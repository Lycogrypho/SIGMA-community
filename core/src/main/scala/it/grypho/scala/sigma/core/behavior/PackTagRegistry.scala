package it.grypho.scala.sigma.core.behavior

/** Which of the three PackTags structures a member belongs to. */
enum PackTagGroup:
  /** Written by the line controller or MES: mode and state requests. */
  case Command

  /** Read by them: what the machine is doing now. */
  case Status

  /** Read by them: diagnostics, counters and accumulated times. All optional. */
  case Admin

/** The neutral PLC type of a PackTag member.
  *
  * Neutral because each backend spells it differently — `DINT`/`DInt`/`DINT`,
  * `REAL`/`Real`/`REAL`, `BOOL`/`Bool`/`BOOL`. The registry holds the decision;
  * the dialect mapping belongs to each generator, in the same shape as the
  * existing `stType` / `tiaType` / `l5xType` (M42.16).
  */
enum PackTagType:
  case Bool, Int, Real, Text

/** Where a member's value comes from — or why it has none yet (M42.13).
  *
  * This is the registry's reason for existing. Every PackML `Status` and `Admin`
  * member is optional, which makes it tempting to emit nothing and still claim
  * conformance: true, and useless to an integrator. Recording the decision per
  * field makes "which members does SIGMA actually populate" a question the code
  * answers, so the emitted stub comments and the documentation render from one
  * source and cannot drift from each other.
  */
enum PackTagSource:
  /** Populated, from the named part of SIGMA's model or runtime. */
  case Derived(from: String)

  /** Declared and zeroed, with `reason` saying what is missing. The integrator
    * gets the standard shape and can see exactly what SIGMA does not fill. */
  case Stub(reason: String)

/** How many elements one dimension of an array member has (M42.16a).
  *
  * Named rather than numbered, so an extent is never a bare literal in a backend:
  * each case says which part of the model sizes it, and [[PackTagLayout]] turns
  * that into a number per cell. */
enum PackTagExtent:
  /** Distinct phase parameters across the cell's phased units. */
  case PhaseParameters
  /** Distinct equipment-module parameters across those units. */
  case EmParameters
  /** The project's unit modes. */
  case Modes
  /** Every PackML state — [[OuterStateRegistry]]'s seventeen. */
  case States
  /** A stub the model has no count for: [[PackTagLayout.UnmodelledExtent]]. */
  case Unmodelled

/** The shape of a member as a PLC declares it (M42.16a).
  *
  * PackML is not uniform here, and following the standard member by member is
  * the point: `Parameter[]` is an array of descriptors (id, name, unit, value),
  * which is what an MES reads, while the `Admin` time accumulators are plain
  * Int32 arrays (OPC 30050) and `StateCurrentTime` is two-dimensional, mode by
  * state. Typing every array as descriptors — the plan's first proposal — would
  * have been uniform and wrong for those. */
enum PackTagShape:
  case Scalar
  /** An array of the member's own `plcType`, one extent per dimension. */
  case Values(dims: Vector[PackTagExtent])
  /** An array of [[PackTagRegistry.descriptorTypeName]]. */
  case Descriptors(extent: PackTagExtent)

/** One member of a PackTags structure.
  *
  * @param group   which structure it belongs to
  * @param name    the PackML member name, emitted verbatim — never normalised,
  *                since an MES matches on it
  * @param plcType the neutral type; each backend maps it to its own spelling. For
  *                a descriptor array it is the descriptor's `Value` type
  * @param shape   scalar, or which kind of array and how it is sized
  * @param source  what supplies it, or why nothing does
  */
final case class PackTag(
    group:   PackTagGroup,
    name:    String,
    plcType: PackTagType,
    shape:   PackTagShape,
    source:  PackTagSource
):
  def isDerived: Boolean = source match
    case _: PackTagSource.Derived => true
    case _                        => false

  def isStub: Boolean = !isDerived

  /** Whether the member is a collection of any kind. */
  def array: Boolean = shape != PackTagShape.Scalar

  /** Its extents, outermost first; empty for a scalar. */
  def dims: Vector[PackTagExtent] = shape match
    case PackTagShape.Scalar          => Vector.empty
    case PackTagShape.Values(d)       => d
    case PackTagShape.Descriptors(e)  => Vector(e)

/** Sizing a cell's PackTags arrays from its model (M42.16a).
  *
  * One set of PackTags types per cell, so a backend declares `PackML_Status` once
  * and every unit's instance shares it; each extent is therefore the largest any
  * of the cell's phased units needs, and never below one, since no dialect
  * accepts an empty array. */
