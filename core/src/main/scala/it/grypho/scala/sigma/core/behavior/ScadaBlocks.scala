package it.grypho.scala.sigma.core.behavior

/** The type of a SCADA block member, as every backend and the simulation declare it. `Text` is
  * a `Str` parameter's (SIGMA F_0014), at most [[ParameterKind.MaxTextLength]] characters. */
enum ScadaType:
  case Bool, Int, Real, Text

object ScadaType:
  /** The member type a parameter of kind `k` is mirrored as (SIGMA F_0014). */
  def of(k: ParameterKind): ScadaType = k match
    case ParameterKind.Real => Real
    case ParameterKind.Bool => Bool
    case ParameterKind.Str  => Text

/** What a SCADA block member mirrors (SIGMA F_0066) — one description each backend spells in its
  * own variables and the simulation in its runtime names, so the four cannot disagree. */
enum ScadaSource:
  /** A control module's effective value — a composite's channel's value. */
  case ModuleValue(tag: String)
  /** A module's record member: `Status_Enabled`, `Status_Auto`, a `Fault_*`, or a `CM_AC`'s member
    * the SCADA and the ACA read (SIGMA F_0097). */
  case ModuleMember(tag: String, member: String)
  /** An equipment module's state index, its slash path. */
  case EmState(emPath: String)
  /** The unit's PackML state and the mode in force. */
  case UnitState, UnitMode
  /** A phase parameter's value, and an EM parameter's. */
  case PhaseParam(phase: String, name: String)
  case EmParam(emPath: String, name: String)
  /** A PackTags `Command` member the SCADA writes: `UnitMode`, `CntrlCmd` and their requests. */
  case PackCommand(member: String)
  /** A module command the SCADA writes, through the module's own logic: a `Commands_*`
    * member, or the manual value `Val_ManIn` (AO) and `Commands_ManIn` (DO); and a `CM_AC`'s
    * member the ACA writes or its staged edit (SIGMA F_0097). */
  case ModuleCommand(tag: String, member: String)
  /** An interface's status on its controller (SIGMA F_0056, SIGMA F_0063). */
  case InterfaceStatus(block: String, status: String)

  /** What the member mirrors, as a message names it (SIGMA F_0179). */
  def describe: String = this match
    case ModuleValue(t)          => s"module '$t''s value"
    case ModuleMember(t, m)      => s"module '$t''s $m"
    case EmState(p)              => s"EM '$p''s state"
    case UnitState               => "the unit's state"
    case UnitMode                => "the unit's mode"
    case PhaseParam(ph, n)       => s"phase '$ph''s parameter '$n'"
    case EmParam(p, n)           => s"EM '$p''s parameter '$n'"
    case PackCommand(m)          => s"the command member '$m'"
    case ModuleCommand(t, m)     => s"module '$t''s command $m"
    case InterfaceStatus(b, s)   => s"interface block '$b''s $s"

/** One member of a SCADA block: its name in the block, its type, what it mirrors.
  *
  * @param signed a change to it is an authorised operator's, signed at the SCADA with an
  *               audit-trail record (SIGMA F_0097; SIGMA DesignNotes J.2): every export marks it, and how the
  *               product enforces it is the product's */
final case class ScadaMember(name: String, dataType: ScadaType, source: ScadaSource, signed: Boolean = false)

/** Which way a block's members travel. */
enum ScadaDirection:
  case ToScada, FromScada

/** One SCADA block (SIGMA F_0066; SIGMA DesignNotes §5.59): a unit's pair — the block the SCADA reads and
  * the block it writes — or a controller's own, the SCADA reads, for its interface statuses.
  *
  * @param unit the unit's id, `None` for the controller block */
final case class ScadaBlock(
    name:       String,
    controller: String,
    cell:       String,
    unit:       Option[String],
    direction:  ScadaDirection,
    members:    Vector[ScadaMember]
)

