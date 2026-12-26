package it.grypho.scala.sigma.hmi.e2e

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmi.HmiServer
import it.grypho.scala.sigma.persistence.SigmaProject
import org.openqa.selenium.firefox.{FirefoxDriver, FirefoxOptions}
import org.openqa.selenium.{By, Dimension, OutputType}

import java.nio.file.{Files, Path, StandardCopyOption}
import java.time.{Duration as JDuration}

/** Captures screenshots of the running HMI for design discussion.
  *
  * A `runMain` utility rather than a test: it asserts nothing, and it must not
  * run as part of `sbt test` (needs a browser) or `sbt e2eTest` (would add
  * ~30 s of unrelated work to every run).
  *
  * {{{
  *   sbt "hmi/Test/runMain it.grypho.scala.sigma.hmi.e2e.CaptureScreenshots"
  * }}}
  *
  * Output goes to `tools/screenshots/` (git-ignored, like the other binaries
  * under `tools/`). Uses a deliberately *rich* project — several EMs, inner EMs,
  * conditions, timers, a Machine phase slot, a populated class catalog — because
  * the point is to show the interface under realistic density, not at its best.
  */
object CaptureScreenshots:

  // ── a project dense enough to be representative ──────────────────────────

  private def cm(t: CmType, tag: String, d: String) = ControlModule(t, Tag(tag), d)

  private val chiller = EquipmentModule(
    "chiller", "Chiller unit",
    parameters = Vector(
      Parameter("setpoint", "degC", -30.0, 10.0),
      Parameter("hysteresis", "degC", 0.1, 5.0)
    ),
    controlModules = Vector(
      cm(CmType.AI, "TT-101", "Room temperature"),
      cm(CmType.AI, "PT-101", "Suction pressure"),
      cm(CmType.DO, "KM-101", "Compressor contactor"),
      cm(CmType.DI, "XS-101", "Compressor running")
    ),
    states = Vector(
      State("Off", Vector.empty),
      State("Cooling", Vector.empty),
      State("Defrost", Vector.empty)
    ),
    equipmentModules = Vector(
      EquipmentModule("fan", "Evaporator fan",
        controlModules = Vector(cm(CmType.DO, "KM-102", "Fan contactor")),
        states = Vector(State("Off", Vector.empty), State("Running", Vector.empty)))
    )
  )

  private val doorMonitor = EquipmentModule(
    "door", "Cold-room door",
    controlModules = Vector(
      cm(CmType.DI, "ZS-101", "Door closed"),
      cm(CmType.DO, "HL-101", "Door-open beacon")
    ),
    states = Vector(State("Closed", Vector.empty), State("Open", Vector.empty))
  )

  private val defrostHeater = EquipmentModule(
    "heater", "Defrost heater",
    parameters     = Vector(Parameter("duration", "min", 1.0, 60.0)),
    controlModules = Vector(cm(CmType.DO, "EH-101", "Defrost heater")),
    states         = Vector(State("Off", Vector.empty), State("On", Vector.empty))
  )

  private val conditions = ConditionCatalog(
    byName = Map(
      "roomWarm"    -> Condition.OverThreshold(Tag("TT-101"), Threshold.Literal(4.0)),
      "roomCold"    -> Condition.BelowThreshold(Tag("TT-101"), Threshold.Literal(2.0)),
      "doorOpen"    -> Condition.Status(Tag("ZS-101")),
      "defrostTick" -> Condition.Clock(Duration(3600000L))
    ),
    order = Vector("roomWarm", "roomCold", "doorOpen", "defrostTick")
  )

  private val coolPhase = Phase(
    name = "Cool",
    execute = PhaseSlot.Machine(
      subStatuses = Vector(
        SubStatus("Idle",    Vector(DeviceStatus(EmRef("chiller"), StateRef("Off")))),
        SubStatus("Cooling", Vector(
          DeviceStatus(EmRef("chiller"), StateRef("Cooling")),
          DeviceStatus(EmRef("chiller/fan"), StateRef("Running"))
        ))
      ),
      transitions = Vector(
        Transition(ConditionRef("roomWarm"), TransitionTarget.ToSubStatus("Cooling")),
        Transition(ConditionRef("roomCold"), TransitionTarget.ToSubStatus("Idle"))
      )
    ),
    aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("chiller"), StateRef("Off")))),
    timers   = Vector(PhaseTimer("runTime", TimerKind.PhaseDuration))
  )

  private val defrostPhase = Phase(
    name     = "Defrost",
    execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("heater"), StateRef("On")))),
    aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("heater"), StateRef("Off"))))
  )

  private val coldRoom = ProcessUnit(
    "CR-01", "Cold room 1", conditions,
    Vector(chiller, doorMonitor, defrostHeater),
    Phases(PhaseModelKind.StateMachine, Vector(coolPhase, defrostPhase))
  )

  private val classes = ClassCatalog(
    unitClasses = Map("ColdRoomClass" -> UnitClass(
      emSlots    = Vector(EmSlot("cooling", "ChillerClass"), EmSlot("access", "DoorClass")),
      conditions = conditions,
      phases     = Phases(PhaseModelKind.StateMachine, Vector(coolPhase))
    )),
    emClasses = Map(
      "ChillerClass" -> EmClass(defaultRole = "Chiller", states = Vector(State("Off", Vector.empty), State("Cooling", Vector.empty))),
      "DoorClass"    -> EmClass(defaultRole = "Door", states = Vector(State("Closed", Vector.empty), State("Open", Vector.empty)))
    ),
    cellClasses = Map("ColdStoreLine" -> CellClass(Vector(UnitSlot("room", "ColdRoomClass"))))
  )

  private val project = SigmaProject(
    cells = Vector(
      ProcessCell("coldstore", "Cold store", Vector(coldRoom)),
      ProcessCell("utilities", "Utilities", Vector.empty)
    ),
    classes = classes
  )

  // ── capture ───────────────────────────────────────────────────────────────

  def main(args: Array[String]): Unit =
    val gecko = Option(System.getProperty("sigma.geckodriver"))
    val ff    = Option(System.getProperty("sigma.firefox"))
    if gecko.isEmpty || ff.isEmpty then
      println("geckodriver or Firefox not found — run via sbt so the build supplies the paths.")
      sys.exit(1)

    val outDir = Path.of("tools", "screenshots")
    Files.createDirectories(outDir)

    System.setProperty("webdriver.gecko.driver", gecko.get)
    val opts = new FirefoxOptions()
    opts.setBinary(ff.get)
    opts.addArguments("-headless", "--width=1600", "--height=1100")

    // Via BrowserPorts, not `port = 0` directly — Firefox refuses a set of
    // well-known ports and the OS may assign one of them (SIGMA §1.17).
    val hmi    = BrowserPorts.startOnConnectablePort(project)
    val base   = s"http://127.0.0.1:${hmi.boundPort}"
    val driver = new FirefoxDriver(opts)
    driver.manage().timeouts().implicitlyWait(JDuration.ofMillis(800))
    driver.manage().window().setSize(new Dimension(1600, 1100))

    def shot(name: String): Unit =
      Thread.sleep(1200)
      val f = driver.getFullPageScreenshotAs(OutputType.FILE)
      val dest = outDir.resolve(s"$name.png")
      Files.copy(f.toPath, dest, StandardCopyOption.REPLACE_EXISTING)
      println(s"  wrote $dest")

    def click(css: String, contains: String): Boolean =
      import scala.jdk.CollectionConverters.*
      driver.findElements(By.cssSelector(css)).asScala
        .find(_.getText.contains(contains))
        .map { e => e.click(); Thread.sleep(800); true }
        .getOrElse { println(s"  (no '$css' containing '$contains')"); false }

    try
      driver.get(s"$base/")
      Thread.sleep(2500)

      println("capturing:")
      shot("01-initial-load")

      click(".tree-unit-label", "CR-01")
      shot("02-unit-detail")

      click(".tab", "Defrost")
      shot("03-phase-defrost")

      // M31: an EM has its own workspace now, so the fixture has to visit one —
      // the unit page no longer shows any EM internals at all.
      click(".tree-em-label", "chiller")
      shot("03b-em-workspace")
      click(".breadcrumb .link-like", "CR-01")

      click(".tree-unit-label", "⊞ ColdRoomClass")
      shot("04-class-logic-view")

      click(".tree-unit-label", "⊞ ColdStoreLine")
      shot("05-cell-class")

      // The CM config gear lives in the EM workspace since M31, not on the unit
      // page — this used to click nothing and shoot the wrong screen.
      click(".tree-unit-label", "CR-01")
      click(".tree-em-label", "chiller")
      click(".btn-config", "")
      shot("06-cm-config-panel")
    finally
      try driver.quit() catch case _: Throwable => ()
      hmi.stop()
    println("done.")
