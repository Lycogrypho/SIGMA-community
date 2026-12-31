package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** One assignment change in the reverse-generator output.
  *
  * `emId` is the `EmRef.id` used in the phase model — the EM id for flat units,
  * the slot name for class-bound units.
  * `oldState` is `None` when the EM was absent from the original slot (new
  * assignment) and `Some(name)` when its state was changed. `newState` is empty when the
  * assignment was deleted (F_0077). */
case class DeltaLine(outerState: String, emId: String, oldState: Option[String], newState: String)

/** Summary of all changes applied by one [[StReverseGenerator]] call.
  * `phaseName` is the original (un-normalized) phase name. */
case class ReverseGeneratorDelta(cellName: String, phaseName: String, changes: Vector[DeltaLine])

/** How one line of an edited file would land (M39.3).
  *
  * The vocabulary is M36b's, reused rather than reinvented: the two problems are
  * the same shape — an external artefact proposing to overwrite model state — so
  * a reader who has seen one preview can read the other.
  */
object ReverseVerdict:
  /** The EM had no assignment in this slot; the import adds one. */
  val Set        = "set"
  /** The EM had a different state; the import replaces it. */
  val Overwrite  = "overwrite"
  /** The state's section no longer assigns the EM a state; the import removes the assignment (F_0077). */
  val Remove     = "remove"
  /** Already matches the model — nothing to do. */
  val Unchanged  = "unchanged"
  /** The file names an EM this project cannot resolve. Reported, never invented. */
  val Unresolved = "unresolved"
  /** An edit SIGMA's parser cannot read back at all (M39.4). Not applied, and —
    * the point of the verdict — not silently dropped either. */
  val Unreadable = "unreadable"

/** One classified line of a proposed reverse import (M39.3). `phase` is `<unit>/<phase>` when the
  * file held more than one phase, as an L5X does (SIGMA F_0130), and empty otherwise. */
case class ReverseChangePreview(
    outerState: String,
    emId:       String,
    current:    String,
    proposed:   String,
    verdict:    String,
    detail:     String = "",
    phase:      String = ""
)

/** What importing an edited file would do, before it does any of it (M39.3).
  *
  * `applicable` counts only the lines that would change something — `set`,
  * `overwrite` and `remove`. An `unchanged` line is noise in a list meant to be reviewed, and
  * `unresolved` / `unreadable` lines are reported precisely because they will
  * *not* be applied.
  */
case class ReversePreview(
    cellName:   String,
    phaseName:  String,
    changes:    Vector[ReverseChangePreview],
    applicable: Int
)

/** Context-assisted reverse generator: maps a generated phase file back to a
  * `SigmaProject` update.
  *
  * Uses [[PhaseFileParser]], with the file's [[PhaseDialect]], to extract device-status assignments, then resolves
  * normalized EM IDs back to `EmRef.id` values using the original project as
  * context (non-invertible normalization resolved via lookup).
  *
  * For *flat* units the EM lookup uses `unit.equipmentModules`; for
  * *class-bound* units it uses `EmBinding.instanceId → slotName` (the flattened
  * ST uses instance IDs, but the class-level phases use slot names).
  *
  * Only [[it.grypho.scala.sigma.core.behavior.PhaseSlot.Flat PhaseSlot.Flat]] slots are modified.  [[it.grypho.scala.sigma.core.behavior.PhaseSlot.Machine PhaseSlot.Machine]] slots are
  * left unchanged (the parser never produces assignments for their inner sub-CASE
  * blocks).
  */