/** The SCADA blocks of a project (SIGMA F_0066; SIGMA DesignNotes §5.59) — the one definition every
  * backend, the SCADA exports and the simulation read.
  *
  * The SCADA is one more end with an ID, [[Id]], so its blocks follow the interfaces' naming
  * rule (SIGMA §5.52): `<CTRL>_SCADA_<unit>` the SCADA reads, `SCADA_<CTRL>_<unit>` it writes, and
  * `<CTRL>_SCADA` the controller's own. A controller without an ID — a cell running as its
  * own — is named by its normalised name. Members are prefixed by kind:
  * `CM_<tag>` and its `_<member>`s, `EM_<path>_State`, `PAR_<phase|em>_<name>`, the unit's
  * `UnitState` and `UnitModeCurrent`, the commands `UnitMode`, `CntrlCmd` and their requests. A
  * prefix does not keep two names apart on its own (`CM_P1_Auto` is module `P1_Auto`'s value and
  * module `P1`'s auto status), so `Validate.controllers` refuses two members of one block that
  * share a name (SIGMA F_0179).
  *
  * What the SCADA writes was decided on 2026-10-22: parameters, mode and command
  * requests, and each output module's manual-mode commands through its own logic — enable,
  * auto/manual, the manual value, and the alarm acknowledge and clear of a module that
  * raises alarms. Never a module's output. An internal module (SIGMA F_0010) is reset, and its
  * alarm acknowledged.
  */
