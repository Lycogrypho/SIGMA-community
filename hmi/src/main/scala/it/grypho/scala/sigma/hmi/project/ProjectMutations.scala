package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.{ClassConditionMutationRequest, ConditionMutationRequest}
import it.grypho.scala.sigma.persistence.{
  AtomicFile, CellLibraryEntry, CmLibraryEntry, Connection, Controller, EmLibraryEntry, PlcConfig, SigmaProject, UnitLibraryEntry}

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

/** Pure mutation functions over [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]].
  *
  * This is the single mutation layer shared by the Project REST API (M10 edit
  * mode) and the REPL mutation commands (M10b) — no mutation logic may live
  * anywhere else.  Every function:
  *
  *   - is pure: takes a project, returns a new project, never mutates its input;
  *   - validates the result with [[it.grypho.scala.sigma.core.behavior.Validate.processCell Validate.processCell]] before returning
  *     `Right` — an invalid mutation returns `Left(message)` and callers must
  *     keep the previous project;
  *   - reports precise errors for unknown targets (cell / unit / EM / CM /
  *     phase / state).
  *
  * Model-mapping notes:
  *   - a "device status" is a [[it.grypho.scala.sigma.core.behavior.DeviceStatus DeviceStatus]] `(EmRef, StateRef)` entry inside
  *     one of the seven ISA-88 outer-state vectors of a [[it.grypho.scala.sigma.core.behavior.Phase Phase]];
  *   - the "description" of a cell / unit / EM maps to its `role` field; only
  *     control modules have a real `description` field.
  */
