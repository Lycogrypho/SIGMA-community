package it.grypho.scala.sigma.hmifrontend

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import org.scalajs.dom

/** Shared fixture and mount helper for the frontend render tests (SIGMA §2.13b.3).
  *
  * The fixture is deliberately one project rich enough to drive *every* view, so
  * the ten smoke tests do not each invent their own shape and drift apart: two
  * cells, a plain unit and a class-bound one, an EM with inner EMs, a phase with
  * both a `Flat` and a `Machine` slot, timers, conditions, and a populated class
  * catalog with unit / EM / cell classes.
  */
object TestFixture:

  // ── control modules ─────────────────────────────────────────────────────────

  val levelSensor: CmNode = CmNode(
    kind = "AI", tags = Vector("LT-01"), description = "Level transmitter",
    configSchema = Vector(
      CmFieldSchemaNode("Config_H", "REAL", 80.0, 85.0),
      CmFieldSchemaNode("Config_L", "REAL", 20.0, 20.0)
    ),
    commandable = false   // an input, as the server sends it (SIGMA F_0010)
  )

  val inletValve: CmNode = CmNode(
    kind = "DO", tags = Vector("XV-01"), description = "Inlet valve"
  )

  // ── equipment modules ───────────────────────────────────────────────────────

  val innerPump: EmNode = EmNode(
    id = "pump01", role = "Transfer pump",
    parameters = Vector(ParameterNode("speed", "rpm", 0.0, 3000.0)),
    states     = Vector(StateNode("Off"), StateNode("Running",
                   Vector(CommandNode("XV-01", "Open", Some("literal"), None, Some(1.0))))),
    cms        = Vector(inletValve)
  )

  val arbiter: EmNode = EmNode(
    id = "arbiter", role = "Feed arbiter",
    parameters = Vector(ParameterNode("setpoint", "degC", 0.0, 120.0)),
    states     = Vector(StateNode("Idle"), StateNode("Feeding")),
    cms        = Vector(levelSensor, inletValve),
    innerEms   = Vector(innerPump)
  )

  // ── conditions and phases ───────────────────────────────────────────────────

  val conditions: Vector[ConditionNode] = Vector(
    ConditionNode("levelHigh", 1, "OverThreshold", tagField = Some("LT-01"), thresholdLiteral = Some(90.0)),
    ConditionNode("tick",      2, "Clock",         periodMs = Some(1000L)),
    ConditionNode("dwellOver", 3, "TimerOver",     timerRef = Some("dwell"), thresholdLiteral = Some(5.0))
  )

  /** `execute` is a Machine slot (drives the M23 matrix and transitions);
    * `held` is a Flat slot (drives the device-status list). Both are needed:
    * the two render through entirely different branches of PhaseMatrix. */
  val fillPhase: PhaseNode = PhaseNode(
    name = "Fill",
    slots = Map(
      "execute" -> PhaseSlotNode(
        kind        = "Machine",
        statuses    = Vector.empty,
        subStatuses = Vector(
          SubStatusNode("Priming", Vector(DeviceStatusNode("arbiter", "Idle"))),
          SubStatusNode("Filling", Vector(DeviceStatusNode("arbiter", "Feeding"),
                                          DeviceStatusNode("arbiter/pump01", "Running")))
        ),
        transitions = Vector(
          TransitionNode("levelHigh", "SubStatus", "Filling"),
          TransitionNode("dwellOver", "OuterState", "completing")
        )
      ),
      "held" -> PhaseSlotNode(
        kind        = "Flat",
        statuses    = Vector(DeviceStatusNode("arbiter", "Idle")),
        subStatuses = Vector.empty,
        transitions = Vector.empty
      )
    ),
    timers = Vector(PhaseTimerNode("dwell", "PhaseDuration"))
  )

  val drainPhase: PhaseNode = PhaseNode(
    name  = "Drain",
    slots = Map("execute" -> PhaseSlotNode("Flat", Vector(DeviceStatusNode("arbiter", "Idle")),
                                           Vector.empty, Vector.empty))
  )

  // ── units and cells ─────────────────────────────────────────────────────────

  val plainUnit: UnitNode = UnitNode(
    id = "U-01", role = "Mix tank",
    conditions = conditions,
    ems        = Vector(arbiter),
    phases     = Vector(fillPhase, drainPhase),
    // As the server fills them: cell1 runs on its own implicit controller (SIGMA F_0048).
    runsOn     = "cell1",
    nodePath   = "cell1/cell1/U-01"
  )

  /** A class-bound unit. Since `baa41b0` there is no separate view for one:
    * `UnitDetail` renders it too, routing the structural edits to the class and
    * keeping the bindings and overrides here (1.24f2). */
  val boundUnit: UnitNode = UnitNode(
    id = "U-02", role = "Mix tank (from class)",
    conditions = Vector.empty,
    ems        = Vector.empty,
    phases     = Vector.empty,
    classRef   = Some("MixTank"),
    emBindings = Vector(EmBindingNode(
      slotName       = "feeder",
      instanceId     = "arbiter",
      instanceRole   = "Feed arbiter",
      tagBindings    = Map("$level" -> "LT-01"),
      paramOverrides = Map("setpoint" -> 75.0)
    )),
    runsOn     = "cell1",
    nodePath   = "cell1/cell1/U-02"
  )

  val mixTankClass: UnitClassNode = UnitClassNode(
    name       = "MixTank",
    emSlots    = Vector(EmSlotNode("feeder", "Feeder")),
    conditions = conditions,
    phases     = Vector(fillPhase)
  )

  val lineClass: CellClassNode =
    CellClassNode("Line", Vector(UnitSlotNode("mixer", "MixTank")))

  /** Two EM classes with deliberately different shapes: `Feeder` is populated as
    * `promoteToClass` would leave it, `Agitator` is the empty shell the navigator's
    * "+" produces. Both states are real and the views must handle each (M30.2). */
  val feederClass: EmClassNode = EmClassNode(
    name           = "Feeder",
    defaultRole    = "Feed arbiter",
    parameters     = Vector(ParameterNode("setpoint", "degC", 0.0, 120.0)),
    controlModules = Vector(
      CmShapeNode("AI", "$level", "Level transmitter"),
      CmShapeNode("DO", "$inlet", "Inlet valve")
    ),
    states = Vector(
      StateNode("Idle"),
      StateNode("Feeding", Vector(CommandNode("$inlet", "Open", Some("literal"), None, Some(1.0))))
    )
  )

  val agitatorClass: EmClassNode = EmClassNode(name = "Agitator", defaultRole = "Agitator")

  val catalog: ClassCatalogNode = ClassCatalogNode(
    unitClasses   = Vector(mixTankClass),
    emClasses     = Vector(feederClass, agitatorClass),
    cellClasses   = Vector(lineClass)
  )

  val hierarchy: HierarchyResponse = HierarchyResponse(
    cells = Vector(
      CellNode("cell1", "Primary cell", Vector(plainUnit, boundUnit)),
      CellNode("cell2", "Secondary cell", Vector.empty)
    ),
    classes = catalog
  )

  /** SIGMA F_0050 — `arbiter` bound to `Feeder`, a class two modules share, so an edit that
    * reaches the class must ask first. */
  /** What `GET /api/project/platforms` answers (SIGMA F_0125), a subset in the server's order. */
  val platforms: Vector[PlatformNode] = Vector(
    PlatformNode("st", "IEC 61131-3 ST"), PlatformNode("tia", "TIA Portal SCL"),
    PlatformNode("rockwell", "Rockwell L5X"), PlatformNode("scala", "Scala DSL"))

  val boundArbiter: EmNode = arbiter.copy(classRef = Some("Feeder"))
  val boundEmHierarchy: HierarchyResponse = hierarchy.copy(
    cells = hierarchy.cells.map(c => c.copy(units = c.units.map(u =>
      if u.id == "U-01" then u.copy(ems = Vector(boundArbiter)) else u))),
    classes = catalog.copy(emClasses = catalog.emClasses.map(ec =>
      if ec.name == "Feeder" then ec.copy(instanceCount = 2) else ec)))

  /** SIGMA F_0054 — `U-01`, phases and all, bound to `MixTank`, a class two units share, so a
    * structural edit through it must ask first. */
  val boundPlainUnit: UnitNode = plainUnit.copy(classRef = Some("MixTank"))
  val boundUnitHierarchy: HierarchyResponse = hierarchy.copy(
    cells = hierarchy.cells.map(c => c.copy(units = c.units.map(u =>
      if u.id == "U-01" then boundPlainUnit else u))),
    classes = catalog.copy(unitClasses = catalog.unitClasses.map(_.copy(instanceCount = 2))))

  // ── mount helper ────────────────────────────────────────────────────────────

  /** Mounts `el` into a detached container, runs `body`, then always unmounts.
    *
    * Unmounting is not tidiness: Laminar ties subscriptions to mounting, so a
    * test that leaves an element mounted keeps reacting to the shared `AppState`
    * Vars that later tests write, and failures then depend on execution order.
    */
  def withMounted[A](el: HtmlElement)(body: dom.Element => A): A =
    val container = dom.document.createElement("div")
    dom.document.body.appendChild(container)
    val root = render(container, el)
    try body(container)
    finally
      root.unmount()
      dom.document.body.removeChild(container)

  /** Resets every shared `AppState` Var to the state `hierarchy` implies.
    *
    * `AppState` is a global object, so its Vars persist across tests in one JS
    * run — the price of the SIGMA §5.16 decision that views read it directly. Every
    * test that touches selection state must start from a known point.
    */
  def resetState(): Unit =
    AppState.hierVar.set(Some(hierarchy))
    AppState.errorVar.set(None)
    AppState.selectionVar.set(Selection.Unit("cell1", "U-01"))
    AppState.selPhaseVar.set(Some("Fill"))
    AppState.selStateVar.set("execute")

    AppState.genPlatVar.set("st")
    AppState.platformsVar.set(platforms)
    AppState.simRunningVar.set(false)
    AppState.libraryVar.set(Vector.empty)
    AppState.forcedVar.set(Map.empty)
    AppState.foldVar.set(Map.empty)
    AppState.inspectorVar.set(Inspector.Empty)
    // `None` — "not yet known", as before the first refresh. A test that cares
    // which shape the project has sets it explicitly (M34.4).
    AppState.originVar.set(None)
    AppState.layoutVar.set(LayoutSidecar())
    AppState.pidAvailableVar.set(false)
    AppState.editModeVar.set(false)
    AppState.activeTabVar.set("project")
    AppState.pidCacheBust.set(0L)

  // ── DOM query helpers ───────────────────────────────────────────────────────

  extension (e: dom.Element)
    /** All elements carrying `cls`, as a Seq (the DOM NodeList is awkward to assert on). */
    def findAll(selector: String): Seq[dom.Element] =
      val nl = e.querySelectorAll(selector)
      (0 until nl.length).map(i => nl(i).asInstanceOf[dom.Element])

    def has(selector: String): Boolean = e.querySelector(selector) != null

    /** Text of the first match, or "" — keeps assertions readable. */
    def textOf(selector: String): String =
      Option(e.querySelector(selector)).map(_.textContent).getOrElse("")
