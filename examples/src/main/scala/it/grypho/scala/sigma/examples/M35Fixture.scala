package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.dsl.*

/** The M35 reference project: everything an exporter is most likely to drop.
  *
  * `ReferenceProjectExtended.tank` — the fixture M35's plan originally named —
  * contains no `Machine` phase slot, no phase timers, no class catalog and no
  * nested condition. Those are exactly the four constructs the exit criterion is
  * supposed to exercise, so it could not have exercised them.
  *
  * Written entirely through the DSL, which is itself part of the point: until
  * M35.6 none of these four could be expressed here at all.
  */
object M35Fixture:

  private val level  = Tag("LT-01")
  private val inlet  = Tag("XV-01")
  private val outlet = Tag("XV-02")

  // ── conditions, including a nested reference expression (M35.1) ─────────────

  val catalog: ConditionCatalog = conditions(
    "levelHigh"   -> overThreshold(level, Threshold.Literal(90.0)),
    "levelLow"    -> belowThreshold(level, Threshold.Param(ParamRef("arbiter.Min level"))),
    "inletOpen"   -> status(inlet),
    "dwellOver"   -> timerOver("dwell", Threshold.Literal(5.0)),
    "heartbeat"   -> squareWave(Duration(1000L), 0.5),
    "tick"        -> periodicPulse(Duration(250L)),
    // Three levels, mixed operators, a negation — and every operand a *name*,
    // which before M35.1 would have been stored as a structural copy.
    "readyToFill" -> ((ref("levelLow") || ref("tick")) && !ref("inletOpen"))
  )

  // ── equipment, with an inner EM (M26) ──────────────────────────────────────

  val pump: EquipmentModule = equipmentModule("pump01", "Transfer pump")(
    parameters(parameter("Speed", "rpm", 0.0, 3000.0)),
    controls(aOut(Tag("SC-01"), "Pump speed")),
    states(
      state("Off")(command(cm(Tag("SC-01")), "stop", cmdLiteral(0.0))),
      state("Running")(command(cm(Tag("SC-01")), "start", cmdParam("Speed"), condRef("levelLow")))
    )
  )

  /** SIGMA F_0095 — an advanced controller keeping the level under a limit by the pump's speed, every
    * field but the kind's version (AIACE publishes version 1 only) away from its default, so the
    * export has to spell each; its parameters are the MPC's engineered ones (step 1). */
  val levelControl: ControlModule = advancedController(Tag("AC-01"), "Level controller", AcConfig(
    AcId(java.util.UUID.fromString("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57")), "mpc", "edge-1", kindVersion = 1, ts = 2.0,
    inputs  = Vector(AcInput("LT", CmRef(level), "%", range = AcRange(0.0, 100.0))),
    cvs     = Vector(AcCv("L", "%", Map("LT" -> 1.0), AcCvRole.Upper, AcRange(0.0, 100.0), learnUpper = Some(95.0))),
    outputs = Vector(AcOutput("SC", CmRef(Tag("SC-01")), "rpm", AcRange(0.0, 3000.0), 50.0, AcRange(500.0, 2500.0), 10.0)),
    parameters = Map("design" -> AcValue.Text("b"), "rho1" -> AcValue.Num(50.0))))

  val feeder: EquipmentModule = equipmentModule("arbiter", "Feed arbiter")(
    parameters(parameter("Min level", "%", 0.0, 100.0)),
    controls(
      ai(level, "Level transmitter"),
      dOut(inlet, "Inlet valve", interlock = condRef("levelHigh")),
      dOut(outlet, "Outlet valve"),
      levelControl
    ),
    // SIGMA F_0074 — the arbiter commands its pump: command flows down the hierarchy.
    states(
      state("Idle")(command(cm(inlet), "close")).commanding(device(emRef("pump01"), stateRef("Off"))),
      state("Feeding")(command(cm(inlet), "open", condRef("readyToFill")))
        .commanding(device(emRef("pump01"), stateRef("Running")))
    ),
    innerEms(pump)
  )

  // ── a phase with a Machine slot (M17) and timers (M24) ─────────────────────

  val fill: Phase = phase("fill")(
    machine("execute")(
      machineSlot(
        subStatus("Priming")(device(emRef("arbiter"), stateRef("Idle"))),
        subStatus("Filling")(device(emRef("arbiter"), stateRef("Feeding")))
      )(
        transition(condRef("readyToFill"), toSubStatus("Filling")),
        transition(condRef("dwellOver"), toOuterState("completing"))
      )
    ),
    aborting(device(emRef("arbiter"), stateRef("Idle"))),
    timers(
      timer("dwell", phaseDuration),
      timer("inState", stateDuration("execute")),
      timer("inSub", substateDuration)
    )
  )

  // SIGMA F_0077 — a phase parameter, wired into the arbiter's; the export dropped them.
  val drain: Phase = phase("drain")(
    execute(device(emRef("arbiter"), stateRef("Idle"), wire("floor" -> "Min level"))),
    aborting(device(emRef("arbiter"), stateRef("Idle"))),
    phaseParams(parameter("floor", "%", 0.0, 100.0, 5.0))
  )

  /** SIGMA F_0077 — a class-bound EM in a standalone unit, with its own tag bindings, overrides and
    * an inner binding. The export wrote it as an empty standalone EM: class and wiring gone. */
  val skid: EquipmentModule = EquipmentModule("skid01", "Mixing skid", classRef = Some("Skid"),
    tagBindings = Map("$ready" -> "ZS-01"), paramOverrides = Map("Batch" -> 2.0),
    innerBindings = Vector(emBinding("agitator", "agit01", "Agitator", tagBindings = Map("$motor" -> "M-01"))))

  val tank: ProcessUnit = processUnit("TK-01", "Formulation tank")(
    catalog,
    equipment(feeder, skid),
    phases(stateMachine)(fill, drain)
  )

  // ── a populated class catalog, and a cell that uses it (M18 / M27) ─────────

  val feederClass: EmClass = emClass("Feed arbiter")(
    parameters     = Vector(parameter("Min level", "%", 0.0, 100.0)),
    controlModules = Vector(
      cmShape(CmType.AI, "$level", "Level transmitter"),
      cmShape(CmType.DO, "$inlet", "Inlet valve")
    ),
    states = Vector(
      state("Idle")(command(cm(Tag("$inlet")), "close")),
      state("Feeding")(command(cm(Tag("$inlet")), "open"))
    )
  )

  /** SIGMA F_0077 — a class with an inner slot, so a binding has inner bindings to carry. */
  val agitatorClass: EmClass = emClass("Agitator")(
    parameters     = Vector(parameter("Speed", "rpm", 0.0, 120.0)),
    controlModules = Vector(cmShape(CmType.DO, "$motor", "Agitator motor")),
    states         = Vector(state("Off")(command(cm(Tag("$motor")), "stop")))
  )

  val skidClass: EmClass = emClass("Mixing skid")(
    parameters     = Vector(parameter("Batch", "", 1.0, 10.0)),
    controlModules = Vector(cmShape(CmType.DI, "$ready", "Skid ready")),
    innerEmSlots   = Vector(emSlot("agitator", "Agitator"))
  )

  val mixTankClass: UnitClass = unitClass(
    emSlots    = Vector(emSlot("feeder", "Feeder"), emSlot("skid", "Skid")),
    conditions = conditions("levelHigh" -> overThreshold(Tag("$level"), Threshold.Literal(90.0))),
    phases     = phases(stateMachine)(
      phase("fill")(execute(device(emRef("feeder"), stateRef("Feeding"))))
    ),
    // SIGMA F_0071 — an interface the class declares, wired by `boundMixer`.
    interfaces = Vector(classInterface("Level")(ofSlotTag("feeder", "$level")))
  )

  val classes: ClassCatalog = classCatalog(
    unitClasses = Map("MixTank" -> mixTankClass),
    emClasses   = Map("Feeder" -> feederClass, "Skid" -> skidClass, "Agitator" -> agitatorClass),
    cellClasses = Map("Line"    -> cellClass(unitSlot("mixer", "MixTank")))
  )

  /** A second unit, bound to `MixTank` — so the export has to preserve a
    * `classRef` and its bindings rather than the resolved structure. */
  val boundMixer: ProcessUnit = boundUnit("TK-02", "Mix tank", "MixTank")(
    emBinding("feeder", "mixerFeeder", "Mixer feed arbiter",
      tagBindings    = Map("$level" -> "LT-02", "$inlet" -> "XV-03"),
      paramOverrides = Map("Min level" -> 12.5)),
    // SIGMA F_0077 — a binding's own inner bindings, which the export dropped.
    emBinding("skid", "mixSkid", "Mixer skid", tagBindings = Map("$ready" -> "ZS-02"))
      .copy(innerBindings = Vector(emBinding("agitator", "mixAgit", "Mixer agitator",
        tagBindings = Map("$motor" -> "M-02"), paramOverrides = Map("Speed" -> 60.0))))
  ).on("PLC-B").wires(InterfaceBinding("Level", Vector("PLC-A"), Protocol.ModbusTcp, 500, 2,
    Initiator.Producer, WordOrder.LowFirst))

  val cell: ProcessCell = processCell("tank_cell", "Formulation Tank")(tank, boundMixer).on("PLC-A")

  // ── the envelope's other fields: controllers, interfaces, scenarios, modes (SIGMA F_0071) ──

  val controllers: Vector[Controller] = Vector(
    Controller("PLC-A", Some(PlcConfig("Siemens TIA", "10.0.0.1")), Some("PLA"),
      Connection(rack = Some(0), slot = Some(1), connectionIds = Map("PLC-B" -> 3), interfaceDbBase = Some(900))),
    Controller("PLC-B", None, Some("PLB"), Connection(connectionIds = Map("PLC-A" -> 4), modbusPort = Some(503),
      opcUaNamespaceUri = Some("urn:plant:plc-b"))))

  val tankIface: Interface = Interface("Tank", "PLC-A", Vector("PLC-B"), Protocol.PutGet, 250, 1,
    Vector(ofEm("tank_cell", "TK-01", "arbiter"), ofSignal(outlet)))

  val fillRun: Scenario = cellScenario("fillRun", "tank_cell", ticks = 4)(start("TK-01", "fill"))(
    inject(1, level, 10.0))(expect(2, "Execute", Some("Filling")), expectOn("TK-01", 3, "Execute"))

  /** The standard modes and one of the project's own, with a command guard. */
  val modes: Vector[UnitMode] = UnitMode.standard :+
    UnitMode("Cleaning", UnitMode.FirstUserDefinedNumber, Set("idle", "execute", "stopped"),
      Map("Start" -> condRef("levelLow")))

  /** SIGMA F_0077 — a device outside the project, every field away from its default. */
  val drive: DeviceInterface = DeviceInterface("Drive", "PLC-A",
    DeviceEnd("DRV", "10.0.0.9", port = Some(5020), unitId = Some(2)),
    DeviceDirection.FromDevice, Protocol.ModbusTcp, Role.Client, 500, 3, Some("alive"), WordOrder.LowFirst,
    Vector(DevicePoint("alive"), DevicePoint("speed", analog = true, at = Some("4"))))

  val project: SigmaProject = sigmaProject(
    cells    = Vector(cell),
    classes  = classes,
    platform = Some(platformConfig(plc = Some(PlcConfig("Siemens TIA", "10.0.0.1")))),
    // SIGMA F_0143 — the tank's controller's map.
    ioMap    = Some(ioMaps("PLC-A" -> ioMap(
      address(level, "%IW0.0.1"),
      address(inlet, "%QX0.0.1"),
      address(outlet, "%QX0.0.2"),
      address(Tag("SC-01"), "%QW0.0.4")
    ).copy(unchecked = Set(Tag("SC-01"))))),   // SIGMA F_0077 — the exemption the export dropped
    scenarios        = Vector(fillRun),
    modes            = modes,
    controllers      = controllers,
    interfaces       = Vector(tankIface),
    deviceInterfaces = Vector(drive),
    acas             = Vector(AcaInstance("edge-1", "Formulation edge PC"))   // SIGMA F_0095
  )