object ProjectMutations:

  /** The outer states of a [[it.grypho.scala.sigma.core.behavior.Phase Phase]] that carry EM assignments, in PLC order.
    *
    * Derived from [[it.grypho.scala.sigma.core.behavior.OuterStateRegistry OuterStateRegistry]] since M42.1. The order is now the order
    * a controller runs them in rather than the arbitrary one this vector held,
    * which is visible only in the "expected one of …" error message — and is an
    * improvement there too. */
  val OuterStates: Vector[String] = OuterStateRegistry.slotKeys

  // ── skeleton factory ──────────────────────────────────────────────────────

  /** A minimal valid [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]]: one cell containing one empty unit.
    * Passes [[validate]] immediately and is ready to edit. */
  def newProject(): SigmaProject =
    val unit = ProcessUnit(
      id               = "U-01",
      role             = "Unit",
      conditions       = ConditionCatalog(Map.empty),
      equipmentModules = Vector.empty,
      phases           = Phases(PhaseModelKind.StateMachine, Vector.empty)
    )
    SigmaProject(cells = Vector(ProcessCell("cell_01", "New Project", Vector(unit))))

  // ── validation gate ────────────────────────────────────────────────────────

  /** Run [[it.grypho.scala.sigma.core.behavior.Validate.processCell Validate.processCell]] over every cell **and** [[it.grypho.scala.sigma.core.behavior.Validate.classCatalog Validate.classCatalog]] over
    * the project's class catalog; `Left` with all findings joined into one message.
    *
    * Both checks are needed: `processCell` resolves references *inside* a cell, while
    * `classCatalog` resolves the class-level ones it cannot see — a dangling
    * `EmSlot.emClassName`, `CellClass.unitSlots.unitClassName`, or `ProcessCell.classRef`.
    * Without the second, such a project passes the gate and only fails later, as a
    * flatten/generation error rather than a validation finding. */
  def validate(proj: SigmaProject): Either[String, SigmaProject] =
    val cellErrors    = proj.cells.flatMap(c => Validate.processCell(c).fold(identity, _ => Nil))
    val catalogErrors = Validate.classCatalog(proj.classes, proj.cells).fold(identity, _ => Nil)
    // SIGMA F_0053 — the overrides the gate could not see without flattening.
    val overrideErrors = Validate.paramOverrides(proj.cells, proj.classes)
    // SIGMA F_0048 — resolved where it can be, so a bound unit's conditions name physical tags; a
    // project that does not flatten yet is checked as it stands. SIGMA F_0056 — with the interfaces.
    val resolved = proj.flattenAll.map(_.cells).getOrElse(proj.cells)
    val controllerErrors =
      Validate.controllers(resolved, proj.controllerDecls, proj.allInterfaces, proj.deviceInterfaces)
    // SIGMA F_0095 — every CM_AC, a class's in each instance, and the ACAs they name.
    val acErrors      = AcValidation.errors(resolved, proj.acas)
    val errors        = cellErrors ++ catalogErrors ++ overrideErrors ++ controllerErrors ++ proj.connectionErrors ++ acErrors
    if errors.isEmpty then Right(proj)
    else Left(errors.map(_.message).mkString("; "))

  /** Pass `f`'s result through [[validate]] — the gate the class-catalog mutations
    * share (1.24a).
    *
    * They were the one family that returned `Right` unchecked, against this file's
    * stated contract, so a class edit could leave a dangling `EmSlot.emClassName` or
    * `CellClass.unitSlots` behind and surface it much later as a flatten or generation
    * failure. Naming the gate once, rather than repeating `.flatMap(validate)`, is what
    * makes omitting it from a new mutation visible in review. */
  private def gated(f: => Either[String, SigmaProject]): Either[String, SigmaProject] =
    f.flatMap(validate)

  // ── device-status assignment ───────────────────────────────────────────────

  /** Assign EM `emId` the state `stateName` in `outerState` of phase
    * `phaseName`.  Replaces the EM's existing entry in that outer state, or
    * appends a new one. */
  def setDeviceStatus(
      proj: SigmaProject,
      cellName: String,
      unitId: String,
      phaseName: String,
      outerState: String,
      emId: String,
      stateName: String
  ): Either[String, SigmaProject] =
    boundClassOf(proj, cellName, unitId).flatMap {
      // The class's phases name their EMs by slot; the screen names them by instance id.
      case Some(className) =>
        emRefFor(proj, cellName, unitId, emId)
          .flatMap(setClassDeviceStatus(proj, className, phaseName, outerState, _, stateName))
      case None => setDeviceStatusInline(proj, cellName, unitId, phaseName, outerState, emId, stateName)
    }

  private def setDeviceStatusInline(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String, emId: String, stateName: String
  ): Either[String, SigmaProject] =
    updateUnit(proj, cellName, unitId) { unit =>
      val pi = unit.phases.phases.indexWhere(_.name == phaseName)
      if pi < 0 then Left(s"unknown phase '$phaseName' in unit '$unitId'")
      else
        val ph = unit.phases.phases(pi)
        readState(ph, outerState) match
          case None => Left(unknownOuterState(outerState))
          case Some(vec) =>
            val ds     = DeviceStatus(EmRef(emId), StateRef(stateName))
            val di     = vec.indexWhere(_.device.id == emId)
            val newVec = if di >= 0 then vec.updated(di, ds) else vec :+ ds
            writeState(ph, outerState, newVec)
              .map(newPh => unit.copy(phases = unit.phases.copy(phases = unit.phases.phases.updated(pi, newPh))))
              .toRight(unknownOuterState(outerState))
    }.flatMap(validate)

  // ── renames ────────────────────────────────────────────────────────────────

  /** Rename a cell, and follow the rename into every [[it.grypho.scala.sigma.core.behavior.Scenario Scenario]] that named it (SIGMA F_0025).
    *
    * A scenario names its cell, unit and phase by string and is **not** covered by the
    * mutation gate — [[validate]] runs `Validate.processCell` and `Validate.classCatalog`
    * only — so before this the rename succeeded and left the scenario pointing at a name
    * that no longer existed, surfacing at the next reload or `sigma validate` rather than
    * at the edit. Gated with [[validateWithScenarios]] so the class of mistake cannot
    * return silently. */
  def renameCell(proj: SigmaProject, oldName: String, newName: String): Either[String, SigmaProject] =
    if newName.trim.isEmpty then Left("new name must not be blank")
    else if proj.cells.exists(_.name == newName) then Left(s"cell '$newName' already exists")
    else
      updateCell(proj, oldName)(c => Right(c.copy(name = newName)))
        .map(followIo(proj))
        .map(p => p.copy(scenarios = p.scenarios.map(s =>
          if s.cell == oldName then s.copy(cell = newName) else s)))
        .map(repointSelections(_) {   // SIGMA F_0056
          case MemberSelection.OfUnit(`oldName`, u)   => MemberSelection.OfUnit(newName, u)
          case MemberSelection.OfEm(`oldName`, u, em) => MemberSelection.OfEm(newName, u, em)
          case s                                      => s
        })
        .flatMap(validateWithScenarios)

  /** Rename a unit, and follow the rename into every [[it.grypho.scala.sigma.core.behavior.Scenario Scenario]] that named it — see
    * [[renameCell]] for why the ordinary gate does not catch this (SIGMA F_0025). */
  def renameUnit(proj: SigmaProject, cellName: String, unitId: String, newId: String): Either[String, SigmaProject] =
    if newId.trim.isEmpty then Left("new id must not be blank")
    else
      updateCell(proj, cellName) { cell =>
        if cell.units.exists(_.id == newId) then Left(s"unit '$newId' already exists in cell '$cellName'")
        else
          val i = cell.units.indexWhere(_.id == unitId)
          if i < 0 then Left(s"unknown unit '$unitId' in cell '$cellName'")
          else Right(cell.copy(units = cell.units.updated(i, cell.units(i).copy(id = newId))))
      }.map(p => p.copy(scenarios = p.scenarios.map(s =>
        if s.cell == cellName then renameScenarioUnit(s, unitId, newId) else s)))
        .map(repointSelections(_) {   // SIGMA F_0056
          case MemberSelection.OfUnit(`cellName`, `unitId`)   => MemberSelection.OfUnit(cellName, newId)
          case MemberSelection.OfEm(`cellName`, `unitId`, em) => MemberSelection.OfEm(cellName, newId, em)
          case s                                              => s
        })
        .flatMap(validateWithScenarios)

  /** `s` with unit `from` called `to` wherever it names it: a start and an expectation
    * (SIGMA F_0047 — a scenario names several units since format 12). */
  private def renameScenarioUnit(s: Scenario, from: String, to: String): Scenario =
    s.copy(
      starts       = s.starts.map(st => if st.unit == from then st.copy(unit = to) else st),
      expectations = s.expectations.map(e => if e.unit.contains(from) then e.copy(unit = Some(to)) else e))

  /** Rename an equipment module and rewrite every [[it.grypho.scala.sigma.core.behavior.EmRef EmRef]] to it inside the
    * unit's phases, so device-status assignments stay consistent — and every
    * condition's `emId.x` parameter name (SIGMA F_0004), so the conditions do too. */
  def renameEm(proj: SigmaProject, cellName: String, unitId: String, oldId: String, newId: String): Either[String, SigmaProject] =
    if newId.trim.isEmpty then Left("new id must not be blank")
    else
      updateUnit(proj, cellName, unitId) { unit =>
        if unit.equipmentModules.exists(_.id == newId) then
          Left(s"equipment module '$newId' already exists in unit '$unitId'")
        else
          val i = unit.equipmentModules.indexWhere(_.id == oldId)
          if i < 0 then Left(s"unknown equipment module '$oldId' in unit '$unitId'")
          else
            val ems = unit.equipmentModules.updated(i, unit.equipmentModules(i).copy(id = newId))
            val phs = unit.phases.phases.map(rewriteEmRefs(_, oldId, newId))
            val cat = ParamNamespace.repointEm(unit.conditions, ParamNamespace.emParams(unit.equipmentModules), oldId, newId)
            Right(unit.copy(equipmentModules = ems, conditions = cat, phases = unit.phases.copy(phases = phs)))
      }.map(repointSelections(_) {   // SIGMA F_0056 — the module and anything beneath it
        case MemberSelection.OfEm(`cellName`, `unitId`, em) if em == oldId || em.startsWith(s"$oldId/") =>
          MemberSelection.OfEm(cellName, unitId, newId + em.drop(oldId.length))
        case s => s
      }).flatMap(validate)

  /** Rewrite every [[it.grypho.scala.sigma.core.behavior.EmRef EmRef]] naming `from` — or anything beneath it — to `to` (M41.1).
    *
    * Paths, not ids. Renaming or moving `SKID-01` has to carry `SKID-01/P-01` with
    * it, and the predecessor of this function matched `ds.device.id == oldId`
    * exactly: renaming an EM that had inner EMs left every inner reference pointing
    * at a path that no longer existed. That defect shipped with M26 and was found
    * while planning M41, whose moves need this rewrite anyway — so the fix is the
    * generalisation rather than a patch beside it.
    *
    * Passing `to = ""` is not special-cased: callers that *remove* a reference
    * rather than repoint it collect the affected assignments first (see
    * [[dropEmRefs]]), because a phase slot with a dangling ref must lose the
    * assignment, not gain an empty one. */
  private def rewriteEmRefs(ph: Phase, from: String, to: String): Phase =
    mapAssignments(ph)(_.map(ds => ds.copy(device = EmRef(rewritePath(ds.device.id, from, to)))))

  /** `path`, with a leading `from` segment-run replaced by `to`; unchanged otherwise. */
  private def rewritePath(path: String, from: String, to: String): String =
    if path == from then to
    else if path.startsWith(s"$from/") then to + path.drop(from.length)
    else path

  /** True when `path` names `root` or anything nested inside it. */
  private def isAtOrUnder(path: String, root: String): Boolean =
    path == root || path.startsWith(s"$root/")

  /** Remove every assignment naming `root` or anything beneath it, reporting each. */
  private def dropEmRefs(ph: Phase, root: String): (Phase, Vector[MoveNote]) =
    val lost = ph.allAssignments.filter(ds => isAtOrUnder(ds.device.id, root))
    val notes = lost.map(ds => MoveNote.AssignmentDropped(ph.name, ds.device.id, ds.status.name))
    (mapAssignments(ph)(_.filterNot(ds => isAtOrUnder(ds.device.id, root))), notes)

  // ── element moves (M41) ────────────────────────────────────────────────────

  /** Move one control module from `fromEm` to `toEm`, anywhere in the project (M41.3).
    *
    * Commands targeting it travel when the destination has a state of the same
    * name, and are reported dropped when it does not — a state is a designed part
    * of an EM's interface, so one is never minted to hold an orphan. Crossing a
    * unit boundary additionally clears an interlock that named a condition of the
    * unit being left, and reports any condition there still reading the tag.
    *
    * Both EMs must be standalone: a class-bound module's control modules live in
    * its [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]], where moving one would change every instance at once.
    */
  def moveCm(
      proj: SigmaProject,
      fromCell: String, fromUnit: String, fromEm: String,
      toCell: String, toUnit: String, toEm: String,
      tag: String
  ): Either[String, MoveResult] =
    for
      src <- locateEm(proj, fromCell, fromUnit, fromEm)
      dst <- locateEm(proj, toCell, toUnit, toEm)
      _   <- Either.cond(!src.isClassBound, (), boundEmError(fromEm))
      _   <- Either.cond(!dst.isClassBound, (), boundEmError(toEm))
      _   <- Either.cond(!(fromCell == toCell && fromUnit == toUnit && fromEm == toEm), (),
               s"control module '$tag' is already in '$toEm'")
      cm  <- src.controlModules.find(c => cmTags(c).contains(tag))
               .toRight(s"no control module with tag '$tag' in '$fromEm'")
      _   <- Either.cond(fromCell == toCell || !cellTags(proj, toCell).exists(cmTags(cm).contains), (),
               s"cell '$toCell' already uses one of ${cmTags(cm).mkString(", ")}; " +
               "control-module tags must be unique per cell")
      res <- applyCmMove(proj, fromCell, fromUnit, fromEm, toCell, toUnit, toEm, cm)
    yield res

  /** The write half of [[moveCm]], once every refusal has been settled. */
  private def applyCmMove(
      proj: SigmaProject,
      fromCell: String, fromUnit: String, fromEm: String,
      toCell: String, toUnit: String, toEm: String,
      cm: ControlModule
  ): Either[String, MoveResult] =
    val tags       = cmTags(cm).toSet
    val crossUnit  = fromCell != toCell || fromUnit != toUnit
    val srcCatalog = unitAt(proj, fromCell, fromUnit).map(_.conditions.byName.keySet).getOrElse(Set.empty)
    val dstCatalog = unitAt(proj, toCell, toUnit).map(_.conditions.byName.keySet).getOrElse(Set.empty)

    // An interlock names a condition of the unit the module is leaving. Reset it to
    // the default rather than carrying a name the destination cannot resolve.
    val (arriving, interlockNote) =
      if crossUnit then rehomeInterlock(cm, dstCatalog) else (cm, None)
    val interlockNotes = interlockNote.toVector

    val dstStates = locateEm(proj, toCell, toUnit, toEm).map(_.states.map(_.name).toSet).getOrElse(Set.empty)
    val travelling = locateEm(proj, fromCell, fromUnit, fromEm).toOption.toVector.flatMap: em =>
      em.states.flatMap(st => st.commands.filter(c => tags(c.target.tag.value)).map(st.name -> _))
    val commandNotes = travelling.map: (state, c) =>
      if dstStates(state) then MoveNote.CommandCarried(state, c.target.tag.value)
      else MoveNote.CommandDropped(state, c.target.tag.value)

    val orphanNotes = if crossUnit then orphanedConditions(proj, fromCell, fromUnit, tags) else Vector.empty

    for
      srcEm  <- locateEm(proj, fromCell, fromUnit, fromEm)
      p1     <- replaceEm(proj, fromCell, fromUnit, fromEm, srcEm.copy(
                  controlModules = srcEm.controlModules.filterNot(c => cmTags(c).exists(tags)),
                  states         = srcEm.states.map(st =>
                                     st.copy(commands = st.commands.filterNot(c => tags(c.target.tag.value))))
                ))
      dstEm  <- locateEm(p1, toCell, toUnit, toEm)
      carried = travelling.filter((state, _) => dstStates(state))
      p2     <- replaceEm(p1, toCell, toUnit, toEm, dstEm.copy(
                  controlModules = dstEm.controlModules :+ arriving,
                  states         = dstEm.states.map { st =>
                                     val add = carried.collect { case (s, c) if s == st.name => c }
                                     if add.isEmpty then st else st.copy(commands = st.commands ++ add)
                                   }
                ))
      valid  <- validate(p2)
    yield MoveResult(valid, interlockNotes ++ commandNotes ++ orphanNotes)

  /** Move an equipment module — with its whole subtree — to another unit, or to a
    * different place in the same one (M41.4).
    *
    * `toParent` is `None` for the destination unit's top level and `Some(path)` to
    * nest it inside an existing module, so promotion and demotion are this one
    * operation rather than two more. Within a unit the phase references are
    * repointed at the new path; across units they are dropped and reported, since
    * the destination unit's phases are its own and no correspondence exists.
    */
  def moveEm(
      proj: SigmaProject,
      fromCell: String, fromUnit: String, fromEmPath: String,
      toCell: String, toUnit: String, toParent: Option[String]
  ): Either[String, MoveResult] =
    for
      em     <- locateEm(proj, fromCell, fromUnit, fromEmPath)
      srcU   <- unitAt(proj, fromCell, fromUnit).toRight(s"unknown unit '$fromUnit' in cell '$fromCell'")
      dstU   <- unitAt(proj, toCell, toUnit).toRight(s"unknown unit '$toUnit' in cell '$toCell'")
      _      <- Either.cond(srcU.classRef.isEmpty, (), classBoundError(fromUnit))
      _      <- Either.cond(dstU.classRef.isEmpty, (), classBoundError(toUnit))
      parent <- toParent.fold[Either[String, Option[EquipmentModule]]](Right(None))(p =>
                  locateEm(proj, toCell, toUnit, p).map(Some(_)))
      _      <- toParent.filter(_ => parent.exists(_.isClassBound)).map(boundEmError).toLeft(())
      // Moving a module into itself or into its own descendant would detach the
      // subtree from the tree it is being spliced into.
      _      <- Either.cond(
                  !(fromCell == toCell && fromUnit == toUnit &&
                    toParent.exists(p => isAtOrUnder(p, fromEmPath))), (),
                  s"cannot move '$fromEmPath' into itself")
      newPath = toParent.fold(em.id)(p => s"$p/${em.id}")
      // Path alone does not say "no move": the same path in a different unit is a
      // perfectly good destination.
      _      <- Either.cond(!(fromCell == toCell && fromUnit == toUnit && newPath == fromEmPath), (),
                  s"'$fromEmPath' is already there")
      siblings = parent.map(_.equipmentModules).getOrElse(
                   if fromCell == toCell && fromUnit == toUnit then
                     dstU.equipmentModules.filterNot(_.id == fromEmPath.split('/').head)
                   else dstU.equipmentModules)
      _      <- Either.cond(!siblings.exists(_.id == em.id), (),
                  s"'${em.id}' already exists at the destination")
      _      <- Either.cond(depthOf(em) + toParent.fold(0)(_.split('/').length) < Validate.MaxEmDepth + 1, (),
                  s"moving '$fromEmPath' there would exceed the nesting limit of ${Validate.MaxEmDepth}")
      _      <- Either.cond(fromCell == toCell || !cellTags(proj, toCell).exists(subtreeTags(em)), (),
                  s"cell '$toCell' already uses one of this module's control-module tags")
      res    <- applyEmMove(proj, fromCell, fromUnit, fromEmPath, toCell, toUnit, toParent, em, newPath)
    yield res

  /** The write half of [[moveEm]]. */
  private def applyEmMove(
      proj: SigmaProject,
      fromCell: String, fromUnit: String, fromEmPath: String,
      toCell: String, toUnit: String, toParent: Option[String],
      em: EquipmentModule, newPath: String
  ): Either[String, MoveResult] =
    val sameUnit = fromCell == toCell && fromUnit == toUnit
    val notes    = Vector.newBuilder[MoveNote]

    // Crossing a unit boundary, the subtree's interlocks name conditions it is
    // leaving behind, and conditions here may read tags it is taking away. Same
    // rule as `moveCm`, applied to every module in the tree rather than to one.
    val dstConditions = unitAt(proj, toCell, toUnit).map(_.conditions.byName.keySet).getOrElse(Set.empty)
    val (arriving, interlockNotes) =
      if sameUnit then (em, Vector.empty) else rehomeSubtree(em, dstConditions)
    notes ++= interlockNotes
    if !sameUnit then notes ++= orphanedConditions(proj, fromCell, fromUnit, subtreeTags(em))

    // Detach first, then splice, so a same-unit move cannot see the module twice.
    val detached = updateUnit(proj, fromCell, fromUnit) { u =>
      removeAt(u.equipmentModules, fromEmPath.split('/').toList)
        .toRight(s"unknown equipment module '$fromEmPath' in unit '$fromUnit'")
        .map { detachedEms =>
          // SIGMA F_0074 — a phase commands top-level modules only: its assignments follow a module
          // that stays at the top level, and are dropped (and reported) once it is nested. The
          // parent it left no longer commands it.
          val phases =
            if sameUnit && !newPath.contains('/') then u.phases.phases.map(rewriteEmRefs(_, fromEmPath, newPath))
            else u.phases.phases.map { ph =>
              val (p, ns) = dropEmRefs(ph, fromEmPath)
              notes ++= ns
              p
            }
          val parentPath   = fromEmPath.split('/').init.mkString("/")
          val (ems, kids)  =
            if parentPath.isEmpty then (detachedEms, Vector.empty)
            else dropChildAssignments(detachedEms, parentPath, em.id)
          notes ++= kids
          // Within the unit, `emPath.x` parameter names follow the module (SIGMA F_0004);
          // across units they stay behind and the gate reports them unresolved.
          val conditions =
            if sameUnit then ParamNamespace.repointEm(u.conditions, ParamNamespace.emParams(u.equipmentModules), fromEmPath, newPath)
            else u.conditions
          u.copy(equipmentModules = ems, conditions = conditions, phases = u.phases.copy(phases = phases))
        }
    }

    for
      p1    <- detached
      p2    <- updateUnit(p1, toCell, toUnit) { u =>
                 toParent match
                   case None    => Right(u.copy(equipmentModules = u.equipmentModules :+ arriving))
                   case Some(p) =>
                     insertUnder(u.equipmentModules, p.split('/').toList, arriving)
                       .toRight(s"unknown equipment module '$p' in unit '$toUnit'")
                       .map(ems => u.copy(equipmentModules = ems))
               }
      valid <- validate(p2)
    yield MoveResult(valid, notes.result())

  /** SIGMA F_0074 — `ems` with no state of the EM at `parentPath` commanding `child` any more, each
    * assignment dropped reported. */
  private def dropChildAssignments(
      ems: Vector[EquipmentModule], parentPath: String, child: String
  ): (Vector[EquipmentModule], Vector[MoveNote]) =
    val notes = Vector.newBuilder[MoveNote]
    def go(es: Vector[EquipmentModule], prefix: String): Vector[EquipmentModule] =
      es.map { e =>
        val path = if prefix.isEmpty then e.id else s"$prefix/${e.id}"
        val here =
          if path != parentPath then e
          else e.copy(states = e.states.map { st =>
            val (gone, kept) = st.children.partition(_.device.id == child)
            notes ++= gone.map(c => MoveNote.ChildAssignmentDropped(path, st.name, child, c.status.name))
            st.copy(children = kept)
          })
        here.copy(equipmentModules = go(here.equipmentModules, path))
      }
    (go(ems, ""), notes.result())

  /** Move a whole unit to another cell (M41.5).
    *
    * The simplest of the three: a unit owns its conditions, phases and modules, so
    * nothing inside it needs rewriting. What does need rewriting is outside it —
    * a [[it.grypho.scala.sigma.core.behavior.Scenario Scenario]] names its cell by string, and would silently stop matching any
    * run if the unit moved out from under it.
    */
  def moveUnit(
      proj: SigmaProject, fromCell: String, toCell: String, unitId: String
  ): Either[String, MoveResult] =
    for
      src  <- proj.cells.find(_.name == fromCell).toRight(s"unknown cell '$fromCell'")
      dst  <- proj.cells.find(_.name == toCell).toRight(s"unknown cell '$toCell'")
      _    <- Either.cond(fromCell != toCell, (), s"unit '$unitId' is already in cell '$toCell'")
      unit <- src.units.find(_.id == unitId).toRight(s"unknown unit '$unitId' in cell '$fromCell'")
      _    <- Either.cond(!dst.units.exists(_.id == unitId), (),
                s"cell '$toCell' already has a unit '$unitId'")
      _    <- Either.cond(!cellTags(proj, toCell).exists(unitTags(unit)), (),
                s"cell '$toCell' already uses one of this unit's control-module tags; " +
                "they share one globals block")
      moved = proj.copy(cells = proj.cells.map { c =>
                if c.name == fromCell then c.copy(units = c.units.filterNot(_.id == unitId))
                else if c.name == toCell then c.copy(units = c.units :+ unit)
                else c
              })
      affected = proj.scenarios.filter(s => s.cell == fromCell && s.units.contains(unitId))
      // SIGMA F_0047 — a scenario runs one cell: one that also starts a unit staying behind
      // cannot follow, and repointing it would split it across two cells.
      _    <- affected.find(_.units.exists(_ != unitId))
                .map(s => s"scenario '${s.name}' also starts other units of '$fromCell'; edit it first").toLeft(())
      repointed = moved.copy(scenarios = moved.scenarios.map(s =>
                    if s.cell == fromCell && s.units.contains(unitId) then s.copy(cell = toCell) else s))
      valid <- validate(repointed)
    yield MoveResult(valid, affected.map(s => MoveNote.ScenarioRepointed(s.name, toCell)))

  // ── move helpers ───────────────────────────────────────────────────────────

  private def unitAt(proj: SigmaProject, cellName: String, unitId: String): Option[ProcessUnit] =
    proj.cells.find(_.name == cellName).flatMap(_.units.find(_.id == unitId))

  /** Reset an interlock the destination unit cannot resolve, and say so.
    *
    * A `ConditionRef` names an entry in *its unit's* catalog, so it cannot follow
    * the module out of that unit. `AlwaysTrue` is already every control module's
    * default and means "no interlock" everywhere that reads one, which is why it
    * is the honest landing place rather than a copy of the condition. */
  private def rehomeInterlock(
      cm: ControlModule, destinationConditions: Set[String]
  ): (ControlModule, Option[MoveNote]) = cm match
    case p: PrimitiveCM if !ConditionRef.isSentinel(p.interlock) && !destinationConditions(p.interlock.name) =>
      (p.copy(interlock = ConditionRef.AlwaysTrue), Some(MoveNote.InterlockCleared(p.tag.value, p.interlock.name)))
    case other => (other, None)

  /** [[rehomeInterlock]] over a whole subtree, for [[moveEm]]. */
  private def rehomeSubtree(
      em: EquipmentModule, destinationConditions: Set[String]
  ): (EquipmentModule, Vector[MoveNote]) =
    val cms   = em.controlModules.map(rehomeInterlock(_, destinationConditions))
    val inner = em.equipmentModules.map(rehomeSubtree(_, destinationConditions))
    (em.copy(controlModules = cms.map(_._1), equipmentModules = inner.map(_._1)),
      cms.flatMap(_._2) ++ inner.flatMap(_._2))

  /** Conditions of the unit being left that still read one of `tags`.
    *
    * Reported here or nowhere: `IoInventory` counts a condition tag as a signal in
    * its own right, so a condition left reading a departed module's tag passes
    * validation unchanged. Within one cell the generated code still resolves too —
    * one globals block per cell — so the failure appears only across cells, at
    * generate time. */
  private def orphanedConditions(
      proj: SigmaProject, cellName: String, unitId: String, tags: Set[String]
  ): Vector[MoveNote] =
    unitAt(proj, cellName, unitId).toVector.flatMap: u =>
      u.conditions.byName.toVector.flatMap: (name, cond) =>
        conditionTags(cond).filter(tags).map(t => MoveNote.ConditionLeftBehind(name, t))

  /** Every control-module tag in a cell — the scope tag uniqueness is judged in,
    * because one globals block is emitted per cell. */
  private def cellTags(proj: SigmaProject, cellName: String): Set[String] =
    proj.cells.find(_.name == cellName).toVector.flatMap(_.units.flatMap(unitTags)).toSet

  private def unitTags(u: ProcessUnit): Set[String] = u.equipmentModules.flatMap(subtreeTags).toSet

  private def subtreeTags(em: EquipmentModule): Set[String] =
    (em.controlModules.flatMap(cmTags) ++ em.equipmentModules.flatMap(subtreeTags)).toSet

  /** Nesting levels in `em`, counting itself: a leaf is 1. */
  private def depthOf(em: EquipmentModule): Int =
    if em.equipmentModules.isEmpty then 1 else 1 + em.equipmentModules.map(depthOf).max

  /** Every tag a condition reads, so a condition orphaned by a move can be named. */
  private def conditionTags(c: Condition): Vector[String] = c match
    case Condition.Status(t)            => Vector(t.value)
    case Condition.OverThreshold(t, _)  => Vector(t.value)
    case Condition.BelowThreshold(t, _) => Vector(t.value)
    case Condition.Negate(inner)        => conditionTags(inner)
    case Condition.And(l, r)            => conditionTags(l) ++ conditionTags(r)
    case Condition.Or(l, r)             => conditionTags(l) ++ conditionTags(r)
    case Condition.Xor(l, r)            => conditionTags(l) ++ conditionTags(r)
    case _                              => Vector.empty

  /** Remove the EM at `path`, at any nesting level. */
  private def removeAt(ems: Vector[EquipmentModule], path: List[String]): Option[Vector[EquipmentModule]] =
    path match
      case Nil         => None
      case last :: Nil =>
        val i = ems.indexWhere(_.id == last)
        Option.when(i >= 0)(ems.patch(i, Nil, 1))
      case head :: rest =>
        val i = ems.indexWhere(_.id == head)
        Option.when(i >= 0)(()).flatMap(_ =>
          removeAt(ems(i).equipmentModules, rest).map(cs => ems.updated(i, ems(i).copy(equipmentModules = cs))))

  /** Append `child` to the EM at `path`, at any nesting level. */
  private def insertUnder(
      ems: Vector[EquipmentModule], path: List[String], child: EquipmentModule
  ): Option[Vector[EquipmentModule]] =
    path match
      case Nil         => None
      case last :: Nil =>
        val i = ems.indexWhere(_.id == last)
        Option.when(i >= 0)(ems.updated(i, ems(i).copy(equipmentModules = ems(i).equipmentModules :+ child)))
      case head :: rest =>
        val i = ems.indexWhere(_.id == head)
        Option.when(i >= 0)(()).flatMap(_ =>
          insertUnder(ems(i).equipmentModules, rest, child).map(cs => ems.updated(i, ems(i).copy(equipmentModules = cs))))

  // ── control modules ────────────────────────────────────────────────────────

  /** Add a primitive CM of any type to an equipment module, with its text configuration — an
    * accumulator's trigger or source, which it is refused without (SIGMA F_0010). The tag must be
    * unique across all CM tags of the unit. */
  def addCm(
      proj: SigmaProject,
      cellName: String,
      unitId: String,
      emId: String,
      cmType: String,
      tag: String,
      description: String,
      configText: Map[String, String] = Map.empty
  ): Either[String, SigmaProject] =
    // Any case: upper-casing the request could never match a type named `RunHour` (SIGMA F_0010).
    val parsedType = CmType.values.find(_.toString.equalsIgnoreCase(cmType.trim))
    if tag.trim.isEmpty then Left("tag must not be blank")
    else
      parsedType match
        case None => Left(s"unknown CM type '$cmType' (expected one of ${CmType.values.mkString(", ")})")
        case Some(tpe) =>
          val taken = proj.cells.find(_.name == cellName).toVector
            .flatMap(_.units.filter(_.id == unitId))
            .flatMap(_.equipmentModules.flatMap(_.controlModules).flatMap(cmTags))
          if taken.contains(tag) then Left(s"tag '$tag' already exists in unit '$unitId'")
          else
            updateEm(proj, cellName, unitId, emId) { em =>
              Right(em.copy(controlModules = em.controlModules :+
                PrimitiveCM(tpe, Tag(tag), description, configText = configText.filter(_._2.trim.nonEmpty))))
            }.flatMap(validate)

  /** Remove the CM of `emId` whose tag set contains `cmTag` (primitive tag or
    * any role tag of a composite).  Fails validation — and therefore returns
    * `Left` — if any state command still references the removed CM. */
  def removeCm(proj: SigmaProject, cellName: String, unitId: String, emId: String, cmTag: String): Either[String, SigmaProject] =
    updateEm(proj, cellName, unitId, emId) { em =>
      if !em.controlModules.exists(cm => cmTags(cm).contains(cmTag)) then
        Left(s"no control module with tag '$cmTag' in '$emId'")
      else Right(em.copy(controlModules = em.controlModules.filterNot(cm => cmTags(cm).contains(cmTag))))
    }.flatMap(validate)

  private def cmTags(cm: ControlModule): Vector[String] = cm match
    case c: PrimitiveCM => Vector(c.tag.value)
    case c: CM_V2S      => Vector(c.openCmd.value, c.closedFb.value)
    case c: CM_CV       => Vector(c.positionCmd.value, c.positionFb.value)
    case c: CM_M2S      => Vector(c.runCmd.value, c.runFb.value)
    case c: CM_MFD      => Vector(c.speedCmd.value, c.speedFb.value)

  // ── descriptions ───────────────────────────────────────────────────────────

  /** Cell "description" — maps to [[it.grypho.scala.sigma.core.behavior.ProcessCell.role ProcessCell.role]]. */
  def setCellDescription(proj: SigmaProject, cellName: String, text: String): Either[String, SigmaProject] =
    updateCell(proj, cellName)(c => Right(c.copy(role = text))).flatMap(validate)

  /** Unit "description" — maps to [[it.grypho.scala.sigma.core.behavior.ProcessUnit.role ProcessUnit.role]]. */
  def setUnitDescription(proj: SigmaProject, cellName: String, unitId: String, text: String): Either[String, SigmaProject] =
    updateUnit(proj, cellName, unitId)(u => Right(u.copy(role = text))).flatMap(validate)

  /** EM "description" — maps to [[it.grypho.scala.sigma.core.behavior.EquipmentModule.role EquipmentModule.role]]. */
  def setEmDescription(proj: SigmaProject, cellName: String, unitId: String, emId: String, text: String): Either[String, SigmaProject] =
    // SIGMA F_0055 — by path, so an inner module's own workspace can set it. Instance-level, so
    // it never edits through to a class.
    locateEm(proj, cellName, unitId, emId)
      .flatMap(em => replaceEm(proj, cellName, unitId, emId, em.copy(role = text)))
      .flatMap(validate)

  /** CM description — the only element with a real `description` field. */
  def setCmDescription(proj: SigmaProject, cellName: String, unitId: String, emId: String, cmTag: String, text: String): Either[String, SigmaProject] =
    updateEm(proj, cellName, unitId, emId) { em =>
      if !em.controlModules.exists(cm => cmTags(cm).contains(cmTag)) then
        Left(s"no control module with tag '$cmTag' in '$emId'")
      else
        val cms = em.controlModules.map { cm =>
          if !cmTags(cm).contains(cmTag) then cm
          else cm match
            case c: PrimitiveCM => c.copy(description = text)
            case c: CM_V2S      => c.copy(description = text)
            case c: CM_CV       => c.copy(description = text)
            case c: CM_M2S      => c.copy(description = text)
            case c: CM_MFD      => c.copy(description = text)
        }
        Right(em.copy(controlModules = cms))
    }.flatMap(validate)

  /** Set (or update) one Config_* parameter for a primitive CM.
    * Validation rejects unknown field names via `ValidationError.UnknownCmConfigField`. */
  def setCmConfigParam(
      proj: SigmaProject, cellName: String, unitId: String, emId: String,
      cmTag: String, param: String, value: Double
  ): Either[String, SigmaProject] =
    updateEm(proj, cellName, unitId, emId) { em =>
      if !em.controlModules.exists { case c: PrimitiveCM => c.tag.value == cmTag; case _ => false } then
        Left(s"no primitive CM with tag '$cmTag' in '$emId'")
      else
        Right(em.copy(controlModules = em.controlModules.map {
          case c: PrimitiveCM if c.tag.value == cmTag => c.copy(configParams = c.configParams + (param -> value))
          case c => c
        }))
    }.flatMap(validate)

  /** Remove one Config_* parameter from a primitive CM (reverts to the registry default at generate/runtime time). */
  def removeCmConfigParam(
      proj: SigmaProject, cellName: String, unitId: String, emId: String,
      cmTag: String, param: String
  ): Either[String, SigmaProject] =
    updateEm(proj, cellName, unitId, emId) { em =>
      if !em.controlModules.exists { case c: PrimitiveCM => c.tag.value == cmTag; case _ => false } then
        Left(s"no primitive CM with tag '$cmTag' in '$emId'")
      else
        Right(em.copy(controlModules = em.controlModules.map {
          case c: PrimitiveCM if c.tag.value == cmTag => c.copy(configParams = c.configParams - param)
          case c => c
        }))
    }.flatMap(validate)

  /** Set one text configuration field of a primitive CM (SIGMA F_0010). Validation refuses a field
    * the type does not have and a name that resolves to nothing. */
  def setCmConfigText(
      proj: SigmaProject, cellName: String, unitId: String, emId: String,
      cmTag: String, field: String, value: String
  ): Either[String, SigmaProject] =
    updateCmConfigText(proj, cellName, unitId, emId, cmTag)(_ + (field -> value.trim))

  /** Clear one text configuration field — refused by validation when the field is required. */
  def removeCmConfigText(
      proj: SigmaProject, cellName: String, unitId: String, emId: String,
      cmTag: String, field: String
  ): Either[String, SigmaProject] =
    updateCmConfigText(proj, cellName, unitId, emId, cmTag)(_ - field)

  private def updateCmConfigText(
      proj: SigmaProject, cellName: String, unitId: String, emId: String, cmTag: String
  )(f: Map[String, String] => Map[String, String]): Either[String, SigmaProject] =
    updateEm(proj, cellName, unitId, emId) { em =>
      if !em.controlModules.exists { case c: PrimitiveCM => c.tag.value == cmTag; case _ => false } then
        Left(s"no primitive CM with tag '$cmTag' in '$emId'")
      else
        Right(em.copy(controlModules = em.controlModules.map {
          case c: PrimitiveCM if c.tag.value == cmTag => c.copy(configText = f(c.configText))
          case c => c
        }))
    }.flatMap(validate)

  // ── advanced controllers (SIGMA F_0095; SIGMA DesignNotes §5.65) ───────────────────────────────────────

  /** Add `CM_AC` `tag` to an equipment module, configured by `config` — with an identity made
    * here, whatever `config` carries: a new controller is never an existing one's, or the ACA
    * would hand it that one's learned state. A class-bound module's goes to its class,
    * whose instances each derive their own identity from it. */
  def addAdvancedController(
      proj: SigmaProject, cellName: String, unitId: String, emId: String,
      tag: String, description: String, config: AcConfig
  ): Either[String, SigmaProject] =
    val t = tag.trim
    val taken = proj.cells.find(_.name == cellName).toVector
      .flatMap(_.units.filter(_.id == unitId))
      .flatMap(_.equipmentModules.flatMap(_.controlModules).flatMap(cmTags))
    if t.isEmpty then Left("tag must not be blank")
    else if taken.contains(t) then Left(s"tag '$t' already exists in unit '$unitId'")
    else
      val cm = PrimitiveCM(CmType.AC, Tag(t), description, ac = Some(config.copy(identity = AcId.random())))
      gated(updateEm(proj, cellName, unitId, emId)(em => Right(em.copy(controlModules = em.controlModules :+ cm))))

  /** Replace `CM_AC` `cmTag`'s configuration with `config` — its kind, ACA, sample time,
    * inputs, CVs, outputs and parameters — keeping its identity, which no edit changes. */
  def setAdvancedController(
      proj: SigmaProject, cellName: String, unitId: String, emId: String, cmTag: String, config: AcConfig
  ): Either[String, SigmaProject] =
    gated(updateEm(proj, cellName, unitId, emId) { em =>
      em.controlModules.collectFirst { case c: PrimitiveCM if c.tag.value == cmTag => c } match
        case None => Left(s"no primitive CM with tag '$cmTag' in '$emId'")
        case Some(c) =>
          c.ac.filter(_ => c.cmType == CmType.AC).toRight(s"'$cmTag' is no CM_AC").map { old =>
            em.copy(controlModules = em.controlModules.map {
              case x: PrimitiveCM if x.tag.value == cmTag => x.copy(ac = Some(config.copy(identity = old.identity)))
              case x => x
            })
          }
    })

  /** Declare ACA `name`, the application one device runs. */
  def addAca(proj: SigmaProject, name: String, description: String): Either[String, SigmaProject] =
    val n = name.trim
    if n.isEmpty then Left("ACA name must not be blank")
    else if proj.acas.exists(_.name == n) then Left(s"ACA '$n' already exists")
    else validate(proj.copy(acas = proj.acas :+ AcaInstance(n, description)))

  /** Set ACA `name`'s description. */
  def setAcaDescription(proj: SigmaProject, name: String, description: String): Either[String, SigmaProject] =
    if !proj.acas.exists(_.name == name) then Left(s"unknown ACA '$name'")
    else validate(proj.copy(acas = proj.acas.map(a => if a.name == name then a.copy(description = description) else a)))

  /** Rename an ACA, and every `CM_AC` — of a cell or of a class — that names it. */
  def renameAca(proj: SigmaProject, name: String, newName: String): Either[String, SigmaProject] =
    val n = newName.trim
    if !proj.acas.exists(_.name == name) then Left(s"unknown ACA '$name'")
    else if n.isEmpty then Left("ACA name must not be blank")
    else if n != name && proj.acas.exists(_.name == n) then Left(s"ACA '$n' already exists")
    else
      val moved = mapAcConfigs(proj)(a => if a.aca == name then a.copy(aca = n) else a)
      validate(moved.copy(acas = moved.acas.map(a => if a.name == name then a.copy(name = n) else a)))

  /** Remove an ACA — refused while a `CM_AC` names it, which would be left run by nothing. */
  def removeAca(proj: SigmaProject, name: String): Either[String, SigmaProject] =
    val users = acUsers(proj, name)
    if !proj.acas.exists(_.name == name) then Left(s"unknown ACA '$name'")
    else if users.nonEmpty then Left(s"ACA '$name' runs ${users.mkString(", ")}; move them to another first")
    else validate(proj.copy(acas = proj.acas.filterNot(_.name == name)))

  /** Every `CM_AC` configuration of `proj`, the cells' and the classes', through `f`. */
  private def mapAcConfigs(proj: SigmaProject)(f: AcConfig => AcConfig): SigmaProject =
    def cms(v: Vector[ControlModule]) = v.map {
      case c: PrimitiveCM => c.copy(ac = c.ac.map(f))
      case c              => c
    }
    def ems(v: Vector[EquipmentModule]): Vector[EquipmentModule] =
      v.map(e => e.copy(controlModules = cms(e.controlModules), equipmentModules = ems(e.equipmentModules)))
    proj.copy(
      cells = proj.cells.map(c => c.copy(units = c.units.map(u => u.copy(equipmentModules = ems(u.equipmentModules))))),
      classes = proj.classes.copy(emClasses = proj.classes.emClasses.view.mapValues(k =>
        k.copy(controlModules = k.controlModules.map(s => s.copy(ac = s.ac.map(f))))).toMap))

  /** Where the `CM_AC`s naming ACA `name` are: `<cell>/<unit>/<em>/<tag>`, and
    * `class <name>/<slot>` for a class's. */
  private def acUsers(proj: SigmaProject, name: String): Vector[String] =
    val inCells = for
      c       <- proj.cells
      u       <- c.units
      (p, cm) <- AcValidation.modules(u)
      if cm.ac.exists(_.aca == name)
    yield s"'${c.name}/${u.id}/$p'"
    val inClasses = for
      (k, cls) <- proj.classes.emClasses.toVector.sortBy(_._1)
      s        <- cls.controlModules
      if s.ac.exists(_.aca == name)
    yield s"'class $k/${s.slotTag}'"
    inCells ++ inClasses

  // ── controllers (SIGMA F_0048; SIGMA DesignNotes §5.51) ─────────────────────────────────────────────────

  /** A PLC from a brand and an address given together; one without the other is refused,
    * since a controller's PLC is both or neither. */
  private def plcOf(brand: Option[String], address: Option[String]): Either[String, Option[PlcConfig]] =
    (brand.map(_.trim).filter(_.nonEmpty), address.map(_.trim).filter(_.nonEmpty)) match
      case (Some(b), Some(a)) => Right(Some(PlcConfig(b, a)))
      case (None, None)       => Right(None)
      case _                  => Left("a controller's PLC needs both a brand and an address")

  /** Declare controller `name`, with its own PLC when `brand` and `address` are given. */
  def addController(proj: SigmaProject, name: String, brand: Option[String], address: Option[String]): Either[String, SigmaProject] =
    val n = name.trim
    if n.isEmpty then Left("controller name must not be blank")
    else if proj.controllers.exists(_.name == n) then Left(s"controller '$n' already exists")
    else plcOf(brand, address).flatMap(plc => validate(proj.copy(controllers = proj.controllers :+ Controller(n, plc))))

  /** Set, or clear, controller `name`'s own PLC. */
  def setControllerPlc(proj: SigmaProject, name: String, brand: Option[String], address: Option[String]): Either[String, SigmaProject] =
    for
      _   <- Either.cond(proj.controllers.exists(_.name == name), (), s"unknown controller '$name'")
      plc <- plcOf(brand, address)
      res <- validate(proj.copy(controllers = proj.controllers.map(c => if c.name == name then c.copy(plc = plc) else c)))
    yield res

  /** Rename a controller, and every cell, unit, interface end and partner connection that
    * names it. */
  def renameController(proj: SigmaProject, name: String, newName: String): Either[String, SigmaProject] =
    val n = newName.trim
    if !proj.controllers.exists(_.name == name) then Left(s"unknown controller '$name'")
    else if n.isEmpty then Left("controller name must not be blank")
    else if n != name && proj.controllers.exists(_.name == n) then Left(s"controller '$n' already exists")
    else
      def repoint(c: Option[String]) = c.map(x => if x == name then n else x)
      def one(x: String) = if x == name then n else x
      validate(followIo(proj)(proj.copy(
        controllers = proj.controllers.map { c =>
          val ids = c.conn.connectionIds.map((p, id) => one(p) -> id)
          (if c.name == name then c.copy(name = n) else c).copy(conn = c.conn.copy(connectionIds = ids))
        },
        cells = proj.cells.map(c => c.copy(controller = repoint(c.controller),
          units = c.units.map(u => u.copy(controller = repoint(u.controller),
            interfaceBindings = u.interfaceBindings.map(b => b.copy(consumers = b.consumers.map(one))))))),
        interfaces = proj.interfaces.map(i => i.copy(producer = one(i.producer), consumers = i.consumers.map(one))),
        deviceInterfaces = proj.deviceInterfaces.map(d => d.copy(controller = one(d.controller))))))

  /** SIGMA F_0174 — `after`, with its I/O maps moved to the controllers that now hold their signals
    * ([[it.grypho.scala.sigma.core.behavior.IoMaps.follow IoMaps.follow]]). Every mutation that
    * changes which controller a unit runs on, or a controller's name, goes through it: the maps
    * are keyed by that name, and no gate runs `Validate.ioMap` to notice they were left behind. */
  private def followIo(before: SigmaProject)(after: SigmaProject): SigmaProject =
    after.copy(ioMap = after.ioMap.map(_.follow(before.cells, after.cells)))

  /** Remove a controller — refused while a cell or unit names it, which would otherwise be
    * left naming nothing, or an interface does (SIGMA F_0056). Its partners forget their
    * connection to it. */
  def removeController(proj: SigmaProject, name: String): Either[String, SigmaProject] =
    val users = proj.cells.flatMap(c =>
      c.controller.filter(_ == name).map(_ => s"cell '${c.name}'").toVector ++
        c.units.filter(_.controller.contains(name)).map(u => s"unit '${c.name}/${u.id}'"))
    // SIGMA F_0062 — with the ones unit classes declare, which a consumer's wiring names
    val ifaces = proj.allInterfaces.filter(i => i.producer == name || i.consumers.contains(name)).map(_.name) ++
      proj.deviceInterfaces.filter(_.controller == name).map(_.name)   // SIGMA F_0063
    if !proj.controllers.exists(_.name == name) then Left(s"unknown controller '$name'")
    else if users.nonEmpty then Left(s"controller '$name' runs ${users.mkString(", ")}; reassign them first")
    else if ifaces.nonEmpty then
      Left(s"controller '$name' is an end of interface ${ifaces.mkString("'", "', '", "'")}; remove it from them first")
    else validate(proj.copy(controllers = proj.controllers.filterNot(_.name == name)
      .map(c => c.copy(conn = c.conn.copy(connectionIds = c.conn.connectionIds - name)))))

  /** Run cell `cellName` — or its unit `unitId`, when given — on `controller`, or clear it.
    * A unit's controller is instance identity, so a class-bound unit keeps its own and
    * nothing is routed to its class. The gate refuses a name the project does not declare,
    * and a layout that would make logic read another controller's signal. */
  def assignController(
      proj: SigmaProject, cellName: String, unitId: Option[String], controller: Option[String]
  ): Either[String, SigmaProject] =
    val target = controller.map(_.trim).filter(_.nonEmpty)
    unitId match
      case None     => updateCell(proj, cellName)(c => Right(c.copy(controller = target))).map(followIo(proj)).flatMap(validate)
      case Some(id) => updateUnit(proj, cellName, id)(u => Right(u.copy(controller = target))).map(followIo(proj)).flatMap(validate)

  // ── interfaces (SIGMA F_0056; SIGMA DesignNotes §5.52) ────────────────────────────────────────────────

  /** Set, or clear, controller `name`'s ID. The gate checks its form and that no other
    * controller has it. */
  def setControllerId(proj: SigmaProject, name: String, id: Option[String]): Either[String, SigmaProject] =
    updateController(proj, name)(_.copy(id = id.map(_.trim).filter(_.nonEmpty)))

  /** Replace controller `name`'s connection data. */
  def setControllerConnection(proj: SigmaProject, name: String, conn: Connection): Either[String, SigmaProject] =
    updateController(proj, name)(_.copy(conn = conn))

  private def updateController(proj: SigmaProject, name: String)(f: Controller => Controller): Either[String, SigmaProject] =
    if !proj.controllers.exists(_.name == name) then Left(s"unknown controller '$name'")
    else validate(proj.copy(controllers = proj.controllers.map(c => if c.name == name then f(c) else c)))

  /** Add `iface`, or replace the interface called `previous` with it — a rename when the
    * names differ. Its ends, protocol, timing and members are the gate's to check. */
  def saveInterface(proj: SigmaProject, previous: Option[String], iface: Interface): Either[String, SigmaProject] =
    val i = iface.copy(name = iface.name.trim)
    previous match
      case None =>
        if proj.interfaces.exists(_.name == i.name) then Left(s"interface '${i.name}' already exists")
        else validate(proj.copy(interfaces = proj.interfaces :+ i))
      case Some(p) =>
        if !proj.interfaces.exists(_.name == p) then Left(s"unknown interface '$p'")
        else if i.name != p && proj.interfaces.exists(_.name == i.name) then Left(s"interface '${i.name}' already exists")
        else validate(proj.copy(interfaces = proj.interfaces.map(x => if x.name == p then i else x)))

  /** Remove interface `name`; a consumer still reading one of its signals is then refused
    * by the gate, naming the signal. */
  def removeInterface(proj: SigmaProject, name: String): Either[String, SigmaProject] =
    if !proj.interfaces.exists(_.name == name) then Left(s"unknown interface '$name'")
    else validate(proj.copy(interfaces = proj.interfaces.filterNot(_.name == name)))

  /** `proj` with every interface selection passed through `f` — how a rename of a cell, a
    * unit or a module follows into the interfaces that chose it. Any other edit that
    * strands a selection is refused by the gate, which runs
    * [[it.grypho.scala.sigma.core.behavior.Validate.controllers Validate.controllers]]. */
  private def repointSelections(proj: SigmaProject)(f: MemberSelection => MemberSelection): SigmaProject =
    proj.copy(interfaces = proj.interfaces.map(i => i.copy(selections = i.selections.map(f))))

  // ── interfaces declared on unit classes (SIGMA F_0062; SIGMA DesignNotes §5.55) ──────────────────────

  /** Add `ci` to unit class `unitClass`, or replace its interface `previous` with it. A
    * rename follows into every instance's wiring of it; names and members are the gate's to
    * check. */
  def saveClassInterface(
      proj: SigmaProject, unitClass: String, previous: Option[String], ci: ClassInterface
  ): Either[String, SigmaProject] =
    val i = ci.copy(name = ci.name.trim)
    proj.classes.unitClasses.get(unitClass).toRight(s"unknown unit class '$unitClass'").flatMap { uc =>
      val exists = (n: String) => uc.interfaces.exists(_.name == n)
      previous match
        case None =>
          if exists(i.name) then Left(s"class '$unitClass' already declares interface '${i.name}'")
          else validate(withUnitClass(proj, unitClass, uc.copy(interfaces = uc.interfaces :+ i)))
        case Some(p) =>
          if !exists(p) then Left(s"unknown interface '$p' of class '$unitClass'")
          else if i.name != p && exists(i.name) then Left(s"class '$unitClass' already declares interface '${i.name}'")
          else
            val renamed = withUnitClass(proj, unitClass, uc.copy(interfaces = uc.interfaces.map(x => if x.name == p then i else x)))
            validate(mapUnitsOfClass(renamed, unitClass)(u => u.copy(interfaceBindings =
              u.interfaceBindings.map(b => if b.name == p then b.copy(name = i.name) else b))))
    }

  /** Remove unit class `unitClass`'s interface `name`, and every instance's wiring of it; a
    * consumer still reading one of its signals is then refused by the gate. */
  def removeClassInterface(proj: SigmaProject, unitClass: String, name: String): Either[String, SigmaProject] =
    proj.classes.unitClasses.get(unitClass).toRight(s"unknown unit class '$unitClass'").flatMap { uc =>
      if !uc.interfaces.exists(_.name == name) then Left(s"unknown interface '$name' of class '$unitClass'")
      else
        val kept = withUnitClass(proj, unitClass, uc.copy(interfaces = uc.interfaces.filterNot(_.name == name)))
        validate(mapUnitsOfClass(kept, unitClass)(u => u.copy(interfaceBindings = u.interfaceBindings.filterNot(_.name == name))))
    }

  /** Set unit `unitId`'s wiring of its class's interface `b.name`, replacing the one it had.
    * Wiring is instance identity, so it stays on the unit; the gate refuses a name its class
    * does not declare. */
  def setInterfaceBinding(
      proj: SigmaProject, cellName: String, unitId: String, b: InterfaceBinding
  ): Either[String, SigmaProject] =
    updateUnit(proj, cellName, unitId) { u =>
      if u.classRef.isEmpty then Left(s"unit '$unitId' is bound to no class, so it wires no class interface")
      else
        val i = u.interfaceBindings.indexWhere(_.name == b.name)
        Right(u.copy(interfaceBindings = if i < 0 then u.interfaceBindings :+ b else u.interfaceBindings.updated(i, b)))
    }.flatMap(validate)

  /** Remove unit `unitId`'s wiring of interface `name`: the instance then offers it to no one. */
  def removeInterfaceBinding(proj: SigmaProject, cellName: String, unitId: String, name: String): Either[String, SigmaProject] =
    updateUnit(proj, cellName, unitId) { u =>
      if !u.interfaceBindings.exists(_.name == name) then Left(s"unit '$unitId' does not wire interface '$name'")
      else Right(u.copy(interfaceBindings = u.interfaceBindings.filterNot(_.name == name)))
    }.flatMap(validate)

  // ── interfaces to devices outside the project (SIGMA F_0063; SIGMA DesignNotes §5.56) ──

  /** Add device interface `di`, or replace the one called `previous` with it — a rename
    * when the names differ. Its controller, device end, mechanism and points are the gate's
    * to check. */
  def saveDeviceInterface(proj: SigmaProject, previous: Option[String], di: DeviceInterface): Either[String, SigmaProject] =
    val d = di.copy(name = di.name.trim)
    val exists = (n: String) => proj.deviceInterfaces.exists(_.name == n)
    previous match
      case None =>
        if exists(d.name) then Left(s"device interface '${d.name}' already exists")
        else validate(proj.copy(deviceInterfaces = proj.deviceInterfaces :+ d))
      case Some(p) =>
        if !exists(p) then Left(s"unknown device interface '$p'")
        else if d.name != p && exists(d.name) then Left(s"device interface '${d.name}' already exists")
        else validate(proj.copy(deviceInterfaces = proj.deviceInterfaces.map(x => if x.name == p then d else x)))

  /** Remove device interface `name` — refused while logic on its controller reads one of its
    * points, which would silently become a tag nothing fills; the gate cannot tell that read
    * from a tag no module declares, so the refusal is here. */
  def removeDeviceInterface(proj: SigmaProject, name: String): Either[String, SigmaProject] =
    proj.deviceInterfaces.find(_.name == name) match
      case None => Left(s"unknown device interface '$name'")
      case Some(di) =>
        val received = di.points.map(p => Devices.receivedName(di, p.name)).toSet.filter(_ => di.receives)
        val cells = proj.flattenAll.map(_.cells).getOrElse(proj.cells)
        val readers = for
          c <- cells; u <- c.units if ControllerLayout.of(c, u) == di.controller
          t <- IoInventory.readTags(u).toVector.sorted if received(t)
        yield s"'${c.name}/${u.id}' reads '$t'"
        if readers.nonEmpty then Left(s"device interface '$name' is still read: ${readers.mkString(", ")}")
        else validate(proj.copy(deviceInterfaces = proj.deviceInterfaces.filterNot(_.name == name)))

  private def withUnitClass(proj: SigmaProject, name: String, uc: UnitClass): SigmaProject =
    proj.copy(classes = proj.classes.copy(unitClasses = proj.classes.unitClasses + (name -> uc)))

  // ── scenarios (M38.6) ─────────────────────────────────────────────────────

  /** Add a scenario, or replace the one with the same name.
    *
    * Upsert rather than reject-on-duplicate because the common path is
    * *re-recording*: a run is refined and captured again under the name it
    * already had, and making that an error would mean deleting first every time.
    */
  def addScenario(proj: SigmaProject, sc: Scenario): Either[String, SigmaProject] =
    if sc.name.trim.isEmpty then Left("scenario name must not be blank")
    else
      val kept = proj.scenarios.filterNot(_.name == sc.name)
      validateWithScenarios(proj.copy(scenarios = kept :+ sc))

  def removeScenario(proj: SigmaProject, name: String): Either[String, SigmaProject] =
    if !proj.scenarios.exists(_.name == name) then Left(s"unknown scenario '$name'")
    else Right(proj.copy(scenarios = proj.scenarios.filterNot(_.name == name)))

  /** Like [[validate]], plus the scenario checks.
    *
    * Separate because `validate` is the gate every other mutation passes and
    * deliberately does not run project-scoped checks (see the I/O map note in
    * M36b.3); a scenario, unlike an address, is *only* meaningful against the
    * whole project, so its own mutation is where it gets checked. */
  private def validateWithScenarios(proj: SigmaProject): Either[String, SigmaProject] =
    validate(proj).flatMap: p =>
      Validate.scenarios(p.scenarios, p.cells) match
        case Right(_)   => Right(p)
        case Left(errs) => Left(errs.map(_.message).mkString("; "))

  // ── phase parameters and their wiring (M37.7) ─────────────────────────────

  /** Apply `f` to the named phase of a unit. */
  /** Apply `f` to phase `phaseName` — of the [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]] when the unit is bound
    * (1.24b4d), since that is where a bound unit's phases live. */
  private def updatePhase(
      proj: SigmaProject, cellName: String, unitId: String, phaseName: String
  )(f: Phase => Either[String, Phase]): Either[String, SigmaProject] =
    boundClassOf(proj, cellName, unitId).flatMap {
      case Some(className) =>
        updateUnitClass(proj, className): uc =>
          val i = uc.phases.phases.indexWhere(_.name == phaseName)
          if i < 0 then Left(s"unknown phase '$phaseName' in class '$className'")
          else f(uc.phases.phases(i)).map: ph =>
            uc.copy(phases = uc.phases.copy(phases = uc.phases.phases.updated(i, ph)))
      case None =>
        updateUnit(proj, cellName, unitId) { unit =>
          val i = unit.phases.phases.indexWhere(_.name == phaseName)
          if i < 0 then Left(s"unknown phase '$phaseName' in unit '$unitId'")
          else f(unit.phases.phases(i)).map: ph =>
            unit.copy(phases = unit.phases.copy(phases = unit.phases.phases.updated(i, ph)))
        }.flatMap(validate)
    }

  /** The id a phase uses for `emId`: the **slot name** when the unit is class-bound,
    * because the class's phases name their EMs by slot, and `emId` itself otherwise
    * (1.24b4d). One definition, shared by every mutation that names an EM inside a
    * phase — flat assignments and sub-status ones alike. */
  private def emRefFor(proj: SigmaProject, cellName: String, unitId: String, emId: String): Either[String, String] =
    locateUnit(proj, cellName, unitId).flatMap: u =>
      if u.classRef.isEmpty then Right(emId) else slotNameOf(u, emId)

  /** Declare a parameter the operator sets when the phase runs (M37), of kind `kind` (SIGMA F_0014). */
  def addPhaseParam(
      proj: SigmaProject, cellName: String, unitId: String, phaseName: String,
      name: String, unit: String, min: Double, max: Double, initial: Option[Double] = None,
      kind: String = "Real", initialText: Option[String] = None
  ): Either[String, SigmaProject] =
    updatePhase(proj, cellName, unitId, phaseName): ph =>
      if name.trim.isEmpty then Left("parameter name must not be blank")
      else if ph.parameters.exists(_.name == name) then
        Left(s"phase '$phaseName' already has a parameter '$name'")
      else if kind == "Real" && min > max then Left(s"min $min is greater than max $max")
      else newParameter(name, unit, min, max, initial, kind, initialText)
        .map(p => ph.copy(parameters = ph.parameters :+ p))

  /** A new parameter of kind `kind` (SIGMA F_0014; SIGMA DesignNotes §5.61): a `Bool`'s range is 0..1
    * whatever was sent, a `Str` keeps no range and starts from `initialText`. One definition
    * for a module's parameters and a phase's. */
  private def newParameter(
      name: String, unit: String, min: Double, max: Double, initial: Option[Double],
      kind: String, initialText: Option[String]
  ): Either[String, Parameter] =
    ParameterKind.values.find(_.toString == kind)
      .toRight(s"unknown parameter kind '$kind' (expected ${ParameterKind.values.mkString(", ")})")
      .map {
        case ParameterKind.Real => Parameter(name, unit, min, max, initial)
        case ParameterKind.Bool => Parameter(name, unit, 0.0, 1.0, initial, ParameterKind.Bool)
        case ParameterKind.Str  => Parameter(name, unit, 0.0, 0.0, None, ParameterKind.Str, initialText)
      }

  /** `p` with a new unit and range, and the start `initial` or `initialText`, as its kind takes
    * them (SIGMA F_0014): a `Bool` keeps its 0..1 range, a `Str` takes only a text. */
  private def revised(
      p: Parameter, unit: String, min: Double, max: Double, initial: Option[Double], initialText: Option[String]
  ): Parameter = p.kind match
    case ParameterKind.Real => p.copy(unit = unit, min = min, max = max, initial = initial)
    case ParameterKind.Bool => p.copy(unit = unit, initial = initial)
    case ParameterKind.Str  => p.copy(unit = unit, initialText = initialText)

  /** Replace a phase parameter's unit, range and starting value (SIGMA F_0004 step 6); the name
    * is the key. Phase parameters could only be added and removed before, so a range
    * could not be corrected without dropping every wiring that read it. The gate refuses
    * a starting value outside the new range. */
  def updatePhaseParam(
      proj: SigmaProject, cellName: String, unitId: String, phaseName: String,
      name: String, unit: String, min: Double, max: Double, initial: Option[Double],
      initialText: Option[String] = None
  ): Either[String, SigmaProject] =
    updatePhase(proj, cellName, unitId, phaseName): ph =>
      val pi = ph.parameters.indexWhere(_.name == name)
      if pi < 0 then Left(s"phase '$phaseName' has no parameter '$name'")
      else if ph.parameters(pi).kind == ParameterKind.Real && min > max then Left(s"min $min is greater than max $max")
      else Right(ph.copy(parameters = ph.parameters.updated(pi,
        revised(ph.parameters(pi), unit, min, max, initial, initialText))))

  /** Remove a phase parameter, and every wiring that reads it.
    *
    * The wirings go too rather than being left dangling: `Validate` would reject
    * the project on the next save, and a mutation that knowingly produces an
    * invalid project is a worse answer than one that finishes the job. */
  def removePhaseParam(
      proj: SigmaProject, cellName: String, unitId: String, phaseName: String, name: String
  ): Either[String, SigmaProject] =
    updatePhase(proj, cellName, unitId, phaseName): ph =>
      if !ph.parameters.exists(_.name == name) then Left(s"phase '$phaseName' has no parameter '$name'")
      else Right(mapEachAssignment(ph.copy(parameters = ph.parameters.filterNot(_.name == name)))(
        ds => ds.copy(params = ds.params.filterNot((from, _) => from == name))))

  /** Wire (or unwire) one phase parameter into one EM parameter, for one
    * assignment. An empty `emParam` removes the wiring. */
  def setStatusParamWiring(
      proj: SigmaProject, cellName: String, unitId: String, phaseName: String,
      slotKey: String, emId: String, phaseParam: String, emParam: String
  ): Either[String, SigmaProject] =
    updatePhase(proj, cellName, unitId, phaseName): ph =>
      slotOf(ph, slotKey) match
        case None => Left(s"unknown phase state '$slotKey'")
        case Some(_) if !ph.parameters.exists(_.name == phaseParam) =>
          Left(s"phase '$phaseName' has no parameter '$phaseParam'")
        case Some(slot) =>
          val rewrite = (ds: DeviceStatus) =>
            if ds.device.id != emId then ds
            else if emParam.trim.isEmpty then ds.copy(params = ds.params - phaseParam)
            else ds.copy(params = ds.params + (phaseParam -> emParam.trim))
          Right(withSlot(ph, slotKey, mapSlot(slot)(_.map(rewrite))))

  /** The slot for outer state `key`, or `None` when `key` names no state.
    *
    * `Phase` keys its slots since M42.2, so this is a registry membership check
    * rather than the seven-case table it used to be — and it now answers for all
    * seventeen states instead of silently returning `None` for ten of them. */
  private def slotOf(ph: Phase, key: String): Option[PhaseSlot] =
    Option.when(OuterStateRegistry.get(key).isDefined)(ph.slot(key))

  private def withSlot(ph: Phase, key: String, slot: PhaseSlot): Phase =
    if OuterStateRegistry.get(key).isDefined then ph.withSlot(key, slot) else ph

  /** Rewrite a slot's assignment list, flat or inside a sub-status.
    *
    * Takes the whole vector rather than one assignment, so that *removing*
    * assignments goes through the same walk as rewriting them (M41.1). Every
    * caller that only maps element-wise uses [[mapEachAssignment]]. */
  private def mapSlot(slot: PhaseSlot)(f: Vector[DeviceStatus] => Vector[DeviceStatus]): PhaseSlot = slot match
    case PhaseSlot.Flat(a)              => PhaseSlot.Flat(f(a))
    case PhaseSlot.Machine(subs, trans) =>
      PhaseSlot.Machine(subs.map(ss => ss.copy(assignments = f(ss.assignments))), trans)

  /** Rewrite every assignment list of every slot of a phase.
    *
    * The single seven-slot walk. It had grown three copies by M41 — the EM
    * rename, the state rename, and the phase-parameter unwiring — each of which
    * had to remember `PhaseSlot.Machine`'s sub-statuses separately, and one of
    * which had already got the EM case wrong (see [[rewriteEmRefs]]). */
  private def mapAssignments(ph: Phase)(f: Vector[DeviceStatus] => Vector[DeviceStatus]): Phase =
    ph.copy(slotsByState = ph.slotsByState.view.mapValues(mapSlot(_)(f)).toMap)

  /** [[mapAssignments]] for the common case of rewriting each assignment in place. */
  private def mapEachAssignment(ph: Phase)(f: DeviceStatus => DeviceStatus): Phase =
    mapAssignments(ph)(_.map(f))

  /** Rewrite every [[Transition]] of every machine slot of a phase (SIGMA F_0002).
    *
    * The sibling of [[mapAssignments]]: that one walks the slots for their *assignments*,
    * this one for their *transitions*. Kept as its own definition for the reason
    * [[mapAssignments]] records — the seven-slot walk had grown three copies before it was
    * collapsed, and a second walk written inline at the one call site that needs it today
    * is how the fourth would start. A `Flat` slot has no transitions and is returned as is. */
  private def mapTransitions(ph: Phase)(f: Transition => Transition): Phase =
    ph.copy(slotsByState = ph.slotsByState.view.mapValues {
      case PhaseSlot.Machine(subs, trans) => PhaseSlot.Machine(subs, trans.map(f))
      case flat                           => flat
    }.toMap)

  // ── I/O addressing (M36b.3) ───────────────────────────────────────────────

  /** Shape is checked here; **completeness is not** (M36b.3).
    *
    * The two halves of `Validate.ioMap` belong at different moments. A malformed
    * address is always wrong, so it is rejected at the keystroke that writes it.
    * An *incomplete* map is the normal state of a project being addressed — tags
    * are bound one at a time — so demanding completeness here would make it
    * impossible to save the first address. Completeness is a pre-generation
    * check, which is where `SigmaProject.validate` and `sigma validate` apply it.
    *
    * `ProjectMutations.validate` never ran `Validate.ioMap`, so this split is
    * what already happened; naming it stops it being 'fixed' into a deadlock.
    */
  private def gradeAddress(proj: SigmaProject, controller: String, tag: Tag, address: String): Either[String, Unit] =
    val exempt = proj.ioMap.exists(_.isUnchecked(controller, tag))
    // SIGMA F_0143 — in the notation of the controller's own PLC, not the project's.
    proj.addressGrammarOf(controller) match
      case Some(g) if !exempt && !g.isValid(IOAddress(address)) =>
        Left(s"'$address' is not a valid address for this PLC — expected ${g.describe}")
      case _ => Right(())

  /** The controller whose map an edit of `tag` goes to (SIGMA F_0143): `controller` when named, which
    * must have a signal of that tag; else the one controller that has, refused when several
    * have, naming them. Refused when no controller has: a row that matches nothing is a
    * mistake in the input, not an entry to invent. */
  private[project] def ioControllerOf(proj: SigmaProject, tag: Tag, controller: String): Either[String, String] =
    val cs   = IoInventory.signals(proj.cells).filter(_.tag == tag).map(_.controller).distinct
    val none = s"'${tag.value}' is not a signal in this project"
    oneController(cs, controller)(
      none    = none,
      notOn   = if cs.isEmpty then none else s"'${tag.value}' is not a signal of controller '$controller'",
      several = names => s"'${tag.value}' is a signal of controllers $names: name the controller")

  /** The one controller of `candidates` an I/O edit goes to (SIGMA F_0143; SIGMA F_0191, the selection
    * [[ioControllerOf]] and [[clearIoAddress]] share): `controller` when named, which must be
    * one of them; else the only one. Refused with `none` when there is none and with `several`,
    * given them sorted and quoted, when there are more. */
  private def oneController(candidates: Vector[String], controller: String)(
      none: => String, notOn: => String, several: String => String): Either[String, String] =
    if controller.nonEmpty then Either.cond(candidates.contains(controller), controller, notOn)
    else candidates.sorted match
      case Vector()     => Left(none)
      case Vector(only) => Right(only)
      case many         => Left(several(many.mkString("'", "', '", "'")))

  private def withIoMap(proj: SigmaProject, controller: String)(f: IoMap => IoMap): SigmaProject =
    proj.copy(ioMap = Some(proj.ioMap.getOrElse(IoMaps()).update(controller)(f)))

  /** Map `tag` to `address`, creating the project's [[it.grypho.scala.sigma.core.behavior.IoMap IoMap]] on first write.
    *
    * Rejects a tag no control module or condition uses: a row that matches
    * nothing is a mistake in the input, and inventing an entry for it would put
    * the mistake in the model as an orphan address. */
  def setIoAddress(proj: SigmaProject, tag: String, address: String, controller: String = ""): Either[String, SigmaProject] =
    val t = Tag(tag)
    if tag.trim.isEmpty then Left("tag must not be blank")
    else if address.trim.isEmpty then Left(s"address for '$tag' must not be blank — use clear to unbind it")
    else ioControllerOf(proj, t, controller).flatMap(c =>
      gradeAddress(proj, c, t, address.trim)
        .map(_ => withIoMap(proj, c)(m => m.copy(entries = m.entries + (t -> IOAddress(address.trim))))))
      .flatMap(validate)

  /** Unbind `tag`, dropping its grammar exemption with it — an exemption for an
    * address that no longer exists would silently survive the next binding. An orphan's
    * address is cleared too: the controllers holding one are what counts (SIGMA F_0143). */
  def clearIoAddress(proj: SigmaProject, tag: String, controller: String = ""): Either[String, SigmaProject] =
    val t = Tag(tag)
    val holders = proj.ioMap.fold(Vector.empty[String])(
      _.byController.collect { case (c, m) if m.entries.contains(t) => c }.toVector)
    oneController(holders, controller)(
      none    = s"'$tag' has no address to clear",
      notOn   = s"'$tag' has no address to clear on controller '$controller'",
      several = names => s"'$tag' has an address on controllers $names: name the controller"
    ).flatMap(c => validate(withIoMap(proj, c)(m => m.copy(entries = m.entries - t, unchecked = m.unchecked - t))))

  /** Exempt `tag`'s address from **shape** checking, or stop exempting it (M36.4).
    *
    * Un-exempting a malformed address is allowed rather than rejected: refusing
    * would trap the user, since the exemption is what let the address be saved
    * in the first place. The row simply reports itself invalid, which is true
    * and is the thing they need to see.
    */
  def setIoUnchecked(proj: SigmaProject, tag: String, exempt: Boolean, controller: String = ""): Either[String, SigmaProject] =
    val t = Tag(tag)
    ioControllerOf(proj, t, controller).flatMap(c => validate(withIoMap(proj, c): m =>
      m.copy(unchecked = if exempt then m.unchecked + t else m.unchecked - t)))

  // ── structural mutations (add / remove Cell, Unit, EM, Phase) ─────────────

  /** Append a new cell named `name` with `role`.  One empty unit is
    * auto-seeded so the result immediately passes validation. */
  def addCell(proj: SigmaProject, name: String, role: String): Either[String, SigmaProject] =
    if name.trim.isEmpty then Left("cell name must not be blank")
    else if proj.cells.exists(_.name == name) then Left(s"cell '$name' already exists")
    else
      val unit = ProcessUnit("U-01", "Unit", ConditionCatalog(Map.empty), Vector.empty,
                             Phases(PhaseModelKind.StateMachine, Vector.empty))
      validate(proj.copy(cells = proj.cells :+ ProcessCell(name, role, Vector(unit))))

  /** Remove the cell named `name`.  Rejects when only one cell remains
    * (a project must always contain at least one cell). */
  def removeCell(proj: SigmaProject, name: String): Either[String, SigmaProject] =
    if proj.cells.length <= 1 then Left("cannot remove the last cell")
    else
      val i = proj.cells.indexWhere(_.name == name)
      if i < 0 then Left(s"unknown cell '$name'")
      else
        blockingScenarios(proj, s"cell '$name'", _.cell == name)
          .flatMap(_ => validate(proj.copy(cells = proj.cells.patch(i, Nil, 1))))

  /** Refuse while a [[it.grypho.scala.sigma.core.behavior.Scenario Scenario]] still names what is about to be removed (SIGMA F_0025).
    *
    * A rename can be followed into a scenario; a removal cannot — there is nothing left to
    * point at. So this refuses and names the scenarios, the same shape [[removeEmClass]]
    * and [[removeUnitClass]] use for a class something still references, and for the same
    * reason: the alternative is deleting the user's scenario as a side effect of deleting
    * something else. */
  private def blockingScenarios(proj: SigmaProject, what: String, names: Scenario => Boolean): Either[String, Unit] =
    val blocking = proj.scenarios.filter(names).map(_.name)
    Either.cond(blocking.isEmpty, (),
      s"$what is used by scenario(s) ${blocking.mkString(", ")}; remove or repoint them first")

  /** Append a new unit `id` / `role` to cell `cellName`, pre-populated with a "Run phase". */
  def addUnit(proj: SigmaProject, cellName: String, id: String, role: String): Either[String, SigmaProject] =
    if id.trim.isEmpty then Left("unit id must not be blank")
    else
      updateCell(proj, cellName) { cell =>
        if cell.units.exists(_.id == id) then Left(s"unit '$id' already exists in cell '$cellName'")
        else
          val defaultPhase = Phase(name = "Run phase",
            execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat(),
            resetting = PhaseSlot.Flat(), starting = PhaseSlot.Flat(),
            completing = PhaseSlot.Flat(), holding = PhaseSlot.Flat(), held = PhaseSlot.Flat())
          val unit = ProcessUnit(id, role, ConditionCatalog(Map.empty), Vector.empty,
                                 Phases(PhaseModelKind.StateMachine, Vector(defaultPhase)))
          Right(cell.copy(units = cell.units :+ unit))
      }.flatMap(validate)

  /** Remove unit `id` from cell `cellName`.  Rejects when it is the last
    * unit in the cell.  `Validate` will also reject if dangling conditions
    * or phase references remain in the unit's siblings. */
  def removeUnit(proj: SigmaProject, cellName: String, id: String): Either[String, SigmaProject] =
    blockingScenarios(proj, s"unit '$id'", s => s.cell == cellName && s.units.contains(id)).flatMap: _ =>
      updateCell(proj, cellName) { cell =>
        if cell.units.length <= 1 then Left(s"cannot remove the last unit in cell '$cellName'")
        else
          val i = cell.units.indexWhere(_.id == id)
          if i < 0 then Left(s"unknown unit '$id' in cell '$cellName'")
          else Right(cell.copy(units = cell.units.patch(i, Nil, 1)))
      }.flatMap(validate)

  /** Append a new equipment module `emId` / `role` to the given unit, pre-populated with a "Stopped" state. */
  /** Append an equipment module to the unit — or, when the unit is class-bound, an
    * **EM slot** to its [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]] plus a binding on every instance (1.24b4c).
    *
    * A `UnitClass` holds slots, not modules, so there is no "fresh inline EM" for it to
    * create: `emClassName` says which [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]] the slot points at, and is required on
    * a bound unit and ignored on an inline one. Each instance gains a skeleton
    * [[it.grypho.scala.sigma.core.behavior.EmBinding EmBinding]] exactly as [[instantiateUnitClass]] mints one — the slot resolves once
    * its physical tags are supplied, and until then the unit reports the slot as
    * outstanding rather than silently borrowing another instance's tags. */
  def addEm(
      proj: SigmaProject, cellName: String, unitId: String, emId: String, role: String,
      emClassName: Option[String] = None
  ): Either[String, SigmaProject] =
    if emId.trim.isEmpty then Left("equipment module id must not be blank")
    else
      boundClassOf(proj, cellName, unitId).flatMap {
        case Some(className) =>
          for
            ec  <- emClassName.toRight(
                     s"unit '$unitId' is class-bound, so adding an equipment module adds a slot to " +
                       s"class '$className'; say which EM class the slot uses")
            p1  <- addEmSlot(proj, className, emId, ec)
            res <- validate(mapUnitsOfClass(p1, className)(u =>
                     if u.emBindings.exists(_.slotName == emId) then u
                     else u.copy(emBindings = u.emBindings :+ EmBinding(emId, emId, role))))
          yield res
        case None =>
          updateUnit(proj, cellName, unitId) { unit =>
            if unit.equipmentModules.exists(_.id == emId) then
              Left(s"equipment module '$emId' already exists in unit '$unitId'")
            else
              val em = EquipmentModule(id = emId, role = role, states = Vector(State("Stopped", Vector.empty)))
              Right(unit.copy(equipmentModules = unit.equipmentModules :+ em))
          }.flatMap(validate)
      }

  /** Remove equipment module `emId` from the given unit — or its slot from the
    * [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]], and the matching binding from every instance (1.24b4c). If any phase
    * still assigns a device status to it, `Validate` will return `Left`. */
  def removeEm(proj: SigmaProject, cellName: String, unitId: String, emId: String): Either[String, SigmaProject] =
    boundClassOf(proj, cellName, unitId).flatMap {
      case Some(className) =>
        removeEmSlot(proj, className, emId)
          .map(p => mapUnitsOfClass(p, className)(u =>
            u.copy(emBindings = u.emBindings.filterNot(_.slotName == emId))))
          .flatMap(validate)
      // SIGMA F_0055 — an inner module's own workspace removes it by path; that is the parent's
      // inner-module removal, which already knows a bound parent from an inline one.
      case None if emId.contains('/') =>
        val cut = emId.lastIndexOf('/')
        removeInnerEm(proj, cellName, unitId, emId.take(cut), emId.drop(cut + 1))
      case None =>
        updateUnit(proj, cellName, unitId) { unit =>
          val i = unit.equipmentModules.indexWhere(_.id == emId)
          if i < 0 then Left(s"unknown equipment module '$emId' in unit '$unitId'")
          else Right(unit.copy(equipmentModules = unit.equipmentModules.patch(i, Nil, 1)))
        }.flatMap(validate)
    }

  /** Apply `f` to every unit bound to `className` — the unit-level twin of
    * [[pruneInstances]], for the edits that change what a class's instances must bind. */
  private def mapUnitsOfClass(proj: SigmaProject, className: String)(f: ProcessUnit => ProcessUnit): SigmaProject =
    proj.copy(cells = proj.cells.map(c => c.copy(units = c.units.map(u =>
      if u.classRef.contains(className) then f(u) else u))))

  // ── inner EM CRUD (M26.6) ─────────────────────────────────────────────────

  /** Append an inner EM to `outerEmId`.  Fails if `outerEmId` does not exist,
    * if the inner id already exists, or if the id contains `/`. */
  /** Append an inner EM to `outerEmId` — or an **inner slot** to its [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]] when
    * the outer module is class-bound (1.24b5).
    *
    * The EM-level mirror of [[addEm]] on a bound unit, and for the same reason: an
    * `EmClass` holds `innerEmSlots`, not modules, so `emClassName` says which class the
    * slot uses. Every instance of the outer class gains the matching
    * [[it.grypho.scala.sigma.core.behavior.EmBinding.innerBindings EmBinding.innerBindings]] entry, with no tags, exactly as a new unit-level slot
    * does. */
  def addInnerEm(
      proj: SigmaProject,
      cellName: String, unitId: String, outerEmId: String,
      innerEmId: String, role: String, emClassName: Option[String] = None
  ): Either[String, SigmaProject] =
    if innerEmId.trim.isEmpty then Left("inner EM id must not be blank")
    else if innerEmId.contains('/') then Left(s"inner EM id '$innerEmId' must not contain '/'")
    else
      locateEm(proj, cellName, unitId, outerEmId).flatMap: outer =>
        outer.classRef match
          case Some(className) =>
            for
              ec  <- emClassName.toRight(
                       s"equipment module '$outerEmId' is class-bound, so adding an inner module adds a " +
                         s"slot to EM class '$className'; say which EM class the slot uses")
              p1  <- addInnerEmSlot(proj, className, innerEmId, ec)
              res <- validate(mapEmsOfClass(p1, className)(e =>
                       if e.innerBindings.exists(_.slotName == innerEmId) then e
                       else e.copy(innerBindings = e.innerBindings :+ EmBinding(innerEmId, innerEmId, role))))
            yield res
          case None =>
            updateEm(proj, cellName, unitId, outerEmId) { o =>
              if o.equipmentModules.exists(_.id == innerEmId) then
                Left(s"inner EM '$innerEmId' already exists in '$outerEmId'")
              else
                val inner = EquipmentModule(id = innerEmId, role = role, states = Vector(State("Stopped", Vector.empty)))
                Right(o.copy(equipmentModules = o.equipmentModules :+ inner))
            }.flatMap(validate)

  /** Remove inner EM `innerEmId` from `outerEmId`, or its slot from the [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]] and
    * the matching binding from every instance (1.24b5). */
  def removeInnerEm(
      proj: SigmaProject,
      cellName: String, unitId: String, outerEmId: String,
      innerEmId: String
  ): Either[String, SigmaProject] =
    locateEm(proj, cellName, unitId, outerEmId).flatMap: outer =>
      outer.classRef match
        case Some(className) =>
          removeInnerEmSlot(proj, className, innerEmId)
            .map(p => mapEmsOfClass(p, className)(e =>
              e.copy(innerBindings = e.innerBindings.filterNot(_.slotName == innerEmId))))
            .flatMap(validate)
        case None =>
          updateEm(proj, cellName, unitId, outerEmId) { o =>
            val ii = o.equipmentModules.indexWhere(_.id == innerEmId)
            if ii < 0 then Left(s"unknown inner EM '$innerEmId' in '$outerEmId'")
            else Right(o.copy(equipmentModules = o.equipmentModules.patch(ii, Nil, 1)))
          }.flatMap(validate)

  /** Change the role of inner EM `innerEmId` inside `outerEmId`.
    *
    * **A role is wiring, not structure** (1.24b5): on a class-bound outer module it is
    * written to *this instance's* `innerBindings`, not to the class, so two instances of
    * one class may name their inner modules differently — exactly as
    * [[it.grypho.scala.sigma.core.behavior.EmBinding.instanceRole EmBinding.instanceRole]] already allows at unit granularity. This is the one
    * inner-EM mutation that does **not** edit through. */
  def setInnerEmRole(
      proj: SigmaProject,
      cellName: String, unitId: String, outerEmId: String,
      innerEmId: String, role: String
  ): Either[String, SigmaProject] =
    locateEm(proj, cellName, unitId, outerEmId).flatMap: outer =>
      if outer.isClassBound then
        val bi = outer.innerBindings.indexWhere(_.slotName == innerEmId)
        if bi < 0 then Left(s"unknown inner EM '$innerEmId' in '$outerEmId'")
        else
          val b = outer.innerBindings(bi)
          replaceEm(proj, cellName, unitId, outerEmId,
            outer.copy(innerBindings = outer.innerBindings.updated(bi, b.copy(instanceRole = role))))
            .flatMap(validate)
      else
        updateEm(proj, cellName, unitId, outerEmId) { o =>
          val ii = o.equipmentModules.indexWhere(_.id == innerEmId)
          if ii < 0 then Left(s"unknown inner EM '$innerEmId' in '$outerEmId'")
          else
            val newInner = o.equipmentModules(ii).copy(role = role)
            Right(o.copy(equipmentModules = o.equipmentModules.updated(ii, newInner)))
        }.flatMap(validate)

  /** Append an empty StateMachine phase named `phaseName` to the given unit — or to its
    * [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]], when the unit is bound (1.24b4a).
    *
    * Phases are structure, so a bound unit's belong to its class. No argument needs
    * translating here, so this delegates to [[addClassPhase]] rather than rebuilding it:
    * the class-level mutation has existed since M22.9 and a second copy of it would be
    * one more table to keep in step. */
  def addPhase(proj: SigmaProject, cellName: String, unitId: String, phaseName: String): Either[String, SigmaProject] =
    if phaseName.trim.isEmpty then Left("phase name must not be blank")
    else
      boundClassOf(proj, cellName, unitId).flatMap {
        case Some(className) => addClassPhase(proj, className, phaseName)
        case None            => addPhaseInline(proj, cellName, unitId, phaseName)
      }

  private def addPhaseInline(proj: SigmaProject, cellName: String, unitId: String, phaseName: String): Either[String, SigmaProject] =
    updateUnit(proj, cellName, unitId) { unit =>
      if unit.phases.phases.exists(_.name == phaseName) then
        Left(s"phase '$phaseName' already exists in unit '$unitId'")
      else
        val ph = Phase(name = phaseName, execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat())
        Right(unit.copy(phases = unit.phases.copy(phases = unit.phases.phases :+ ph)))
    }.flatMap(validate)

  /** Rename a phase, and follow the rename into everything that names it (SIGMA F_0002).
    *
    * A phase name is stored in three places, and all three are rewritten here:
    *   1. `Phase.name` itself;
    *   2. every [[it.grypho.scala.sigma.core.behavior.TransitionTarget.ToPhase TransitionTarget.ToPhase]] arc of the **same owner** — a hand-off can only
    *      target a phase of the same unit or class, which `Validate` enforces as
    *      `UnknownPhaseTarget`, so the sweep is bounded by the owning unit or class rather than the project;
    *   3. every [[it.grypho.scala.sigma.core.behavior.Scenario Scenario]] naming this unit and the old phase.
    *
    * Split the way [[renameState]] is split, and for the same reason: the name lives on the
    * phase, the arcs live on the owning unit's or class's other phases, and the scenarios live on the project,
    * so one `copy` cannot reach them all. That owner is resolved through [[boundClassOf]], so a
    * bound unit's rename lands on its [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]] and reaches every instance.
    *
    * Gated with [[validateWithScenarios]], not [[validate]]: the ordinary gate cannot see a
    * scenario, which is what let SIGMA F_0025 strand them for as long as it did.
    *
    * Renaming to the same name is accepted as a no-op rather than refused as a duplicate —
    * the alternative makes an idempotent edit an error, which callers then have to special-case.
    */
  def renamePhase(
      proj: SigmaProject, cellName: String, unitId: String, oldName: String, newName: String
  ): Either[String, SigmaProject] =
    if newName.trim.isEmpty then Left("new name must not be blank")
    else
      val rename = (ph: Phase) =>
        val renamed = if ph.name == oldName then ph.copy(name = newName) else ph
        mapTransitions(renamed) { t =>
          t.target match
            case TransitionTarget.ToPhase(n) if n == oldName =>
              t.copy(target = TransitionTarget.ToPhase(newName))
            case _ => t
        }
      for
        className <- boundClassOf(proj, cellName, unitId)
        phases    <- className.fold(locateUnit(proj, cellName, unitId).map(_.phases.phases))(n =>
                       proj.classes.unitClasses.get(n).map(_.phases.phases)
                         .toRight(s"unknown unit class '$n'"))
        where      = className.fold(s"unit '$unitId'")(n => s"class '$n'")
        _         <- Either.cond(phases.exists(_.name == oldName), (), s"unknown phase '$oldName' in $where")
        _         <- Either.cond(oldName == newName || !phases.exists(_.name == newName), (),
                       s"phase '$newName' already exists in $where")
        renamed   <- className match
                       case Some(n) =>
                         updateUnitClass(proj, n)(uc =>
                           Right(uc.copy(phases = uc.phases.copy(phases = uc.phases.phases.map(rename)))))
                       case None =>
                         updateUnit(proj, cellName, unitId)(u =>
                           Right(u.copy(phases = u.phases.copy(phases = u.phases.phases.map(rename)))))
        // Every instance of a bound class is affected, so the sweep is by class rather than
        // by the unit named. (Today `Validate.scenarios` resolves a scenario's phase against
        // the *unflattened* unit, so a scenario cannot name a bound unit at all and this
        // reaches nothing for them — see SIGMA F_0002's entry. Written for the unbound case, and
        // correct for bound units the moment that composes.)
        instances  = className.fold(Set(unitId))(n =>
                       renamed.cells.flatMap(_.units).filter(_.classRef.contains(n)).map(_.id).toSet)
        result    <- validateWithScenarios(renamed.copy(scenarios = renamed.scenarios.map(s =>
                       if s.cell != cellName then s
                       else s.copy(starts = s.starts.map(st =>
                         if instances(st.unit) && st.phase == oldName then st.copy(phase = newName) else st)))))
      yield result

  /** Remove the phase named `phaseName` from the given unit, or from its [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]]
    * when the unit is bound (1.24b4a). */
  def removePhase(proj: SigmaProject, cellName: String, unitId: String, phaseName: String): Either[String, SigmaProject] =
    boundClassOf(proj, cellName, unitId).flatMap {
      case Some(className) => removeClassPhase(proj, className, phaseName)
      case None            =>
        updateUnit(proj, cellName, unitId) { unit =>
          val i = unit.phases.phases.indexWhere(_.name == phaseName)
          if i < 0 then Left(s"unknown phase '$phaseName' in unit '$unitId'")
          else Right(unit.copy(phases = unit.phases.copy(phases = unit.phases.phases.patch(i, Nil, 1))))
        }.flatMap(validate)
    }

  // ── parameters ────────────────────────────────────────────────────────────

  /** Append a new [[it.grypho.scala.sigma.core.behavior.Parameter Parameter]] to the EM.  Fails if a parameter with the
    * same name already exists — names are the `ParamRef` keys used by
    * conditions and state commands. */
  def addParameter(
      proj: SigmaProject,
      cellName: String, unitId: String, emId: String,
      name: String, paramUnit: String, min: Double, max: Double, initial: Option[Double] = None,
      kind: String = "Real", initialText: Option[String] = None
  ): Either[String, SigmaProject] =
    if name.trim.isEmpty then Left("parameter name must not be blank")
    else
      updateEm(proj, cellName, unitId, emId) { em =>
        if em.parameters.exists(_.name == name) then Left(s"parameter '$name' already exists in '$emId'")
        else newParameter(name, paramUnit, min, max, initial, kind, initialText)
          .map(p => em.copy(parameters = em.parameters :+ p))
      }.flatMap(validate)

  /** Set, or clear with `None`, the starting value of parameter `name` of module `emId`
    * (SIGMA F_0004 step 6) — wherever it belongs:
    *
    *  - on an inline module, the parameter's own `initial`;
    *  - on a class-bound module, that module's `paramOverrides` entry;
    *  - on a module of a class-bound unit, that unit's binding's `paramOverrides` entry.
    *
    * The two bound cases are the 2026-10-13 decision (SIGMA DesignNotes §5.48): a value
    * is the instance's, so it never reaches the class default every sibling reads. The
    * gate checks the value against the parameter's range either way. */
  def setParamStart(
      proj: SigmaProject, cellName: String, unitId: String, emId: String,
      name: String, value: Option[Double], text: Option[String] = None
  ): Either[String, SigmaProject] =
    def put(overrides: Map[String, Double]): Map[String, Double] =
      value.fold(overrides - name)(v => overrides + (name -> v))
    for
      unit    <- locateUnit(proj, cellName, unitId)
      // Checked against the module as resolved, so an unknown name is refused here with
      // a message rather than as an override `Flatten` cannot place.
      shown   <- Flatten.unit(unit, proj.classes).left.map(_.map(_.message).mkString("; "))
                   .flatMap(u => emAt(u.equipmentModules, emId.split('/').toList)
                     .toRight(s"unknown equipment module '$emId' in unit '$unitId'"))
      param   <- shown.parameters.find(_.name == name).toRight(s"unknown parameter '$name' in '$emId'")
      // SIGMA F_0014 — a Str's start is a text, and its declaration's alone: an override is a number.
      isText   = param.kind == ParameterKind.Str
      _       <- Either.cond(!isText || (unit.classRef.isEmpty && !locateEm(proj, cellName, unitId, emId).exists(_.isClassBound)),
                   (), s"'$name' is a Str parameter; its starting text belongs to the class, not to one instance")
      updated <- unit.classRef match
        case Some(_) =>
          val bi = unit.emBindings.indexWhere(_.instanceId == emId)
          if emId.contains('/') then
            Left(s"'$emId' is an inner module of a class-bound unit; setting its starting value " +
              "per instance is not supported yet")
          else if bi < 0 then Left(s"unknown equipment module '$emId' in unit '$unitId'")
          else
            val b = unit.emBindings(bi)
            updateUnit(proj, cellName, unitId)(u =>
              Right(u.copy(emBindings = u.emBindings.updated(bi, b.copy(paramOverrides = put(b.paramOverrides))))))
        case None =>
          locateEm(proj, cellName, unitId, emId).flatMap { em =>
            if em.isClassBound then
              replaceEm(proj, cellName, unitId, emId, em.copy(paramOverrides = put(em.paramOverrides)))
            else
              updateEm(proj, cellName, unitId, emId) { e =>
                val pi = e.parameters.indexWhere(_.name == name)
                val p  = e.parameters(pi)
                Right(e.copy(parameters = e.parameters.updated(pi,
                  if isText then p.copy(initialText = text) else p.copy(initial = value))))
              }
          }
      result  <- validate(updated)
    yield result

  /** Replace the `unit`, `min`, and `max` of an existing parameter (name is
    * the key and cannot be changed — remove + add to rename). An authored
    * starting value (SIGMA F_0004) is kept, and the gate refuses it once outside the
    * new range. */
  def updateParameter(
      proj: SigmaProject,
      cellName: String, unitId: String, emId: String,
      name: String, paramUnit: String, min: Double, max: Double
  ): Either[String, SigmaProject] =
    updateEm(proj, cellName, unitId, emId) { em =>
      val pi = em.parameters.indexWhere(_.name == name)
      if pi < 0 then Left(s"unknown parameter '$name' in '$emId'")
      else
        val p = em.parameters(pi)
        Right(em.copy(parameters = em.parameters.updated(pi, revised(p, paramUnit, min, max, p.initial, p.initialText))))
    }.flatMap(validate)

  /** Remove a parameter from the EM.  `Validate` will return `Left` if any
    * unit condition or state command still references the parameter by name. */
  def removeParameter(
      proj: SigmaProject,
      cellName: String, unitId: String, emId: String, name: String
  ): Either[String, SigmaProject] =
    updateEm(proj, cellName, unitId, emId) { em =>
      val pi = em.parameters.indexWhere(_.name == name)
      if pi < 0 then Left(s"unknown parameter '$name' in '$emId'")
      else Right(em.copy(parameters = em.parameters.patch(pi, Nil, 1)))
    }.flatMap(validate)

  // ── conditions (M15) ──────────────────────────────────────────────────────

  /** Add a named condition to the unit's catalog (appended to `order`).
    * Fails if `name` already exists or the `Condition` cannot be built from the request. */
  def addCondition(proj: SigmaProject, req: ConditionMutationRequest): Either[String, SigmaProject] =
    if req.name.trim.isEmpty then Left("condition name must not be blank")
    else
      boundClassOf(proj, req.cell, req.unit).flatMap {
        case Some(className) => asClassCondition(proj, req, className).flatMap(addClassCondition(proj, _))
        case None            => addConditionInline(proj, req)
      }

  private def addConditionInline(proj: SigmaProject, req: ConditionMutationRequest): Either[String, SigmaProject] =
    updateUnit(proj, req.cell, req.unit) { unit =>
      if unit.conditions.byName.contains(req.name) then Left(s"condition '${req.name}' already exists")
      else
        toCondition(req, unit.conditions).map { cond =>
          val cat = unit.conditions
          unit.copy(conditions = ConditionCatalog(
            byName = cat.byName + (req.name -> cond),
            order  = cat.order :+ req.name
          ))
        }
    }.flatMap(validate)

  /** Replace the `Condition` value of an existing named entry (`name` is immutable) —
    * on the [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]] when the unit is bound (1.24b4b). */
  def updateCondition(proj: SigmaProject, req: ConditionMutationRequest): Either[String, SigmaProject] =
    boundClassOf(proj, req.cell, req.unit).flatMap {
      case Some(className) => asClassCondition(proj, req, className).flatMap(updateClassCondition(proj, _))
      case None            =>
        updateUnit(proj, req.cell, req.unit) { unit =>
          if !unit.conditions.byName.contains(req.name) then Left(s"unknown condition '${req.name}'")
          else
            toCondition(req, unit.conditions).map { cond =>
              val cat = unit.conditions
              unit.copy(conditions = cat.copy(byName = cat.byName + (req.name -> cond)))
            }
        }.flatMap(validate)
    }

  /** Remove the named condition.  `Validate` will return `Left` if any CM
    * interlock or command guard still references the condition. */
  def removeCondition(proj: SigmaProject, cellName: String, unitId: String, name: String): Either[String, SigmaProject] =
    boundClassOf(proj, cellName, unitId).flatMap {
      case Some(className) => removeClassCondition(proj, className, name)
      case None            =>
        updateUnit(proj, cellName, unitId) { unit =>
          if !unit.conditions.byName.contains(name) then Left(s"unknown condition '$name'")
          else
            val cat = unit.conditions
            Right(unit.copy(conditions = ConditionCatalog(
              byName = cat.byName - name,
              order  = cat.order.filterNot(_ == name)
            )))
        }.flatMap(validate)
    }

  /** Move the condition at `fromIndex` (1-based) to `toIndex` (1-based), reordering `order`. */
  def reorderCondition(proj: SigmaProject, cellName: String, unitId: String, fromIndex: Int, toIndex: Int): Either[String, SigmaProject] =
    boundClassOf(proj, cellName, unitId).flatMap {
      case Some(className) => reorderClassCondition(proj, className, fromIndex, toIndex)
      case None            => reorderConditionInline(proj, cellName, unitId, fromIndex, toIndex)
    }

  private def reorderConditionInline(proj: SigmaProject, cellName: String, unitId: String, fromIndex: Int, toIndex: Int): Either[String, SigmaProject] =
    updateUnit(proj, cellName, unitId) { unit =>
      val entries = unit.conditions.orderedEntries
      val n       = entries.length
      if fromIndex < 1 || fromIndex > n then Left(s"fromIndex $fromIndex out of range [1, $n]")
      else if toIndex < 1 || toIndex > n then Left(s"toIndex $toIndex out of range [1, $n]")
      else if fromIndex == toIndex then Right(unit)
      else
        val fi   = fromIndex - 1
        val ti   = toIndex - 1
        val names = unit.conditions.orderedEntries.map(_._1)
        val moved = names(fi)
        val without = names.patch(fi, Nil, 1)
        val reordered = without.patch(ti, Vector(moved), 0)
        Right(unit.copy(conditions = unit.conditions.copy(order = reordered)))
    }.flatMap(validate)

  /** Build a [[Condition]] from the flat request fields.
    *
    * For And/Or/Xor/Negate the named operand becomes a [[Condition.Ref]] (M35.5).
    * It used to become the referenced condition's **value**, copied out of the
    * catalog: editing the referenced condition then left every user of it stale,
    * and the name — the thing the operator actually chose — was not stored
    * anywhere, so the round trip back to the editor had to guess it. The name is
    * still checked against the catalog here, so an unknown operand is refused at
    * the mutation rather than deferred to `Validate`. */
  private def toCondition(req: ConditionMutationRequest, catalog: ConditionCatalog): Either[String, Condition] =
    def resolveRef(nameOpt: Option[String], role: String): Either[String, Condition] =
      nameOpt.toRight(s"$role requires a condition name reference").flatMap { n =>
        if catalog.byName.contains(n) then Right(Condition.Ref(n))
        else Left(s"unknown condition '$n' in catalog")
      }
    def threshold: Either[String, Threshold] = (req.thresholdLiteral, req.thresholdParam) match
      case (Some(v), _) => Right(Threshold.Literal(v))
      case (_, Some(p)) => Right(Threshold.Param(ParamRef(p)))
      case _            => Left(s"${req.kind} requires thresholdLiteral or thresholdParam")
    def tag: Either[String, Tag] = req.tagField.toRight(s"${req.kind} requires tagField").map(Tag.apply)

    req.kind match
      case "Clock"          => req.periodMs.toRight("Clock requires periodMs").map(ms => Condition.Clock(Duration(ms)))
      case "Status"         => tag.map(Condition.Status.apply)
      case "OverThreshold"  => for t <- tag; th <- threshold yield Condition.OverThreshold(t, th)
      case "BelowThreshold" => for t <- tag; th <- threshold yield Condition.BelowThreshold(t, th)
      case "SquareWave"     =>
        for
          ms <- req.periodMs.toRight("SquareWave requires periodMs")
          dc <- req.dutyCycle.toRight("SquareWave requires dutyCycle")
        yield Condition.SquareWave(Duration(ms), dc)
      case "PeriodicPulse"  => req.periodMs.toRight("PeriodicPulse requires periodMs").map(ms => Condition.PeriodicPulse(Duration(ms)))
      case "Negate"         => resolveRef(req.innerRef, "Negate").map(Condition.Negate.apply)
      case "And"            => for l <- resolveRef(req.leftRef, "And.left"); r <- resolveRef(req.rightRef, "And.right") yield Condition.And(l, r)
      case "Or"             => for l <- resolveRef(req.leftRef, "Or.left"); r <- resolveRef(req.rightRef, "Or.right") yield Condition.Or(l, r)
      case "Xor"            => for l <- resolveRef(req.leftRef, "Xor.left"); r <- resolveRef(req.rightRef, "Xor.right") yield Condition.Xor(l, r)
      case "TimerOver"      =>
        for
          ref <- req.timerRef.filter(_.nonEmpty).toRight("TimerOver requires timerRef")
          th  <- threshold
        yield Condition.TimerOver(ref, th)
      case "Ref"            => resolveRef(req.innerRef, "Ref")
      // M35.11 — an arbitrarily nested condition, as the text the operator typed.
      //
      // The name being edited is excluded from the identifiers in scope, so an
      // expression cannot refer to itself: `a = a && b` would be a cycle created
      // in one keystroke, and rejecting it here names the mistake at the point it
      // is made rather than as a validation error about the whole catalog.
      case "Expr"           =>
        req.expr.map(_.trim).filter(_.nonEmpty)
          .toRight("Expr requires a non-empty expression")
          .flatMap { text =>
            val inScope = catalog.byName.keySet - req.name
            ConditionExpr.parse(text, inScope).left.map(e => s"${e.message} (at position ${e.position})")
          }
      case other            => Left(s"unknown condition kind '$other'")

  // ── EM states (M16.2) ─────────────────────────────────────────────────────

  /** Append a new empty state named `stateName` to the EM.
    * Fails if the name already exists in the EM. */
  def addState(proj: SigmaProject, cellName: String, unitId: String, emId: String, stateName: String): Either[String, SigmaProject] =
    if stateName.trim.isEmpty then Left("state name must not be blank")
    else
      updateEm(proj, cellName, unitId, emId) { em =>
        if em.states.exists(_.name == stateName) then Left(s"state '$stateName' already exists in '$emId'")
        else Right(em.copy(states = em.states :+ State(stateName, Vector.empty)))
      }.flatMap(validate)

  /** Rename a state and cascade the new name into every phase DeviceStatus
    * that assigns this EM to the old name, keeping phase references consistent. */
  /** Rename a state of `emId`, and every phase assignment that names it.
    *
    * Two edits in one: the state list is the EM's — and so its *class's*, when the EM
    * is bound, which is why the rename goes through [[updateEm]] rather than reaching
    * into `equipmentModules` directly (1.24b2) — while the device statuses that
    * reference it belong to the unit and are rewritten here. Splitting them is what
    * lets a bound EM be renamed at all; the checks run against the resolved view,
    * since a bound EM carries no states of its own to check. */
  def renameState(proj: SigmaProject, cellName: String, unitId: String, emId: String, oldName: String, newName: String): Either[String, SigmaProject] =
    if newName.trim.isEmpty then Left("new name must not be blank")
    else
      for
        em      <- locateEm(proj, cellName, unitId, emId)
        view    <- resolvedEm(proj, em)
        _       <- Either.cond(view.states.exists(_.name == oldName), (), s"unknown state '$oldName' in '$emId'")
        _       <- Either.cond(!view.states.exists(_.name == newName), (), s"state '$newName' already exists in '$emId'")
        renamed <- updateEm(proj, cellName, unitId, emId) { e =>
                     val si = e.states.indexWhere(_.name == oldName)
                     Right(e.copy(states = e.states.updated(si, e.states(si).copy(name = newName))))
                   }
        result  <- updateUnit(renamed, cellName, unitId) { u =>
                     Right(u.copy(phases = u.phases.copy(
                       phases = u.phases.phases.map(renameStateInPhase(_, emId, oldName, newName))),
                       equipmentModules = renameChildState(u.equipmentModules, "", emId, oldName, newName)))
                   }.flatMap(validate)
      yield result

  /** SIGMA F_0074 — every inline parent state that puts the EM at `emPath` in `oldName`, now in
    * `newName`: the parent is the path's prefix, the child its last segment. */
  private def renameChildState(
      ems: Vector[EquipmentModule], prefix: String, emPath: String, oldName: String, newName: String
  ): Vector[EquipmentModule] =
    ems.map { e =>
      val path = if prefix.isEmpty then e.id else s"$prefix/${e.id}"
      val here =
        if !emPath.startsWith(s"$path/") || emPath.drop(path.length + 1).contains('/') then e
        else
          val child = emPath.drop(path.length + 1)
          e.copy(states = e.states.map(st => st.copy(children = st.children.map(c =>
            if c.device.id == child && c.status.name == oldName then c.copy(status = StateRef(newName)) else c))))
      here.copy(equipmentModules = renameChildState(here.equipmentModules, path, emPath, oldName, newName))
    }

  private def renameStateInPhase(ph: Phase, emId: String, oldName: String, newName: String): Phase =
    mapAssignments(ph): v =>
      v.map(ds => if ds.device.id == emId && ds.status.name == oldName then ds.copy(status = StateRef(newName)) else ds)

  /** Remove the named state from the EM.  `Validate` will return `Left` if any
    * phase still assigns a DeviceStatus to this EM + state. */
  def removeState(proj: SigmaProject, cellName: String, unitId: String, emId: String, stateName: String): Either[String, SigmaProject] =
    updateEm(proj, cellName, unitId, emId) { em =>
      val si = em.states.indexWhere(_.name == stateName)
      if si < 0 then Left(s"unknown state '$stateName' in '$emId'")
      else Right(em.copy(states = em.states.patch(si, Nil, 1)))
    }.flatMap(validate)

  // ── commands (M16.2) ──────────────────────────────────────────────────────

  /** Set (upsert) the command targeting `cmTag` in the given EM state.
    * `valueKind` is "param", "literal", or `None` (no value). `guards` are
    * condition names that `Validate` will resolve. Replaces any existing
    * command for the same CM, or appends if none exists. */
  def setCommand(
      proj: SigmaProject, cellName: String, unitId: String, emId: String, stateName: String,
      cmTag: String, action: String,
      valueKind: Option[String] = None, valueParam: Option[String] = None, valueLiteral: Option[Double] = None,
      guards: Vector[String] = Vector.empty,
      controller: Option[String] = None, controllerOutput: Option[String] = None
  ): Either[String, SigmaProject] =
    val fixedE: Either[String, Option[CommandValue.Fixed]] = valueKind.filter(_.nonEmpty) match
      case None            => Right(None)
      case Some("param")   => valueParam.toRight("valueKind=param requires valueParam").map(n => Some(CommandValue.Param(ParamRef(n))))
      case Some("literal") => valueLiteral.toRight("valueKind=literal requires valueLiteral").map(v => Some(CommandValue.Literal(v)))
      case Some(k)         => Left(s"unknown valueKind '$k' (expected param or literal)")
    // SIGMA F_0096 — handed to a controller's output, the value being what the AO takes otherwise.
    val valueE: Either[String, Option[CommandValue]] = (controller.filter(_.nonEmpty), fixedE) match
      case (None, f)               => f
      case (Some(_), Left(e))      => Left(e)
      case (Some(_), Right(None))  => Left("a command handed to a controller needs the value its AO takes otherwise")
      case (Some(ac), Right(Some(w))) =>
        controllerOutput.filter(_.nonEmpty).toRight("a command handed to a controller names its output")
          .map(out => Some(CommandValue.Ac(Tag(ac), out, w)))
    // SIGMA F_0051 — through `updateEm`, so a bound EM's command lands in its class (the states
    // live there) instead of being refused as an unknown state; the tag arrives physical,
    // as the screen shows it, and `foldIntoClass` maps it back to the slot.
    valueE.flatMap { v =>
      updateEm(proj, cellName, unitId, emId) { em =>
        val si = em.states.indexWhere(_.name == stateName)
        if si < 0 then Left(s"unknown state '$stateName' in '$emId'")
        else if !em.controlModules.flatMap(cmTags).contains(cmTag) then
          Left(s"no control module with tag '$cmTag' in '$emId'")
        else
          val st      = em.states(si)
          val cmd     = Command(CmRef(Tag(cmTag)), action, v, guards.map(ConditionRef(_)))
          val di      = st.commands.indexWhere(_.target.tag.value == cmTag)
          val newCmds = if di >= 0 then st.commands.updated(di, cmd) else st.commands :+ cmd
          Right(em.copy(states = em.states.updated(si, st.copy(commands = newCmds))))
      }.flatMap(validate)
    }

  /** Remove the command targeting `cmTag` from the given EM state.
    * Succeeds silently if no command targets that CM (idempotent). */
  def clearCommand(
      proj: SigmaProject, cellName: String, unitId: String, emId: String, stateName: String, cmTag: String
  ): Either[String, SigmaProject] =
    // SIGMA F_0051 — routed like `setCommand`.
    updateEm(proj, cellName, unitId, emId) { em =>
      val si = em.states.indexWhere(_.name == stateName)
      if si < 0 then Left(s"unknown state '$stateName' in '$emId'")
      else
        val st = em.states(si)
        Right(em.copy(states = em.states.updated(si, st.copy(commands = st.commands.filterNot(_.target.tag.value == cmTag)))))
    }.flatMap(validate)

  // ── child assignments (SIGMA F_0074) ──────────────────────────────────────────────────

  /** Set (upsert) the state `stateName` of `emId` puts its direct child `child` in, with
    * `params` wiring `emId`'s parameters into the child's (SIGMA DesignNotes §5.60). Routed like
    * [[setCommand]], so a bound EM's assignment lands in its class, the child by its slot. */
  def setChildState(
      proj: SigmaProject, cellName: String, unitId: String, emId: String, stateName: String,
      child: String, childState: String, params: Map[String, String] = Map.empty
  ): Either[String, SigmaProject] =
    updateEm(proj, cellName, unitId, emId) { em =>
      val si = em.states.indexWhere(_.name == stateName)
      if si < 0 then Left(s"unknown state '$stateName' in '$emId'")
      else if !em.equipmentModules.exists(_.id == child) then
        Left(s"'$child' is not a direct child of '$emId'; an EM state commands its own children only")
      else
        val st   = em.states(si)
        val ds   = DeviceStatus(EmRef(child), StateRef(childState), params)
        val ci   = st.children.indexWhere(_.device.id == child)
        val kids = if ci >= 0 then st.children.updated(ci, ds) else st.children :+ ds
        Right(em.copy(states = em.states.updated(si, st.copy(children = kids))))
    }.flatMap(validate)

  /** Remove the assignment of `child` from state `stateName` of `emId`; idempotent, as
    * [[clearCommand]] is. The child then keeps whatever state it was last put in. */
  def clearChildState(
      proj: SigmaProject, cellName: String, unitId: String, emId: String, stateName: String, child: String
  ): Either[String, SigmaProject] =
    updateEm(proj, cellName, unitId, emId) { em =>
      val si = em.states.indexWhere(_.name == stateName)
      if si < 0 then Left(s"unknown state '$stateName' in '$emId'")
      else
        val st = em.states(si)
        Right(em.copy(states = em.states.updated(si, st.copy(children = st.children.filterNot(_.device.id == child)))))
    }.flatMap(validate)

  // ── phase device-status CRUD (M16.2) ──────────────────────────────────────

  /** Add an EM→State assignment to an outer state of a phase.  Fails if
    * `emId` already has an assignment in that outer state (use
    * `setDeviceStatus` to modify an existing row). */
  def addDeviceStatus(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String, emId: String, stateName: String
  ): Either[String, SigmaProject] =
    updateUnit(proj, cellName, unitId) { unit =>
      val pi = unit.phases.phases.indexWhere(_.name == phaseName)
      if pi < 0 then Left(s"unknown phase '$phaseName' in unit '$unitId'")
      else
        val ph = unit.phases.phases(pi)
        readState(ph, outerState) match
          case None      => Left(unknownOuterState(outerState))
          case Some(vec) =>
            if vec.exists(_.device.id == emId) then
              Left(s"'$emId' already has a status assignment in phase '$phaseName' / $outerState")
            else
              val ds = DeviceStatus(EmRef(emId), StateRef(stateName))
              writeState(ph, outerState, vec :+ ds)
                .map(newPh => unit.copy(phases = unit.phases.copy(phases = unit.phases.phases.updated(pi, newPh))))
                .toRight(unknownOuterState(outerState))
    }.flatMap(validate)

  /** Remove the EM's assignment from an outer state of a phase — from the
    * [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]] when the unit is bound (1.24b4a).  Fails if `emId` has no
    * assignment in that outer state. */
  def removeDeviceStatus(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String, emId: String
  ): Either[String, SigmaProject] =
    boundClassOf(proj, cellName, unitId).flatMap {
      case Some(className) =>
        emRefFor(proj, cellName, unitId, emId)
          .flatMap(removeClassDeviceStatus(proj, className, phaseName, outerState, _))
      case None => removeDeviceStatusInline(proj, cellName, unitId, phaseName, outerState, emId)
    }

  private def removeDeviceStatusInline(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String, emId: String
  ): Either[String, SigmaProject] =
    updateUnit(proj, cellName, unitId) { unit =>
      val pi = unit.phases.phases.indexWhere(_.name == phaseName)
      if pi < 0 then Left(s"unknown phase '$phaseName' in unit '$unitId'")
      else
        val ph = unit.phases.phases(pi)
        readState(ph, outerState) match
          case None      => Left(unknownOuterState(outerState))
          case Some(vec) =>
            if !vec.exists(_.device.id == emId) then
              Left(s"'$emId' has no status assignment in phase '$phaseName' / $outerState")
            else
              writeState(ph, outerState, vec.filterNot(_.device.id == emId))
                .map(newPh => unit.copy(phases = unit.phases.copy(phases = unit.phases.phases.updated(pi, newPh))))
                .toRight(unknownOuterState(outerState))
    }.flatMap(validate)

  // ── phase inner-machine mutations (M17.6) ────────────────────────────────────

  /** Apply `f` to one outer state's slot — of the [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]]'s phase when the unit
    * is bound (1.24b4d). Expressed through [[updatePhase]] so the two share one
    * definition of where a phase lives. */
  private def updatePhaseSlot(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String
  )(f: (Phase, PhaseSlot) => Either[String, PhaseSlot]): Either[String, SigmaProject] =
    updatePhase(proj, cellName, unitId, phaseName): ph =>
      slotForState(ph, outerState) match
        case None       => Left(unknownOuterState(outerState))
        case Some(slot) =>
          f(ph, slot).flatMap: newSlot =>
            writeSlot(ph, outerState, newSlot).toRight(unknownOuterState(outerState))

  /** Convert a Flat slot to a Machine slot with one default sub-status seeded
    * from the existing flat assignments. */
  def convertToMachine(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String
  ): Either[String, SigmaProject] =
    updatePhaseSlot(proj, cellName, unitId, phaseName, outerState) { (_, slot) =>
      slot match
        case PhaseSlot.Machine(_, _) =>
          Left(s"outer state '$outerState' of phase '$phaseName' is already a Machine slot")
        case PhaseSlot.Flat(assignments) =>
          Right(PhaseSlot.Machine(Vector(SubStatus("default", assignments)), Vector.empty))
    }

  /** Collapse a Machine slot back to Flat, keeping the first sub-status assignments. */
  def convertToFlat(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String
  ): Either[String, SigmaProject] =
    updatePhaseSlot(proj, cellName, unitId, phaseName, outerState) { (_, slot) =>
      slot match
        case PhaseSlot.Flat(_) =>
          Left(s"outer state '$outerState' of phase '$phaseName' is already a Flat slot")
        case PhaseSlot.Machine(subStatuses, _) =>
          Right(PhaseSlot.Flat(subStatuses.headOption.map(_.assignments).getOrElse(Vector.empty)))
    }

  /** Append a new empty sub-status to a Machine slot. */
  def addSubStatus(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String, subStatusName: String
  ): Either[String, SigmaProject] =
    if subStatusName.trim.isEmpty then Left("sub-status name must not be blank")
    else
      updatePhaseSlot(proj, cellName, unitId, phaseName, outerState) { (_, slot) =>
        slot match
          case PhaseSlot.Flat(_) =>
            Left(s"outer state '$outerState' of phase '$phaseName' is a Flat slot; convert to Machine first")
          case PhaseSlot.Machine(subStatuses, transitions) =>
            if subStatuses.exists(_.name == subStatusName) then
              Left(s"sub-status '$subStatusName' already exists in '$phaseName' / $outerState")
            else
              Right(PhaseSlot.Machine(subStatuses :+ SubStatus(subStatusName, Vector.empty), transitions))
      }

  /** Remove a sub-status from a Machine slot.  Transitions pointing to it are also purged. */
  def removeSubStatus(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String, subStatusName: String
  ): Either[String, SigmaProject] =
    updatePhaseSlot(proj, cellName, unitId, phaseName, outerState) { (_, slot) =>
      slot match
        case PhaseSlot.Flat(_) =>
          Left(s"outer state '$outerState' of phase '$phaseName' is a Flat slot")
        case PhaseSlot.Machine(subStatuses, transitions) =>
          val si = subStatuses.indexWhere(_.name == subStatusName)
          if si < 0 then Left(s"unknown sub-status '$subStatusName' in '$phaseName' / $outerState")
          else
            val newTrans = transitions.filterNot {
              case Transition(_, TransitionTarget.ToSubStatus(n)) => n == subStatusName
              case _                                              => false
            }
            Right(PhaseSlot.Machine(subStatuses.patch(si, Nil, 1), newTrans))
    }

  /** Rename a sub-status; updates any transition targets that pointed to the old name. */
  def renameSubStatus(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String, oldName: String, newName: String
  ): Either[String, SigmaProject] =
    if newName.trim.isEmpty then Left("sub-status name must not be blank")
    else
      updatePhaseSlot(proj, cellName, unitId, phaseName, outerState) { (_, slot) =>
        slot match
          case PhaseSlot.Flat(_) =>
            Left(s"outer state '$outerState' of phase '$phaseName' is a Flat slot")
          case PhaseSlot.Machine(subStatuses, transitions) =>
            if !subStatuses.exists(_.name == oldName) then
              Left(s"unknown sub-status '$oldName' in '$phaseName' / $outerState")
            else if oldName != newName && subStatuses.exists(_.name == newName) then
              Left(s"sub-status '$newName' already exists in '$phaseName' / $outerState")
            else
              val newSubs  = subStatuses.map(ss => if ss.name == oldName then ss.copy(name = newName) else ss)
              val newTrans = transitions.map {
                case Transition(c, TransitionTarget.ToSubStatus(n)) if n == oldName =>
                  Transition(c, TransitionTarget.ToSubStatus(newName))
                case t => t
              }
              Right(PhaseSlot.Machine(newSubs, newTrans))
      }

  /** Upsert an EM→State assignment inside a named sub-status. */
  def setSubStatusDeviceStatus(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String, subStatusName: String,
      emId: String, emStateName: String
  ): Either[String, SigmaProject] =
    // A class's phases name their EMs by slot; the screen names them by instance id.
    emRefFor(proj, cellName, unitId, emId).flatMap { emRef =>
    updatePhaseSlot(proj, cellName, unitId, phaseName, outerState) { (_, slot) =>
      slot match
        case PhaseSlot.Flat(_) =>
          Left(s"outer state '$outerState' of phase '$phaseName' is a Flat slot")
        case PhaseSlot.Machine(subStatuses, transitions) =>
          val si = subStatuses.indexWhere(_.name == subStatusName)
          if si < 0 then Left(s"unknown sub-status '$subStatusName' in '$phaseName' / $outerState")
          else
            val ss  = subStatuses(si)
            val ds  = DeviceStatus(EmRef(emRef), StateRef(emStateName))
            val di  = ss.assignments.indexWhere(_.device.id == emRef)
            val newA = if di >= 0 then ss.assignments.updated(di, ds) else ss.assignments :+ ds
            Right(PhaseSlot.Machine(subStatuses.updated(si, ss.copy(assignments = newA)), transitions))
    }}

  /** Remove an EM assignment from a named sub-status. */
  def removeSubStatusDeviceStatus(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String, subStatusName: String, emId: String
  ): Either[String, SigmaProject] =
    emRefFor(proj, cellName, unitId, emId).flatMap { emRef =>
    updatePhaseSlot(proj, cellName, unitId, phaseName, outerState) { (_, slot) =>
      slot match
        case PhaseSlot.Flat(_) =>
          Left(s"outer state '$outerState' of phase '$phaseName' is a Flat slot")
        case PhaseSlot.Machine(subStatuses, transitions) =>
          val si = subStatuses.indexWhere(_.name == subStatusName)
          if si < 0 then Left(s"unknown sub-status '$subStatusName' in '$phaseName' / $outerState")
          else
            val ss = subStatuses(si)
            if !ss.assignments.exists(_.device.id == emRef) then
              Left(s"'$emId' has no assignment in '$phaseName' / $outerState / $subStatusName")
            else
              val newSs = ss.copy(assignments = ss.assignments.filterNot(_.device.id == emRef))
              Right(PhaseSlot.Machine(subStatuses.updated(si, newSs), transitions))
    }}

  /** Append a transition to a Machine slot. `targetKind` must be "SubStatus", "OuterState",
    * or "Phase" (M28 — hand off to another phase of the same unit). */
  def addTransition(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String,
      conditionName: String, targetKind: String, targetName: String
  ): Either[String, SigmaProject] =
    val targetE: Either[String, TransitionTarget] = targetKind match
      case "SubStatus"  => Right(TransitionTarget.ToSubStatus(targetName))
      case "OuterState" => Right(TransitionTarget.ToOuterState(targetName))
      case "Phase"      => Right(TransitionTarget.ToPhase(targetName))
      case other        => Left(s"unknown targetKind '$other' (expected SubStatus, OuterState, or Phase)")
    targetE.flatMap { target =>
      updatePhaseSlot(proj, cellName, unitId, phaseName, outerState) { (_, slot) =>
        slot match
          case PhaseSlot.Flat(_) =>
            Left(s"outer state '$outerState' of phase '$phaseName' is a Flat slot")
          case PhaseSlot.Machine(subStatuses, transitions) =>
            if transitions.exists(_.condition.name == conditionName) then
              Left(s"transition for condition '$conditionName' already exists in '$phaseName' / $outerState")
            else
              Right(PhaseSlot.Machine(subStatuses, transitions :+ Transition(ConditionRef(conditionName), target)))
      }
    }

  /** Remove the transition keyed by `conditionName` from a Machine slot. */
  def removeTransition(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, outerState: String, conditionName: String
  ): Either[String, SigmaProject] =
    updatePhaseSlot(proj, cellName, unitId, phaseName, outerState) { (_, slot) =>
      slot match
        case PhaseSlot.Flat(_) =>
          Left(s"outer state '$outerState' of phase '$phaseName' is a Flat slot")
        case PhaseSlot.Machine(subStatuses, transitions) =>
          val ti = transitions.indexWhere(_.condition.name == conditionName)
          if ti < 0 then Left(s"unknown transition for condition '$conditionName' in '$phaseName' / $outerState")
          else Right(PhaseSlot.Machine(subStatuses, transitions.patch(ti, Nil, 1)))
    }

  // ── phase timer mutations (M24.5) ────────────────────────────────────────────

  private def timerKindFromStr(kind: String, stateKey: Option[String]): Either[String, TimerKind] =
    kind match
      case "PhaseDuration"    => Right(TimerKind.PhaseDuration)
      case "SubstateDuration" => Right(TimerKind.SubstateDuration)
      case "StateDuration"    =>
        stateKey.filter(_.nonEmpty).toRight("StateDuration requires a non-empty stateKey").map(TimerKind.StateDuration(_))
      case other => Left(s"unknown timer kind '$other' (expected PhaseDuration, StateDuration, or SubstateDuration)")

  def addPhaseTimer(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, timerName: String, kind: String, stateKey: Option[String]
  ): Either[String, SigmaProject] =
    if timerName.trim.isEmpty then Left("timer name must not be blank")
    else
      // Through `updatePhase`, so a bound unit's timer lands on its class like every
      // other phase-body edit (1.24b4d). These three carried their own copy of the
      // phase lookup and so were invisible to the routing until then.
      timerKindFromStr(kind, stateKey).flatMap: timerKind =>
        updatePhase(proj, cellName, unitId, phaseName): ph =>
          if ph.timers.exists(_.name == timerName) then Left(s"timer '$timerName' already exists in phase '$phaseName'")
          else Right(ph.copy(timers = ph.timers :+ PhaseTimer(timerName, timerKind)))

  def removePhaseTimer(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, timerName: String
  ): Either[String, SigmaProject] =
    updatePhase(proj, cellName, unitId, phaseName): ph =>
      val ti = ph.timers.indexWhere(_.name == timerName)
      if ti < 0 then Left(s"unknown timer '$timerName' in phase '$phaseName'")
      else Right(ph.copy(timers = ph.timers.patch(ti, Nil, 1)))

  def renamePhaseTimer(
      proj: SigmaProject, cellName: String, unitId: String,
      phaseName: String, oldName: String, newName: String
  ): Either[String, SigmaProject] =
    if newName.trim.isEmpty then Left("timer name must not be blank")
    else
      updatePhase(proj, cellName, unitId, phaseName): ph =>
        if !ph.timers.exists(_.name == oldName) then Left(s"unknown timer '$oldName' in phase '$phaseName'")
        else if oldName != newName && ph.timers.exists(_.name == newName) then Left(s"timer '$newName' already exists in phase '$phaseName'")
        else Right(ph.copy(timers = ph.timers.map(t => if t.name == oldName then t.copy(name = newName) else t)))

  // ── load / save ────────────────────────────────────────────────────────────

  /** Load a project file (`.xml` → XML codec, anything else → JSON), migrated to the
    * current format version (SIGMA D_0040), and validate it.  Never throws. */
  def load(path: Path): Either[String, SigmaProject] =
    try
      val content = Files.readString(path, StandardCharsets.UTF_8)
      SigmaProject.readAnyVersion(content, xml = isXml(path)).flatMap(validate)
    catch case e: Exception => Left(s"cannot read $path: ${e.getMessage}")

  /** Save a project as JSON, 2-space indent. **Never XML** since M34.7.
    *
    * JSON is the canonical format; XML is an export, produced by [[exportXml]].
    * The extension branch that used to live here was the last place a `.xml`
    * could become a save *target*, which is what made "which format is this
    * project in?" a question at all.
    *
    * Creates parent directories as needed, and replaces the file whole or not at
    * all ([[it.grypho.scala.sigma.persistence.AtomicFile AtomicFile]], SIGMA F_0148).  Never throws. */
  def save(proj: SigmaProject, path: Path): Either[String, Path] =
    try
      Option(path.getParent).foreach(Files.createDirectories(_))
      AtomicFile.writeString(path, SigmaProject.encode(proj, 2))
      Right(path)
    catch case e: Exception => Left(s"cannot write $path: ${e.getMessage}")

  /** Write the project as XML — an **export**, not a save (M34.7).
    *
    * The XML codec, its format-version support and `Migration.migrateXml` all
    * stay alive: XML remains readable by [[load]], so an existing `.xml` project
    * still opens as an import. What changed is that it is no longer written back
    * to. */
  def exportXml(proj: SigmaProject, path: Path): Either[String, Path] =
    try
      Option(path.getParent).foreach(Files.createDirectories(_))
      Files.writeString(path, SigmaProject.encodeXml(proj, 2), StandardCharsets.UTF_8)
      Right(path)
    catch case e: Exception => Left(s"cannot write $path: ${e.getMessage}")

  /** Write the I/O address list as CSV — an **export**, like [[exportXml]] and
    * generated code, and so it belongs under the project's `exports/` (M34).
    *
    * It lands in the project rather than in the browser's downloads even though
    * its destination is an electrical designer's inbox: an address list is a
    * project artefact, and one that cannot be found again beside the model
    * cannot be diffed against the next revision of itself either — which is most
    * of why it is CSV (SIGMA DesignNotes.md §5.26).
    */
  def exportIoCsv(proj: SigmaProject, path: Path): Either[String, Path] =
    try
      Option(path.getParent).foreach(Files.createDirectories(_))
      Files.writeString(path, IoCsv.render(ProjectDto.toIoMap(proj).rows), StandardCharsets.UTF_8)
      Right(path)
    catch case e: Exception => Left(s"cannot write $path: ${e.getMessage}")

  private def isXml(path: Path): Boolean = path.toString.toLowerCase.endsWith(".xml")

  // ── class promotion (M18) ─────────────────────────────────────────────────

  /** Extract a standalone [[it.grypho.scala.sigma.core.behavior.ProcessUnit ProcessUnit]] into a new [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]] (+ one [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]] per
    * equipment module) and replace the unit's inline data with a `classRef` + [[it.grypho.scala.sigma.core.behavior.EmBinding EmBinding]]s.
    *
    * Constraints:
    *   - The unit must be standalone (`classRef == None`).
    *   - `unitClassName` must not already exist in the catalog.
    *   - All CMs in every EM must be primitive ([[it.grypho.scala.sigma.core.behavior.PrimitiveCM PrimitiveCM]]); composite CMs are not
    *     representable as [[it.grypho.scala.sigma.core.behavior.CmShape CmShape]] and cause a `Left`.
    *
    * After promotion the unit is equivalent: [[it.grypho.scala.sigma.core.behavior.Flatten.unit Flatten.unit]] on the result reproduces
    * the original standalone unit (minus condition-tag $-rewriting, which is not applied
    * automatically — all condition tags remain as physical tags in the class).
    *
    * The [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]] for each EM is named `"<unitClassName>_<em.id>"`.
    * The slot names equal the original EM ids, so all [[it.grypho.scala.sigma.core.behavior.EmRef EmRef]] references in phases
    * remain valid without rewriting.
    * The tag bindings are identity maps (`physicalTag → physicalTag`) so the promoted
    * unit resolves identically through [[it.grypho.scala.sigma.core.behavior.Flatten Flatten]].
    */
  def promoteToClass(
      proj: SigmaProject,
      cellName: String,
      unitId: String,
      unitClassName: String
  ): Either[String, SigmaProject] =
    val cellIdx = proj.cells.indexWhere(_.name == cellName)
    if cellIdx < 0 then return Left(s"unknown cell '$cellName'")
    val cell    = proj.cells(cellIdx)
    val unitIdx = cell.units.indexWhere(_.id == unitId)
    if unitIdx < 0 then return Left(s"unknown unit '$unitId' in cell '$cellName'")
    val u = cell.units(unitIdx)
    u.classRef match
      case Some(bound) => return Left(s"unit '$unitId' is already class-bound to '$bound'")
      case None        => ()
    if unitClassName.trim.isEmpty then return Left("class name must not be blank")
    if proj.classes.unitClasses.contains(unitClassName) then
      return Left(s"unit class '$unitClassName' already exists")

    val compositeCms = u.equipmentModules.flatMap(_.controlModules).filterNot(_.isInstanceOf[PrimitiveCM])
    if compositeCms.nonEmpty then
      return Left(
        s"unit '$unitId' contains composite control modules; promote only units with primitive CMs"
      )

    // Identity bindings: slotTag = physical tag = original CM tag value.
    val extracted = u.equipmentModules.map(em => extractEmClass(em, s"${unitClassName}_${em.id}"))

    val emClassPairs: Vector[(String, EmClass)] = extracted.flatMap(_._1)
    val emSlots: Vector[EmSlot] = u.equipmentModules.map(em => EmSlot(em.id, s"${unitClassName}_${em.id}"))
    val emBindings: Vector[EmBinding] = extracted.map(_._2)

    val unitClass = UnitClass(emSlots, slotTagConditions(u.conditions, emBindings), u.phases)
    val newClasses = ClassCatalog(
      unitClasses = proj.classes.unitClasses + (unitClassName -> unitClass),
      emClasses   = proj.classes.emClasses ++ emClassPairs.toMap
    )
    val boundUnit = u.copy(
      conditions       = ConditionCatalog(Map.empty),
      equipmentModules = Vector.empty,
      phases           = Phases(u.phases.kind, Vector.empty),
      classRef         = Some(unitClassName),
      emBindings       = emBindings
    )
    val newProj = proj.copy(
      cells   = proj.cells.updated(cellIdx, cell.copy(units = cell.units.updated(unitIdx, boundUnit))),
      classes = newClasses
    )
    // Equality, not merely "it resolves" — the same proof `promoteEmToClass` has used
    // since M40.4. Checking only that Flatten succeeded let SIGMA §1.25's tag rewriting be
    // omitted for four milestones without a single test failing.
    Flatten.unit(boundUnit, newClasses)
      .left.map(_.map(_.message).mkString("; "))
      .flatMap(resolved =>
        if resolved == u then Right(newProj)
        else Left(s"promoting '$unitId' would not resolve back to the same unit; refusing"))

  // ── EM-level class promotion (M40.4) ──────────────────────────────────────

  /** Rewrite a promoted unit's conditions to name slot tags rather than physical ones
    * (SIGMA §1.25a).
    *
    * Promotion mints identity bindings, so a tag that is a slot tag of some binding —
    * at any nesting depth — is exactly the tag that binding was created for, and `$`
    * marks it for [[it.grypho.scala.sigma.core.behavior.Flatten Flatten]] to resolve per instance. Without this the class held the
    * promoting instance's physical tags, which pass through `Flatten` untouched: a
    * second instance drove its own control modules while its interlocks and guards read
    * the first instance's field signals.
    *
    * A tag belonging to no binding is left alone rather than refused. It cannot be a
    * control module of this unit — `Validate` would have rejected the unit already — so
    * there is nothing to bind it to and nothing for an instance to vary. */
  private def slotTagConditions(cat: ConditionCatalog, bindings: Vector[EmBinding]): ConditionCatalog =
    val slots = bindings.flatMap(bindingTags).map(_._1).toSet
    cat.copy(byName = cat.byName.view.mapValues(
      _.mapTags(t => if slots(t.value) then Tag(s"$$${t.value}") else t)).toMap)

  /** Every tag binding of a binding subtree — the promotion-side twin of the map
    * [[it.grypho.scala.sigma.core.behavior.Flatten Flatten]] builds when it resolves one. */
  private def bindingTags(b: EmBinding): Vector[(String, String)] =
    b.tagBindings.toVector ++ b.innerBindings.flatMap(bindingTags)

  /** Extract `em`'s shape into an [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]] named `className`, recursively minting
    * one class per nested level and wiring them through [[it.grypho.scala.sigma.core.behavior.EmClass.innerEmSlots EmClass.innerEmSlots]].
    *
    * The single definition of "what a class is made of", shared by [[promoteToClass]]
    * and [[promoteEmToClass]]. Before M40 the unit-level path had its own inline copy
    * that ignored nested EMs entirely, so promoting a unit with inner EMs discarded
    * them without a word (SIGMA DesignNotes §5.32).
    *
    * Tag bindings are identity maps (`physicalTag -> physicalTag`), so the class's
    * slot tags *are* the plant's tags and generated code cannot move: promotion is a
    * refactor, and the emitted PLC output must be byte-identical.
    *
    * @return every minted class (this one first, then nested), and the binding an
    *         instance of it needs. */
  private def extractEmClass(em: EquipmentModule, className: String): (Vector[(String, EmClass)], EmBinding) =
    val shapes = em.controlModules.collect { case cm: PrimitiveCM =>
      // Identity bindings: a module the text configuration names keeps its tag as its slot.
      CmShape(cm.cmType, cm.tag.value, cm.description, cm.interlock, cm.configParams, cm.configText, cm.ac)
    }
    val inner        = em.equipmentModules.map(c => c -> extractEmClass(c, s"${className}_${c.id}"))
    val innerSlots   = inner.map { case (c, _) => EmSlot(c.id, s"${className}_${c.id}") }
    val innerClasses = inner.flatMap { case (_, (cs, _)) => cs }
    val innerBinds   = inner.map { case (_, (_, b)) => b }
    val tagMap       = em.controlModules.collect { case cm: PrimitiveCM => cm.tag.value -> cm.tag.value }.toMap
    val ec           = EmClass(em.role, em.parameters, shapes, em.states, innerSlots)
    ((className -> ec) +: innerClasses, EmBinding(em.id, em.id, em.role, tagMap, Map.empty, innerBinds))

  /** Every class name [[extractEmClass]] would mint for `em` under `className`. */
  private def mintedClassNames(em: EquipmentModule, className: String): Vector[String] =
    className +: em.equipmentModules.flatMap(c => mintedClassNames(c, s"${className}_${c.id}"))

  /** Composite CMs anywhere in `em`'s subtree — not representable as a [[it.grypho.scala.sigma.core.behavior.CmShape CmShape]]. */
  private def compositeCmsIn(em: EquipmentModule): Vector[ControlModule] =
    em.controlModules.filterNot(_.isInstanceOf[PrimitiveCM]) ++ em.equipmentModules.flatMap(compositeCmsIn)

  /** Promote one equipment module to an [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]] and bind it in place (M40.4).
    *
    * The EM-level counterpart of [[promoteToClass]]: its structure moves into the
    * catalog and the EM keeps only its wiring, so later edits to the class reach every
    * instance. `emPath` is a slash path, so an *inner* EM can be promoted on its own —
    * with recursive resolution in place that is the same operation one level down.
    *
    * Refuses rather than merging when `className` (or any name the nested levels would
    * mint) is taken: silently folding a shape into somebody else's class is how two
    * unrelated modules end up sharing one blueprint. */
  def promoteEmToClass(
      proj: SigmaProject,
      cellName: String,
      unitId: String,
      emPath: String,
      className: String
  ): Either[String, SigmaProject] =
    if className.trim.isEmpty then Left("class name must not be blank")
    else
      for
        em <- locateEm(proj, cellName, unitId, emPath)
        _  <- em.classRef.map(bound => s"equipment module '$emPath' is already class-bound to '$bound'").toLeft(())
        _  <- Either.cond(compositeCmsIn(em).isEmpty, (),
                s"equipment module '$emPath' contains composite control modules; promote only EMs with primitive CMs")
        _  <- mintedClassNames(em, className).find(proj.classes.emClasses.contains)
                .toLeft(()).left.map(n => s"EM class '$n' already exists")
        (classes, binding) = extractEmClass(em, className)
        bound   = em.copy(
                    parameters       = Vector.empty,
                    controlModules   = Vector.empty,
                    states           = Vector.empty,
                    equipmentModules = Vector.empty,
                    classRef         = Some(className),
                    tagBindings      = binding.tagBindings,
                    paramOverrides   = binding.paramOverrides,
                    innerBindings    = binding.innerBindings
                  )
        catalog = proj.classes.copy(emClasses = proj.classes.emClasses ++ classes.toMap)
        // The promotion must be a no-op once resolved; proving it here means a wrong
        // extraction is refused rather than written to disk.
        resolved <- Flatten.em(bound, catalog).left.map(_.map(_.message).mkString("; "))
        _        <- Either.cond(resolved == em, (),
                      s"promoting '$emPath' would not resolve back to the same module; refusing")
        updated <- replaceEm(proj, cellName, unitId, emPath, bound)
        result  <- validate(updated.copy(classes = catalog))
      yield result

  /** Resolve a class-bound EM back to inline form (M40.5).
    *
    * The way back from [[promoteEmToClass]]: without it a wrong promotion could only be
    * undone by rebuilding the module by hand. The class is left in the catalog — other
    * instances may still use it, and [[removeEmClass]] is where deleting one belongs. */
  def unbindEm(
      proj: SigmaProject,
      cellName: String,
      unitId: String,
      emPath: String
  ): Either[String, SigmaProject] =
    for
      em      <- locateEm(proj, cellName, unitId, emPath)
      _       <- Either.cond(em.isClassBound, (), s"equipment module '$emPath' is not class-bound")
      inline  <- Flatten.em(em, proj.classes).left.map(_.map(_.message).mkString("; "))
      updated <- replaceEm(proj, cellName, unitId, emPath, inline)
      result  <- validate(updated)
    yield result

  // `findEm` lived here: the same path walk as `locateEm`, written for M40's promotion
  // while every other EM mutation kept a top-level-only `locateEm` (SIGMA F_0055). One lookup now.

  private def emAt(ems: Vector[EquipmentModule], path: List[String]): Option[EquipmentModule] =
    path match
      case Nil          => None
      case last :: Nil  => ems.find(_.id == last)
      case head :: rest => ems.find(_.id == head).flatMap(e => emAt(e.equipmentModules, rest))

  /** Replace the EM at `emPath` with `replacement`, at any nesting level. */
  private def replaceEm(
      proj: SigmaProject, cellName: String, unitId: String, emPath: String, replacement: EquipmentModule
  ): Either[String, SigmaProject] =
    updateUnit(proj, cellName, unitId) { u =>
      replaceAt(u.equipmentModules, emPath.split('/').toList, replacement)
        .toRight(s"unknown equipment module '$emPath' in unit '$unitId'")
        .map(ems => u.copy(equipmentModules = ems))
    }

  private def replaceAt(
      ems: Vector[EquipmentModule], path: List[String], replacement: EquipmentModule
  ): Option[Vector[EquipmentModule]] =
    path match
      case Nil         => None
      case last :: Nil =>
        val i = ems.indexWhere(_.id == last)
        Option.when(i >= 0)(ems.updated(i, replacement))
      case head :: rest =>
        val i = ems.indexWhere(_.id == head)
        Option.when(i >= 0)(()).flatMap { _ =>
          replaceAt(ems(i).equipmentModules, rest, replacement)
            .map(cs => ems.updated(i, ems(i).copy(equipmentModules = cs)))
        }

  // ── class catalog mutations (M18.5) ───────────────────────────────────────

  def addUnitClass(proj: SigmaProject, name: String): Either[String, SigmaProject] = gated:
    if name.trim.isEmpty then Left("class name must not be blank")
    else if proj.classes.unitClasses.contains(name) then Left(s"unit class '$name' already exists")
    else
      val uc = UnitClass(Vector.empty, ConditionCatalog(Map.empty), Phases(PhaseModelKind.StateMachine, Vector.empty))
      Right(proj.copy(classes = proj.classes.copy(unitClasses = proj.classes.unitClasses + (name -> uc))))

  /** Refuse while *anything* still names the class: a bound unit, or a cell class's
    * unit slot. Checking only the instances left the second kind dangling (1.24a). */
  def removeUnitClass(proj: SigmaProject, name: String): Either[String, SigmaProject] = gated:
    if !proj.classes.unitClasses.contains(name) then Left(s"unknown unit class '$name'")
    else
      val bound = proj.cells.flatMap(_.units).filter(_.classRef.contains(name)).map(_.id)
      val slots = proj.classes.cellClasses.collect {
        case (ccName, cc) if cc.unitSlots.exists(_.unitClassName == name) => ccName
      }.toVector
      if bound.nonEmpty then Left(s"unit class '$name' is used by units ${bound.mkString(", ")}; unbind all instances first")
      else if slots.nonEmpty then
        Left(s"unit class '$name' is used by cell classes ${slots.mkString(", ")}; remove those unit slots first")
      else Right(proj.copy(classes = proj.classes.copy(unitClasses = proj.classes.unitClasses - name)))

  /** Rewrite every site that names the class — a bound unit's `classRef` *and* a cell
    * class's unit slot. A rename must never fail because something refers to the class;
    * missing the second site is what left a dangling reference behind (1.24a). */
  def renameUnitClass(proj: SigmaProject, oldName: String, newName: String): Either[String, SigmaProject] = gated:
    if newName.trim.isEmpty then Left("new name must not be blank")
    else if !proj.classes.unitClasses.contains(oldName) then Left(s"unknown unit class '$oldName'")
    else if proj.classes.unitClasses.contains(newName) then Left(s"unit class '$newName' already exists")
    else
      val uc = proj.classes.unitClasses(oldName)
      val newUCs = (proj.classes.unitClasses - oldName) + (newName -> uc)
      val newCCs = proj.classes.cellClasses.view.mapValues { cc =>
        cc.copy(unitSlots = cc.unitSlots.map { slot =>
          if slot.unitClassName == oldName then slot.copy(unitClassName = newName) else slot
        })
      }.toMap
      val updatedCells = proj.cells.map { cell =>
        cell.copy(units = cell.units.map { u =>
          if u.classRef.contains(oldName) then u.copy(classRef = Some(newName)) else u
        })
      }
      Right(proj.copy(cells = updatedCells,
        classes = proj.classes.copy(unitClasses = newUCs, cellClasses = newCCs)))

  def addEmClass(proj: SigmaProject, name: String, defaultRole: String): Either[String, SigmaProject] = gated:
    if name.trim.isEmpty then Left("class name must not be blank")
    else if proj.classes.emClasses.contains(name) then Left(s"EM class '$name' already exists")
    else
      val ec = EmClass(defaultRole = defaultRole, parameters = Vector.empty, controlModules = Vector.empty, states = Vector.empty)
      Right(proj.copy(classes = proj.classes.copy(emClasses = proj.classes.emClasses + (name -> ec))))

  /** Refuse while a unit class's EM slot *or* another EM class's inner slot still names
    * it. The nested case is the ordinary one — `promoteEmToClass` mints a class per
    * nesting level, wired through `innerEmSlots` — and was unchecked until 1.24a. */
  def removeEmClass(proj: SigmaProject, name: String): Either[String, SigmaProject] = gated:
    if !proj.classes.emClasses.contains(name) then Left(s"unknown EM class '$name'")
    else
      val refs = proj.classes.unitClasses.collect {
        case (ucName, uc) if uc.emSlots.exists(_.emClassName == name) => ucName
      }.toVector
      val inner = proj.classes.emClasses.collect {
        case (ecName, ec) if ec.innerEmSlots.exists(_.emClassName == name) => ecName
      }.toVector
      if refs.nonEmpty then Left(s"EM class '$name' is used by unit classes ${refs.mkString(", ")}; remove slots first")
      else if inner.nonEmpty then
        Left(s"EM class '$name' is used by EM classes ${inner.mkString(", ")}; remove those inner slots first")
      else Right(proj.copy(classes = proj.classes.copy(emClasses = proj.classes.emClasses - name)))

  /** Rewrite every slot that names the class, at unit-class *and* EM-class level (1.24a). */
  def renameEmClass(proj: SigmaProject, oldName: String, newName: String): Either[String, SigmaProject] = gated:
    if newName.trim.isEmpty then Left("new name must not be blank")
    else if !proj.classes.emClasses.contains(oldName) then Left(s"unknown EM class '$oldName'")
    else if proj.classes.emClasses.contains(newName) then Left(s"EM class '$newName' already exists")
    else
      val rename = (s: EmSlot) => if s.emClassName == oldName then s.copy(emClassName = newName) else s
      val ec     = proj.classes.emClasses(oldName)
      val newECs = ((proj.classes.emClasses - oldName) + (newName -> ec))
        .view.mapValues(e => e.copy(innerEmSlots = e.innerEmSlots.map(rename))).toMap
      val newUCs = proj.classes.unitClasses.view.mapValues(uc =>
        uc.copy(emSlots = uc.emSlots.map(rename))).toMap
      Right(proj.copy(classes = proj.classes.copy(unitClasses = newUCs, emClasses = newECs)))

  def addEmSlot(proj: SigmaProject, unitClassName: String, slotName: String, emClassName: String): Either[String, SigmaProject] = gated:
    if !proj.classes.unitClasses.contains(unitClassName) then Left(s"unknown unit class '$unitClassName'")
    else if !proj.classes.emClasses.contains(emClassName) then Left(s"unknown EM class '$emClassName'")
    else
      val uc = proj.classes.unitClasses(unitClassName)
      if uc.emSlots.exists(_.slotName == slotName) then Left(s"slot '$slotName' already exists in class '$unitClassName'")
      else
        val newUC = uc.copy(emSlots = uc.emSlots :+ EmSlot(slotName, emClassName))
        Right(proj.copy(classes = proj.classes.copy(unitClasses = proj.classes.unitClasses + (unitClassName -> newUC))))

  def removeEmSlot(proj: SigmaProject, unitClassName: String, slotName: String): Either[String, SigmaProject] = gated:
    if !proj.classes.unitClasses.contains(unitClassName) then Left(s"unknown unit class '$unitClassName'")
    else
      val uc = proj.classes.unitClasses(unitClassName)
      val si = uc.emSlots.indexWhere(_.slotName == slotName)
      if si < 0 then Left(s"unknown slot '$slotName' in class '$unitClassName'")
      else
        val newUC = uc.copy(emSlots = uc.emSlots.patch(si, Nil, 1))
        Right(proj.copy(classes = proj.classes.copy(unitClasses = proj.classes.unitClasses + (unitClassName -> newUC))))

  /** Add an inner-EM slot to an [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]] (1.24b5) — the EM-level counterpart of
    * [[addEmSlot]], which had no twin because `EmClass.innerEmSlots` had no mutation
    * at all until edit-through needed one. */
  def addInnerEmSlot(proj: SigmaProject, emClassName: String, slotName: String, innerClassName: String): Either[String, SigmaProject] = gated:
    if !proj.classes.emClasses.contains(emClassName) then Left(s"unknown EM class '$emClassName'")
    else if !proj.classes.emClasses.contains(innerClassName) then Left(s"unknown EM class '$innerClassName'")
    else
      val ec = proj.classes.emClasses(emClassName)
      if ec.innerEmSlots.exists(_.slotName == slotName) then
        Left(s"inner slot '$slotName' already exists in EM class '$emClassName'")
      else
        val updated = ec.copy(innerEmSlots = ec.innerEmSlots :+ EmSlot(slotName, innerClassName))
        Right(proj.copy(classes = proj.classes.copy(emClasses = proj.classes.emClasses + (emClassName -> updated))))

  /** Remove an inner-EM slot from an [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]] (1.24b5). */
  def removeInnerEmSlot(proj: SigmaProject, emClassName: String, slotName: String): Either[String, SigmaProject] = gated:
    if !proj.classes.emClasses.contains(emClassName) then Left(s"unknown EM class '$emClassName'")
    else
      val ec = proj.classes.emClasses(emClassName)
      val i  = ec.innerEmSlots.indexWhere(_.slotName == slotName)
      if i < 0 then Left(s"unknown inner slot '$slotName' in EM class '$emClassName'")
      else
        val updated = ec.copy(innerEmSlots = ec.innerEmSlots.patch(i, Nil, 1))
        Right(proj.copy(classes = proj.classes.copy(emClasses = proj.classes.emClasses + (emClassName -> updated))))

  /** Set an [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]]'s `defaultRole` — the role a freshly stamped instance starts
    * with (1.24c). The one field of an EM class no instance mutation can reach, since
    * an instance's own `role` is its own. */
  def setEmClassDefaultRole(proj: SigmaProject, emClassName: String, role: String): Either[String, SigmaProject] = gated:
    proj.classes.emClasses.get(emClassName).toRight(s"unknown EM class '$emClassName'").map: ec =>
      proj.copy(classes = proj.classes.copy(emClasses = proj.classes.emClasses + (emClassName -> ec.copy(defaultRole = role))))

  /** Update the tag-binding and param-override maps for one EmBinding of a class-bound unit. */
  def updateEmBinding(
      proj: SigmaProject,
      cellName: String, unitId: String, slotName: String,
      tagBindings: Map[String, String], paramOverrides: Map[String, Double]
  ): Either[String, SigmaProject] = gated:
    updateUnit(proj, cellName, unitId) { u =>
      if u.classRef.isEmpty then Left(s"unit '$unitId' is not class-bound")
      else
        val bi = u.emBindings.indexWhere(_.slotName == slotName)
        if bi < 0 then Left(s"unknown slot binding '$slotName' in unit '$unitId'")
        else
          val b = u.emBindings(bi)
          Right(u.copy(emBindings = u.emBindings.updated(bi, b.copy(tagBindings = tagBindings, paramOverrides = paramOverrides))))
    }

  /** Create a private copy of the class the unit is bound to, give it `newClassName`, and
    * rebind the unit to the new class.  Every EmClass the original class references also gets
    * a fresh copy (named `newClassName_<suffix>`), so edits to the original no longer propagate. */
  def forkClass(proj: SigmaProject, cellName: String, unitId: String, newClassName: String): Either[String, SigmaProject] =
    val cellIdx = proj.cells.indexWhere(_.name == cellName)
    if cellIdx < 0 then return Left(s"unknown cell '$cellName'")
    val cell    = proj.cells(cellIdx)
    val unitIdx = cell.units.indexWhere(_.id == unitId)
    if unitIdx < 0 then return Left(s"unknown unit '$unitId' in cell '$cellName'")
    val u = cell.units(unitIdx)
    val origClassName = u.classRef match
      case Some(bound) => bound
      case None        => return Left(s"unit '$unitId' is not class-bound; use Promote to Class instead")
    if newClassName.trim.isEmpty then return Left("new class name must not be blank")
    if proj.classes.unitClasses.contains(newClassName) then return Left(s"unit class '$newClassName' already exists")
    proj.classes.unitClasses.get(origClassName).toRight(s"class '$origClassName' not found in catalog").flatMap { uc =>
      // Create a fresh EmClass copy for each slot, named newClassName_<last-segment-of-original>
      val newEmClassPairs: Vector[(String, String, EmClass)] = uc.emSlots.map { slot =>
        val suffix = slot.emClassName.split('_').lastOption.getOrElse(slot.emClassName)
        val newEcName = s"${newClassName}_$suffix"
        val ec = proj.classes.emClasses.getOrElse(slot.emClassName, EmClass("", Vector.empty, Vector.empty, Vector.empty))
        (slot.slotName, newEcName, ec)
      }
      val conflicts = newEmClassPairs.map(_._2).filter(proj.classes.emClasses.contains)
      if conflicts.nonEmpty then Left(s"EM class name conflict(s): ${conflicts.mkString(", ")}; rename existing first")
      else
        val newEmClasses = newEmClassPairs.map { case (_, ecName, ec) => ecName -> ec }.toMap
        val newEmSlots   = newEmClassPairs.map { case (slotName, ecName, _) => EmSlot(slotName, ecName) }
        val newUC        = UnitClass(newEmSlots, uc.conditions, uc.phases)
        val newClasses   = proj.classes.copy(
          unitClasses = proj.classes.unitClasses + (newClassName -> newUC),
          emClasses   = proj.classes.emClasses ++ newEmClasses
        )
        val updatedUnit = u.copy(classRef = Some(newClassName))
        val updatedCell = cell.copy(units = cell.units.updated(unitIdx, updatedUnit))
        Right(proj.copy(cells = proj.cells.updated(cellIdx, updatedCell), classes = newClasses))
    // the gate is appended rather than wrapping the body, which uses early `return`
    }.flatMap(validate)

  // ── instantiate from class (M27.4) ──────────────────────────────────────────

  /** One [[it.grypho.scala.sigma.core.behavior.EmBinding EmBinding]] per [[EmSlot]] of `uc`, with empty `tagBindings`/`paramOverrides` —
    * the "skeleton" a fresh class-bound unit starts from. `instanceId` defaults to the slot
    * name so every [[it.grypho.scala.sigma.core.behavior.EmRef EmRef]] already used by the class's phases resolves immediately; the
    * user fills in physical tags/overrides afterward via [[updateEmBinding]]. The result does
    * not yet pass [[it.grypho.scala.sigma.core.behavior.Flatten.unit Flatten.unit]] (tags are unresolved) but does pass [[validate]], since
    * `classRef`/`emBindings` resolution is a [[it.grypho.scala.sigma.core.behavior.Flatten Flatten]] concern, not a [[it.grypho.scala.sigma.core.behavior.Validate.processCell Validate.processCell]]
    * one — same as every other class-bound unit before its bindings are filled in. */
  private def buildSkeletonBindings(uc: UnitClass): Vector[EmBinding] =
    uc.emSlots.map(slot => EmBinding(slot.slotName, slot.slotName, "", Map.empty, Map.empty))

  /** Create a new unit in `cellName`, already bound to `unitClassName` with a skeleton
    * [[it.grypho.scala.sigma.core.behavior.EmBinding EmBinding]] per slot. Complements [[promoteToClass]] (existing unit → new class) by
    * covering "existing class → new unit". */
  def instantiateUnitClass(
      proj: SigmaProject,
      cellName: String,
      newUnitId: String,
      unitClassName: String
  ): Either[String, SigmaProject] =
    if newUnitId.trim.isEmpty then Left("unit id must not be blank")
    else
      proj.classes.unitClasses.get(unitClassName).toRight(s"unknown unit class '$unitClassName'").flatMap { uc =>
        updateCell(proj, cellName) { cell =>
          if cell.units.exists(_.id == newUnitId) then Left(s"unit '$newUnitId' already exists in cell '$cellName'")
          else
            val unit = ProcessUnit(
              id               = newUnitId,
              role             = "",
              conditions       = ConditionCatalog(Map.empty),
              equipmentModules = Vector.empty,
              phases           = Phases(PhaseModelKind.StateMachine, Vector.empty),
              classRef         = Some(unitClassName),
              emBindings       = buildSkeletonBindings(uc)
            )
            Right(cell.copy(units = cell.units :+ unit))
        }
      }.flatMap(validate)

  /** Bind an already-existing unit to `unitClassName`, in place. Requires the unit to be
    * structurally empty (no EMs, conditions, or phases) — a unit that already has structure
    * must go through [[promoteToClass]] instead, which turns that structure into a class
    * rather than discarding it. */
  def assignUnitToClass(
      proj: SigmaProject,
      cellName: String,
      unitId: String,
      unitClassName: String
  ): Either[String, SigmaProject] =
    proj.classes.unitClasses.get(unitClassName).toRight(s"unknown unit class '$unitClassName'").flatMap { uc =>
      updateUnit(proj, cellName, unitId) { u =>
        u.classRef match
          case Some(bound) => Left(s"unit '$unitId' is already class-bound to '$bound'")
          case None if u.equipmentModules.nonEmpty || u.conditions.byName.nonEmpty || u.phases.phases.nonEmpty =>
            Left(s"unit '$unitId' is not empty (has equipment modules, conditions, or phases); " +
              s"use Promote to Class instead to turn its existing structure into a class")
          case None =>
            Right(u.copy(classRef = Some(unitClassName), emBindings = buildSkeletonBindings(uc)))
      }
    }.flatMap(validate)

  /** Instantiate every unit-slot of `cellClassName` into a brand-new cell `newCellName`,
    * each unit already class-bound with a skeleton [[it.grypho.scala.sigma.core.behavior.EmBinding EmBinding]] (see [[instantiateUnitClass]]). */
  def instantiateCellClass(
      proj: SigmaProject,
      cellClassName: String,
      newCellName: String
  ): Either[String, SigmaProject] =
    if newCellName.trim.isEmpty then Left("cell name must not be blank")
    else if proj.cells.exists(_.name == newCellName) then Left(s"cell '$newCellName' already exists")
    else
      proj.classes.cellClasses.get(cellClassName).toRight(s"unknown cell class '$cellClassName'").flatMap { cc =>
        val unknownUcs = cc.unitSlots.map(_.unitClassName).filterNot(proj.classes.unitClasses.contains).distinct
        if unknownUcs.nonEmpty then
          Left(s"cell class '$cellClassName' references unknown unit class(es): ${unknownUcs.mkString(", ")}")
        else
          val dupSlots = cc.unitSlots.groupBy(_.slotName).collect { case (n, vs) if vs.size > 1 => n }
          if dupSlots.nonEmpty then
            Left(s"cell class '$cellClassName' has duplicate unit-slot name(s): ${dupSlots.mkString(", ")}")
          else
            val units = cc.unitSlots.map { slot =>
              val uc = proj.classes.unitClasses(slot.unitClassName)
              ProcessUnit(
                id               = slot.slotName,
                role             = "",
                conditions       = ConditionCatalog(Map.empty),
                equipmentModules = Vector.empty,
                phases           = Phases(PhaseModelKind.StateMachine, Vector.empty),
                classRef         = Some(slot.unitClassName),
                emBindings       = buildSkeletonBindings(uc)
              )
            }
            val cell = ProcessCell(newCellName, "", units, classRef = Some(cellClassName))
            validate(proj.copy(cells = proj.cells :+ cell))
      }

  /** Stamp a new, independent [[it.grypho.scala.sigma.core.behavior.EquipmentModule EquipmentModule]] into a *standalone* unit from `emClassName`'s
    * current shape: parameters, states, and control modules are copied verbatim (each
    * [[it.grypho.scala.sigma.core.behavior.CmShape CmShape]] becomes a [[it.grypho.scala.sigma.core.behavior.PrimitiveCM PrimitiveCM]] whose tag starts out equal to the shape's `slotTag` —
    * a placeholder the user renames to a real physical tag). This is a one-time copy, not a
    * live link: the new module's `classRef` is left `None` on purpose (an `EquipmentModule` can
    * carry one since M40), so later edits to `emClassName` do not propagate here; a bound EM comes
    * from [[promoteEmToClass]], which makes a class of the module. An EM inside a class-bound unit comes from the class's
    * own `emSlots` instead — this mutation targets standalone (`classRef == None`) units only. */
  def instantiateEmClass(
      proj: SigmaProject,
      cellName: String,
      unitId: String,
      newEmId: String,
      emClassName: String
  ): Either[String, SigmaProject] =
    if newEmId.trim.isEmpty then Left("equipment module id must not be blank")
    else
      proj.classes.emClasses.get(emClassName).toRight(s"unknown EM class '$emClassName'").flatMap { ec =>
        updateUnit(proj, cellName, unitId) { unit =>
          if unit.classRef.isDefined then Left(classBoundError(unitId))
          else if unit.equipmentModules.exists(_.id == newEmId) then
            Left(s"equipment module '$newEmId' already exists in unit '$unitId'")
          else
            val cms = ec.controlModules.map(shape =>
              // Each module's tag is its slot tag, so a module reference holds as written.
              PrimitiveCM(shape.cmType, Tag(shape.slotTag), shape.description, shape.interlock,
                shape.configParams, shape.configText,
                // SIGMA F_0095 — a module written out of the class is a new controller.
                shape.ac.map(_.copy(identity = AcId.random())))
            )
            val em = EquipmentModule(
              id             = newEmId,
              role           = ec.defaultRole,
              parameters     = ec.parameters,
              controlModules = cms,
              states         = ec.states
            )
            Right(unit.copy(equipmentModules = unit.equipmentModules :+ em))
        }
      }.flatMap(validate)

  // ── cell class catalog mutations (M27.4) ────────────────────────────────────

  def addCellClass(proj: SigmaProject, name: String): Either[String, SigmaProject] = gated:
    if name.trim.isEmpty then Left("class name must not be blank")
    else if proj.classes.cellClasses.contains(name) then Left(s"cell class '$name' already exists")
    else
      Right(proj.copy(classes = proj.classes.copy(cellClasses = proj.classes.cellClasses + (name -> CellClass()))))

  def removeCellClass(proj: SigmaProject, name: String): Either[String, SigmaProject] = gated:
    if !proj.classes.cellClasses.contains(name) then Left(s"unknown cell class '$name'")
    else
      val bound = proj.cells.filter(_.classRef.contains(name)).map(_.name)
      if bound.nonEmpty then Left(s"cell class '$name' is used by cells ${bound.mkString(", ")}; unbind all instances first")
      else Right(proj.copy(classes = proj.classes.copy(cellClasses = proj.classes.cellClasses - name)))

  def renameCellClass(proj: SigmaProject, oldName: String, newName: String): Either[String, SigmaProject] = gated:
    if newName.trim.isEmpty then Left("new name must not be blank")
    else if !proj.classes.cellClasses.contains(oldName) then Left(s"unknown cell class '$oldName'")
    else if proj.classes.cellClasses.contains(newName) then Left(s"cell class '$newName' already exists")
    else
      val cc      = proj.classes.cellClasses(oldName)
      val newCCs  = (proj.classes.cellClasses - oldName) + (newName -> cc)
      val updated = proj.cells.map(c => if c.classRef.contains(oldName) then c.copy(classRef = Some(newName)) else c)
      Right(proj.copy(cells = updated, classes = proj.classes.copy(cellClasses = newCCs)))

  def addUnitSlot(proj: SigmaProject, cellClassName: String, slotName: String, unitClassName: String): Either[String, SigmaProject] = gated:
    if !proj.classes.cellClasses.contains(cellClassName) then Left(s"unknown cell class '$cellClassName'")
    else if !proj.classes.unitClasses.contains(unitClassName) then Left(s"unknown unit class '$unitClassName'")
    else
      val cc = proj.classes.cellClasses(cellClassName)
      if cc.unitSlots.exists(_.slotName == slotName) then Left(s"slot '$slotName' already exists in cell class '$cellClassName'")
      else
        val newCC = cc.copy(unitSlots = cc.unitSlots :+ UnitSlot(slotName, unitClassName))
        Right(proj.copy(classes = proj.classes.copy(cellClasses = proj.classes.cellClasses + (cellClassName -> newCC))))

  def removeUnitSlot(proj: SigmaProject, cellClassName: String, slotName: String): Either[String, SigmaProject] = gated:
    if !proj.classes.cellClasses.contains(cellClassName) then Left(s"unknown cell class '$cellClassName'")
    else
      val cc = proj.classes.cellClasses(cellClassName)
      val si = cc.unitSlots.indexWhere(_.slotName == slotName)
      if si < 0 then Left(s"unknown slot '$slotName' in cell class '$cellClassName'")
      else
        val newCC = cc.copy(unitSlots = cc.unitSlots.patch(si, Nil, 1))
        Right(proj.copy(classes = proj.classes.copy(cellClasses = proj.classes.cellClasses + (cellClassName -> newCC))))

  // ── class-level phase / condition / status mutations (M22.9) ───────────────

  /** Apply `f` to unit class `className`, through the shared gate — so every class-level
    * phase, condition and device-status mutation is validated by construction (1.24a). */
  private def updateUnitClass(proj: SigmaProject, className: String)(
      f: UnitClass => Either[String, UnitClass]
  ): Either[String, SigmaProject] = gated:
    proj.classes.unitClasses.get(className)
      .toRight(s"unknown unit class '$className'")
      .flatMap(uc => f(uc).map(newUc =>
        proj.copy(classes = proj.classes.copy(unitClasses = proj.classes.unitClasses + (className -> newUc)))
      ))

  def addClassPhase(proj: SigmaProject, className: String, phaseName: String): Either[String, SigmaProject] =
    if phaseName.trim.isEmpty then Left("phase name must not be blank")
    else
      updateUnitClass(proj, className) { uc =>
        if uc.phases.phases.exists(_.name == phaseName) then Left(s"phase '$phaseName' already exists in class '$className'")
        else
          val ph = Phase(name = phaseName, execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat(),
            resetting = PhaseSlot.Flat(), starting = PhaseSlot.Flat(),
            completing = PhaseSlot.Flat(), holding = PhaseSlot.Flat(), held = PhaseSlot.Flat())
          Right(uc.copy(phases = uc.phases.copy(phases = uc.phases.phases :+ ph)))
      }

  def removeClassPhase(proj: SigmaProject, className: String, phaseName: String): Either[String, SigmaProject] =
    updateUnitClass(proj, className) { uc =>
      val i = uc.phases.phases.indexWhere(_.name == phaseName)
      if i < 0 then Left(s"unknown phase '$phaseName' in class '$className'")
      else Right(uc.copy(phases = uc.phases.copy(phases = uc.phases.phases.patch(i, Nil, 1))))
    }

  def addClassCondition(proj: SigmaProject, req: ClassConditionMutationRequest): Either[String, SigmaProject] =
    if req.name.trim.isEmpty then Left("condition name must not be blank")
    else
      updateUnitClass(proj, req.className) { uc =>
        if uc.conditions.byName.contains(req.name) then Left(s"condition '${req.name}' already exists in class '${req.className}'")
        else
          toCondition(asUnitCondition(req), uc.conditions).map { cond =>
            val cat = uc.conditions
            uc.copy(conditions = ConditionCatalog(byName = cat.byName + (req.name -> cond), order = cat.order :+ req.name))
          }
      }

  /** Replace the `Condition` value of an existing entry of the class catalog (1.24b4b) —
    * the class-level counterpart of [[updateCondition]], which had none until edit-through
    * needed a delegation target. `name` is the key and cannot be changed. */
  def updateClassCondition(proj: SigmaProject, req: ClassConditionMutationRequest): Either[String, SigmaProject] =
    updateUnitClass(proj, req.className) { uc =>
      if !uc.conditions.byName.contains(req.name) then
        Left(s"unknown condition '${req.name}' in class '${req.className}'")
      else
        toCondition(asUnitCondition(req), uc.conditions)
          .map(cond => uc.copy(conditions = uc.conditions.copy(byName = uc.conditions.byName + (req.name -> cond))))
    }

  /** Move the class catalog's condition at `fromIndex` (1-based) to `toIndex` (1.24b4b). */
  def reorderClassCondition(proj: SigmaProject, className: String, fromIndex: Int, toIndex: Int): Either[String, SigmaProject] =
    updateUnitClass(proj, className) { uc =>
      val names = uc.conditions.orderedEntries.map(_._1)
      val n     = names.length
      if fromIndex < 1 || fromIndex > n then Left(s"fromIndex $fromIndex out of range [1, $n]")
      else if toIndex < 1 || toIndex > n then Left(s"toIndex $toIndex out of range [1, $n]")
      else if fromIndex == toIndex then Right(uc)
      else
        val moved = names(fromIndex - 1)
        val order = names.patch(fromIndex - 1, Nil, 1).patch(toIndex - 1, Vector(moved), 0)
        Right(uc.copy(conditions = uc.conditions.copy(order = order)))
    }

  def removeClassCondition(proj: SigmaProject, className: String, name: String): Either[String, SigmaProject] =
    updateUnitClass(proj, className) { uc =>
      if !uc.conditions.byName.contains(name) then Left(s"unknown condition '$name' in class '$className'")
      else
        val cat = uc.conditions
        Right(uc.copy(conditions = ConditionCatalog(byName = cat.byName - name, order = cat.order.filterNot(_ == name))))
    }

  def setClassDeviceStatus(
      proj: SigmaProject, className: String,
      phaseName: String, outerState: String, slotName: String, stateName: String
  ): Either[String, SigmaProject] =
    updateUnitClass(proj, className) { uc =>
      val pi = uc.phases.phases.indexWhere(_.name == phaseName)
      if pi < 0 then Left(s"unknown phase '$phaseName' in class '$className'")
      else
        val ph = uc.phases.phases(pi)
        readState(ph, outerState) match
          case None => Left(unknownOuterState(outerState))
          case Some(vec) =>
            val ds     = DeviceStatus(EmRef(slotName), StateRef(stateName))
            val di     = vec.indexWhere(_.device.id == slotName)
            val newVec = if di >= 0 then vec.updated(di, ds) else vec :+ ds
            writeState(ph, outerState, newVec)
              .map(newPh => uc.copy(phases = uc.phases.copy(phases = uc.phases.phases.updated(pi, newPh))))
              .toRight(unknownOuterState(outerState))
    }

  def removeClassDeviceStatus(
      proj: SigmaProject, className: String,
      phaseName: String, outerState: String, slotName: String
  ): Either[String, SigmaProject] =
    updateUnitClass(proj, className) { uc =>
      val pi = uc.phases.phases.indexWhere(_.name == phaseName)
      if pi < 0 then Left(s"unknown phase '$phaseName' in class '$className'")
      else
        val ph = uc.phases.phases(pi)
        readState(ph, outerState) match
          case None      => Left(unknownOuterState(outerState))
          case Some(vec) =>
            if !vec.exists(_.device.id == slotName) then
              Left(s"slot '$slotName' has no status assignment in phase '$phaseName' / $outerState")
            else
              writeState(ph, outerState, vec.filterNot(_.device.id == slotName))
                .map(newPh => uc.copy(phases = uc.phases.copy(phases = uc.phases.phases.updated(pi, newPh))))
                .toRight(unknownOuterState(outerState))
    }

  // ── library instantiation helpers (M19) ──────────────────────────────────

  /** Merge a unit-class library entry into `proj`'s catalog.
    * Bundled EmClasses are added first; name collisions get a numeric suffix, and every
    * reference inside the bundle follows the rename, inner EM slots included (SIGMA F_0100). */
  def instantiateUnitClass(proj: SigmaProject, entry: UnitLibraryEntry): Either[String, SigmaProject] =
    val (emClasses, emRenames) = mergeEmClasses(proj.classes.emClasses, entry.emClasses)
    val ucName = uniqueName(proj.classes.unitClasses.keySet, entry.meta.name)
    Right(proj.copy(classes = proj.classes.copy(
      emClasses   = emClasses,
      unitClasses = proj.classes.unitClasses + (ucName -> rebindEmSlots(entry.unitClass, emRenames))
    )))

  /** Merge a cell-class library entry into `proj`'s catalog (SIGMA F_0100): its EM classes, then its
    * unit classes, then the cell class, each renamed on a collision and each reference rewritten
    * through the renames. It adds the class only; a cell is made from it by the overload
    * `instantiateCellClass(proj, cellClassName, newCellName)`. */
  def instantiateCellClass(proj: SigmaProject, entry: CellLibraryEntry): Either[String, SigmaProject] =
    val (emClasses, emRenames) = mergeEmClasses(proj.classes.emClasses, entry.emClasses)
    val unitRenames = renameAll(proj.classes.unitClasses.keySet, entry.unitClasses.keys)
    val unitClasses = entry.unitClasses.map { (orig, uc) =>
      unitRenames.getOrElse(orig, orig) -> rebindEmSlots(uc, emRenames)
    }
    val cc = entry.cellClass.copy(unitSlots = entry.cellClass.unitSlots.map(s =>
      s.copy(unitClassName = unitRenames.getOrElse(s.unitClassName, s.unitClassName))))
    val ccName = uniqueName(proj.classes.cellClasses.keySet, entry.meta.name)
    Right(proj.copy(classes = proj.classes.copy(
      emClasses   = emClasses,
      unitClasses = proj.classes.unitClasses ++ unitClasses,
      cellClasses = proj.classes.cellClasses + (ccName -> cc)
    )))

  /** `existing` plus `bundled`, each bundled class renamed on a collision, with the renames.
    *
    * The renames reach the bundled classes' own `innerEmSlots` too (SIGMA F_0100): renaming only the
    * unit's `emSlots` left an inner slot naming the project's own class of the old name. */
  private def mergeEmClasses(
      existing: Map[String, EmClass], bundled: Map[String, EmClass]): (Map[String, EmClass], Map[String, String]) =
    val renames = renameAll(existing.keySet, bundled.keys)
    def follow(n: String) = renames.getOrElse(n, n)
    val added = bundled.map { (orig, ec) =>
      follow(orig) -> ec.copy(innerEmSlots = ec.innerEmSlots.map(s => s.copy(emClassName = follow(s.emClassName))))
    }
    (existing ++ added, renames)

  /** `uc` with its EM slots pointed through `renames`. */
  private def rebindEmSlots(uc: UnitClass, renames: Map[String, String]): UnitClass =
    uc.copy(emSlots = uc.emSlots.map(s => s.copy(emClassName = renames.getOrElse(s.emClassName, s.emClassName))))

  /** A name for each of `names` that `used` and the earlier ones do not take. */
  private def renameAll(used: Set[String], names: Iterable[String]): Map[String, String] =
    names.foldLeft((used, Map.empty[String, String])) { case ((taken, acc), orig) =>
      val n = uniqueName(taken, orig)
      (taken + n, acc + (orig -> n))
    }._2

  /** Merge a single EmClass library entry into `proj`'s catalog. */
  def instantiateEmClass(proj: SigmaProject, entry: EmLibraryEntry): Either[String, SigmaProject] =
    val name = uniqueName(proj.classes.emClasses.keySet, entry.meta.name)
    Right(proj.copy(classes = proj.classes.copy(emClasses = proj.classes.emClasses + (name -> entry.emClass))))

  /** Wrap the library CmShape in a minimal EmClass and add it to `proj`'s catalog. */
  def instantiateCmClass(proj: SigmaProject, entry: CmLibraryEntry): Either[String, SigmaProject] =
    val ec   = EmClass(defaultRole = entry.meta.name, controlModules = Vector(entry.shape))
    val name = uniqueName(proj.classes.emClasses.keySet, entry.meta.name)
    Right(proj.copy(classes = proj.classes.copy(emClasses = proj.classes.emClasses + (name -> ec))))

  private def uniqueName(existing: Set[String], base: String): String =
    if !existing.contains(base) then base
    // An infinite iterator against a finite set: `next()` always has an answer.
    else Iterator.from(1).map(i => s"${base}_$i").dropWhile(existing.contains).next()

  // ── locate-and-update helpers ──────────────────────────────────────────────

  private def updateCell(proj: SigmaProject, cellName: String)(
      f: ProcessCell => Either[String, ProcessCell]
  ): Either[String, SigmaProject] =
    val i = proj.cells.indexWhere(_.name == cellName)
    if i < 0 then Left(s"unknown cell '$cellName'")
    else f(proj.cells(i)).map(c => proj.copy(cells = proj.cells.updated(i, c)))

  private def updateUnit(proj: SigmaProject, cellName: String, unitId: String)(
      f: ProcessUnit => Either[String, ProcessUnit]
  ): Either[String, SigmaProject] =
    updateCell(proj, cellName) { cell =>
      val i = cell.units.indexWhere(_.id == unitId)
      if i < 0 then Left(s"unknown unit '$unitId' in cell '$cellName'")
      else f(cell.units(i)).map(u => cell.copy(units = cell.units.updated(i, u)))
    }

  /** Apply `f` to equipment module `emId` of `unitId` — *editing through* to the
    * [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]] when the EM is class-bound (1.24b2).
    *
    * One helper rather than a guard repeated per mutation: every structural EM
    * edit already repeated the same `indexWhere` lookup, and a check added to
    * some copies and forgotten in others is SIGMA §1.14's shape exactly.
    *
    * A bound EM used to be refused here, which left its structure unreachable from
    * both ends — the instance would not take the edit and the class had no mutation
    * that could. Instead `f` is now applied to the module as [[it.grypho.scala.sigma.core.behavior.Flatten Flatten]] resolves
    * it (the same thing the screen shows, physical tags and all) and the result is
    * folded back into the class by [[foldIntoClass]]. The edit therefore reaches
    * every instance at once, which is the point: structure belongs to the class.
    *
    * Instance-level fields (`id`, `role`) are deliberately *not* routed through
    * here: they belong to the instance, not the class, and stay editable on a
    * bound EM exactly as [[it.grypho.scala.sigma.core.behavior.EmBinding.instanceRole EmBinding.instanceRole]] does at unit granularity. */
  private def updateEm(proj: SigmaProject, cellName: String, unitId: String, emId: String)(
      f: EquipmentModule => Either[String, EquipmentModule]
  ): Either[String, SigmaProject] =
    locateEm(proj, cellName, unitId, emId).flatMap { em =>
      if em.isClassBound then editThroughToClass(proj, cellName, unitId, emId, em)(f)
      else f(em).flatMap(edited => replaceEm(proj, cellName, unitId, emId, edited))
    }

  /** `em` as the screen shows it: resolved from its class when bound, itself when
    * inline. The single definition of "what a structural edit is applied to". */
  private def resolvedEm(proj: SigmaProject, em: EquipmentModule): Either[String, EquipmentModule] =
    if em.isClassBound then Flatten.em(em, proj.classes).left.map(_.map(_.message).mkString("; "))
    else Right(em)

  /** The unit at `unitId`, or the message naming what was missing. */
  private def locateUnit(proj: SigmaProject, cellName: String, unitId: String): Either[String, ProcessUnit] =
    proj.cells.find(_.name == cellName).toRight(s"unknown cell '$cellName'")
      .flatMap(_.units.find(_.id == unitId).toRight(s"unknown unit '$unitId' in cell '$cellName'"))

  /** The [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]] `unitId` is bound to, if any — the test that decides whether a
    * structural unit edit is the class's to take (1.24b4a). */
  private def boundClassOf(proj: SigmaProject, cellName: String, unitId: String): Either[String, Option[String]] =
    locateUnit(proj, cellName, unitId).map(_.classRef)

  /** The slot `emId` occupies in a class-bound unit (1.24b4a).
    *
    * The inverse of the `slotName -> instanceId` map [[it.grypho.scala.sigma.core.behavior.Flatten Flatten]] uses to rewrite every
    * `EmRef` of the class's phases, so a mutation that names an EM by the id the screen
    * shows can address the class's slot instead. Refuses rather than guesses when the
    * binding is missing; the id is the user's input and may simply be wrong. */
  private def slotNameOf(unit: ProcessUnit, emId: String): Either[String, String] =
    unit.emBindings.find(_.instanceId == emId).map(_.slotName)
      .toRight(s"unknown equipment module '$emId' in unit '${unit.id}'")

  /** The class-side form of a physical tag on a class-bound unit (1.24b4b).
    *
    * A class's conditions name a field by `$slotTag`, which [[it.grypho.scala.sigma.core.behavior.Flatten Flatten]] resolves through
    * the unit's merged `tagBindings`; the screen shows the resolved physical tag, so a
    * mutation arrives carrying that. Refuses a tag no binding maps to, rather than
    * storing it literally: a literal tag in a class condition is read unchanged by every
    * instance, which is exactly the sharing the slot indirection exists to prevent. */
  private def slotTagFor(unit: ProcessUnit, physical: String): Either[String, String] =
    unit.emBindings.flatMap(_.tagBindings).collectFirst { case (slot, phys) if phys == physical => s"$$$slot" }
      .toRight(s"tag '$physical' is not bound to any slot of unit '${unit.id}'; a class " +
        "condition must reference a slot tag, not one instance's physical tag")

  /** A class condition request read as the unit-level one [[toCondition]] takes — the
    * two carry the same fields and differ only in naming a class rather than a unit.
    * One definition, so a field added to the request cannot reach one builder and not
    * the other (SIGMA §2.12's warning, which the two forms already earned once). */
  private def asUnitCondition(req: ClassConditionMutationRequest): ConditionMutationRequest =
    ConditionMutationRequest(
      cell = "", unit = "", name = req.name, kind = req.kind,
      tagField = req.tagField, periodMs = req.periodMs, dutyCycle = req.dutyCycle,
      thresholdLiteral = req.thresholdLiteral, thresholdParam = req.thresholdParam,
      leftRef = req.leftRef, rightRef = req.rightRef, innerRef = req.innerRef,
      timerRef = req.timerRef, expr = req.expr
    )

  /** `req` restated against `className`, with its tag field translated to slot form. */
  private def asClassCondition(
      proj: SigmaProject, req: ConditionMutationRequest, className: String
  ): Either[String, ClassConditionMutationRequest] =
    for
      unit <- locateUnit(proj, req.cell, req.unit)
      tag  <- req.tagField.fold(Right(None))(t => slotTagFor(unit, t).map(Some(_)))
    yield ClassConditionMutationRequest(
      className = className, name = req.name, kind = req.kind, tagField = tag,
      periodMs = req.periodMs, dutyCycle = req.dutyCycle,
      thresholdLiteral = req.thresholdLiteral, thresholdParam = req.thresholdParam,
      leftRef = req.leftRef, rightRef = req.rightRef, innerRef = req.innerRef,
      timerRef = req.timerRef, expr = req.expr
    )

  /** The EM at `emPath` — a top-level id, or the slash path of an inner module, the form
    * an `EmRef` uses (SIGMA F_0055) — or the message naming what was missing. An inner module of
    * a class-bound module is refused by name: its structure is the class's and is not in
    * the model at that path. */
  private def locateEm(proj: SigmaProject, cellName: String, unitId: String, emPath: String): Either[String, EquipmentModule] =
    locateUnit(proj, cellName, unitId).flatMap { unit =>
      val path = emPath.split('/').toList
      boundAncestor(unit.equipmentModules, path) match
        case Some(outer) =>
          Left(s"'$emPath' is an inner module of class-bound '$outer'; its structure comes from " +
            "the class, and editing it through an instance is not supported yet")
        case None =>
          emAt(unit.equipmentModules, path).toRight(s"unknown equipment module '$emPath' in unit '$unitId'")
    }

  /** The first class-bound module strictly above the end of `path`, as a path. */
  private def boundAncestor(ems: Vector[EquipmentModule], path: List[String], above: String = ""): Option[String] =
    path match
      case head :: rest if rest.nonEmpty =>
        ems.find(_.id == head).flatMap { e =>
          val here = if above.isEmpty then head else s"$above/$head"
          if e.isClassBound then Some(here) else boundAncestor(e.equipmentModules, rest, here)
        }
      case _ => None

  /** Apply a structural edit to `em`'s [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]] rather than to `em` (1.24b2).
    *
    * `f` sees the resolved module, so a mutation addresses a control module by the
    * physical tag the UI shows it under; [[foldIntoClass]] maps those back to slot
    * tags through this instance's own bindings. The instance keeps only its wiring,
    * which is updated in the same step so a removed CM leaves no orphan binding
    * behind and an added one is bound here; [[pruneInstances]] does the same for
    * every *other* instance of the class. */
  private def editThroughToClass(
      proj: SigmaProject, cellName: String, unitId: String, emPath: String, em: EquipmentModule
  )(f: EquipmentModule => Either[String, EquipmentModule]): Either[String, SigmaProject] =
    for
      // Callers route here only for a bound module; saying so as a Left rather
      // than a `.get` keeps a future caller that forgets from crashing (SIGMA F_0021).
      className <- em.classRef.toRight(s"equipment module '${em.id}' is not class-bound")
      ec      <- proj.classes.emClasses.get(className).toRight(s"unknown EM class '$className'")
      view    <- resolvedEm(proj, em)
      edited  <- f(view)
      _       <- Either.cond(edited.equipmentModules.map(_.id) == view.equipmentModules.map(_.id), (),
                   s"the inner equipment modules of '${em.id}' come from EM class '$className'; " +
                     "editing them through an instance is not supported yet")
      (newEc, bindings) = foldIntoClass(ec, edited, em.tagBindings, em.paramOverrides,
                            em.innerBindings.map(ib => ib.instanceId -> ib.slotName).toMap)
      updated <- replaceEm(proj, cellName, unitId, emPath, em.copy(tagBindings = bindings))
      pruned   = pruneInstances(updated, className, newEc)
      result  <- validate(pruned.copy(
                   classes = pruned.classes.copy(emClasses = pruned.classes.emClasses + (className -> newEc))))
    yield result

  /** Drop from every instance of `className` the wiring that `newEc` no longer has a
    * member for (1.24b3) — a tag binding for a removed control-module slot, an
    * override of a removed parameter.
    *
    * The mirror of "a class edit reaches every instance": a *removal* must reach them
    * too, or a sibling keeps pointing at something that no longer exists, which
    * [[it.grypho.scala.sigma.core.behavior.Flatten Flatten]] reports as `UnknownOverrideParameter` on the next load. Only removals
    * are swept. An *addition* deliberately leaves siblings unbound rather than guessing
    * a physical tag, because two units sharing one PLC address is the worse failure and
    * nothing validates against it. */
  private def pruneInstances(proj: SigmaProject, className: String, newEc: EmClass): SigmaProject =
    val slots  = newEc.controlModules.map(_.slotTag).toSet
    val params = newEc.parameters.map(_.name).toSet
    mapEmsOfClass(proj, className): e =>
      e.copy(tagBindings    = e.tagBindings.filter((slot, _) => slots(slot)),
             paramOverrides = e.paramOverrides.filter((name, _) => params(name)))

  /** Apply `f` to every equipment module bound to `className`, at any nesting depth —
    * the EM-level twin of [[mapUnitsOfClass]], and the one traversal both the wiring
    * prune and the inner-slot sync go through. */
  private def mapEmsOfClass(proj: SigmaProject, className: String)(f: EquipmentModule => EquipmentModule): SigmaProject =
    def go(e: EquipmentModule): EquipmentModule =
      val self = if e.classRef.contains(className) then f(e) else e
      self.copy(equipmentModules = self.equipmentModules.map(go))
    proj.copy(cells = proj.cells.map(c => c.copy(units = c.units.map(u =>
      u.copy(equipmentModules = u.equipmentModules.map(go))))))

  /** Re-derive `ec` from an edited view of one of its instances, and the tag bindings
    * that instance now needs (1.24b2).
    *
    * A control module the edit *kept* is recognised by its physical tag and keeps its
    * slot tag; one the edit *added* has no slot yet and takes its physical tag as the
    * slot name. Deriving the binding map from the surviving shapes rather than patching
    * the old one is what makes a removal drop its orphan binding for free.
    *
    * Only the class's own fields are rewritten: `defaultRole` stays, because the view's
    * `role` is the *instance's*, and `innerEmSlots` stays, because inner structure is
    * not editable through an instance.
    *
    * SIGMA F_0049 — nor does a parameter's starting value, where this instance overrides it:
    * `Flatten` put the override in the view as the parameter's `initial`, so folding the
    * view back as it stands made one instance's value every instance's default. Those
    * parameters keep the class's own `initial`; the override stays on the instance. */
  private def foldIntoClass(
      ec: EmClass, edited: EquipmentModule, bindings: Map[String, String],
      overrides: Map[String, Double], innerSlots: Map[String, String] = Map.empty
  ): (EmClass, Map[String, String]) =
    // Exactly the map Flatten used to build the view, read backwards. Pairing on the
    // physical tag rather than on any other field is what lets an edit change every
    // other field — `setCmDescription` would defeat a match made on the description.
    val slotByPhysical = ec.controlModules.flatMap(s => bindings.get(s.slotTag).map(_ -> s.slotTag)).toMap
    val paired = edited.controlModules.collect { case cm: PrimitiveCM =>
      val slot = slotByPhysical.getOrElse(cm.tag.value, cm.tag.value)
      // SIGMA F_0010 — a module reference goes back to its slot through the same pairing.
      CmShape(cm.cmType, slot, cm.description, cm.interlock, cm.configParams,
        CmFieldRegistry.renameModuleRefs(cm.cmType, cm.configText, slotByPhysical.get),  // get-ok: Map.get as the rename
        cm.ac.map(_.renameModules(t => slotByPhysical.get(t.value).map(Tag(_))))) -> (slot -> cm.tag.value)
    }
    val classInitial = ec.parameters.map(p => p.name -> p.initial).toMap
    val parameters   = edited.parameters.map { p =>
      if overrides.contains(p.name) then p.copy(initial = classInitial.getOrElse(p.name, None)) else p
    }
    // SIGMA F_0051 — `Flatten` rewrote each command's target from slot to this instance's
    // physical tag; written back unmapped, the class's states named *this* instance's
    // tags, unnoticed while slot and physical tag coincided (as they do for the instance a
    // class was promoted from). Mapped back through the same pairing as the CMs.
    val slotOf = paired.map((_, binding) => binding._2 -> binding._1).toMap
    // SIGMA F_0074 — a child assignment names the inner instance's id in the view; the class names
    // its inner slot, which `Flatten` rewrote from.
    val states = edited.states.map(st => st.copy(
      // SIGMA F_0096 — a controller a command hands its AO to goes back to its slot too.
      commands = st.commands.map(_.renameModules(t => slotOf.get(t.value).map(Tag(_)))),
      children = st.children.map(c => innerSlots.get(c.device.id).fold(c)(s => c.copy(device = EmRef(s))))))
    (ec.copy(parameters = parameters, controlModules = paired.map(_._1), states = states),
     paired.map(_._2).toMap)

  private def classBoundError(unitId: String): String =
    s"unit '$unitId' is class-bound; use Fork Class to edit its structure"

  private def boundEmError(emId: String): String =
    s"equipment module '$emId' is class-bound; unbind it, or edit its EM class, to change its structure"

  private def unknownOuterState(s: String): String =
    s"unknown ISA-88 state '$s' (expected one of ${OuterStates.mkString(", ")})"

  /** The raw [[it.grypho.scala.sigma.core.behavior.PhaseSlot PhaseSlot]] for outer state `s`, or `None` if `s` is not a valid ISA-88 state key. */
  /** Duplicate of [[slotOf]] kept only while two call sites disagreed about the
    * name; both now go through the registry and mean the same thing. */
  private def slotForState(ph: Phase, s: String): Option[PhaseSlot] = slotOf(ph, s)

  /** `ph` with outer state `s` replaced by `slot`, or `None` for an unknown state. */
  private def writeSlot(ph: Phase, s: String, slot: PhaseSlot): Option[Phase] =
    Option.when(OuterStateRegistry.get(s).isDefined)(ph.withSlot(s, slot))

  /** The assignment vector of `ph` for outer state `s`, if `s` is valid and the slot is Flat. */
  private[project] def readState(ph: Phase, s: String): Option[Vector[DeviceStatus]] =
    slotForState(ph, s).collect { case PhaseSlot.Flat(v) => v }

  /** `ph` with the flat assignment vector for outer state `s` replaced by `v`. */
  private[project] def writeState(ph: Phase, s: String, v: Vector[DeviceStatus]): Option[Phase] =
    writeSlot(ph, s, PhaseSlot.Flat(v))