object ScadaBlocks:

  /** The SCADA's ID, reserved: no controller or device may take it. */
  val Id: String = "SCADA"

  /** The name a controller goes by in block names. */
  def ident(controller: String, ids: Map[String, String]): String =
    ids.getOrElse(controller, Validate.normalizedName(controller))

  def toScadaName(ctrl: String, unit: String): String = Interfaces.blockName(ctrl, Id, Validate.normalizedName(unit))
  def fromScadaName(ctrl: String, unit: String): String = Interfaces.blockName(Id, ctrl, Validate.normalizedName(unit))
  def controllerName(ctrl: String): String = s"${ctrl}_$Id"

  private def n(s: String): String = Validate.normalizedName(s)

  /** The points of a module: a primitive's tag and type, a composite's channels. */
  private def points(cm: ControlModule): Vector[(String, CmType, Option[PrimitiveCM])] = cm match
    case p: PrimitiveCM => Vector((p.tag.value, p.cmType, Some(p)))
    case composite      => CompositeCm.channels(composite).map(ch => (ch.tag.value, ch.cmType, None))

  private def valueType(t: CmType): ScadaType = if t.analog then ScadaType.Real else ScadaType.Bool

  private def acType(t: AcPlcType): ScadaType = t match
    case AcPlcType.Bool => ScadaType.Bool
    case AcPlcType.Dint => ScadaType.Int
    case AcPlcType.Real => ScadaType.Real

  /** SIGMA F_0097 — each member of controller `p`'s record with a contract address, for the slots its
    * configuration uses (`AcRecord.addresses`): where the SCADA and the ACA reach it (J.3). */
  private def acAddressed(p: PrimitiveCM): Vector[(String, AcMember)] =
    p.ac.toVector.flatMap(AcRecord.addresses).flatMap(ad => AcRecord.find(ad.member).map(ad.member -> _))
      .distinctBy(_._1)

  /** What the SCADA and the ACA read of controller `p`: every addressed member but the ACA's own. */
  private def acReads(p: PrimitiveCM, base: String): Vector[ScadaMember] =
    acAddressed(p).filterNot(_._2.section == AcSection.AcaWrites).map((m, x) =>
      ScadaMember(s"${base}_$m", acType(x.plcType), ScadaSource.ModuleMember(p.tag.value, m)))

  /** What is written to controller `p`: the ACA's own members, then the operator's staged edit of
    * each parameter in use and its apply, signed (J.2), then the acknowledge. Its requests are its
    * EM states' (SIGMA F_0096, DECISION B). */
  private def acWrites(p: PrimitiveCM, base: String): Vector[ScadaMember] =
    def w(m: String, t: ScadaType, signed: Boolean = false, suffix: Option[String] = None) =
      ScadaMember(s"${base}_${suffix.getOrElse(m)}", t, ScadaSource.ModuleCommand(p.tag.value, m), signed)
    val addressed = acAddressed(p)
    val aca    = addressed.filter(_._2.section == AcSection.AcaWrites).map((m, x) => w(m, acType(x.plcType)))
    val staged = addressed.filter(_._2.section == AcSection.Parameters).flatMap((m, _) =>
      AcRecord.find(AcRecord.staged(m)).map(x => w(AcRecord.staged(m), acType(x.plcType), signed = true)))
    aca ++ staged ++ Option.when(staged.nonEmpty)(w("Commands_ParamApply", ScadaType.Bool, signed = true, Some("ParamApply"))) :+
      w("Commands_AlmAck", ScadaType.Bool, suffix = Some("AlmAck"))

  /** SIGMA F_0097 — the tags of `unit`'s `CM_AC`s with a configuration: the modules whose SCADA rows
    * mirror their record's members, which a run serves under `RuntimeTags.acMember`. */
  def acTags(unit: ProcessUnit): Vector[String] =
    modules(unit).collect { case (_, p: PrimitiveCM) if p.cmType == CmType.AC && p.ac.nonEmpty => p.tag.value }

  /** Every module of `unit`'s tree with its EM path, parents first. */
  private def modules(unit: ProcessUnit): Vector[(String, ControlModule)] =
    EquipmentModule.tree(unit.equipmentModules).flatMap((path, em) => em.controlModules.map(path -> _))

  private def emPaths(unit: ProcessUnit): Vector[String] = EquipmentModule.tree(unit.equipmentModules).map(_._1)

  /** Every parameter of `unit`, phases' then EMs' (parents first), typed by its kind (SIGMA F_0014) —
    * a `Str` included, though it takes no PackTags slot. */
  private def params(unit: ProcessUnit): Vector[ScadaMember] =
    unit.phases.phases.flatMap(ph => ph.parameters.map(p =>
      ScadaMember(s"PAR_${n(ph.name)}_${n(p.name)}", ScadaType.of(p.kind), ScadaSource.PhaseParam(ph.name, p.name)))) ++
      EquipmentModule.tree(unit.equipmentModules).flatMap((path, em) => em.parameters.map(path -> _)).map((path, p) =>
        ScadaMember(s"PAR_${n(path)}_${n(p.name)}", ScadaType.of(p.kind), ScadaSource.EmParam(path, p.name)))

  /** What the SCADA reads of `unit`: module values, enable and auto status and faults, EM
    * states, the unit's PackML state and mode when it has phases, parameter values. */
  def toScadaMembers(unit: ProcessUnit): Vector[ScadaMember] =
    val mods = modules(unit).flatMap((_, cm) => points(cm)).flatMap { (tag, t, prim) =>
      val base = s"CM_${n(tag)}"
      def member(suffix: String, m: String) = ScadaMember(s"${base}_$suffix", ScadaType.Bool, ScadaSource.ModuleMember(tag, m))
      // SIGMA F_0010 — an internal module has no enable: its template counts whenever it is called.
      ScadaMember(base, valueType(t), ScadaSource.ModuleValue(tag)) +: prim.toVector.flatMap { p =>
        Option.when(!t.isInternal)(member("Enabled", "Status_Enabled")) ++
          Option.when(t.isOutput)(member("Auto", "Status_Auto")) ++
          CmFaults.of(p).map(f => member(f.member.stripPrefix("Fault_"), f.member)) ++
          (if t == CmType.AC then acReads(p, base) else Vector.empty)
      }
    }
    val ems = emPaths(unit).map(p => ScadaMember(s"EM_${n(p)}_State", ScadaType.Int, ScadaSource.EmState(p)))
    val unitState =
      if unit.phases.phases.isEmpty then Vector.empty
      else Vector(ScadaMember("UnitState", ScadaType.Int, ScadaSource.UnitState),
        ScadaMember("UnitModeCurrent", ScadaType.Int, ScadaSource.UnitMode))
    mods ++ ems ++ unitState ++ params(unit)

  /** What the SCADA writes to `unit`: parameters, mode and command requests when it has
    * phases, and each primitive output module's commands. */
  def fromScadaMembers(unit: ProcessUnit): Vector[ScadaMember] =
    val requests =
      if unit.phases.phases.isEmpty then Vector.empty
      else Vector(
        ScadaMember("UnitMode", ScadaType.Int, ScadaSource.PackCommand("UnitMode")),
        ScadaMember("UnitModeChangeRequest", ScadaType.Bool, ScadaSource.PackCommand("UnitModeChangeRequest")),
        ScadaMember("CntrlCmd", ScadaType.Int, ScadaSource.PackCommand("CntrlCmd")),
        ScadaMember("CmdChangeRequest", ScadaType.Bool, ScadaSource.PackCommand("CmdChangeRequest")))
    val commands = modules(unit).collect { case (_, p: PrimitiveCM) if !p.cmType.isInput => p }.flatMap { p =>
      val tag  = p.tag.value
      val base = s"CM_${n(tag)}"
      def cmd(suffix: String, member: String, t: ScadaType = ScadaType.Bool) =
        ScadaMember(s"${base}_$suffix", t, ScadaSource.ModuleCommand(tag, member))
      // SIGMA F_0010 — an internal module is reset, and its alarm acknowledged; its template has no
      // clear, the alarm going when its cause does.
      // SIGMA F_0096, SIGMA F_0097 — a controller has no reset, its record taking the contract's commands.
      if p.cmType == CmType.AC then acWrites(p, base)
      else if p.cmType.isInternal then
        cmd("Reset", "Commands_Reset") +: Option.when(CmFaults.of(p).nonEmpty)(cmd("AlmAck", "Commands_AlmAck")).toVector
      else
        Vector(cmd("EnableCmd", "Commands_EnableCmd"), cmd("DisableCmd", "Commands_DisableCmd"),
          cmd("AutoCmd", "Commands_EnableAutoCmd"), cmd("ManCmd", "Commands_EnableManCmd"),
          if p.cmType.analog then cmd("ManIn", "Val_ManIn", ScadaType.Real) else cmd("ManIn", "Commands_ManIn")) ++
          (if CmFaults.of(p).nonEmpty then Vector(cmd("AlmAck", "Commands_AlmAck"), cmd("AlmClr", "Commands_AlmClr"))
           else Vector.empty)
    }
    params(unit) ++ requests ++ commands

  /** Every SCADA block of the project: each unit's pair under its controller, then each
    * controller's own block when it has interface statuses. A block with no member — the
    * written one of a unit with no output, parameter or phase — is none. `cells` should be
    * resolved. */
  def all(
      cells: Vector[ProcessCell], ids: Map[String, String], interfaces: Vector[Interface],
      devices: Vector[DeviceInterface]
  ): Vector[ScadaBlock] =
    val pairs = for
      cell <- cells
      unit <- cell.units
      ctrl  = ControllerLayout.of(cell, unit)
      c     = ident(ctrl, ids)
      block <- Vector(
        ScadaBlock(toScadaName(c, unit.id), ctrl, cell.name, Some(unit.id), ScadaDirection.ToScada, toScadaMembers(unit)),
        ScadaBlock(fromScadaName(c, unit.id), ctrl, cell.name, Some(unit.id), ScadaDirection.FromScada, fromScadaMembers(unit)))
    yield block
    val statuses = (Interfaces.statusPoints(interfaces, ids) ++ Devices.statusPoints(devices, ids))
      .groupBy(_._1).toVector.sortBy(_._1)
    val controllers = statuses.flatMap { (ctrl, points) =>
      cells.find(c => c.units.exists(u => ControllerLayout.of(c, u) == ctrl)).map { cell =>
        ScadaBlock(controllerName(ident(ctrl, ids)), ctrl, cell.name, None, ScadaDirection.ToScada,
          points.map((_, block, status) => ScadaMember(s"${block}_$status", ScadaType.Bool,
            ScadaSource.InterfaceStatus(block, status))))
      }
    }
    (pairs ++ controllers).filter(_.members.nonEmpty)