object PackTagLayout:

  /** The extent of an array the model has no count for. One element: the shape
    * is declared, zeroed and labelled `SIGMA:TODO` with the stub's reason, and
    * the smallest legal array says the least that is not true. */
  val UnmodelledExtent: Int = 1

  /** The counts that size a cell's arrays. */
  final case class Counts(phaseParameters: Int, emParameters: Int, modes: Int):
    def of(e: PackTagExtent): Int =
      val n = e match
        case PackTagExtent.PhaseParameters => phaseParameters
        case PackTagExtent.EmParameters    => emParameters
        case PackTagExtent.Modes           => modes
        case PackTagExtent.States          => OuterStateRegistry.all.size
        case PackTagExtent.Unmodelled      => UnmodelledExtent
      math.max(1, n)

  /** The units that carry PackTags: those with phases, which are the units every
    * backend gives a unit-level artefact to host them (M42.14). */
  def phasedUnits(cell: ProcessCell): Vector[ProcessUnit] =
    cell.units.filter(_.phases.phases.nonEmpty)

  /** One phase-parameter slot of `Status.Parameter[]` (and `Command.Parameter[]`). */
  final case class PhaseParamSlot(phase: String, param: Parameter):
    /** The descriptor's `Name`: `phase.x`, unambiguous where two phases share a name. */
    def name: String = s"$phase.${param.name}"

  /** One EM-parameter slot of `Admin.Parameter[]`. */
  final case class EmParamSlot(emPath: String, param: Parameter):
    /** The descriptor's `Name`: `emPath.x`, the name a condition writes. */
    def name: String = ParamNamespace.emKey(emPath, param.name)

  /** The unit's phase-parameter slots, one per (phase, parameter) in declaration order
    * (SIGMA F_0004 step 5, decided 2026-10-13; SIGMA DesignNotes §5.47). Slot `i` is array position
    * `i + 1` in IEC, `i` in Logix and the simulation's `…/Parameter/<i + 1>`. The one
    * definition every backend, the simulation and its OPC namespace read. */
  def phaseSlots(unit: ProcessUnit): Vector[PhaseParamSlot] = phaseSlots(unit.phases.phases)

  /** As [[phaseSlots]] over `phases`, which must be in the unit's declared order — the
    * simulation holds them reordered, started phase first, and passes the order in.
    *
    * A `Str` parameter takes no slot (SIGMA F_0014): a PackML descriptor's `Value` is REAL. A
    * `Bool` does, carried as 0 or 1. */
  def phaseSlots(phases: Vector[Phase]): Vector[PhaseParamSlot] =
    for
      ph <- phases
      p  <- ph.parameters
      if p.isNumeric
    yield PhaseParamSlot(ph.name, p)

  /** The unit's EM-parameter slots, one per `emPath.x` over the whole tree, parents first;
    * a `Str` parameter takes none, as in [[phaseSlots]]. */
  def emSlots(unit: ProcessUnit): Vector[EmParamSlot] = emSlots(unit.equipmentModules)

  def emSlots(ems: Vector[EquipmentModule]): Vector[EmParamSlot] =
    EquipmentModule.tree(ems).flatMap((path, em) => em.parameters.filter(_.isNumeric).map(EmParamSlot(path, _)))

  /** Each extent is the largest any phased unit needs: one set of types serves the cell.
    * Counted per unit, from the slot lists — not as names distinct across the cell, which
    * gave two phases' `rate` (or two EMs' `speed`) one slot. */
  def counts(cell: ProcessCell, modes: Vector[UnitMode]): Counts =
    val units = phasedUnits(cell)
    Counts(
      phaseParameters = units.map(phaseSlots(_).size).maxOption.getOrElse(0),
      emParameters    = units.map(emSlots(_).size).maxOption.getOrElse(0),
      modes           = modes.size
    )

/** The single definition of SIGMA's PackTags surface (M42.13).
  *
  * The third registry of its kind, after [[OuterStateRegistry]] and
  * [[CommandRegistry]], and deliberately modelled on them rather than on
  * `CmFieldRegistry`: that one holds only user-settable numeric fields, excludes
  * string members by design so each backend hand-writes them, carries no
  * per-dialect type names, and the Logix backend bypasses it entirely. A
  * registry two of three consumers follow is a proposal, not a pattern.
  *
  * === Provenance, which differs by structure ===
  * The `Status` and `Admin` member lists are **verified** against the OPC
  * Foundation's published companion specification (OPC 30050) — free, unlike
  * ISA-TR88.00.02. Two absences there are deliberate: there is no
  * `EquipmentInterlock`, and no `StateCurrent` variable, because the current
  * state *is* the state machine's.
  *
  * `Command` is **corroborated, not verified**: the OPC UA rendering models
  * commands as methods rather than a tag structure, so there is no free
  * normative source for this one. Its members and the `CntrlCmd` encoding on
  * [[CommandRegistry]] agree across independent vendor libraries, which is
  * weaker evidence and is marked as such wherever it is relied on.
  */
