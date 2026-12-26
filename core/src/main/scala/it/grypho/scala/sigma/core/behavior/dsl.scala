package it.grypho.scala.sigma.core.behavior

/** Hybrid-style authoring surface. Each builder is a thin, one-line layer over
  * the model types; cross-links are written as short symbolic references
  * (`condRef("…")`, `cm(tag)`, `emRef("…")`) that are typed handles resolved by
  * [[Validate]]. Heterogeneous children are expressed as distinct block types so
  * the compiler rejects an ill-formed body.
  */
object dsl:

  // --- conditions ------------------------------------------------------------

  def conditions(entries: (String, Condition)*): ConditionCatalog =
    ConditionCatalog(byName = entries.toMap, order = entries.map(_._1).toVector)

  /** Alias used by the standalone heater slice. */
  def conditionCatalog(entries: (String, Condition)*): ConditionCatalog =
    ConditionCatalog(byName = entries.toMap, order = entries.map(_._1).toVector)

  def clock(period: Duration): Condition = Condition.Clock(period)
  def status(tag: Tag): Condition = Condition.Status(tag)
  def overThreshold(tag: Tag, threshold: Threshold): Condition =
    Condition.OverThreshold(tag, threshold)
  def belowThreshold(tag: Tag, threshold: Threshold): Condition =
    Condition.BelowThreshold(tag, threshold)

  // M35.6 — the three condition kinds the DSL could not express. The model and
  // every backend have understood them since M14/M24; only the authoring surface
  // was missing, so a DSL-written project could not use them at all.
  def squareWave(period: Duration, dutyCycle: Double): Condition =
    Condition.SquareWave(period, dutyCycle)
  def periodicPulse(period: Duration): Condition = Condition.PeriodicPulse(period)
  def timerOver(timerRef: String, threshold: Threshold): Condition =
    Condition.TimerOver(timerRef, threshold)

  /** True while module `tag` latches fault `member` — `"Fault_AlmHH"` and the rest of
    * [[CmFaults.of]] (SIGMA F_0101). */
  def cmFault(tag: Tag, member: String): Condition = Condition.CmFault(tag, member)

  /** True while the unit's controller has lost interface `name` (SIGMA F_0101). */
  def commLost(name: String): Condition = Condition.CommLost(name)

  /** Another catalog entry, by name (M35.1).
    *
    * `ref`, not `condRef`: [[condRef]] builds a [[ConditionRef]], the handle used
    * by interlocks, command guards and transitions. This builds a *[[Condition]]*
    * usable as an operand of `&&` / `||` / `^` / `!`. Two different things that
    * both mean "by name", and conflating them is a type error rather than a
    * silent mistake — but the names should still not look alike. */
  def ref(name: String): Condition = Condition.Ref(name)

  /** A literal threshold value. */
  def value(v: Double): Threshold = Threshold.Literal(v)

  /** A threshold that references a named parameter (resolved by validation). */
  def param(name: String): Threshold = Threshold.Param(ParamRef(name))

  // --- references ------------------------------------------------------------

  def condRef(name: String): ConditionRef = ConditionRef(name)
  def paramRef(name: String): ParamRef = ParamRef(name)
  def cm(tag: Tag): CmRef = CmRef(tag)
  def emRef(id: String): EmRef = EmRef(id)
  def stateRef(name: String): StateRef = StateRef(name)

  // --- equipment module and its typed child blocks ---------------------------

  /** A child block of an equipment module. Using distinct block types lets the
    * body be given in any order and any subset while staying type-checked. */
  sealed trait EmElement
  final case class ParametersBlock(items: Vector[Parameter]) extends EmElement
  final case class ControlsBlock(items: Vector[ControlModule]) extends EmElement
  final case class StatesBlock(items: Vector[State]) extends EmElement
  /** Directly nested child EMs (M26). Added by M35.6 — `equipmentModule`
    * collected three block kinds and silently had no way to express the fourth,
    * so a nested EM tree could be modelled and persisted but not authored. */
  final case class InnerEmsBlock(items: Vector[EquipmentModule]) extends EmElement

  def parameters(ps: Parameter*): ParametersBlock = ParametersBlock(ps.toVector)
  def controls(cs: ControlModule*): ControlsBlock = ControlsBlock(cs.toVector)
  def states(ss: State*): StatesBlock = StatesBlock(ss.toVector)
  def innerEms(ems: EquipmentModule*): InnerEmsBlock = InnerEmsBlock(ems.toVector)

  def equipmentModule(id: String, role: String)(elements: EmElement*): EquipmentModule =
    val params = elements.collect { case ParametersBlock(p) => p }.flatten.toVector
    val ctrls  = elements.collect { case ControlsBlock(c) => c }.flatten.toVector
    val sts    = elements.collect { case StatesBlock(s) => s }.flatten.toVector
    val inner  = elements.collect { case InnerEmsBlock(e) => e }.flatten.toVector
    EquipmentModule(id, role, params, ctrls, sts, inner)

  def parameter(name: String, unit: String, min: Double, max: Double): Parameter =
    Parameter(name, unit, min, max)

  /** A parameter with an authored starting value (SIGMA F_0004): `parameter("setpoint", "degC", 20, 90, 65)`. */
  def parameter(name: String, unit: String, min: Double, max: Double, initial: Double): Parameter =
    Parameter(name, unit, min, max, Some(initial))

  /** A `Bool` parameter (SIGMA F_0014), its range 0..1: `boolParameter("heat")`. Overloads rather
    * than a default, which `export` would strip. */
  def boolParameter(name: String): Parameter = Parameter(name, "", 0.0, 1.0, kind = ParameterKind.Bool)

  /** A `Bool` parameter with its start: `boolParameter("heat", true)`. */
  def boolParameter(name: String, initial: Boolean): Parameter =
    Parameter(name, "", 0.0, 1.0, Some(if initial then 1.0 else 0.0), ParameterKind.Bool)

  /** A `Str` parameter (SIGMA F_0014): `textParameter("recipe")`. */
  def textParameter(name: String): Parameter = Parameter(name, "", 0.0, 0.0, kind = ParameterKind.Str)

  /** A `Str` parameter with its start: `textParameter("recipe", "Lager")`. */
  def textParameter(name: String, initial: String): Parameter =
    Parameter(name, "", 0.0, 0.0, kind = ParameterKind.Str, initialText = Some(initial))

  // --- control modules (the library of CM types) -----------------------------

  def ai(tag: Tag, description: String, interlock: ConditionRef = ConditionRef.AlwaysTrue): ControlModule =
    PrimitiveCM(CmType.AI, tag, description, interlock)

  def dIn(tag: Tag, description: String, interlock: ConditionRef = ConditionRef.AlwaysTrue): ControlModule =
    PrimitiveCM(CmType.DI, tag, description, interlock)

  def aOut(tag: Tag, description: String, interlock: ConditionRef = ConditionRef.AlwaysTrue): ControlModule =
    PrimitiveCM(CmType.AO, tag, description, interlock)

  def dOut(tag: Tag, description: String, interlock: ConditionRef = ConditionRef.AlwaysTrue): ControlModule =
    PrimitiveCM(CmType.DO, tag, description, interlock)

  // SIGMA F_0010 — the accumulators, each with the reference its input is wired from.

  /** An operating-hours meter, counting while its EM is in state `trigger`. */
  def runHour(tag: Tag, description: String, trigger: String): ControlModule =
    PrimitiveCM(CmType.RunHour, tag, description, configText = Map("Config_TriggerState" -> trigger))

  /** A totalizer integrating the rate analog input `source` reads. */
  def totalizer(tag: Tag, description: String, source: Tag): ControlModule =
    PrimitiveCM(CmType.Totalizer, tag, description, configText = Map("Config_SourceTag" -> source.value))

  /** A counter of the rising edges of digital module `source`. */
  def counter(tag: Tag, description: String, source: Tag): ControlModule =
    PrimitiveCM(CmType.Counter, tag, description, configText = Map("Config_SourceTag" -> source.value))

  /** An advanced controller (SIGMA F_0095): `config` names what it reads, controls and drives, its
    * AIACE kind and the ACA that runs it. Its identity is `config`'s, written once and kept — a
    * builder making a new one on each evaluation would lose the controller's learned state. */
  def advancedController(tag: Tag, description: String, config: AcConfig): ControlModule =
    PrimitiveCM(CmType.AC, tag, description, ac = Some(config))

  def cmV2S(openCmd: Tag, closedFb: Tag, description: String = ""): CM_V2S =
    CM_V2S(openCmd, closedFb, description)

  def cmCV(positionCmd: Tag, positionFb: Tag, description: String = ""): CM_CV =
    CM_CV(positionCmd, positionFb, description)

  def cmM2S(runCmd: Tag, runFb: Tag, description: String = ""): CM_M2S =
    CM_M2S(runCmd, runFb, description)

  def cmMFD(speedCmd: Tag, speedFb: Tag, description: String = ""): CM_MFD =
    CM_MFD(speedCmd, speedFb, description)

  // --- states and commands ---------------------------------------------------

  def state(name: String)(commands: Command*): State = State(name, commands.toVector)

  /** SIGMA F_0074 — the states this EM state puts its direct children in, a child by its id and
    * `wire` mapping this EM's parameters to the child's:
    * `state("run")(…).commanding(device(emRef("EM-IN"), stateRef("heating")))`. */
  extension (s: State) def commanding(children: DeviceStatus*): State = s.copy(children = s.children ++ children)

  def command(target: CmRef, action: String, value: CommandValue, guards: ConditionRef*): Command =
    Command(target, action, Some(value), guards.toVector)

  def command(target: CmRef, action: String, guards: ConditionRef*): Command =
    Command(target, action, None, guards.toVector)

  def cmdParam(name: String): CommandValue = CommandValue.Param(ParamRef(name))
  def cmdLiteral(v: Double): CommandValue  = CommandValue.Literal(v)

  /** SIGMA F_0096 — an AO handed to output `output` of the `CM_AC` `controller`, beside it in the EM,
    * taking `otherwise` while the controller is inactive: `cmdAc(cm("AC-01"), "flow", 0.0)`. */
  def cmdAc(controller: CmRef, output: String, otherwise: Double): CommandValue =
    CommandValue.Ac(controller.tag, output, CommandValue.Literal(otherwise))

  /** SIGMA F_0096 — as above, taking the EM's `Real` parameter named `otherwiseParam` while the
    * controller is inactive: `cmdAc(cm("AC-01"), "flow", "fallback")`. */
  def cmdAc(controller: CmRef, output: String, otherwiseParam: String): CommandValue =
    CommandValue.Ac(controller.tag, output, CommandValue.Param(ParamRef(otherwiseParam)))

  // --- phases ----------------------------------------------------------------

  val stateMachine: PhaseModelKind = PhaseModelKind.StateMachine
  val petriNet: PhaseModelKind = PhaseModelKind.PetriNet

  /** Device assignments for one outer state inside a phase (M42.9).
    *
    * One type carrying its state's key, not one case class per state. There were
    * seven; seventeen would have made the DSL the largest remaining copy of a
    * list the registry already holds — and M35 recorded what that costs, having
    * found the DSL eighteen milestones behind the model. A state added to
    * `OuterStateRegistry` now needs one builder function here and nothing else. */
  final case class PhaseBlock(state: String, devices: Vector[DeviceStatus]) extends PhaseElement

  private def block(key: String)(devices: DeviceStatus*): PhaseBlock =
    PhaseBlock(key, devices.toVector)

  def execute(devices: DeviceStatus*): PhaseBlock      = block("execute")(devices*)
  def aborting(devices: DeviceStatus*): PhaseBlock     = block("aborting")(devices*)
  def resetting(devices: DeviceStatus*): PhaseBlock    = block("resetting")(devices*)
  def starting(devices: DeviceStatus*): PhaseBlock     = block("starting")(devices*)
  def completing(devices: DeviceStatus*): PhaseBlock   = block("completing")(devices*)
  def holding(devices: DeviceStatus*): PhaseBlock      = block("holding")(devices*)
  def held(devices: DeviceStatus*): PhaseBlock         = block("held")(devices*)
  // The ten PackML states a phase could not author before M42.2. `stopped`,
  // `idle`, `complete` and `aborted` are the ones that matter most: they are
  // where a plant rests, and until now it rested on whatever the previous state
  // happened to have commanded.
  def clearing(devices: DeviceStatus*): PhaseBlock     = block("clearing")(devices*)
  def stopped(devices: DeviceStatus*): PhaseBlock      = block("stopped")(devices*)
  def idle(devices: DeviceStatus*): PhaseBlock         = block("idle")(devices*)
  def suspended(devices: DeviceStatus*): PhaseBlock    = block("suspended")(devices*)
  def stopping(devices: DeviceStatus*): PhaseBlock     = block("stopping")(devices*)
  def aborted(devices: DeviceStatus*): PhaseBlock      = block("aborted")(devices*)
  def unholding(devices: DeviceStatus*): PhaseBlock    = block("unholding")(devices*)
  def suspending(devices: DeviceStatus*): PhaseBlock   = block("suspending")(devices*)
  def unsuspending(devices: DeviceStatus*): PhaseBlock = block("unsuspending")(devices*)
  def complete(devices: DeviceStatus*): PhaseBlock     = block("complete")(devices*)
  /** An EM commanded into a state, optionally wiring phase parameters into that
    * EM's own (M37): `device(emRef("EM-01"), stateRef("on"), wire("charge" -> "setpoint"))`. */
  def device(device: EmRef, status: StateRef, params: Map[String, String] = Map.empty): DeviceStatus =
    DeviceStatus(device, status, params)

  /** Phase parameter name → EM parameter name, for [[device]]. Named `wire`
    * rather than `params` so a reader can tell at the call site which end is
    * which without checking the signature. */
  def wire(pairs: (String, String)*): Map[String, String] = pairs.toMap

  /** A `Machine` slot bound to one outer state, and the timers a phase owns.
    *
    * Both are [[PhaseElement]]s rather than extra parameter lists on [[phase]],
    * so a phase body stays "any subset, any order" — the property the seven
    * device blocks already had and the reason they were modelled as blocks.
    *
    * Added by M35.6. Until then `machineSlot` was an **orphan**: it built a
    * `PhaseSlot.Machine` that no builder accepted, because `phase` took only
    * `PhaseBlock`s and collected them into `Flat` slots. Every M17 inner state
    * machine was therefore unreachable from the DSL — the authoring surface
    * could not express a feature the model, runtime and all four backends had
    * supported for eighteen milestones. */
  sealed trait PhaseElement
  final case class MachineSlotBlock(outerState: String, slot: PhaseSlot.Machine) extends PhaseElement
  final case class TimersBlock(items: Vector[PhaseTimer]) extends PhaseElement
  /** The phase's own parameters (M37), a block like the others so a phase body
    * stays "any subset, any order". */
  final case class PhaseParamsBlock(items: Vector[Parameter]) extends PhaseElement

  /** Bind a machine slot to an outer state: `machine("execute")(machineSlot(…)(…))`. */
  def machine(outerState: String)(slot: PhaseSlot.Machine): MachineSlotBlock =
    MachineSlotBlock(outerState, slot)

  def timers(ts: PhaseTimer*): TimersBlock = TimersBlock(ts.toVector)

  /** Parameters the operator sets when the phase runs (M37):
    * `phaseParams(parameter("charge", "kg", 0, 500))`. */
  def phaseParams(ps: Parameter*): PhaseParamsBlock = PhaseParamsBlock(ps.toVector)
  def timer(name: String, kind: TimerKind): PhaseTimer = PhaseTimer(name, kind)
  val phaseDuration: TimerKind    = TimerKind.PhaseDuration
  val substateDuration: TimerKind = TimerKind.SubstateDuration
  def stateDuration(key: String): TimerKind = TimerKind.StateDuration(key)

  def phase(name: String)(blocks: PhaseElement*): Phase =
    val machines = blocks.collect { case m: MachineSlotBlock => m.outerState -> m.slot }.toMap
    val flats    = blocks.collect { case b: PhaseBlock => b }
      .groupMapReduce(_.state)(_.devices)(_ ++ _)
      .view.mapValues(PhaseSlot.Flat(_)).toMap
    // A machine slot wins over a flat one for the same outer state: writing both
    // is a mistake, and silently merging them would produce a slot that is
    // neither of the two things the author wrote.
    Phase(
      name,
      slotsByState = (flats ++ machines).filterNot((_, s) => Phase.isEmpty(s)),
      timers       = blocks.collect { case TimersBlock(ts) => ts }.flatten.toVector,
      parameters   = blocks.collect { case PhaseParamsBlock(ps) => ps }.flatten.toVector
    )

  // inner machine DSL (M17)
  def subStatus(name: String)(devices: DeviceStatus*): SubStatus =
    SubStatus(name, devices.toVector)
  def machineSlot(subStatuses: SubStatus*)(transitions: Transition*): PhaseSlot.Machine =
    PhaseSlot.Machine(subStatuses.toVector, transitions.toVector)
  def transition(cond: ConditionRef, target: TransitionTarget): Transition =
    Transition(cond, target)
  def toSubStatus(name: String): TransitionTarget = TransitionTarget.ToSubStatus(name)
  def toOuterState(key: String): TransitionTarget = TransitionTarget.ToOuterState(key)

  def phases(kind: PhaseModelKind)(ps: Phase*): Phases = Phases(kind, ps.toVector)

  // --- I/O map -----------------------------------------------------------------

  // --- scenarios (M38.6) -------------------------------------------------------

  /** A repeatable simulation run with expected results:
    * `scenario("charge", "cell1", "U-01", "Fill", ticks = 5)(inject(1, tt, 80.0))(expect(2, "Execute"))` */
  def scenario(name: String, cell: String, unit: String, phase: String, ticks: Int = 10)(
      injections: ScenarioInjection*
  )(
      expectations: ScenarioExpectation*
  ): Scenario =
    Scenario.single(name, cell, unit, phase, ticks, injections.toVector, expectations.toVector)

  /** A scenario over several units of a cell (SIGMA F_0047):
    * `cellScenario("both", "cell1", ticks = 5)(start("U-01", "Fill"), start("U-02", "Mix"))()(
    *   expectOn("U-02", 2, "Execute"))` */
  def cellScenario(name: String, cell: String, ticks: Int = 10)(starts: ScenarioStart*)(
      injections: ScenarioInjection*
  )(
      expectations: ScenarioExpectation*
  ): Scenario =
    Scenario(name, cell, starts.toVector, ticks, injections.toVector, expectations.toVector)

  def start(unit: String, phase: String): ScenarioStart = ScenarioStart(unit, phase)

  def inject(tick: Int, tag: Tag, value: Double): ScenarioInjection =
    ScenarioInjection(tick, tag, value)

  def expect(tick: Int, outerState: String, subStatus: Option[String] = None): ScenarioExpectation =
    ScenarioExpectation(tick, outerState, subStatus)

  /** An expectation on one unit of a multi-unit scenario (SIGMA F_0047). */
  def expectOn(unit: String, tick: Int, outerState: String, subStatus: Option[String] = None): ScenarioExpectation =
    ScenarioExpectation(tick, outerState, subStatus, Some(unit))

  /** Build an [[IoMap]] from tag/address pairs. Use [[address]] to construct
    * each pair: `ioMap(address(tt, "%IW0.0.1"), address(ht, "%QX0.0.1"))`.
    *
    * Named `ioMap` rather than `binding` since M36.1, matching the type — the old
    * name collided with [[EmBinding]], which means something else entirely. */
  def ioMap(entries: (Tag, IOAddress)*): IoMap = IoMap(entries.toMap)

  /** Build a project's [[IoMaps]]: one [[ioMap]] per controller, named as the controller is,
    * or as its cell when the cell names none (SIGMA F_0143):
    * `ioMaps("PLC1" -> ioMap(address(tt, "%IW64")))`. */
  def ioMaps(maps: (String, IoMap)*): IoMaps = IoMaps(maps.toMap)

  /** Pair a tag with its hardware I/O address string. */
  def address(tag: Tag, addr: String): (Tag, IOAddress) = tag -> IOAddress(addr)

  // --- structure -------------------------------------------------------------

  def equipment(ems: EquipmentModule*): Vector[EquipmentModule] = ems.toVector

  def processUnit(id: String, role: String)(
      conditions: ConditionCatalog,
      equipment: Vector[EquipmentModule],
      phases: Phases
  ): ProcessUnit =
    ProcessUnit(id, role, conditions, equipment, phases)

  def processCell(name: String, role: String)(units: ProcessUnit*): ProcessCell =
    ProcessCell(name, role, units.toVector)

  /** `cell` running on controller `name` (SIGMA F_0048): `processCell(…)(…).on("PLC-1")`. */
  extension (cell: ProcessCell) def on(controller: String): ProcessCell = cell.copy(controller = Some(controller))

  /** `unit` running on controller `name` rather than its cell's (SIGMA F_0048). */
  extension (unit: ProcessUnit) def on(controller: String): ProcessUnit = unit.copy(controller = Some(controller))

  /** A class-bound `unit` wiring its class's interfaces (SIGMA F_0062):
    * `boundUnit(…)(…).wires(InterfaceBinding("Level", Vector("PLC-2")))`. */
  extension (unit: ProcessUnit) def wires(bindings: InterfaceBinding*): ProcessUnit =
    unit.copy(interfaceBindings = bindings.toVector)

  // --- interfaces (SIGMA F_0056, SIGMA F_0062) ---------------------------------------------

  /** An interface a unit class declares: `classInterface("Level")(ofSlotTag("tank", "$high"))`. */
  def classInterface(name: String)(members: ClassMember*): ClassInterface = ClassInterface(name, members.toVector)

  /** The whole unit, as a class interface's member. */
  val wholeUnit: ClassMember = ClassMember.WholeUnit
  /** An EM slot by path (`tank/valve`) and everything beneath it. */
  def ofSlot(path: String): ClassMember = ClassMember.OfSlot(path)
  /** One control module of the slot at `path`, by its slot tag. */
  def ofSlotTag(path: String, slotTag: String): ClassMember = ClassMember.OfSlotTag(path, slotTag)

  /** An interface's members: a whole unit, a module and everything beneath it, or one signal. */
  def ofUnit(cell: String, unit: String): MemberSelection = MemberSelection.OfUnit(cell, unit)
  def ofEm(cell: String, unit: String, em: String): MemberSelection = MemberSelection.OfEm(cell, unit, em)
  def ofSignal(tag: Tag): MemberSelection = MemberSelection.OfSignal(tag)

  /** A cell instantiated from a [[CellClass]] (M27): `classRef` is provenance for
    * the HMI and carries no structural-resolution semantics. */
  def boundCell(name: String, role: String, classRef: String)(units: ProcessUnit*): ProcessCell =
    ProcessCell(name, role, units.toVector, classRef = Some(classRef))

  // --- class / instance model (M18 / M26 / M27) --------------------------------
  //
  // M35.6 — none of this had a builder. The class model has been the recommended
  // way to model a plant since M18, and it was expressible in JSON, in XML and in
  // the HMI, but not in the DSL: a DSL author could only write standalone units.

  /** A class-bound unit: structure comes from `classRef`, this record carries the
    * per-instance bindings. The counterpart of [[processUnit]], which builds the
    * standalone kind. */
  def boundUnit(id: String, role: String, classRef: String)(bindings: EmBinding*): ProcessUnit =
    ProcessUnit(
      id, role,
      conditions       = ConditionCatalog(Map.empty),
      equipmentModules = Vector.empty,
      phases           = Phases(PhaseModelKind.StateMachine, Vector.empty),
      classRef         = Some(classRef),
      emBindings       = bindings.toVector
    )

  def emBinding(
      slotName: String,
      instanceId: String,
      instanceRole: String,
      tagBindings: Map[String, String] = Map.empty,
      paramOverrides: Map[String, Double] = Map.empty
  ): EmBinding = EmBinding(slotName, instanceId, instanceRole, tagBindings, paramOverrides)

  def emSlot(slotName: String, emClassName: String): EmSlot = EmSlot(slotName, emClassName)
  def unitSlot(slotName: String, unitClassName: String): UnitSlot = UnitSlot(slotName, unitClassName)

  /** A control-module *shape*: a CM type plus the `$`-prefixed slot tag that an
    * [[EmBinding]] resolves to a physical [[Tag]] per instance. */
  def cmShape(
      cmType: CmType,
      slotTag: String,
      description: String = "",
      interlock: ConditionRef = ConditionRef.AlwaysTrue
  ): CmShape = CmShape(cmType, slotTag, description, interlock)

  def emClass(defaultRole: String)(
      parameters: Vector[Parameter] = Vector.empty,
      controlModules: Vector[CmShape] = Vector.empty,
      states: Vector[State] = Vector.empty,
      innerEmSlots: Vector[EmSlot] = Vector.empty
  ): EmClass = EmClass(defaultRole, parameters, controlModules, states, innerEmSlots)

  def unitClass(
      emSlots: Vector[EmSlot] = Vector.empty,
      conditions: ConditionCatalog = ConditionCatalog(Map.empty),
      phases: Phases = Phases(PhaseModelKind.StateMachine, Vector.empty),
      interfaces: Vector[ClassInterface] = Vector.empty
  ): UnitClass = UnitClass(emSlots, conditions, phases, interfaces)

  def cellClass(slots: UnitSlot*): CellClass = CellClass(slots.toVector)

  def classCatalog(
      unitClasses: Map[String, UnitClass] = Map.empty,
      emClasses: Map[String, EmClass] = Map.empty,
      cellClasses: Map[String, CellClass] = Map.empty
  ): ClassCatalog = ClassCatalog(unitClasses, emClasses, cellClasses)
