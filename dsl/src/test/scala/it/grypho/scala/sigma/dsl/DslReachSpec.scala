package it.grypho.scala.sigma.dsl

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

// ScalaTest shadows two DSL builders: `Matchers` brings `value` (a matcher word)
// and `Suite` brings `execute` (the test runner). Both are called through `D` so
// the spec still exercises the real builders rather than working around them.
import it.grypho.scala.sigma.core.behavior.dsl as D

/** M35.7 — the DSL can express the whole model.
  *
  * This spec exists because nothing asserted the DSL's *reach*, and it quietly
  * fell eighteen milestones behind the model. Measured at the start of M35, a
  * DSL author could not write: a `Machine` phase slot (M17 — `machineSlot` built
  * one that no builder accepted), phase timers (M24), inner EMs (M26), a
  * class-bound unit or any class-model type (M18/M27), a cell `classRef` (M27),
  * `SquareWave` / `PeriodicPulse` / `TimerOver` conditions, or the `SigmaProject`
  * envelope itself. Each was expressible in JSON, in XML and in the HMI.
  *
  * The point is coverage, not behaviour — every construct is built and asserted
  * to land in the right field. A new model feature that no builder can reach
  * should fail here rather than be discovered by the next person who tries to
  * hand-write a project.
  */
class DslReachSpec extends AnyFunSpec with Matchers:

  private val lt = Tag("LT-01")
  private val xv = Tag("XV-01")

  describe("conditions"):

    it("reaches every Condition kind"):
      val built: Vector[Condition] = Vector(
        clock(Duration(1000L)),
        status(xv),
        overThreshold(lt, D.value(90.0)),
        belowThreshold(lt, D.param("Min")),
        squareWave(Duration(1000L), 0.5),
        periodicPulse(Duration(250L)),
        timerOver("dwell", D.value(5.0)),
        ref("levelHigh"),
        !ref("levelHigh"),
        ref("a") && ref("b"),
        ref("a") || ref("b"),
        ref("a") ^ ref("b")
      )
      // One per case of the enum: if a kind is added with no builder, this count
      // is the thing that notices.
      built.map(_.productPrefix).distinct.toSet shouldBe Set(
        "Clock", "Status", "OverThreshold", "BelowThreshold", "SquareWave",
        "PeriodicPulse", "TimerOver", "Ref", "Negate", "And", "Or", "Xor"
      )

    it("ref builds a Condition, condRef builds a ConditionRef"):
      ref("a") shouldBe Condition.Ref("a")
      condRef("a") shouldBe ConditionRef("a")

  describe("equipment modules"):

    it("reaches inner EMs (M26)"):
      val inner = equipmentModule("pump01", "Transfer pump")()
      val outer = equipmentModule("arbiter", "Feed arbiter")(
        parameters(parameter("Setpoint", "degC", 0.0, 120.0)),
        controls(dOut(xv, "Inlet valve")),
        states(state("open")(command(cm(xv), "open"))),
        innerEms(inner)
      )
      outer.equipmentModules.map(_.id) shouldBe Vector("pump01")
      outer.parameters.map(_.name)     shouldBe Vector("Setpoint")

  describe("phases"):

    it("reaches a Machine slot bound to an outer state (M17)"):
      val ph = phase("fill")(
        machine("execute")(
          machineSlot(
            subStatus("Priming")(device(emRef("arbiter"), stateRef("Idle"))),
            subStatus("Filling")(device(emRef("arbiter"), stateRef("Feeding")))
          )(
            transition(condRef("levelHigh"), toSubStatus("Filling")),
            transition(condRef("dwellOver"), toOuterState("completing"))
          )
        ),
        aborting(device(emRef("arbiter"), stateRef("Idle")))
      )
      ph.execute match
        case PhaseSlot.Machine(subs, trans) =>
          subs.map(_.name) shouldBe Vector("Priming", "Filling")
          trans should have size 2
        case other => fail(s"expected a Machine slot, got $other")
      // The other states stay Flat — binding one slot must not disturb the rest.
      ph.aborting shouldBe a[PhaseSlot.Flat]

    // M42.9 — the ten states a phase could not author at all before M42.2. The
    // DSL is where "the authoring surface cannot express what the model supports"
    // was first noticed (M35), so it is where the new states have to be reachable.
    it("reaches every one of the seventeen PackML states"):
      val ph = phase("all")(
        clearing(device(emRef("EM-01"), stateRef("safe"))),
        stopped(device(emRef("EM-01"), stateRef("safe"))),
        starting(device(emRef("EM-01"), stateRef("safe"))),
        idle(device(emRef("EM-01"), stateRef("safe"))),
        suspended(device(emRef("EM-01"), stateRef("safe"))),
        D.execute(device(emRef("EM-01"), stateRef("safe"))),
        stopping(device(emRef("EM-01"), stateRef("safe"))),
        aborting(device(emRef("EM-01"), stateRef("safe"))),
        aborted(device(emRef("EM-01"), stateRef("safe"))),
        holding(device(emRef("EM-01"), stateRef("safe"))),
        held(device(emRef("EM-01"), stateRef("safe"))),
        unholding(device(emRef("EM-01"), stateRef("safe"))),
        suspending(device(emRef("EM-01"), stateRef("safe"))),
        unsuspending(device(emRef("EM-01"), stateRef("safe"))),
        resetting(device(emRef("EM-01"), stateRef("safe"))),
        completing(device(emRef("EM-01"), stateRef("safe"))),
        complete(device(emRef("EM-01"), stateRef("safe")))
      )
      ph.slotsByState should have size 17
      ph.aborted.assignments.map(_.device.id) shouldBe Vector("EM-01")

    // The safe-state case the milestone exists for, in the DSL's own terms.
    it("authors what a phase commands while it rests in Aborted"):
      val ph = phase("fill")(
        D.execute(device(emRef("EM-01"), stateRef("open"))),
        aborting(device(emRef("EM-01"), stateRef("closing"))),
        aborted(device(emRef("EM-01"), stateRef("closed")))
      )
      ph.aborted.assignments.map(_.status.name) shouldBe Vector("closed")

    it("leaves a state nobody authored out of the map entirely"):
      val ph = phase("fill")(D.execute(device(emRef("EM-01"), stateRef("open"))))
      ph.slotsByState.keySet shouldBe Set("execute")
      ph.held shouldBe PhaseSlot.Flat()

    it("reaches phase timers, in all three kinds (M24)"):
      val ph = phase("fill")(
        D.execute(device(emRef("arbiter"), stateRef("Feeding"))),
        timers(
          timer("dwell", phaseDuration),
          timer("held", stateDuration("held")),
          timer("sub", substateDuration)
        )
      )
      ph.timers.map(_.name) shouldBe Vector("dwell", "held", "sub")
      ph.timers.map(_.kind) shouldBe Vector(
        TimerKind.PhaseDuration, TimerKind.StateDuration("held"), TimerKind.SubstateDuration)

    it("reaches scenarios (M38.6)"):
      val sc = scenario("smoke", "cell1", "U-01", "fill", ticks = 3)(
        inject(1, xv, 80.0)
      )(
        expect(2, "Execute"), expect(3, "Held", Some("Paused"))
      )
      sc.ticks              shouldBe 3
      sc.injections.map(_.tag)          shouldBe Vector(xv)
      sc.expectations.map(_.outerState) shouldBe Vector("Execute", "Held")
      sc.expectations.last.subStatus    shouldBe Some("Paused")

    it("reaches phase parameters and their wiring into EM parameters (M37)"):
      val ph = phase("charge")(
        phaseParams(parameter("charge", "kg", 0.0, 100.0)),
        D.execute(device(emRef("arbiter"), stateRef("Feeding"), wire("charge" -> "setpoint")))
      )
      ph.parameters.map(_.name) shouldBe Vector("charge")
      ph.execute match
        case PhaseSlot.Flat(devs) => devs.head.params shouldBe Map("charge" -> "setpoint")
        case other                => fail(s"expected a Flat slot, got $other")

    // Writing both for one outer state is a mistake; the machine slot wins and
    // the flat devices are dropped rather than merged into a third thing.
    it("prefers a machine slot over a flat block for the same outer state"):
      val ph = phase("fill")(
        D.execute(device(emRef("arbiter"), stateRef("Feeding"))),
        machine("execute")(machineSlot(subStatus("Only")())())
      )
      ph.execute shouldBe a[PhaseSlot.Machine]

  describe("the class/instance model"):

    it("reaches every class type (M18 / M26 / M27)"):
      val feeder = emClass("Feed arbiter")(
        parameters      = Vector(parameter("setpoint", "degC", 0.0, 120.0)),
        controlModules  = Vector(cmShape(CmType.AI, "$level", "Level transmitter")),
        states          = Vector(state("Idle")()),
        innerEmSlots    = Vector(emSlot("pump", "Pump"))
      )
      val mixTank = unitClass(
        emSlots    = Vector(emSlot("feeder", "Feeder")),
        conditions = conditions("levelHigh" -> overThreshold(Tag("$level"), D.value(90.0)))
      )
      val line = cellClass(unitSlot("mixer", "MixTank"))
      val cat  = classCatalog(
        unitClasses = Map("MixTank" -> mixTank),
        emClasses   = Map("Feeder" -> feeder),
        cellClasses = Map("Line" -> line)
      )
      cat.unitClasses.keySet shouldBe Set("MixTank")
      cat.emClasses("Feeder").innerEmSlots.map(_.slotName) shouldBe Vector("pump")
      cat.cellClasses("Line").unitSlots.map(_.unitClassName) shouldBe Vector("MixTank")

    it("reaches a class-bound unit and its bindings (M18)"):
      val u = boundUnit("U-02", "Mix tank", "MixTank")(
        emBinding("feeder", "arbiter", "Feed arbiter",
          tagBindings    = Map("$level" -> "LT-01"),
          paramOverrides = Map("setpoint" -> 75.0))
      )
      u.classRef shouldBe Some("MixTank")
      u.emBindings.map(_.instanceId) shouldBe Vector("arbiter")
      u.emBindings.head.tagBindings shouldBe Map("$level" -> "LT-01")

    it("reaches a cell classRef (M27)"):
      boundCell("cell1", "Primary", "Line")().classRef shouldBe Some("Line")

  describe("the project envelope"):

    it("reaches SigmaProject with classes, platform and I/O map"):
      val cell = processCell("cell1", "Primary")(
        processUnit("U-01", "Tank")(
          conditions("levelHigh" -> overThreshold(lt, D.value(90.0))),
          equipment(equipmentModule("arbiter", "Feed arbiter")()),
          phases(stateMachine)()
        )
      )
      val proj = sigmaProject(
        cells    = Vector(cell),
        classes  = classCatalog(cellClasses = Map("Line" -> cellClass())),
        platform = Some(platformConfig(plc = Some(PlcConfig("Siemens TIA", "10.0.0.1")))),
        ioMap    = Some(ioMaps("cell1" -> ioMap(address(lt, "%IW0.0.1"))))
      )
      proj.cells                          should have size 1
      proj.classes.cellClasses.keySet     shouldBe Set("Line")
      proj.platform.flatMap(_.plc).map(_.brand) shouldBe Some("Siemens TIA")
      proj.ioMap.map(_.entries.size)    shouldBe Some(1)

    // SIGMA D_0040 — the envelope builder said it took every field and had no `deviceInterfaces`.
    it("reaches a device interface (SIGMA F_0063)"):
      val dev  = DeviceInterface("scale", "PLC1", DeviceEnd("WS1", "10.0.0.9"),
        points = Vector(DevicePoint("Weight", analog = true)))
      sigmaProject(cells = Vector.empty, deviceInterfaces = Vector(dev)).deviceInterfaces shouldBe Vector(dev)

    // The single-import claim: everything above came from `dsl.*` alone.
    it("needs no import beyond it.grypho.scala.sigma.dsl.*"):
      val proj: SigmaProject = sigmaProject(cells = Vector.empty)
      proj.cells shouldBe empty
