package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

/** Generates IEC 61131-3 Structured Text artifacts for a [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]].
  *
  * Output root: `st/{cellName}/`
  *
  * Files produced per cell:
  *   - `globals.st`           — `VAR_GLOBAL`: control-module I/O (3.3.3), the EM
  *                              instances (M42.14c1), and the platform/operator
  *                              interface — `Tick_1s`, and a `CntrlCmd` register
  *                              and `UnitMode` selector per unit (M42.14c3)
  *   - `em_{id}.st`           — one `FUNCTION_BLOCK` per equipment module (3.3.4)
  *   - `phase_{name}.st`      — one `FUNCTION_BLOCK` per phase (3.3.5)
  *   - `phase_sequencer_*.st` — one dispatch `PROGRAM` per unit with phases (M28.4)
  *   - `em_scan_{unit}.st`    — one `PROGRAM` per unit with EMs, calling them so
  *                              their state logic actually executes (SIGMA §1.22)
  *   - `configuration.st`     — the `CONFIGURATION` that binds those programs to a
  *                              task (M42.14c3). Without it nothing runs: an IEC
  *                              61131-3 `PROGRAM` executes only when scheduled.
  */
object StGenerator extends Generator:

  def generate(project: SigmaProject): Vector[GeneratedFile] = generate(project, GenerateOptions())

  /** Both: the array shape is idiomatic in a CODESYS bulk loop (SIGMA F_0011). */
  override def cmLayouts: Set[CmLayout] = CmLayout.values.toSet

  /** Each IEC controller's program. Conditions are read through
    * [[it.grypho.scala.sigma.core.behavior.Interfaces.consumerView Interfaces.consumerView]],
    * so a signal a controller receives is read under its received name (SIGMA F_0061). */
  override def generate(project: SigmaProject, options: GenerateOptions): Vector[GeneratedFile] =
    val links  = InterfaceLayout.all(project)
    val viewed = project.copy(cells = Interfaces.consumerView(project.cells, project.interfaces, project.wiring.ids))
    ControllerTargets.plc(viewed, PlcBrand.Iec61131).flatMap { cell =>
      val ctrl = ControllerTargets.controllerOf(cell)
      generateCell(cell, ControllerTargets.ioMapOf(project, cell), project.modes, StInterfaces(ctrl, links),
        ScadaEmit.blocks(project, cell), options,
        n => Interfaces.commLostBlock(n, ctrl, project.interfaces, project.deviceInterfaces, project.wiring.ids),
        AcInit.of(project.cells, ctrl))
    }

  private def generateCell(
      cell:    ProcessCell,
      ioMap:   Option[IoMap],
      modes:   Vector[UnitMode]   = UnitMode.standard,
      ifaces:  StInterfaces       = StInterfaces.empty,
      scada:   Vector[ScadaBlock] = Vector.empty,
      options: GenerateOptions    = GenerateOptions(),
      commLost: String => Option[String] = _ => None,
      ac:      Map[String, Vector[AcInit.Value]] = Map.empty
  ): Vector[GeneratedFile] =
    val dir          = s"st/${cell.name}"
    val recs         = Records(CmSlots.of(cell, dir, options))
    val reads        = stReads(cell, recs, ifaces.all, commLost)

    val globals = GeneratedFile(s"$dir/globals.st", globalsBlock(cell, ioMap, modes, ifaces))
    // SIGMA F_0061 — the blocks and copy programs of the interfaces this controller takes part in.
    val ifaceFiles =
      if ifaces.isEmpty then Vector.empty else Vector(GeneratedFile(s"$dir/interfaces.st", ifaces.file(reads)))
    // SIGMA F_0066 — the blocks the SCADA reads and writes, and their copy programs.
    val scadaFiles =
      if scada.isEmpty then Vector.empty
      else Vector(GeneratedFile(s"$dir/scada.st", scadaFile(scada, scadaSpelling(cell, reads, ifaces.all, recs))))

    val emFiles = for
      unit <- cell.units
      wired = wiredParamsByEm(unit)
      (path, em) <- EquipmentModule.tree(unit.equipmentModules)
    yield GeneratedFile(s"$dir/em_${UnitNames.em(unit.id, path)}.st",
      emFunctionBlock(unit.id, em, path, scopeOf(unit, reads), wired, recs))

    val phaseFiles = for
      unit  <- cell.units
      phase <- unit.phases.phases
    yield GeneratedFile(s"$dir/phase_${UnitNames.phase(unit.id, phase.name)}.st",
      phaseFunctionBlock(unit.id, phase, buildEmStateIndex(unit), scopeOf(unit, reads, Some(phase)), phaseIndexOf(unit), modes))

    // One dispatch PROGRAM per unit that has phases (M28.4): calls exactly one phase
    // FB per scan and switches on a hand-off request.
    val sequencerFiles = for
      unit <- cell.units
      if unit.phases.phases.nonEmpty
    yield GeneratedFile(s"$dir/phase_sequencer_${PlcIdentifiers.ident(unit.id)}.st",
      phaseSequencerProgram(unit, reads, modes))

    // SIGMA F_0010 — every type with modules, in the one scan order; an internal module's trigger reads
    // its EM's State as the SCADA copy spells it.
    val spell   = scadaSpelling(cell, reads, ifaces.all, recs)
    val cmFiles = CmType.scanOrder.flatMap(t =>
      cmSlice(t, cell, dir, ioMap, reads, recs, (u, p) => spell(Some(u.id), ScadaSource.EmState(p)), ac))
    // SIGMA F_0011 — a batched controller's indices, kept beside the code so the next run keeps them.
    val layoutFiles = recs.slots.toVector.map(s => GeneratedFile(s"$dir/${CmSlots.FileName}", s.render))

    // SIGMA §1.22 — one program per unit that calls its EMs; without it the EM layer
    // never executes and no phase command reaches a control module.
    val emScanFiles = for
      unit <- cell.units
      if unit.equipmentModules.nonEmpty
    yield GeneratedFile(s"$dir/em_scan_${PlcIdentifiers.ident(unit.id)}.st", emScanProgram(unit))

    // M42.14c3 — the invocation root, without which none of the above runs.
    val configFiles = configurationProgram(cell, dir, ifaces, scada)
    // SIGMA F_0132 — the clocks of the units that use a temporal condition.
    val clockFiles = clocksProgram(cell).map(GeneratedFile(s"$dir/clocks.st", _)).toVector

    StDeclarations.checked(cell.name,   // F_0073
      globals +: (emFiles ++ phaseFiles ++ sequencerFiles ++ emScanFiles ++ configFiles ++
                  cmFiles ++ ifaceFiles ++ scadaFiles ++ layoutFiles ++ clockFiles))

  /** SIGMA F_0132 — each clocked unit's clock: milliseconds since the run started or the unit's last
    * hand-off, which its temporal conditions read ([[PermitExpr.Temporal]]). Run first in the
    * scan, the previous value kept before the new one is read, so every reader sees one pair;
    * a hand-off's restart request is taken here on the next scan. None without a clocked unit. */
  private def clocksProgram(cell: ProcessCell): Option[String] =
    val clocked = PermitExpr.Temporal.clocked(cell.units)
    Option.when(clocked.nonEmpty) {
      val sb = StringBuilder()
      sb ++= s"PROGRAM ${clocksProgramName(cell)}\n"
      sb ++= "(* SIGMA F_0132 - each unit's clock, read by its temporal conditions: milliseconds since the run\n"
      sb ++= "   started or the unit's last hand-off. First in the scan, so every reader sees one pair. *)\n"
      sb ++= "VAR\n"
      clocked.foreach(u => sb ++= s"    ${PermitExpr.Temporal.names(u.id).timer} : TON;  (* ${cmt(u.id)} *)\n")
      sb ++= "END_VAR\n"
      clocked.foreach { u =>
        val n = PermitExpr.Temporal.names(u.id)
        sb ++= s"\nIF ${n.restart} THEN\n"
        sb ++= s"    ${n.timer}(IN := FALSE);\n"
        sb ++= s"    ${n.restart} := FALSE;\n"
        sb ++= "END_IF\n"
        sb ++= s"${n.timer}(IN := TRUE, PT := ${PermitExpr.Temporal.IecPreset});\n"
        sb ++= s"${n.previous} := ${n.elapsed};\n"
        sb ++= s"${n.elapsed} := TIME_TO_DINT(${n.timer}.ET);\n"
      }
      sb ++= "END_PROGRAM\n"
      sb.toString
    }

  private def clocksProgramName(cell: ProcessCell): String = s"${PlcIdentifiers.ident(cell.name)}_Clocks"

  // ── control-module records (SIGMA F_0011) ────────────────────────────────────────────────

  /** How this backend names each primitive module's record (SIGMA F_0011; SIGMA DesignNotes §5.62): one
    * definition for every site that reads or writes one — the scans, the EM commands, the
    * condition reads and the SCADA copy. Per instance a record is the global `<id>`; batched
    * it is `CM_<T>_Recs[IDX_<id>]`, its index a global constant. */
  private final case class Records(slots: Option[CmSlots]):
    def apply(id: String): String = slots.flatMap(s => CmType.values.find(s.index(_, id).nonEmpty)) match
      case Some(t) => s"${arrayOf(t)}[${indexConst(id)}]"
      case None    => id

  private def arrayOf(t: CmType): String    = s"${cmRecordType(t)}_Recs"
  private def indexConst(id: String): String = s"IDX_$id"
  private def cmRecordType(t: CmType): String = s"CM_$t"

  // ── scada.st (SIGMA F_0066) ──────────────────────────────────────────────────────

  /** How this backend reads and writes what a SCADA member mirrors in `cell`: the whole
    * EM tree, as every other part of this backend walks it. */
  private def scadaSpelling(
      cell: ProcessCell, reads: Map[String, String], links: Vector[InterfaceLayout], recs: Records
  ): (Option[String], ScadaSource) => Option[String] =
    val tree    = cell.units.flatMap(u => EquipmentModule.tree(u.equipmentModules))
    val records = tree.flatMap((_, em) => em.controlModules.collect { case p: PrimitiveCM => p.tag.value }).toSet
    val paths   = cell.units.map(u => u.id -> EquipmentModule.tree(u.equipmentModules).map(_._1).toSet).toMap
    def has(u: String, p: String) = paths.get(u).exists(_(p))  // get-ok: Map.get as the lookup
    def record(t: String, m: String) = Option.when(records(t))(s"${recs(PlcIdentifiers.ident(t))}.$m")
    def pack(u: String, g: PackTagGroup, m: String) = s"${PackTagRegistry.instanceName(PlcIdentifiers.ident(u), g)}.$m"
    (unit, source) => source match
      case ScadaSource.ModuleValue(t)        => reads.get(t)
      case ScadaSource.ModuleMember(t, m)    => record(t, m)
      case ScadaSource.ModuleCommand(t, m)   => record(t, m)
      case ScadaSource.EmState(p)            => unit.filter(has(_, p)).map(u => s"${UnitNames.emAccess(u, p)}.State")
      case ScadaSource.UnitState             => unit.map(u => s"${PlcIdentifiers.ident(u)}_Seq.UnitState")
      case ScadaSource.UnitMode              => unit.map(pack(_, PackTagGroup.Status, "UnitModeCurrent"))
      case ScadaSource.PackCommand(m)        => unit.map(pack(_, PackTagGroup.Command, m))
      case ScadaSource.PhaseParam(ph, x)     => unit.map(ParamVars.phaseIdent(_, ph, x))
      case ScadaSource.EmParam(p, x)         => unit.map(ParamVars.emIdent(_, p, x))
      case ScadaSource.InterfaceStatus(b, s) => Some(s"${ScadaEmit.statusHolder(links, b)}.$s")

  /** Each SCADA block as a structure in the global variable list a CODESYS node id names, and
    * its copy as a program the configuration runs. */
  private def scadaFile(blocks: Vector[ScadaBlock], spell: (Option[String], ScadaSource) => Option[String]): String =
    val sb = StringBuilder()
    sb ++= "(* SIGMA:BEGIN scada *)\n(* SIGMA F_0066 - the blocks the SCADA reads and writes, and their copies. *)\n\n"
    blocks.foreach { b =>
      sb ++= s"TYPE ${b.name}_T :\nSTRUCT\n"
      b.members.foreach(m => sb ++= s"    ${m.name} : ${ScadaEmit.iecType(m.dataType)};  (* ${cmt(ScadaEmit.describe(m.source))} *)\n")
      sb ++= "END_STRUCT\nEND_TYPE\n\n"
    }
    sb ++= s"(* SIGMA:TODO declare these globals in a global variable list named ${ScadaAddresses.IecScadaGvl} and add it " +
      "to the symbol configuration: OPC UA node ids name it. *)\nVAR_GLOBAL\n"
    blocks.foreach(b => sb ++= s"    ${b.name} : ${b.name}_T;  (* ${if b.direction == ScadaDirection.ToScada then "read" else "written"} by the SCADA *)\n")
    sb ++= "END_VAR\n\n"
    blocks.foreach { b =>
      val reads = b.direction == ScadaDirection.ToScada
      sb ++= s"PROGRAM PRG_${ScadaEmit.copyName(b)}\n"
      if !reads then
        sb ++= "VAR\n    Started : BOOL;\n"
        b.members.foreach(m => sb ++= s"    Last_${m.name} : ${ScadaEmit.iecType(m.dataType)};\n")
        sb ++= "END_VAR\n"
      def at(m: String) = s"${b.name}.$m"
      val lines = if reads then ScadaEmit.outCopy(b, at, spell)
                  else ScadaEmit.inCopy(b, at, m => s"Last_$m", "Started", spell)
      lines.foreach(l => sb ++= l + "\n")
      sb ++= "END_PROGRAM\n\n"
    }
    sb ++= "(* SIGMA:END scada *)\n"
    sb.toString

  /** Phase name → 1-based index within its unit; 0 is reserved for "no hand-off". */
  private def phaseIndexOf(unit: ProcessUnit): Map[String, Int] =
    unit.phases.phases.map(_.name).zipWithIndex.map { (n, i) => n -> (i + 1) }.toMap

  // ── em_scan_{unit}.st (SIGMA §1.22) ─────────────────────────────────────────────

  /** One program per unit that calls its equipment modules — the missing middle
    * link of phase → EM → CM.
    *
    * The instances existed since M42.14c1 and the phases wrote their `State`,
    * but nothing ever *called* them, so an EM's `CASE` never ran and no control
    * module was commanded. A `CONFIGURATION` binds only programs, hence this one;
    * it is separate from the sequencer because a unit with no phases has no
    * sequencer, yet its EMs still need calling to hold their default state.
    * Inner EMs need nothing here — each parent's body already calls them.
    */
  private def emScanProgram(unit: ProcessUnit): String =
    val sb = StringBuilder()
    sb ++= s"PROGRAM ${PlcIdentifiers.ident(unit.id)}_EmScan\n"
    sb ++= "(* Runs after the unit's phase logic: the phase sets each EM's State,\n"
    sb ++= "   this executes it, and the CM scans apply the result next scan. *)\n"
    val wired = wiredParamsByEm(unit)
    unit.equipmentModules.foreach { em =>
      sb ++= emCall(unit.id, UnitNames.em(unit.id, em.id), em.id, emInputParams(em, wired.getOrElse(em.id, Set.empty))) + "\n"
    }
    sb ++= "END_PROGRAM\n"
    sb.toString

  // ── configuration.st (M42.14c3) ───────────────────────────────────────────

  /** The invocation root: what actually makes the emitted programs run.
    *
    * IEC 61131-3 executes a `PROGRAM` only when a `CONFIGURATION` binds it to a
    * `TASK`. This backend emitted five programs per cell and no configuration,
    * so an import produced a library that read like a controller and did
    * nothing — the same gap TIA and Rockwell have, and which an earlier survey
    * wrongly reported ST as not having.
    *
    * **Scan order is the generator's own contract, not a fresh choice.** Every
    * emitted CM scan program carries the comment *"Call once per scan from the
    * platform task, before the EM/phase scan"*, so the CM scans are bound first
    * and the unit sequencers after: inputs resolve, then the phase logic decides,
    * and its commands reach the field on the next scan.
    *
    * Only programs this cell actually emitted are scheduled — binding a task to
    * a program that does not exist would not import.
    *
    * @return the file, or nothing when the cell has no programs to run
    */
  private def configurationProgram(
      cell: ProcessCell, dir: String, ifaces: StInterfaces, scada: Vector[ScadaBlock] = Vector.empty
  ): Vector[GeneratedFile] =
    // SIGMA F_0010 — the one scan order: inputs, the internal modules reading them, outputs.
    val scans = CmType.scanOrder.filter(instancesOf(cell, _).nonEmpty).map(t => s"${cmRecordType(t)}_Scan")

    val sequenced = cell.units.filter(_.phases.phases.nonEmpty)
    val emUnits   = cell.units.filter(_.equipmentModules.nonEmpty)

    val (scadaOut, scadaIn) = scada.partition(_.direction == ScadaDirection.ToScada)
    def scadaProgram(b: ScadaBlock) =
      s"        PROGRAM ${ScadaEmit.copyName(b)} WITH Main : PRG_${ScadaEmit.copyName(b)};\n"
    val clocked = PermitExpr.Temporal.clocked(cell.units).nonEmpty
    if scans.isEmpty && sequenced.isEmpty && emUnits.isEmpty && ifaces.isEmpty && scada.isEmpty && !clocked then Vector.empty
    else
      val name = PlcIdentifiers.ident(cell.name)
      val sb   = StringBuilder()
      sb ++= s"CONFIGURATION ${name}_Config\n"
      sb ++= s"    RESOURCE ${name}_Resource ON PLC\n"
      // A period the platform can meet; the 1 s tick is a separate global the
      // platform pulses, so this interval is not what a PhaseTimer counts.
      sb ++= "        TASK Main(INTERVAL := T#100ms, PRIORITY := 1);\n"
      sb ++= "\n"
      // SIGMA F_0132 — the units' clocks before anything reads them.
      if clocked then
        sb ++= "        (* The units' clocks first, so every temporal condition reads one pair. *)\n"
        sb ++= s"        PROGRAM ${clocksProgramName(cell)}_Inst WITH Main : ${clocksProgramName(cell)};\n"
        sb ++= "\n"
      // SIGMA F_0061 — what other controllers sent, before any logic reads it: one snapshot a scan.
      if ifaces.inputPrograms.nonEmpty then
        sb ++= "        (* Interfaces received first, so this scan reads one consistent snapshot. *)\n"
        ifaces.inputPrograms.foreach((inst, typ) => sb ++= s"        PROGRAM $inst WITH Main : $typ;\n")
        sb ++= "\n"
      // SIGMA F_0066 — what the SCADA wrote, before any logic reads it.
      if scadaIn.nonEmpty then
        sb ++= "        (* What the SCADA wrote, applied before any logic reads it. *)\n"
        scadaIn.foreach(b => sb ++= scadaProgram(b))
        sb ++= "\n"
      sb ++= "        (* Control modules resolve first: inputs in, outputs applied. *)\n"
      scans.foreach { s => sb ++= s"        PROGRAM ${s}_Inst WITH Main : $s;\n" }
      if sequenced.nonEmpty then
        sb ++= "\n"
        sb ++= "        (* Then the unit logic, which commands the modules above. *)\n"
        sequenced.foreach { u =>
          val id = PlcIdentifiers.ident(u.id)
          // SIGMA F_0003 16c — command and mode arrive through the unit's PackTags.
          sb ++= s"        PROGRAM ${id}_Seq WITH Main : ${id}_PhaseSequencer(Tick_1s := Tick_1s);\n"
        }
      // SIGMA §1.22 — the EM layer, after the phases that set its states. Present even
      // for a unit with no phases, whose EMs hold their default state.
      if emUnits.nonEmpty then
        sb ++= "\n"
        sb ++= "        (* Then the equipment modules act on the states just set. *)\n"
        emUnits.foreach { u =>
          val id = PlcIdentifiers.ident(u.id)
          sb ++= s"        PROGRAM ${id}_Ems WITH Main : ${id}_EmScan;\n"
        }
      // SIGMA F_0061 — what this controller sends, last, so it leaves complete.
      if ifaces.outputPrograms.nonEmpty then
        sb ++= "\n        (* Interfaces sent last, so what leaves is this scan's complete result. *)\n"
        ifaces.outputPrograms.foreach((inst, typ) => sb ++= s"        PROGRAM $inst WITH Main : $typ;\n")
      // SIGMA F_0066 — what the SCADA reads, last, so it leaves complete.
      if scadaOut.nonEmpty then
        sb ++= "\n        (* What the SCADA reads, filled last, so it is this scan's complete result. *)\n"
        scadaOut.foreach(b => sb ++= scadaProgram(b))
      sb ++= "    END_RESOURCE\n"
      sb ++= "END_CONFIGURATION\n"
      Vector(GeneratedFile(s"$dir/configuration.st", sb.toString))

  // ── PackTags types (M42.16a) ─────────────────────────────────────────────────

  /** PackML Int32 is `DINT`, not the `INT` the per-unit command register uses: an
    * accumulated-seconds member in a 16-bit `INT` would overflow in nine hours. */
  private def stPackType(t: PackTagType): String = t match
    case PackTagType.Bool => "BOOL"
    case PackTagType.Int  => "DINT"
    case PackTagType.Real => "REAL"
    case PackTagType.Text => "STRING"

  private def stPackDecl(tag: PackTag, counts: PackTagLayout.Counts): String = tag.shape match
    case PackTagShape.Scalar         => stPackType(tag.plcType)
    case PackTagShape.Values(_)      => s"ARRAY[${PackTagsEmit.iecRanges(tag, counts)}] OF ${stPackType(tag.plcType)}"
    case PackTagShape.Descriptors(_) =>
      s"ARRAY[${PackTagsEmit.iecRanges(tag, counts)}] OF ${PackTagRegistry.descriptorTypeName}"

  /** The descriptor and the three PackTags structures, declared once per cell from
    * the registry. Every member is declared; a stub carries its reason as a
    * `SIGMA:TODO` comment, a derived member names its source. */
  private def packTagTypes(counts: PackTagLayout.Counts): String =
    val sb = StringBuilder()
    sb ++= "(* SIGMA:BEGIN packtags_types *)\n"
    sb ++= "(* PackML PackTags (M42.16a), declared from PackTagRegistry. A member marked\n"
    sb ++= "   SIGMA:TODO is zeroed; the comment says what the model lacks. *)\n"
    sb ++= s"TYPE ${PackTagRegistry.descriptorTypeName} :\nSTRUCT\n"
    PackTagRegistry.descriptor.foreach((n, t) => sb ++= s"    $n : ${stPackType(t)};\n")
    sb ++= "END_STRUCT\nEND_TYPE\n\n"
    PackTagsEmit.groups.foreach { g =>
      sb ++= s"TYPE ${PackTagRegistry.typeName(g)} :\nSTRUCT\n"
      PackTagRegistry.of(g).foreach { tag =>
        sb ++= s"    ${tag.name} : ${stPackDecl(tag, counts)};  (* ${PackTagsEmit.comment(tag)} *)\n"
      }
      sb ++= "END_STRUCT\nEND_TYPE\n\n"
    }
    sb ++= "(* SIGMA:END packtags_types *)\n\n"
    sb.toString

  // ── globals.st ────────────────────────────────────────────────────────────

  private def globalsBlock(
      cell: ProcessCell, ioMap: Option[IoMap], modes: Vector[UnitMode], ifaces: StInterfaces = StInterfaces.empty
  ): String =
    val allCMs =
      for
        unit <- cell.units
        (_, em) <- EquipmentModule.tree(unit.equipmentModules)
        cm   <- em.controlModules
      yield cm

    val sb = StringBuilder()
    // M42.16a — the PackTags types precede the globals that instance them.
    if PackTagsEmit.wanted(cell) then sb ++= packTagTypes(PackTagLayout.counts(cell, modes))
    sb ++= "VAR_GLOBAL\n"
    allCMs.foreach {
      // SIGMA F_0010 — an internal module has no channel, so no glue variable.
      case cm: PrimitiveCM if cm.cmType.isInternal => ()
      case cm: PrimitiveCM =>
        val baseName = PlcIdentifiers.ident(cm.tag.value)
        val suffix   = if isOutput(cm.cmType) then "_Q" else "_I"
        val varName  = s"$baseName$suffix"
        val varType  = stType(cm.cmType)
        val atClause = ioMap.flatMap(_.get(cm.tag)).fold("") { addr => s" AT ${addr.value}" }
        sb ++= s"    $varName : $varType$atClause;  (* ${cmt(cm.description)} *)\n"
      case cm: CM_V2S =>
        val openAt = ioMap.flatMap(_.get(cm.openCmd)).fold("") { a => s" AT ${a.value}" }
        val fbAt   = ioMap.flatMap(_.get(cm.closedFb)).fold("") { a => s" AT ${a.value}" }
        sb ++= s"    ${PlcIdentifiers.ident(cm.openCmd.value)} : BOOL$openAt;  (* ${cmt(cm.description)} — open command *)\n"
        sb ++= s"    ${PlcIdentifiers.ident(cm.closedFb.value)} : BOOL$fbAt;  (* ${cmt(cm.description)} — closed feedback *)\n"
      case cm: CM_CV =>
        val cmdAt = ioMap.flatMap(_.get(cm.positionCmd)).fold("") { a => s" AT ${a.value}" }
        val fbAt  = ioMap.flatMap(_.get(cm.positionFb)).fold("") { a => s" AT ${a.value}" }
        sb ++= s"    ${PlcIdentifiers.ident(cm.positionCmd.value)} : REAL$cmdAt;  (* ${cmt(cm.description)} — position command *)\n"
        sb ++= s"    ${PlcIdentifiers.ident(cm.positionFb.value)} : REAL$fbAt;  (* ${cmt(cm.description)} — position feedback *)\n"
      case cm: CM_M2S =>
        val cmdAt = ioMap.flatMap(_.get(cm.runCmd)).fold("") { a => s" AT ${a.value}" }
        val fbAt  = ioMap.flatMap(_.get(cm.runFb)).fold("") { a => s" AT ${a.value}" }
        sb ++= s"    ${PlcIdentifiers.ident(cm.runCmd.value)} : BOOL$cmdAt;  (* ${cmt(cm.description)} — run command *)\n"
        sb ++= s"    ${PlcIdentifiers.ident(cm.runFb.value)} : BOOL$fbAt;  (* ${cmt(cm.description)} — run feedback *)\n"
      case cm: CM_MFD =>
        val cmdAt = ioMap.flatMap(_.get(cm.speedCmd)).fold("") { a => s" AT ${a.value}" }
        val fbAt  = ioMap.flatMap(_.get(cm.speedFb)).fold("") { a => s" AT ${a.value}" }
        sb ++= s"    ${PlcIdentifiers.ident(cm.speedCmd.value)} : REAL$cmdAt;  (* ${cmt(cm.description)} — speed command *)\n"
        sb ++= s"    ${PlcIdentifiers.ident(cm.speedFb.value)} : REAL$fbAt;  (* ${cmt(cm.description)} — speed feedback *)\n"
    }
    // SIGMA F_0061 — signals received from other controllers, filled by the input programs.
    ifaces.receivedDecls.foreach((n, t, c) => sb ++= s"    $n : $t;  (* received: ${cmt(c)} *)\n")
    // SIGMA F_0070 — tags a condition reads that no control module declares, at their address.
    TagReads.conditionOnly(cell).filterNot((t, _) => ifaces.receivedTags(t)).foreach { (t, analog) =>
      val atClause = ioMap.flatMap(_.get(Tag(t))).fold("") { a => s" AT ${a.value}" }
      sb ++= s"    ${PlcIdentifiers.ident(t)} : ${if analog then "REAL" else "BOOL"}$atClause;  (* read by a condition; no control module declares '${cmt(t)}' *)\n"
    }
    // M42.14c3 — the operator-facing surface the configuration wires in. The
    // tick was referenced bare by every CM scan program and declared nowhere.
    // SIGMA F_0003 16c — a SCADA or HMI drives a unit through its PackTags `Command`
    // (DECISION 2): the `<unit>_CntrlCmd` / `<unit>_UnitMode` globals are gone.
    sb ++= "\n    (* Platform and operator interface (M42.14c3, SIGMA F_0003) *)\n"
    sb ++= "    Tick_1s : BOOL;  (* project-wide 1 s pulse, supplied by the platform *)\n"
    cell.units.filter(_.phases.phases.nonEmpty).foreach { u =>
      val id = PlcIdentifiers.ident(u.id)
      // M42.16a — the unit's PackTags: one instance of each structure.
      PackTagsEmit.groups.foreach { g =>
        sb ++= s"    ${PackTagRegistry.instanceName(id, g)} : ${PackTagRegistry.typeName(g)};  (* PackML $g for ${cmt(u.id)} *)\n"
      }
    }

    // SIGMA F_0132 — each clocked unit's clock, which its temporal conditions read.
    PermitExpr.Temporal.clocked(cell.units).foreach { u =>
      val n = PermitExpr.Temporal.names(u.id)
      sb ++= s"    ${n.elapsed} : DINT := 0;  (* ms since the run started or ${cmt(u.id)}'s last hand-off (SIGMA F_0132) *)\n"
      sb ++= s"    ${n.previous} : DINT := 0;  (* the same, one scan earlier *)\n"
      sb ++= s"    ${n.restart} : BOOL := FALSE;  (* set on a hand-off; the clocks program restarts the clock *)\n"
    }

    // M42.14c1 — the equipment-module instances a phase writes into. Nothing
    // declared these before, so `EM_01.State := 0;` named a symbol that did not
    // exist and the output would not compile. Top-level EMs only: an inner EM is
    // a member of its parent's FB and is declared there.
    // SIGMA F_0110 — named with their unit: two units may share an EM id.
    ParamVars.checkEmIdents(cell)
    PlcIdentifiers.checkIdents(cell, modes)   // SIGMA F_0115
    StReservedWords.check(cell)               // F_0016
    val topLevelEms = cell.units.flatMap(u => u.equipmentModules.map(u -> _))
    if topLevelEms.nonEmpty then
      sb ++= "\n    (* Equipment-module instances (M42.14c1) *)\n"
      topLevelEms.foreach { (u, em) =>
        val id = UnitNames.em(u.id, em.id)
        sb ++= s"    $id : FB_$id;  (* ${cmt(em.role)} *)\n"
      }
    sb ++= "END_VAR\n"

    // SIGMA F_0004 — the parameter values, RETAIN (decided 2026-10-13): a warm restart keeps
    // what the operator or a phase last set; a cold start re-applies the initial value.
    val params = ParamVars.forCell(cell)
    if params.nonEmpty then
      sb ++= "\nVAR_GLOBAL RETAIN\n"
      sb ++= "    (* Parameter values (SIGMA F_0004); the initial value applies on a cold start *)\n"
      params.foreach { v =>
        sb ++= s"    ${v.ident} : ${paramType(v.param)} := ${paramInit(v.param)};  (* ${cmt(ParamVars.describe(v))} *)\n"
      }
      sb ++= "END_VAR\n"
    sb.toString

  // ── em_{id}.st ────────────────────────────────────────────────────────────

  /** EM path → the EM parameters some phase state of `unit` writes (M37.5).
    *
    * Collected across every slot of every phase, sub-statuses included, because
    * the FB's input list has to cover any state that might write it — not only
    * the one the phase happens to start in. */
  private def wiredParamsByEm(unit: ProcessUnit): Map[String, Set[String]] = ParamVars.wiredParams(unit)

  /** The EM parameters an EM's FB takes as inputs: those an AO command reads, plus any a
    * phase wires into (M37.5). The union rather than every declared `em.parameters`: an
    * EM whose parameters are neither commanded nor wired emits exactly the FB it always
    * did. One definition for the declaration and for every call that feeds it (SIGMA F_0004). */
  private def emInputParams(em: EquipmentModule, wiredParams: Set[String]): Vector[String] =
    ParamVars.emInputs(em, wiredParams)

  /** The call of the EM at `path`, feeding each input from its RETAIN variable (SIGMA F_0004):
    * the variable holds the value — what the operator set or a phase pushed — and the
    * input only carries it into this scan. */
  private def emCall(unitId: String, instance: String, path: String, inputs: Vector[String]): String =
    inputs.map(p => s"${PlcIdentifiers.ident(p)} := ${emParam(unitId, path, p)}").mkString(s"$instance(", ", ", ");")

  // `scope` is the unit's, for the commands' guards (SIGMA F_0044) and their parameters
  // (SIGMA F_0004). Not defaulted: an empty default is how three runtime callers lost
  // references until SIGMA F_0043. `wired` is the unit's whole map, for the inner EMs.
  private def emFunctionBlock(
      unitId: String, em: EquipmentModule, path: String, scope: CondScope, wired: Map[String, Set[String]], recs: Records
  ): String =
    val fbName  = s"FB_${UnitNames.em(unitId, path)}"
    val cmByTag = em.controlModules.collect { case cm: PrimitiveCM => cm.tag -> cm }.toMap
    // SIGMA §1.14 — the composites this lookup deliberately excludes, so a command on
    // one is written rather than dropped.
    val compositeCmd = CompositeCm.commandChannels(em.controlModules)
    // The record of a module, which is a global (F_0093).
    def record(t: Tag) = StDeclarations.global(recs(PlcIdentifiers.ident(t.value)))
    // What a command of the output `t` writes. SIGMA §1.14 — a composite has no CM instance to write into:
    // its command channel is the bare I/O variable globals.st declares.
    def output(t: Tag): Option[(String, CmType)] = cmByTag.get(t).map(_.cmType) match
      case Some(CmType.DO) => Some(s"${record(t)}.Commands_AutoIn" -> CmType.DO)
      case Some(CmType.AO) => Some(s"${record(t)}.Val_AutoIn" -> CmType.AO)
      case Some(_)         => None
      case None            => compositeCmd.get(t).filter(_.isOutput).map(StDeclarations.global(PlcIdentifiers.ident(t.value)) -> _)

    val sb = StringBuilder()
    sb ++= s"FUNCTION_BLOCK $fbName\n"

    val inputParams = emInputParams(em, wired.getOrElse(path, Set.empty))
    if inputParams.nonEmpty then
      sb ++= "VAR_INPUT\n"
      inputParams.foreach { p =>
        sb ++= s"    ${PlcIdentifiers.ident(p)} : ${em.parameters.find(_.name == p).fold("REAL")(paramType)};\n"
      }
      sb ++= "END_VAR\n"

    sb ++= "VAR\n"
    sb ++= "    State : INT;\n"
    em.states.zipWithIndex.foreach { (st, idx) =>
      sb ++= s"    ${stateConst(st.name)} : INT := $idx;\n"
    }
    em.equipmentModules.foreach { inner =>
      sb ++= s"    ${PlcIdentifiers.ident(inner.id)} : FB_${UnitNames.em(unitId, s"$path/${inner.id}")};\n"
    }
    sb ++= "END_VAR\n"
    sb ++= "\n"
    em.equipmentModules.foreach { inner =>
      val innerPath = s"$path/${inner.id}"
      sb ++= emCall(unitId, PlcIdentifiers.ident(inner.id), innerPath, emInputParams(inner, wired.getOrElse(innerPath, Set.empty))) + "\n"
    }
    // SIGMA F_0096 step 5 — a controller's requests are held only in the states that make them.
    AcCommandCode.requestDefaults(em, record).foreach(l => sb ++= s"$l\n")
    val commanded = em.states.flatMap(_.commands).map(_.target.tag).distinct
    sb ++= "CASE State OF\n"
    em.states.zipWithIndex.foreach { (st, idx) =>
      sb ++= s"    $idx:  (* ${cmt(st.name)} *)\n"
      st.commands.foreach { cmd =>
        def fixed(v: CommandValue.Fixed) = v match
          case CommandValue.Param(p)    => PlcIdentifiers.ident(p.name)
          case CommandValue.Literal(lv) => GeneratedText.real(lv)
        // SIGMA F_0044 — commanded only while the guards hold (SIGMA DesignNotes §5.46).
        val permit = CommandGuards.permit(cmd.guards, scope.catalog)(compilePermitExpr(_, scope))
        // SIGMA F_0014 — a DO commanded with a Bool parameter follows it; otherwise its action sets it.
        def digital(target: String) = cmd.value match
          case Some(CommandValue.Param(p)) => CommandGuards.follows(target, PlcIdentifiers.ident(p.name), permit)
          case _                           => CommandGuards.digital(target, isOnAction(cmd.action), permit)
        // SIGMA F_0096 (DECISION A) — handed to a controller: its applied value while active.
        def analog(target: String) = cmd.value match
          case None                              => CommandGuards.analog(target, "0.0", permit)
          case Some(v: CommandValue.Fixed)       => CommandGuards.analog(target, fixed(v), permit)
          case Some(CommandValue.Ac(ac, out, w)) =>
            val rec = record(ac)
            CommandGuards.appliedMember(cmByTag, ac, out).fold(CommandGuards.analog(target, fixed(w), permit))(m =>
              CommandGuards.handed(target, s"$rec.${AcRecord.Active}", s"$rec.$m", fixed(w), permit))
        output(cmd.target.tag).foreach((target, t) => sb ++= s"        ${if t == CmType.DO then digital(target) else analog(target)}\n")
        cmByTag.get(cmd.target.tag).foreach {
          // SIGMA F_0010 — an internal module is held reset while the state lasts and the guards hold.
          // SIGMA F_0096 step 5 (DECISION B) — a controller is commanded by the contract's member path.
          case cm if cm.cmType == CmType.AC =>
            val dialect = AcCommandCode.Dialect(record, fixed, s => s"REAL_TO_DINT($s)")
            cm.ac.toVector.flatMap(AcCommandCode.lines(cmd, _, permit, dialect)).foreach(l => sb ++= s"        $l\n")
          case cm if cm.cmType.isInternal =>
            sb ++= s"        ${CommandGuards.digital(s"${record(cm.tag)}.Commands_Reset", on = true, permit)}\n"
          case _ => () // an output is written above; AI/DI are read-only, cannot be commanded
        }
      }
      // F_0104 — an output that another state commands and this one does not is off, as in the simulation.
      // After the state's commands rather than once before the CASE: a guard may read a composite's
      // channel, and has to find the last scan's value.
      commanded.diff(st.commands.map(_.target.tag)).flatMap(output).foreach { (target, t) =>
        sb ++= s"        $target := ${if t == CmType.DO then "FALSE" else "0.0"};  (* not commanded in this state *)\n"
      }
      // SIGMA F_0074 — this state puts its children in theirs, passing its parameters into theirs;
      // a child it does not name keeps its State, as the variable does.
      st.children.foreach { c =>
        em.equipmentModules.find(_.id == c.device.id).foreach { child =>
          val childIdx = child.states.indexWhere(_.name == c.status.name)
          sb ++= s"        ${PlcIdentifiers.ident(child.id)}.State := $childIdx;  (* ${cmt(c.status.name)} *)\n"
          c.params.toVector.sortBy(_._1).foreach { (from, to) =>
            sb ++= s"        ${emParam(unitId, s"$path/${child.id}", to)} := ${emParam(unitId, path, from)};" +
                   s"  (* parameter '${cmt(from)}' *)\n"
          }
        }
      }
      sb ++= "\n"
    }
    sb ++= "END_CASE\n"
    sb ++= s"END_FUNCTION_BLOCK\n"
    sb.toString

  // ── phase_{name}.st ───────────────────────────────────────────────────────

  /** emPath → (stateName → 0-based index) for all EMs of `unit` (including inner EMs). */
  private def buildEmStateIndex(unit: ProcessUnit): UnitEms = UnitEms.of(unit)

  // `scope` is the unit's catalog, with a bare parameter name reading this phase's
  // input (SIGMA F_0004).
  private def phaseFunctionBlock(
      unitId:       String,
      ph:           Phase,
      emStateIndex: UnitEms,
      scope:        CondScope,
      phaseIdx:     Map[String, Int] = Map.empty,
      modes:        Vector[UnitMode] = UnitMode.standard
  ): String =
    val fbName = s"FB_Phase_${UnitNames.phase(unitId, ph.name)}"
    val sb     = StringBuilder()

    sb ++= s"FUNCTION_BLOCK $fbName\n"
    sb ++= "VAR_INPUT\n"
    // M42.15 — PackML's numeric command register replaces the nine booleans.
    // `0` is no command; the encoding is CommandRegistry's, so the controller and
    // the runtime cannot disagree about what a number means. Level-triggered, as
    // the booleans were: a register left set re-applies its command each scan.
    sb ++= "    CntrlCmd   : INT := 0;\n"
    sb ++= "    Tick_1s    : BOOL;\n"
    // M42.12 — the mode in force, by PackML mode number. An input because the unit
    // owns it: one selector serves every phase, and a phase never changes its own.
    sb ++= s"    UnitMode   : INT := ${modes.headOption.fold(UnitMode.Producing.number)(_.number)};\n"
    // Raised by the unit sequencer for one scan when control enters this phase (M28.4),
    // so a re-entered phase starts fresh — mirrors PhaseSequencer's reset-on-handoff.
    sb ++= "    ResetPhase : BOOL;\n"
    // M37.5 — values the operator sets for this run, carried into EM parameters
    // by the assignments below. Inputs, because the recipe controller supplies
    // them; the phase never computes them.
    ph.parameters.foreach { p =>
      sb ++= s"    ${PlcIdentifiers.ident(p.name)} : ${paramType(p)};  (* ${cmt(ParamVars.range(p))} *)\n"
    }
    sb ++= "END_VAR\n"
    sb ++= "VAR_OUTPUT\n"
    // 0 = no hand-off requested; N = 1-based index of the target phase in this unit (M28.4).
    sb ++= "    RequestedPhase : INT := 0;\n"
    // SIGMA F_0003 16c — the state as of this call, for the unit's PackML handshake. An
    // output because IEC 61131-3 does not let a caller read an FB's local `State`.
    sb ++= s"    CurrentState   : INT := ${OuterStateRegistry.index("stopped")};\n"
    sb ++= "END_VAR\n"
    sb ++= "VAR\n"
    // F_0101 — 0 is no PackML state: a phase that starts there runs no branch, and no command moves it.
    sb ++= s"    State            : INT := ${OuterStateRegistry.index("stopped")};\n"
    // SIGMA F_0138 — seconds in a DINT, as L5X and the simulation count them: a UINT wrapped at
    // 65535 s (18 h), so a longer threshold never fired.
    sb ++= "    PhaseTimer       : DINT := 0;\n"
    ph.timers.foreach { t => sb ++= s"    ${PhaseTimers.varName(t)} : DINT := 0;\n" }
    // Named constants for the state numbers, so the emitted code is readable
    // against a PackML reference. Generated from the registry rather than written
    // out: as literals these silently kept the pre-M42 numbers while the CASE
    // below moved to PackML's, which is the failure mode the no-literals rule
    // exists to prevent.
    val stateConstWidth = OuterStateRegistry.all.map(_.key.length).max + "STATE_".length
    OuterStateRegistry.all.foreach { s =>
      val name = s"STATE_${s.key.toUpperCase}".padTo(stateConstWidth, ' ')
      sb ++= s"    $name : INT := ${s.plcIndex};\n"
    }
    // M42.15 — the command numbers, named for the same reason the state numbers
    // are: a literal here could not be changed with any confidence.
    val cmdConstWidth = CommandRegistry.commands.map(_.length).max + "CMD_".length
    CommandRegistry.commands.foreach { c =>
      val name = s"CMD_${c.toUpperCase}".padTo(cmdConstWidth, ' ')
      sb ++= s"    $name : INT := ${CommandRegistry.cntrlCmd(c)};\n"
    }
    // Mode numbers get the same treatment as state numbers, for the same reason.
    val modeConstWidth = modes.map(PackTagsEmit.modeConst(_).length).maxOption.getOrElse(0)
    modes.foreach { m =>
      sb ++= s"    ${PackTagsEmit.modeConst(m).padTo(modeConstWidth, ' ')} : INT := ${m.number};\n"
    }
    machineSubStateVars(ph).foreach { v => sb ++= s"    $v\n" }
    sb ++= "END_VAR\n"
    sb ++= "\n"
    // Reset-on-entry (M28.4): clear this phase's whole state so a re-entered phase
    // starts from Stopped, matching PhaseSequencer's reset-on-handoff semantics.
    sb ++= "IF ResetPhase THEN\n"
    sb ++= s"    State := ${OuterStateRegistry.index("stopped")};\n"
    sb ++= "    RequestedPhase := 0;\n"
    sb ++= "    PhaseTimer := 0;\n"
    ph.timers.foreach { t => sb ++= s"    ${PhaseTimers.varName(t)} := 0;\n" }
    machineSubStateVars(ph).foreach { v =>
      sb ++= s"    ${v.takeWhile(_ != ' ')} := 0;\n"
    }
    sb ++= "END_IF\n"
    sb ++= "\n"
    sb ++= "CASE State OF\n"
    sb ++= "\n"

    // Numbers and labels come from OuterStateRegistry (M42.1), never from
    // literals: a state number written by hand here cannot be renumbered with any
    // confidence, and renumbering to PackML is what M42 goes on to do.
    def n(key: String): Int        = OuterStateRegistry.index(key)
    def lbl(key: String): String   = OuterStateRegistry.label(key)
    def branch(key: String): Unit  = sb ++= s"    ${n(key)}:  (* ${cmt(lbl(key))} *)\n"

    /** The command arcs leaving `key`, from [[it.grypho.scala.sigma.core.behavior.CommandRegistry CommandRegistry]] (M42.12).
      *
      * Emitted *after* any auto-advance assignment so a command wins over it —
      * an abort raised during Starting must not be overwritten by the advance
      * into Execute. Arcs no mode keeps produce no line at all. */
    def cmds(key: String): Unit = sb ++= commandBlock(ph, key, modes, scope)

    /** The automatic advance from `key` to `next`. */
    def advance(key: String, next: String): Unit = sb ++= s"        State := ${n(next)};${onEntry(ph, key, next)}\n"

    // 1.21 - zeroed wherever the sub-status is reassigned, so the timer reads
    // time in the *current* sub-status rather than since the machine started.
    val subTimerVars = PhaseTimers.substateVarNames(ph)

    // Clearing (auto-advance): the way out of Aborted, then → Stopped
    branch("clearing")
    appendSlot(ph.slot("clearing"), lbl("clearing"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "clearing", sb)
    advance("clearing", "stopped")
    cmds("clearing")
    sb ++= "\n"

    // Stopped (stable): Reset → Resetting, Abort → Aborting
    branch("stopped")
    appendSlot(ph.slot("stopped"), lbl("stopped"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "stopped", sb)
    cmds("stopped")
    sb ++= "\n"

    // Resetting (auto-advance): EM assignments, reset timers, then → Idle
    branch("resetting")
    appendSlot(ph.resetting, lbl("resetting"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "resetting", sb)
    sb ++= "        PhaseTimer := 0;\n"
    ph.timers.foreach { t => sb ++= s"        ${PhaseTimers.varName(t)} := 0;\n" }
    // F_0074 — the one sub-status that entering its state does not clear.
    subStateOf(ph, OuterStateRegistry.resumeKey).foreach(v => sb ++= s"        $v := 0;\n")
    advance("resetting", "idle")
    cmds("resetting")
    sb ++= "\n"

    // Idle (stable): Start → Starting, Abort → Aborting
    branch("idle")
    appendSlot(ph.slot("idle"), lbl("idle"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "idle", sb)
    cmds("idle")
    sb ++= "\n"

    // Starting (auto-advance): EM assignments, then → Execute
    branch("starting")
    appendSlot(ph.starting, lbl("starting"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "starting", sb)
    advance("starting", "execute")
    cmds("starting")
    sb ++= "\n"

    // Execute (stable): EM assignments + tick counters + command transitions
    branch("execute")
    appendSlot(ph.execute, lbl("execute"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "execute", sb)
    sb ++= "        IF Tick_1s THEN PhaseTimer := PhaseTimer + 1; END_IF\n"
    cmds("execute")
    sb ++= "\n"

    // Stopping (auto-advance): the controlled way down, then → Stopped
    branch("stopping")
    appendSlot(ph.slot("stopping"), lbl("stopping"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "stopping", sb)
    advance("stopping", "stopped")
    cmds("stopping")
    sb ++= "\n"

    // Completing (auto-advance): EM assignments, then → Complete
    branch("completing")
    appendSlot(ph.completing, lbl("completing"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "completing", sb)
    advance("completing", "complete")
    cmds("completing")
    sb ++= "\n"

    // Complete (stable): waiting for recipe controller. Emitted with no body —
    // the state that most visibly has nowhere to put logic, which M42 fixes.
    branch("complete")
    appendSlot(ph.slot("complete"), lbl("complete"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "complete", sb)
    cmds("complete")
    sb ++= "\n"

    // Aborting (auto-advance): EM assignments, then → Aborted
    branch("aborting")
    appendSlot(ph.aborting, lbl("aborting"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "aborting", sb)
    advance("aborting", "aborted")
    cmds("aborting")
    sb ++= "\n"

    // Aborted (stable): Clear → Clearing
    branch("aborted")
    appendSlot(ph.slot("aborted"), lbl("aborted"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "aborted", sb)
    cmds("aborted")
    sb ++= "\n"

    // Holding (auto-advance): EM assignments, then → Held
    branch("holding")
    appendSlot(ph.holding, lbl("holding"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "holding", sb)
    advance("holding", "held")
    cmds("holding")
    sb ++= "\n"

    // Held (stable): Unhold → Unholding, Abort → Aborting. PackML resumes into
    // Execute rather than restarting, so the starting slot does not run again.
    branch("held")
    appendSlot(ph.held, lbl("held"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "held", sb)
    cmds("held")
    sb ++= "\n"

    // Unholding (auto-advance): back to production
    branch("unholding")
    appendSlot(ph.slot("unholding"), lbl("unholding"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "unholding", sb)
    advance("unholding", "execute")
    cmds("unholding")
    sb ++= "\n"

    // Suspending (auto-advance): external cause, then → Suspended
    branch("suspending")
    appendSlot(ph.slot("suspending"), lbl("suspending"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "suspending", sb)
    advance("suspending", "suspended")
    cmds("suspending")
    sb ++= "\n"

    // Suspended (stable): Unsuspend → Unsuspending, Abort → Aborting
    branch("suspended")
    appendSlot(ph.slot("suspended"), lbl("suspended"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "suspended", sb)
    cmds("suspended")
    sb ++= "\n"

    // Unsuspending (auto-advance): back to production
    branch("unsuspending")
    appendSlot(ph.slot("unsuspending"), lbl("unsuspending"), emStateIndex, scope, sb, phaseIdx, subTimerVars, clearedOnEntry(ph, _))
    appendTimerIncrements(ph, "unsuspending", sb)
    advance("unsuspending", "execute")
    cmds("unsuspending")
    sb ++= "\n"

    sb ++= "END_CASE\n"
    sb ++= "CurrentState := State;\n"
    sb ++= s"END_FUNCTION_BLOCK\n"
    sb.toString

  /** The ST for every command arc leaving `stateKey` (M42.12).
    *
    * One line per arc, from [[it.grypho.scala.sigma.core.behavior.CommandRegistry CommandRegistry]] — the table the runtime also
    * transitions on, so the PLC and the simulation cannot drift apart. Two things
    * narrow a line beyond the bare command variable:
    *
    *   - a **mode test**, when some declared mode does not have the arc's target
    *     state (`Suspend` reaches `Suspending` in Producing but nowhere else);
    *   - the **guard** the mode puts in front of the command, compiled to the same
    *     ST expression an interlock would be.
    *
    * Arcs whose guard differs between modes emit one line per distinct guard, each
    * carrying the mode test that selects it — so a project can gate `Start` on one
    * condition in Producing and another in Maintenance without forking the FB.
    * An arc no declared mode keeps emits nothing.
    */
  private def commandBlock(
      ph:       Phase,
      stateKey: String,
      modes:    Vector[UnitMode],
      scope:    CondScope
  ): String =
    val sb = StringBuilder()
    CommandRegistry.from(stateKey).foreach { arc =>
      modes
        .filter(_.allows(arc.to))
        .groupBy(modeGuard(_, arc.command, scope))
        .toVector
        .sortBy((_, ms) => ms.map(_.number).min)
        .foreach { (guard, ms) =>
          val modeTest = Option.when(ms.size != modes.size)(
            ms.map(m => s"UnitMode = ${PackTagsEmit.modeConst(m)}").mkString("(", " OR ", ")"))
          val test = (Vector(s"CntrlCmd = CMD_${arc.command.toUpperCase}") ++ modeTest ++ guard)
            .mkString(" AND ")
          sb ++= s"        IF $test THEN State := ${OuterStateRegistry.index(arc.to)};${onEntry(ph, stateKey, arc.to)} END_IF" +
                 s"  (* → ${OuterStateRegistry.label(arc.to)} *)\n"
        }
    }
    sb.toString

  /** The mode's guard for `command`, as a parenthesised ST expression (M42.12). */
  private def modeGuard(mode: UnitMode, command: String, scope: CondScope): Option[String] =
    mode.guardFor(command).map { ref =>
      val expr = scope.catalog.byName.get(ref.name)
        .fold(s"FALSE (* SIGMA:TODO unresolved mode guard '${cmt(ref.name)}' *)")(compilePermitExpr(_, scope))
      s"($expr)"
    }

  // ── phase_sequencer_{unit}.st (M28.4) ─────────────────────────────────────

  /** Unit-level phase dispatch: the ST counterpart of
    * [[it.grypho.scala.sigma.runtime.PhaseSequencer PhaseSequencer]].
    *
    * Exactly one phase FB is called per scan — the active one.  When that FB raises
    * `RequestedPhase`, the sequencer switches `ActivePhase` and arms `ResetPending`
    * so the incoming phase is reset on its first scan, mirroring the runtime's
    * reset-on-handoff semantics.
    */
  private def phaseSequencerProgram(
      unit:  ProcessUnit,
      reads: Map[String, String],
      modes: Vector[UnitMode] = UnitMode.standard
  ): String =
    val phases  = unit.phases.phases
    val progName = s"${PlcIdentifiers.ident(unit.id)}_PhaseSequencer"
    val clock    = Option.when(PermitExpr.Temporal.uses(unit.conditions))(PermitExpr.Temporal.names(unit.id))
    val sb       = StringBuilder()

    val id      = PlcIdentifiers.ident(unit.id)
    val command = PackTagRegistry.instanceName(id, PackTagGroup.Command)
    val status  = PackTagRegistry.instanceName(id, PackTagGroup.Status)
    val admin   = PackTagRegistry.instanceName(id, PackTagGroup.Admin)
    val names   = PackTagsEmit.HostNames(
      command = m => s"$command.$m", status = m => s"$status.$m", admin = m => s"$admin.$m",
      local = identity, constant = identity, firstIndex = 1, strings = true,
      phaseVar = (ph, x) => ParamVars.phaseIdent(unit.id, ph, x), emVar = ParamVars.emIdent(unit.id, _, _))

    sb ++= s"PROGRAM $progName\n"
    sb ++= "VAR_INPUT\n"
    sb ++= "    Tick_1s : BOOL;\n"
    sb ++= "END_VAR\n"
    // SIGMA F_0066 — an output, so the SCADA copy reads the unit's state from outside.
    sb ++= "VAR_OUTPUT\n"
    sb ++= s"    UnitState    : INT := ${OuterStateRegistry.index("stopped")};  (* the active phase's state as of its last call *)\n"
    sb ++= "END_VAR\n"
    sb ++= "VAR\n"
    sb ++= "    ActivePhase  : INT := 1;  (* 1-based index into this unit's phases *)\n"
    sb ++= "    ResetPending : BOOL := FALSE;  (* armed on hand-off; reset the incoming phase once *)\n"
    // SIGMA F_0003 16c — the command and mode now arrive through the unit's PackTags
    // (DECISION 2); these carry them to the active phase.
    sb ++= "    Cmd          : INT := 0;  (* the PackML command handed to the active phase this scan *)\n"
    // SIGMA F_0003 16d — positions indexing the Admin time accumulators, and last scan's.
    PackTagsEmit.hostLocals.foreach { v =>
      sb ++= s"    ${v.padTo(12, ' ')} : INT := ${if v.startsWith("Prev") then 0 else 1};\n"
    }
    // SIGMA F_0045 — the value each Command.Parameter[] slot last took.
    PackTagsEmit.paramShadows(unit).foreach { v =>
      sb ++= s"    ${v.padTo(12, ' ')} : REAL := 0.0;  (* synced on the first scan *)\n"
    }
    val constWidth = PackTagsEmit.hostConstants(modes).map(_._1.length).max
    PackTagsEmit.hostConstants(modes).foreach { (c, v) =>
      sb ++= s"    ${c.padTo(constWidth, ' ')} : INT := $v;\n"
    }
    phases.zipWithIndex.foreach { (ph, i) =>
      sb ++= s"    PHASE_${PlcIdentifiers.ident(ph.name).toUpperCase} : INT := ${i + 1};\n"
    }
    phases.foreach { ph =>
      val v = PlcIdentifiers.ident(ph.name)
      sb ++= s"    fb_$v : FB_Phase_${UnitNames.phase(unit.id, ph.name)};\n"
    }
    sb ++= "END_VAR\n"
    sb ++= "\n"
    PackTagsEmit.beforeDispatch(unit, modes, names).foreach(l => sb ++= l + "\n")
    sb ++= "\n"
    sb ++= "CASE ActivePhase OF\n"
    phases.zipWithIndex.foreach { (ph, i) =>
      val v = PlcIdentifiers.ident(ph.name)
      sb ++= s"    ${i + 1}:  (* ${cmt(ph.name)} *)\n"
      // SIGMA F_0004 — each parameter input fed from its RETAIN variable, every scan.
      val feed = ph.parameters.map(p =>
        s",\n             ${PlcIdentifiers.ident(p.name)} := ${ParamVars.phaseIdent(unit.id, ph.name, p.name)}").mkString
      sb ++= s"        fb_$v(CntrlCmd := Cmd, Tick_1s := Tick_1s, UnitMode := $status.UnitModeCurrent,\n"
      sb ++= s"             ResetPhase := ResetPending$feed);\n"
      sb ++= s"        UnitState := fb_$v.CurrentState;\n"
      sb ++= "        ResetPending := FALSE;\n"
      sb ++= s"        IF fb_$v.RequestedPhase <> 0 THEN\n"
      sb ++= s"            ActivePhase  := fb_$v.RequestedPhase;\n"
      sb ++= "            ResetPending := TRUE;\n"
      // SIGMA F_0132 — the incoming phase times from its entry, as the simulation does.
      clock.foreach(n => sb ++= s"            ${n.restart} := TRUE;\n")
      sb ++= "        END_IF\n"
      sb ++= "\n"
    }
    sb ++= "END_CASE\n"
    PackTagsEmit.afterDispatch(unit, names).foreach(l => sb ++= l + "\n")
    PackTagsEmit.timeAccumulators(modes, names).foreach(l => sb ++= l + "\n")
    sb ++= packTagInterlocks(unit, reads)
    sb ++= "END_PROGRAM\n"
    sb.toString

  /** M42.16b — the unit's reserved conditions, written to its PackTags `Status`
    * once per scan, after the dispatch so it runs whichever phase is active. A
    * unit without one of the three conditions writes FALSE and says why, so the
    * member is never left to read as merely uninitialised. */
  private def packTagInterlocks(unit: ProcessUnit, reads: Map[String, String]): String =
    val status = PackTagRegistry.instanceName(PlcIdentifiers.ident(unit.id), PackTagGroup.Status)
    val sb     = StringBuilder()
    sb ++= "\n(* PackML interlock status, from the unit's reserved conditions (M42.16b) *)\n"
    PackTagRegistry.reservedConditions.foreach { (cond, member) =>
      if unit.conditions.byName.contains(cond) then
        sb ++= s"$status.$member := ${compilePermitExpr(Condition.Ref(cond), scopeOf(unit, reads))};\n"
      else
        sb ++= s"$status.$member := FALSE;  (* no '${cmt(cond)}' condition in ${cmt(unit.id)} *)\n"
    }
    sb.toString

  private val outerStateIdx: Map[String, Int] =
    OuterStateRegistry.withSlots.map(s => s.key -> s.plcIndex).toMap

  private def subStateVarName(outerLabel: String): String =
    s"SubState_${outerLabel.capitalize}"

  /** One sub-status variable per state that holds a machine, in PLC order. The states come from
    * the registry, so each `CASE` that [[appendSlot]] opens has its variable (F_0068). */
  private def machineSubStateVars(ph: Phase): Vector[String] =
    OuterStateRegistry.slotKeys.map(key => key -> ph.slot(key)).collect {
      case (key, _: PhaseSlot.Machine) => s"${subStateVarName(key)} : INT := 0;"
    }

  /** The variable of `stateKey`'s sub-status, when the state has a machine. */
  private def subStateOf(ph: Phase, stateKey: String): Option[String] = ph.slot(stateKey) match
    case _: PhaseSlot.Machine => Some(subStateVarName(stateKey))
    case _                    => None

  /** The sub-status that entering `stateKey` clears (F_0074): its own, unless it is the state that
    * resumes after a Hold or a Suspend, which Resetting clears. */
  private def clearedOnEntry(ph: Phase, stateKey: String): Option[String] =
    subStateOf(ph, stateKey).filter(_ => stateKey != OuterStateRegistry.resumeKey)

  /** What follows a write of `State` that leaves `from` for `to`, as `PhaseRunner` has it (F_0074): the
    * sub-status `to` starts over, and the sub-status timers when either state starts its own over,
    * since every machine of the phase counts in the same ones. */
  private def onEntry(ph: Phase, from: String, to: String): String =
    val entered = clearedOnEntry(ph, to)
    val timers  = entered.orElse(clearedOnEntry(ph, from)).fold(Vector.empty)(_ => PhaseTimers.substateVarNames(ph))
    (entered.toVector ++ timers).map(v => s" $v := 0;").mkString

  private def appendTimerIncrements(ph: Phase, stateKey: String, sb: StringBuilder): Unit =
    val relevant = PhaseTimers.runningIn(ph, stateKey)
    if relevant.nonEmpty then
      sb ++= "        IF Tick_1s THEN\n"
      relevant.foreach { t =>
        sb ++= s"            ${PhaseTimers.varName(t)} := ${PhaseTimers.varName(t)} + 1;\n"
      }
      sb ++= "        END_IF\n"

  /** The sub-status timers to zero wherever the sub-status is reassigned (1.21).
    *
    * Passed in rather than derived here because a slot does not know its phase.
    * Empty for a phase that declares none, which is every phase that did not use
    * the kind - so the emitted output is unchanged for them. `entered` is the sub-status that
    * entering a state clears (F_0074). */
  private def appendSlot(
      slot:         PhaseSlot,
      outerLabel:   String,
      emStateIndex: UnitEms,
      scope:        CondScope,
      sb:           StringBuilder,
      phaseIdx:     Map[String, Int],
      subTimers:    Vector[String],
      entered:      String => Option[String]
  ): Unit =
    val subReset = subTimers.map(v => s" $v := 0;").mkString
    // A transitional state advances by itself: an exit there restarts its sub-statuses and moves
    // nothing, as PhaseRunner has it (F_0069).
    val transitional = OuterStateRegistry.get(outerLabel.toLowerCase).exists(_.isTransitional)
    slot match
      case PhaseSlot.Flat(assignments) =>
        appendEmAssignments(assignments, emStateIndex, sb)
      case PhaseSlot.Machine(subStatuses, transitions) if subStatuses.isEmpty =>
        ()
      case PhaseSlot.Machine(subStatuses, transitions) =>
        val subVar = subStateVarName(outerLabel.toLowerCase)
        sb ++= s"        CASE $subVar OF\n"
        subStatuses.zipWithIndex.foreach { (ss, idx) =>
          sb ++= s"            $idx:  (* ${cmt(ss.name)} *)\n"
          ss.assignments.foreach { ds =>
            val fbRef    = StDeclarations.global(UnitNames.emAccess(emStateIndex.unitId, ds.device.id))
            val stateIdx = emStateIndex.get(ds.device.id).flatMap(_.get(ds.status.name))
            stateIdx.foreach { si =>
              sb ++= s"                $fbRef.State := $si;  (* ${cmt(ds.status.name)} *)\n"
            }
            appendParamWiring(emStateIndex.unitId, ds, "                ", sb)
          }
          val subIdx = subStatuses.map(_.name).zipWithIndex.toMap
          val arcs = transitions.flatMap { t =>
            def condExpr =
              // AlwaysTrue is a sentinel, never a catalog entry: an unguarded arc is
              // unconditional, matching how compileInterlock already treats it.
              if t.condition == ConditionRef.AlwaysTrue then "TRUE"
              // ...and its counterpart parks the arc without deleting it (M32.3),
              // keeping the target and the ordering visible.
              else if t.condition == ConditionRef.AlwaysFalse then "FALSE"
              else scope.catalog.byName.get(t.condition.name)
                .fold(s"FALSE (* TODO: unresolved condition '${cmt(t.condition.name)}' *)")(compilePermitExpr(_, scope))
            def exit(moves: String) = s"${if transitional then "" else moves}$subVar := 0;"
            (t.target match
              case TransitionTarget.ToSubStatus(name) =>
                subIdx.get(name).map(ni => s"$subVar := $ni;" -> name)
              case TransitionTarget.ToOuterState(key) =>
                val cleared = entered(key).filter(_ != subVar).fold("")(v => s"$v := 0; ")
                outerStateIdx.get(key).map(oi => exit(s"State := $oi; $cleared") -> key)
              case TransitionTarget.ToPhase(name) =>
                // Mirrors PhaseRunner.stepWithHandoff: settle to Complete, clear the
                // sub-status, and raise RequestedPhase for the unit's sequencer to act on.
                phaseIdx.get(name).map { pi =>
                  exit(s"RequestedPhase := $pi; State := ${OuterStateRegistry.index("complete")}; ") -> s"phase '$name'"
                }
            ).map((moves, to) => s"IF $condExpr THEN $moves$subReset  (* → ${cmt(to)} *)\n")
          }
          // One chain, so the first arc that holds is the only one taken, as PhaseInnerExecutor.step
          // does. An IF each let the last one win, or two mix (F_0069).
          arcs.zipWithIndex.foreach((arc, i) => sb ++= s"                ${if i == 0 then "" else "ELS"}$arc")
          if arcs.nonEmpty then sb ++= "                END_IF\n"
        }
        sb ++= "        END_CASE\n"

  private def appendEmAssignments(
      devices: Vector[DeviceStatus],
      emStateIndex: UnitEms,
      sb: StringBuilder
  ): Unit =
    devices.foreach { ds =>
      val fbRef    = StDeclarations.global(UnitNames.emAccess(emStateIndex.unitId, ds.device.id))
      val stateIdx = emStateIndex.get(ds.device.id).flatMap(_.get(ds.status.name))
      stateIdx.foreach { idx =>
        sb ++= s"        $fbRef.State := $idx;  (* ${cmt(ds.status.name)} *)\n"
      }
      appendParamWiring(emStateIndex.unitId, ds, "        ", sb)
    }

  /** Writes the phase's parameters into the EM's, for one assignment (M37.5).
    *
    * Emitted with the state assignment rather than once per scan, so the value
    * arrives exactly when the EM is commanded into the state that uses it — and
    * a different state binding a different phase parameter to the same EM
    * parameter works, which is one of the two things the milestone exists for.
    *
    * SIGMA F_0004 — into the EM's RETAIN variable, not its FB input: the EM scan feeds the
    * input from the variable every scan, so a write to the input would be overwritten
    * and the variable, which an HMI reads, would not show it.
    *
    * Sorted, so an unchanged model regenerates byte-identically.
    */
  private def appendParamWiring(
      unitId: String,
      ds:     DeviceStatus,
      indent: String,
      sb:     StringBuilder
  ): Unit =
    ds.params.toVector.sortBy(_._1).foreach { (fromParam, toParam) =>
      sb ++= s"$indent${emParam(unitId, ds.device.id, toParam)} := ${PlcIdentifiers.ident(fromParam)};" +
             s"  (* phase parameter '${cmt(fromParam)}' *)\n"
    }

  // ── helpers ───────────────────────────────────────────────────────────────


  /** Constant name for a named state: `STATE_HEATING` from `"heating"`. */
  private def stateConst(name: String): String =
    s"STATE_${PlcIdentifiers.ident(name).toUpperCase}"

  /** True for action strings that map to "ON" for a digital output. */
  private def isOnAction(action: String): Boolean =
    action.toLowerCase match
      case "start" | "on" | "open" => true
      case _                        => false

  /** A parameter's IEC type (SIGMA F_0014): a `Str` is `STRING`, 80 characters by default. */
  private def paramType(p: Parameter): String = p.kind match
    case ParameterKind.Real => "REAL"
    case ParameterKind.Bool => "BOOL"
    case ParameterKind.Str  => "STRING"

  /** A parameter's starting value as an IEC literal of its type. */
  private def paramInit(p: Parameter): String = p.kind match
    case ParameterKind.Real => GeneratedText.real(p.initialOrMin)
    case ParameterKind.Bool => if p.initialOrMin != 0.0 then "TRUE" else "FALSE"
    case ParameterKind.Str  => s"'${stStr(p.initialTextOrEmpty)}'"

  private def stType(cmType: CmType): String = if cmType.analog then "REAL" else "BOOL"

  private def isOutput(cmType: CmType): Boolean = cmType.isOutput

  private def formatConfigValue(fd: CmFieldDef, value: Double): String =
    fd.plcType match
      case CmFieldType.Real => GeneratedText.real(value)
      case CmFieldType.Bool => if value != 0.0 then "TRUE" else "FALSE"
      case CmFieldType.UInt | CmFieldType.Int | CmFieldType.DInt => value.toLong.toString

  private def configInitFields(cm: PrimitiveCM): String =
    if cm.configParams.isEmpty then ""
    else
      CmFieldRegistry.fields.getOrElse(cm.cmType, Vector.empty)
        .flatMap { fd => cm.configParams.get(fd.name).map { v => s", ${fd.name} := ${formatConfigValue(fd, v)}" } }
        .mkString

  // ── the CM scan of one type ──────────────────────────────────────────────────────

  /** Every primitive module of type `t` in `cell`'s whole EM tree, with its unit. */
  private def instancesOf(cell: ProcessCell, t: CmType): Vector[(ProcessUnit, PrimitiveCM)] =
    for
      unit <- cell.units
      (_, em) <- EquipmentModule.tree(unit.equipmentModules)
      cm   <- em.controlModules.collect { case cm: PrimitiveCM if cm.cmType == t => cm }
    yield (unit, cm)

  /** The records of type `t` and the program that scans them — one definition for the four
    * types, which differ only in what they wire (SIGMA F_0011): a DO's interlock, an input's raw
    * value and tick, an output's actual value.
    *
    * Per instance, each record is a named global with its own FB instance and call (SIGMA §5.6).
    * Batched, the records are one array, each module's index a named constant, and a single
    * FB instance scans the array in a `FOR` loop — sound because a CM FB keeps all its state
    * in `rec`, its own `VAR` only per-call edge flags. A spare slot is scanned like any other
    * and wired to nothing. */
  private def cmContent(
      t: CmType, insts: Vector[(ProcessUnit, PrimitiveCM)], ioMap: Option[IoMap],
      reads: Map[String, String], recs: Records,
      owners: Map[String, (String, EquipmentModule)] = Map.empty, stateOf: (ProcessUnit, String) => Option[String] = (_, _) => None,
      ac: Map[String, Vector[AcInit.Value]] = Map.empty
  ): String =
    val sb    = StringBuilder()
    val typ   = cmRecordType(t)
    val input = t.isInput
    // SIGMA F_0010 — the template says whether its FB takes the tick; an output's never did.
    val ticked = CmTemplates.takesTick(t)
    def id(cm: PrimitiveCM) = PlcIdentifiers.ident(cm.tag.value)
    def init(cm: PrimitiveCM) =
      val addr = ioMap.flatMap(_.get(cm.tag)).fold("") { a => a.value }
      // SIGMA F_0096 — a CM_AC's record takes what its configuration sets (AcInit).
      val acFields = ac.getOrElse(cm.tag.value, Vector.empty).map(v => s", ${v.member} := ${AcInit.iec(v)}").mkString
      s"(Config_Tag := '${stStr(cm.tag.value)}', Config_Desc := '${stStr(cm.description)}', Config_ChannelAddr := '${stStr(addr)}'${configInitFields(cm)}$acFields)"

    recs.slots match
      // SIGMA F_0010 — retentive, so a warm restart keeps accumulated values and operator tuning
      // (decided 2026-10-25; SIGMA DesignNotes §5.63); a cold start re-applies the initialisers.
      case None =>
        sb ++= "VAR_GLOBAL RETAIN\n"
        insts.foreach((_, cm) => sb ++= s"    ${id(cm)} : $typ := ${init(cm)};\n")
        sb ++= "END_VAR\n"
      case Some(slots) =>
        val byId = insts.map((_, cm) => id(cm) -> cm).toMap
        sb ++= s"(* SIGMA F_0011 - each module's slot in ${arrayOf(t)}, kept in ${CmSlots.FileName} so a regeneration never moves one. *)\n"
        sb ++= "VAR_GLOBAL CONSTANT\n"
        slots.entries(t).foreach { case (i, Some(m)) => sb ++= s"    ${indexConst(m)} : INT := $i;\n"; case _ => () }
        sb ++= "END_VAR\n"
        sb ++= "VAR_GLOBAL RETAIN\n"
        sb ++= s"    ${arrayOf(t)} : ARRAY[1..${slots.size(t)}] OF $typ := [\n"
        val last = slots.size(t)
        slots.entries(t).foreach { (i, m) =>
          val (elem, what) = m.flatMap(byId.get).fold(("(Config_Tag := '')", "spare"))(cm => (init(cm), id(cm)))  // get-ok: Map.get as the lookup
          sb ++= s"        $elem${if i < last then "," else ""}  (* $i: ${cmt(what)} *)\n"
        }
        sb ++= "    ];\n"
        sb ++= "END_VAR\n"
    sb ++= "\n"
    sb ++= s"PROGRAM ${typ}_Scan\n"
    sb ++= "(* Call once per scan from the platform task, before the EM/phase scan. *)\n"
    sb ++= "VAR\n"
    recs.slots match
      case None    => insts.foreach((_, cm) => sb ++= s"    FB_${id(cm)} : FB_$typ;\n")
      case Some(_) => sb ++= s"    FB_CM : FB_$typ;\n    i : INT;\n"
    sb ++= "END_VAR\n"
    sb ++= "\n"
    if t == CmType.DO then
      sb ++= "(* §6 Interlock evaluation — set Val_Interlock before each FB call *)\n"
      insts.foreach { (unit, cm) =>
        sb ++= s"${recs(id(cm))}.Val_Interlock := ${compileInterlock(cm.interlock, scopeOf(unit, reads))};\n"
      }
      sb ++= "\n"
    if input then
      sb ++= "(* §6 map_io input — copy physical channel glue variable to Val_Raw *)\n"
      insts.foreach((_, cm) => sb ++= s"${recs(id(cm))}.Val_Raw := ${id(cm)}_I;\n")
      sb ++= "\n"
    if t.isInternal then
      sb ++= "(* §6 Wiring — each module's input from what its configuration names (SIGMA F_0010) *)\n"
      insts.foreach((unit, cm) => CmWiring.statements(cm, owners.get(cm.tag.value), recs(id(cm)), stateOf(unit, _), reads.get)  // get-ok: Map.get as the read
        .foreach(l => sb ++= l + "\n"))
      sb ++= "\n"
    sb ++= (if ticked then "(* §7 FB calls — Tick_1s is the project-global 1 s tick *)\n" else "(* §7 FB calls *)\n")
    val tick = if ticked then ", Tick_1s := Tick_1s" else ""
    recs.slots match
      case None        => insts.foreach((_, cm) => sb ++= s"FB_${id(cm)}(rec := ${id(cm)}$tick);\n")
      case Some(slots) =>
        sb ++= s"FOR i := 1 TO ${slots.size(t)} DO\n    FB_CM(rec := ${arrayOf(t)}[i]$tick);\nEND_FOR;\n"
    sb ++= "\n"
    if t.isOutput then
      sb ++= "(* §8 map_io output — write Val_Act to physical channel glue variable *)\n"
      insts.foreach((_, cm) => sb ++= s"${id(cm)}_Q := ${recs(id(cm))}.Val_Act;\n")
      sb ++= "\n"
    sb ++= "END_PROGRAM\n"
    sb.toString

  // ── one type's vertical slice ──────────────────────────────────────────────

  /** Type `t`'s library, records and scan, and — when it has a channel — its I/O list; nothing
    * when the cell has no module of it. One definition for every type (SIGMA F_0010). */
  private def cmSlice(
      t: CmType, cell: ProcessCell, dir: String, ioMap: Option[IoMap], reads: Map[String, String], recs: Records,
      stateOf: (ProcessUnit, String) => Option[String], ac: Map[String, Vector[AcInit.Value]]
  ): Vector[GeneratedFile] =
    val insts = instancesOf(cell, t)
    val name  = t.toString.toLowerCase
    if insts.isEmpty then Vector.empty
    else Vector(
      GeneratedFile(s"$dir/cm_${name}_library.st", CmTemplates.load(t.toString)),
      GeneratedFile(s"$dir/cm_$name.st",         cmContent(t, insts, ioMap, reads, recs, CmWiring.owners(cell), stateOf,
                                                          if t == CmType.AC then ac else Map.empty))
    ) ++ Option.when(!t.isInternal)(GeneratedFile(s"$dir/cm_${name}_iolist.md", cmIoList(t, cell.name, insts, ioMap)))

  /** Type `t`'s I/O list: each module's channel address, and a DO's permit condition. */
  private def cmIoList(t: CmType, cellName: String, insts: Vector[(ProcessUnit, PrimitiveCM)], ioMap: Option[IoMap]): String =
    val permits = t == CmType.DO
    val sb = StringBuilder()
    sb ++= s"# I/O List — ${if t.analog then "Analog" else "Digital"} ${if t.isInput then "Inputs" else "Outputs"} (CM_$t)\n\n"
    sb ++= s"Cell: $cellName\n\n"
    if permits then
      sb ++= "| Tag | Description | Channel Address | Permit Condition |\n"
      sb ++= "|-----|-------------|-----------------|------------------|\n"
    else
      sb ++= "| Tag | Description | Channel Address |\n"
      sb ++= "|-----|-------------|----------------|\n"
    insts.foreach { (unit, cm) =>
      val addr   = ioMap.flatMap(_.get(cm.tag)).map(_.value).getOrElse("(unbound)")
      def permit =
        if cm.interlock == ConditionRef.AlwaysTrue then "AlwaysTrue"
        else if cm.interlock == ConditionRef.AlwaysFalse then "AlwaysFalse (always blocked)"
        else unit.conditions.get(cm.interlock).fold(s"(unresolved: ${cm.interlock.name})")(
          // the I/O list names tags, not variables — and faults and lost links as documents do (SIGMA F_0101)
          compilePermitExpr(_, scopeOf(unit, TagReads.named(Vector(unit)))))
      val cells = Vector(cm.tag.value, cm.description, addr) ++ Option.when(permits)(permit)
      sb ++= cells.map(GeneratedText.mdCell).mkString("| ", " | ", " |\n")
    }
    sb.toString

  /** Compiles a [[ConditionRef]] interlock to an IEC 61131-3 ST boolean expression
    * that evaluates to TRUE when the output should be blocked (BLOCK = NOT PERMIT). */
  private def compileInterlock(ref: ConditionRef, scope: CondScope): String =
    // This compiles the *blocked* expression, so the polarity is inverted:
    // AlwaysTrue never blocks, AlwaysFalse always does (M32.3).
    if ref == ConditionRef.AlwaysTrue then "FALSE"
    else if ref == ConditionRef.AlwaysFalse then "TRUE"
    else scope.catalog.get(ref) match
      case Some(cond) => s"NOT (${compilePermitExpr(cond, scope)})"
      case None       => s"TRUE (* SIGMA:TODO unresolved condition ref: ${cmt(ref.name)} *)"

  /** Where a condition compiled in `unit` reads its parameters (SIGMA F_0004 step 4): the EM
    * variables, and inside `phase` that phase's inputs, which the sequencer feeds; and its
    * field tags as `reads` spells them (SIGMA F_0070). */
  private def scopeOf(unit: ProcessUnit, reads: Map[String, String], phase: Option[Phase] = None): CondScope =
    ParamVars.scope(unit, phase, emParam(unit.id, _, _), PlcIdentifiers.ident)
      .copy(io = reads.get, clock = PermitExpr.Temporal.clockOf(unit, StDeclarations.global))   // get-ok: Map.get as the lookup CondScope.io is

  /** The RETAIN variable of an equipment module's parameter, as a block that does not declare it
    * reads or writes it (F_0093). */
  private def emParam(unitId: String, path: String, param: String): String =
    StDeclarations.global(ParamVars.emIdent(unitId, path, param))

  /** How a condition reads each tag of `cell` (SIGMA F_0070; SIGMA DesignNotes §5.53): a primitive
    * module's effective value from its `CM_*` record, a composite's channel and a tag no
    * module declares by their global variable, as [[globalsBlock]] declares them. An analog input's
    * is its value in engineering units, which the model's thresholds are in (F_0106). */
  private def stReads(
      cell: ProcessCell, recs: Records, links: Vector[InterfaceLayout], commLost: String => Option[String]
  ): Map[String, String] =
    // SIGMA F_0101 — a fault and a lost link as the SCADA copy reads them: one spelling of each.
    val scada = scadaSpelling(cell, Map.empty, links, recs)
    TagReads.spelled(cell, commLost) {
      case (TagRead.Record(CmType.AI), id) => s"${recs(id)}.Val_Act"
      case (TagRead.Record(_), id)     => s"${recs(id)}.Val_Eff"
      case (TagRead.Fault(t, _, m), _) => scada(None, ScadaSource.ModuleMember(t, m)).getOrElse(TagReads.noFault(t, m))
      case (TagRead.CommLost(b), _)    => scada(None, ScadaSource.InterfaceStatus(b, Interfaces.CommLostStatus)).getOrElse("FALSE")
      case (_, id)                     => id
    }

  /** A [[Condition]] as an IEC 61131-3 PERMIT expression (TRUE = allowed to operate), through
    * the one walk [[PermitExpr]] (SIGMA F_0126). A parameter threshold reads the variable the scope
    * names for it (SIGMA F_0004); the timer is a DINT count, compared with a REAL parameter as REAL,
    * since IEC 61131-3 has no implicit conversion between the two. What it reads outside the phase
    * is marked as a global (F_0093). */
  private def compilePermitExpr(c: Condition, scope: CondScope): String =
    PermitExpr.compile(c, scope, PermitExpr.Dialect(
      io          = t => StDeclarations.global(scope.io(t.value).getOrElse(PlcIdentifiers.ident(t.value))),
      real        = GeneratedText.real,
      timer       = identity,
      timerAsReal = v => s"DINT_TO_REAL($v)",
      fault       = (t, m) => StDeclarations.global(PermitExpr.scopedFault(scope)(t, m)),
      commLost    = n => StDeclarations.global(PermitExpr.scopedCommLost(scope)(n))))

  /** SIGMA F_0115 — the model's text in a string literal and in a comment, as every backend writes it. */
  private def stStr(s: String): String = GeneratedText.iecString(s)
  private def cmt(s: String): String   = GeneratedText.comment(s)

/** The `st` platform's provider (SIGMA F_0125), listed in `META-INF/services`; beside its backend so it goes
  * where the backend goes (SIGMA F_0161). */
final class StPlatform extends Platform("st", "IEC 61131-3 ST",
  "IEC 61131-3 Structured Text (Codesys / generic PLCopen)", 10, StGenerator, Some(StPhaseDialect))