object PackTagRegistry:

  import PackTagGroup.*
  import PackTagType.*
  import PackTagSource.*
  import PackTagExtent.*

  private val scalar = PackTagShape.Scalar
  private def values(dims: PackTagExtent*) = PackTagShape.Values(dims.toVector)
  private def descriptors(e: PackTagExtent) = PackTagShape.Descriptors(e)

  private def derived(g: PackTagGroup, n: String, t: PackTagType, from: String, shape: PackTagShape = scalar) =
    PackTag(g, n, t, shape, Derived(from))

  private def stub(g: PackTagGroup, n: String, t: PackTagType, reason: String, shape: PackTagShape = scalar) =
    PackTag(g, n, t, shape, Stub(reason))

  /** The PackML descriptor every descriptor array is made of: id, name, unit and
    * value (OPC 30050's `PackMLDescriptorDataType`). One definition; each backend
    * declares it from this list. */
  val descriptorTypeName: String = "PackML_Descriptor"
  val descriptor: Vector[(String, PackTagType)] =
    Vector("ID" -> Int, "Name" -> Text, "Unit" -> Text, "Value" -> Real)

  /** The PLC type name of a structure — declared once per cell. */
  def typeName(group: PackTagGroup): String = s"PackML_$group"

  /** The per-unit instance of a structure, given the backend's identifier for
    * the unit: `U_01_Status`. */
  def instanceName(unitIdent: String, group: PackTagGroup): String = s"${unitIdent}_$group"

  /** The tag a simulation publishes a member under (M42.17):
    * `packml/<Group>/<Member>`, an array element `…/<i>` or `…/<i>/<j>` — 1-based
    * positions among the declared modes and in [[OuterStateRegistry.all]]. One
    * definition, read by the runtime that answers it and by the OPC namespace that
    * binds a node to it. */
  val runtimeTagPrefix: String = "packml/"
  def runtimeTag(group: PackTagGroup, member: String, index: Int*): String =
    (s"$runtimeTagPrefix$group/$member" +: index.map(_.toString)).mkString("/")

  /** The reserved condition names (M42.16b, decided 2026-09-24): a
    * condition with one of these names in a unit's catalog drives the paired
    * `Status` member. Authoring is just naming a condition; `Validate` reports a
    * near-miss, which is what makes a magic name tolerable. */
  val reservedConditions: Vector[(String, String)] = Vector(
    "equipmentBlocked"    -> "EquipmentBlocked",
    "equipmentStarved"    -> "EquipmentStarved",
    "materialInterlocked" -> "MaterialInterlocked"
  )

  /** What the line controller writes. */
  val command: Vector[PackTag] = Vector(
    derived(Command, "UnitMode",              Int,  "the requested UnitMode.number; only a declared mode is taken"),
    derived(Command, "UnitModeChangeRequest", Bool, "latches Command.UnitMode, put in force where UnitMode.acceptsChangeIn allows; cleared once read"),
    stub   (Command, "MachSpeed",             Real, "no machine-speed concept in the model; CM_MFD is a channel pair"),
    stub   (Command, "MaterialInterlock",     Int,  "a bitmask of upstream material interlocks written by the line; SIGMA models the unit's own rollup only, as Status.MaterialInterlocked"),
    derived(Command, "CntrlCmd",              Int,  "CommandRegistry.cntrlCmd"),
    derived(Command, "CmdChangeRequest",      Bool, "hands CntrlCmd to the active phase for one scan; cleared once read"),
    stub   (Command, "RemoteInterface",       Int,  "SIGMA models no peer machines", values(Unmodelled)),
    derived(Command, "Parameter",             Real, "Phase.parameters, one per phase and name (phase.x) — a Value the line changed is taken into that phase's retained variable at the next command, when within range (SIGMA F_0045)", descriptors(PhaseParameters))
  )

  /** What the machine reports. */
  val status: Vector[PackTag] = Vector(
    derived(Status, "UnitModeCurrent",         Int,  "the mode in force, by UnitMode.number"),
    derived(Status, "UnitModeRequested",       Int,  "the last declared mode taken from Command.UnitMode"),
    derived(Status, "UnitSupportedModes",      Int,  "SigmaProject.modes, bit n per mode number n (provisional encoding)"),
    derived(Status, "UnitModeChangeInProcess", Bool, "true from a mode request until the mode is in force"),
    derived(Status, "StateRequested",          Int,  "where CommandRegistry's arc for the last command leads"),
    derived(Status, "StateChangeInProcess",    Bool, "true while the machine is in a transitional state"),
    stub   (Status, "MachSpeed",               Real, "no machine-speed concept in the model"),
    stub   (Status, "CurMachSpeed",            Real, "no machine-speed concept in the model"),
    derived(Status, "EquipmentBlocked",        Bool, "the unit's reserved condition 'equipmentBlocked'; FALSE when it has none"),
    derived(Status, "EquipmentStarved",        Bool, "the unit's reserved condition 'equipmentStarved'; FALSE when it has none"),
    derived(Status, "MaterialInterlocked",     Bool, "the unit's reserved condition 'materialInterlocked'; FALSE when it has none"),
    stub   (Status, "MaterialInterlock",       Int,  "one bit per individual material interlock; SIGMA models only the rollup, MaterialInterlocked", values(Unmodelled)),
    derived(Status, "Parameter",               Real, "Phase.parameters, one per phase and name (phase.x) — Value is that phase's retained variable", descriptors(PhaseParameters)),
    stub   (Status, "RemoteParameter",         Real, "SIGMA models no peer machines", descriptors(Unmodelled)),
    stub   (Status, "Product",                 Int,  "no product, recipe or batch concept exists in the model", values(Unmodelled))
  )

  /** Diagnostics and accumulated time. Every member optional in the standard,
    * which is exactly why each one's [[PackTagSource]] is recorded. */
  val admin: Vector[PackTag] = Vector(
    derived(Admin, "Parameter",           Real, "EquipmentModule.parameters, one per emPath.x — Value is that module's retained variable", descriptors(EmParameters)),
    stub   (Admin, "Alarm",               Int,  "alarms exist per control module (CM_AI/CM_DI fault flags) but have no id, extent or unit-level rollup", values(Unmodelled)),
    stub   (Admin, "AlarmExtent",         Int,  "follows from the Alarm rollup, which is new model work"),
    stub   (Admin, "AlarmHistory",        Int,  "no alarm history is retained anywhere in the model", values(Unmodelled)),
    stub   (Admin, "AlarmHistoryExtent",  Int,  "follows from the AlarmHistory rollup"),
    stub   (Admin, "Warning",             Int,  "SIGMA has no warning concept distinct from an alarm", values(Unmodelled)),
    stub   (Admin, "WarningExtent",       Int,  "follows from the Warning rollup"),
    stub   (Admin, "StopReason",          Int,  "no reason code is modelled; runtime Refusal is never generated"),
    stub   (Admin, "StopReasonExtent",    Int,  "follows from StopReason"),
    derived(Admin, "ModeCurrentTime",     Int,  "seconds since the mode was entered, per UnitMode; zeroed on entry", values(Modes)),
    derived(Admin, "ModeCumulativeTime",  Int,  "seconds per mode since the controller started; PackML's external reset is not modelled", values(Modes)),
    derived(Admin, "StateCurrentTime",    Int,  "seconds since the state was entered, per mode; zeroed on entry", values(Modes, States)),
    derived(Admin, "StateCumulativeTime", Int,  "seconds per state per mode since the controller started; PackML's external reset is not modelled", values(Modes, States)),
    stub   (Admin, "ProdConsumedCount",   Int,  "no counter concept exists in the model", values(Unmodelled)),
    stub   (Admin, "ProdProcessedCount",  Int,  "no counter concept exists in the model", values(Unmodelled)),
    stub   (Admin, "ProdDefectiveCount",  Int,  "no counter concept exists in the model", values(Unmodelled)),
    derived(Admin, "AccTimeSinceReset",   Int,  "seconds since the last Resetting, which zeroes it as it zeroes every phase timer"),
    stub   (Admin, "MachDesignSpeed",     Real, "no machine-speed concept in the model")
  )

  /** The members of one structure, in emission order. */
  def of(group: PackTagGroup): Vector[PackTag] = group match
    case Command => command
    case Status  => status
    case Admin   => admin

  /** Every member, structure by structure. */
  val all: Vector[PackTag] = PackTagGroup.values.toVector.flatMap(of)

  /** The members SIGMA populates. */
  val derived: Vector[PackTag] = all.filter(_.isDerived)

  /** The members SIGMA declares but cannot fill, each with its reason — what an
    * integrator needs to know before relying on one. */
  val stubs: Vector[PackTag] = all.filter(_.isStub)

  /** One member by structure and PackML name. */
  def get(group: PackTagGroup, name: String): Option[PackTag] =
    of(group).find(_.name == name)