object StReverseGenerator:

  /** Apply device-status changes from `stContent` back to `original`.
    *
    * Every phase the file holds is applied, in order, each to its own unit: one for ST and SCL,
    * every unit's phase routine for L5X (SIGMA F_0130). All or nothing: one phase that does not
    * resolve fails the whole file.
    *
    * @param original  The [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]] from which `stContent` was generated
    *                  (before PLC-side modifications).  **Must not be
    *                  pre-flattened** — for class-bound units the update is
    *                  written to the [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]] so that it propagates to all
    *                  instances.
    * @param cellName  Name of the [[it.grypho.scala.sigma.core.behavior.ProcessCell ProcessCell]] that contains the phase.
    * @param stContent Full text of the edited phase file.
    * @param dialect   How the file is spelt: `StPhaseDialect`, or a pro backend's (SIGMA F_0161: no default,
    *                  so the shared code names no backend).
    * @return Updated project and one delta per phase, or a human-readable error string.
    */
  def apply(
    original:  SigmaProject,
    cellName:  String,
    stContent: String,
    dialect:   PhaseDialect
  ): Either[String, (SigmaProject, Vector[ReverseGeneratorDelta])] =
    applyFiles(original, cellName, Vector(stContent -> dialect))

  /** [[apply]] over several files at once, each `(content, dialect)`, as `sigma reverse` is given
    * them: every phase of every file is judged against `original`, so two instances' files of one
    * class meet exactly as two routines of one L5X do (SIGMA F_0130). All or nothing.
    *
    * @return Updated project and one delta per phase, in file order. */
  def applyFiles(
    original: SigmaProject,
    cellName: String,
    files:    Vector[(String, PhaseDialect)]
  ): Either[String, (SigmaProject, Vector[ReverseGeneratorDelta])] =
    for
      blocks  <- each(files)((content, d) => PhaseFileParser.readAll(d, content).map(_.map(_ -> d))).map(_.flatten)
      judged  <- each(blocks)((b, d) => buildContext(original, cellName, b.normalizedPhaseName, d)
                   .flatMap(ctx => applyBlock(original, b, ctx).map((_, delta) => (b, d, ctx, delta))))
      _       <- classConflicts(original, judged.map((_, _, ctx, delta) => (ctx, delta)))
      applied <- judged.foldLeft[Either[String, (SigmaProject, Vector[ReverseGeneratorDelta])]](Right((original, Vector.empty))) {
                   // Judged against the original: an unedited phase changes nothing, and must not
                   // undo what another instance's phase changed in the class they share (SIGMA F_0130).
                   case (acc, (_, _, _, delta)) if delta.changes.isEmpty => acc.map((p, ds) => (p, ds :+ delta))
                   case (acc, (b, d, _, _)) => acc.flatMap { (p, ds) =>
                     buildContext(p, cellName, b.normalizedPhaseName, d)
                       .flatMap(applyBlock(p, b, _)).map((q, delta) => (q, ds :+ delta))
                   }
                 }
    yield applied

  private def each[A, B](as: Vector[A])(f: A => Either[String, B]): Either[String, Vector[B]] =
    as.foldLeft[Either[String, Vector[B]]](Right(Vector.empty))((acc, a) => acc.flatMap(bs => f(a).map(bs :+ _)))

  /** Two instances of one unit class whose routines edit the class's phase differently: the
    * edit lands in the class, so one would silently replace the other. */
  private def classConflicts(
    original: SigmaProject,
    judged:   Vector[(PhaseCtx, ReverseGeneratorDelta)]
  ): Either[String, Unit] =
    judged.filter((ctx, d) => d.changes.nonEmpty && ctx.classRef.isDefined)
      .groupBy((ctx, _) => (ctx.classRef, ctx.phaseIdx)).values
      .find(_.map((_, d) => d.changes.map(c => (c.outerState, c.emId, c.newState)).toSet).distinct.size > 1)
      .fold(Right(())) { group =>
        val units = group.map((ctx, _) => original.cells(ctx.cellIdx).units(ctx.unitIdx).id).mkString(", ")
        val (ctx, _) = group.head
        Left(s"units $units of class '${ctx.classRef.getOrElse("")}' edit phase '${ctx.phaseName}' " +
          "differently; the edit belongs to the class, so import one of them")
      }

  /** Classify what importing `stContent` would change, **mutating nothing**
    * (M39.3, M39.4).
    *
    * The split exists because a reverse import overwrites model state from a
    * file edited elsewhere, which is the same hazard M36b's address-list import
    * has — and the same answer: show the change list, then let the user commit
    * it. [[apply]] is the commit, and is all-or-nothing.
    *
    * Reports what it *cannot* carry as well as what it can. A `Machine` slot's
    * edits are invisible to `StPhaseParser` (it produces no assignments for the
    * inner sub-CASE blocks), and until now that was silent — the SIGMA §1.14 shape.
    * They now surface as `unreadable` rows, so the engineer knows which of their
    * edits to reproduce by hand instead of assuming the import took everything.
    *
    * **Still blind to non-assignment edits.** A changed CM config parameter, an
    * edited condition or a retimed timer is not parsed at all, so it cannot be
    * reported per-line; the milestone's scope is device-status assignments.
    *
    * A file holding several phases (an L5X, SIGMA F_0130) gives one preview of them all: `phaseName`
    * lists them as `<unit>/<phase>`, and each row names its own in `phase`.
    */
  def preview(
    original:  SigmaProject,
    cellName:  String,
    stContent: String,
    dialect:   PhaseDialect
  ): Either[String, ReversePreview] =
    PhaseFileParser.readAll(dialect, stContent).flatMap { blocks =>
      each(blocks)(b => buildContext(original, cellName, b.normalizedPhaseName, dialect).map(ctx => ctx -> previewRows(b, ctx)))
    }.map { parts =>
      def label(ctx: PhaseCtx) = s"${original.cells(ctx.cellIdx).units(ctx.unitIdx).id}/${ctx.phaseName}"
      val rows = parts.flatMap { (ctx, rs) =>
        if parts.size > 1 then rs.map(_.copy(phase = label(ctx))) else rs
      }
      ReversePreview(
        cellName   = original.cells(parts.head._1.cellIdx).name,
        phaseName  = if parts.size == 1 then parts.head._1.phaseName else parts.map((c, _) => label(c)).mkString(", "),
        changes    = rows,
        applicable = rows.count(r => Applicable(r.verdict))
      )
    }

  private val Applicable = Set(ReverseVerdict.Set, ReverseVerdict.Overwrite, ReverseVerdict.Remove)

  /** The assignments of `current` the edited section no longer makes (F_0077). None when a line of it
    * names a module this project does not have: that line may be the missing one, renamed, and
    * [[apply]] refuses the file. One whose line is there and cannot be read is not missing, nor is
    * an inner equipment module's, which no dialect reads. */
  private def removed(current: PhaseSlot, parsed: ParsedPhaseSlot, ctx: PhaseCtx): Vector[DeviceStatus] =
    val lookup  = ctx.emIdLookup
    val unknown = parsed.assignments.exists(a => a.stateName.nonEmpty && !lookup.contains(a.normalizedEmId))
    val present = parsed.assignments.flatMap(a => lookup.get(a.normalizedEmId)).toSet
    if unknown then Vector.empty
    else
      val readable = lookup.values.toSet
      current.assignments.filter(ds => readable(ds.device.id) && !present(ds.device.id))

  /** One phase's rows of [[preview]]. */
  private def previewRows(block: ParsedPhaseBlock, ctx: PhaseCtx): Vector[ReverseChangePreview] =
      // Driven by the *model's* Machine slots, not the parser's output: the
      // parser returns nothing for what a Machine slot holds, so iterating it
      // would report nothing — which is exactly the silence M39.4 is
      // about. A Machine slot is unreadable whether or not the file was edited.
      val unreadable = ctx.phase.slotsByState.toVector.sortBy(_._1).collect {
        case (outerKey, _: PhaseSlot.Machine) =>
          ReverseChangePreview(
            outerKey, emId = "", current = "", proposed = "",
            verdict = ReverseVerdict.Unreadable,
            detail  = "inner state machine — SIGMA cannot read sub-status edits back; " +
                      "reproduce them in the model by hand")
      }

      val fromFile = block.slots.toVector.sortBy(_._1).flatMap { (outerKey, parsedSlot) =>
        ctx.phase.slot(outerKey) match
          case _: PhaseSlot.Machine => Vector.empty  // reported above
          case current =>
            val oldByEmRef = current.assignments
              .map(ds => ds.device.id -> ds.status.name).toMap
            val inFile = parsedSlot.assignments.map { case ParsedAssignment(normId, stateName) =>
              ctx.emIdLookup.get(normId) match
                case ref if stateName.isEmpty =>
                  ReverseChangePreview(
                    outerKey, ref.getOrElse(normId), current = ref.fold("")(oldByEmRef.getOrElse(_, "")), proposed = "",
                    verdict = ReverseVerdict.Unreadable,
                    detail  = "SIGMA cannot read this line; the project keeps the state it has")
                case None =>
                  ReverseChangePreview(
                    outerKey, normId, current = "", proposed = stateName,
                    verdict = ReverseVerdict.Unresolved,
                    detail  = "no equipment module in this project maps to that generated name")
                case Some(refId) =>
                  val current = oldByEmRef.getOrElse(refId, "")
                  val verdict =
                    if current == stateName then ReverseVerdict.Unchanged
                    else if current.isEmpty  then ReverseVerdict.Set
                    else                          ReverseVerdict.Overwrite
                  ReverseChangePreview(outerKey, refId, current, stateName, verdict)
            }
            inFile ++ removed(current, parsedSlot, ctx).map(ds =>
              ReverseChangePreview(outerKey, ds.device.id, ds.status.name, proposed = "", ReverseVerdict.Remove,
                detail = "removed: the file no longer has this line"))
      }
      unreadable ++ fromFile

  // ── Context ──────────────────────────────────────────────────────────────

  private case class PhaseCtx(
    cellIdx:      Int,
    unitIdx:      Int,
    phaseIdx:     Int,
    phase:        Phase,
    classRef:     Option[String],
    emIdLookup:   Map[String, String],       // normalizedId → EmRef.id
    statesByRef:  Map[String, Set[String]]   // EmRef.id → valid state names
  ):
    def phaseName: String = phase.name

  private def buildContext(
    original:            SigmaProject,
    cellName:            String,
    normalizedPhaseName: String,
    dialect:             PhaseDialect
  ): Either[String, PhaseCtx] =
    val cellIdx = original.cells.indexWhere(_.name == cellName)
    if cellIdx < 0 then Left(s"cell '$cellName' not found in project")
    else
      val cell = original.cells(cellIdx)
      findPhase(original, cell, normalizedPhaseName, dialect) match
        case None =>
          Left(s"phase with normalized name '$normalizedPhaseName' not found in cell '$cellName'")
        case Some((unit, uIdx, phase, pIdx)) =>
          buildEmInfo(original, unit, dialect).map { case (emLookup, statesByRef) =>
            PhaseCtx(
              cellIdx      = cellIdx,
              unitIdx      = uIdx,
              phaseIdx     = pIdx,
              phase        = phase,
              classRef     = unit.classRef,
              emIdLookup   = emLookup,
              statesByRef  = statesByRef
            )
          }

  private def findPhase(
    original:            SigmaProject,
    cell:                ProcessCell,
    normalizedPhaseName: String,
    dialect:             PhaseDialect
  ): Option[(ProcessUnit, Int, Phase, Int)] =
    cell.units.zipWithIndex.view.flatMap { case (unit, uIdx) =>
      phasesOf(original, unit).zipWithIndex.collectFirst {
        case (ph, pIdx) if dialect.phaseKey(unit.id, ph.name) == normalizedPhaseName =>
          (unit, uIdx, ph, pIdx)
      }
    }.headOption

  private def phasesOf(original: SigmaProject, unit: ProcessUnit): Vector[Phase] =
    unit.classRef match
      case None    => unit.phases.phases
      case Some(r) => original.classes.unitClasses.get(r).map(_.phases.phases).getOrElse(Vector.empty)

  private def buildEmInfo(
    original: SigmaProject,
    unit:     ProcessUnit,
    dialect:  PhaseDialect
  ): Either[String, (Map[String, String], Map[String, Set[String]])] =
    unit.classRef match
      case None =>
        // Resolved rather than read raw: since M40 an EM inside a standalone unit may
        // itself be class-bound, and its states then live in its EmClass. Reverse import
        // writes a DeviceStatus into the unit's *phases*, never into the EM, so a bound
        // EM needs no special handling beyond knowing which states it has.
        Flatten.unit(unit, original.classes)
          .left.map(errs => s"unit '${unit.id}': ${errs.map(_.message).mkString("; ")}")
          .map { resolved =>
            val lookup = resolved.equipmentModules.map(em => dialect.emKey(unit.id, em.id) -> em.id).toMap
            val states = resolved.equipmentModules.map(em => em.id -> em.states.map(_.name).toSet).toMap
            (lookup, states)
          }

      case Some(ref) =>
        original.classes.unitClasses.get(ref) match
          case None => Left(s"unit class '$ref' referenced by unit '${unit.id}' not found in project classes")
          case Some(uc) =>
            val lookup = unit.emBindings.map(b =>
              dialect.emKey(unit.id, b.instanceId) -> b.slotName
            ).toMap
            val states = uc.emSlots.flatMap { slot =>
              original.classes.emClasses.get(slot.emClassName).map { ec =>
                slot.slotName -> ec.states.map(_.name).toSet
              }
            }.toMap
            Right((lookup, states))

  // ── Apply ────────────────────────────────────────────────────────────────

  private type SlotUpdate = (String, PhaseSlot, Vector[DeltaLine])

  private def applyBlock(
    original: SigmaProject,
    block:    ParsedPhaseBlock,
    ctx:      PhaseCtx
  ): Either[String, (SigmaProject, ReverseGeneratorDelta)] =
    val init: Either[String, Vector[SlotUpdate]] = Right(Vector.empty)

    block.slots.toVector.foldLeft(init) { case (acc, (outerKey, parsedSlot)) =>
      acc.flatMap { updates =>
        ctx.phase.slot(outerKey) match
          case _: PhaseSlot.Machine =>
            Right(updates) // machine slots are not touched by M20
          case current =>
            val oldByEmRef = current.assignments
              .map(ds => ds.device.id -> ds.status.name)
              .toMap

            convertAssignments(parsedSlot.assignments.filter(_.stateName.nonEmpty), outerKey, ctx).map { read =>
              val gone = removed(current, parsedSlot, ctx)
              // What the file does not say, a line not read or an inner module's, stays (F_0077).
              val kept = current.assignments.filterNot(ds => gone.contains(ds) || read.exists(_.device == ds.device))
              val deltaLines = read.flatMap { ds =>
                val refId    = ds.device.id
                val newState = ds.status.name
                val oldState = oldByEmRef.get(refId)
                Option.when(!oldState.contains(newState))(
                  DeltaLine(outerKey, refId, oldState, newState)
                )
              } ++ gone.map(ds => DeltaLine(outerKey, ds.device.id, Some(ds.status.name), newState = ""))
              if deltaLines.nonEmpty then updates :+ (outerKey, PhaseSlot.Flat(read ++ kept), deltaLines)
              else updates
            }
      }
    }.map { updates =>
      val allDeltas = updates.flatMap(_._3)
      // The phase as it was, with the edited slots only: the file carries neither its timers nor
      // its parameters (F_0075).
      val newPhase  = updates.foldLeft(ctx.phase) { case (ph, (key, slot, _)) => ph.withSlot(key, slot) }
      val updated   = writePhase(original, ctx, newPhase)
      val delta     = ReverseGeneratorDelta(
        cellName  = original.cells(ctx.cellIdx).name,
        phaseName = ctx.phaseName,
        changes   = allDeltas
      )
      (updated, delta)
    }

  /** The parsed assignments of one state. An equipment module the state already commands keeps the
    * phase parameters passed to it, which the parser does not read. */
  private def convertAssignments(
    assignments: Vector[ParsedAssignment],
    outerKey:    String,
    ctx:         PhaseCtx
  ): Either[String, Vector[DeviceStatus]] =
    val wiring = ctx.phase.slot(outerKey).assignments.map(ds => ds.device.id -> ds.params).toMap
    val init: Either[String, Vector[DeviceStatus]] = Right(Vector.empty)
    assignments.foldLeft(init) { case (acc, ParsedAssignment(normId, stateName)) =>
      acc.flatMap { collected =>
        ctx.emIdLookup.get(normId) match
          case None =>
            val available = ctx.emIdLookup.keys.mkString(", ")
            Left(s"EM '$normId' in '$outerKey' not found in project (available normalized IDs: $available)")
          case Some(refId) =>
            ctx.statesByRef.get(refId) match
              case None =>
                Left(s"EM ref '$refId' has no state definitions in the project")
              case Some(states) if !states(stateName) =>
                val available = states.mkString(", ")
                Left(s"state '$stateName' not found in EM '$refId' (available: $available)")
              case Some(_) =>
                Right(collected :+ DeviceStatus(EmRef(refId), StateRef(stateName), wiring.getOrElse(refId, Map.empty)))
      }
    }

  private def writePhase(
    original: SigmaProject,
    ctx:      PhaseCtx,
    newPhase: Phase
  ): SigmaProject =
    ctx.classRef match
      case None =>
        val unit     = original.cells(ctx.cellIdx).units(ctx.unitIdx)
        val newUnit  = unit.copy(phases = unit.phases.copy(
          phases = unit.phases.phases.updated(ctx.phaseIdx, newPhase)
        ))
        val newCell  = original.cells(ctx.cellIdx).copy(
          units = original.cells(ctx.cellIdx).units.updated(ctx.unitIdx, newUnit)
        )
        original.copy(cells = original.cells.updated(ctx.cellIdx, newCell))

      case Some(className) =>
        val uc    = original.classes.unitClasses(className)
        val newUc = uc.copy(phases = uc.phases.copy(
          phases = uc.phases.phases.updated(ctx.phaseIdx, newPhase)
        ))
        original.copy(classes = original.classes.copy(
          unitClasses = original.classes.unitClasses.updated(className, newUc)
        ))
