package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*
// `execute` renamed: ScalaTest's suites have a method of that name, which would shadow it.
import it.grypho.scala.sigma.core.behavior.dsl.{
  completing, condRef, device, emRef, execute as inExecute, expect, inject, machine, machineSlot, phase, runHour, scenario,
  stateRef, subStatus, toOuterState, transition}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0101 — a run holds each module's faults where a condition reads them: TRUE while the
  * template's cause stands or while forced; and an interface's lost link is a signal an
  * injection writes. */
class ModuleFaultsRunSpec extends AnyFunSpec with Matchers:

  private val level = PrimitiveCM(CmType.AI, Tag("LT-01"), "level").copy(configParams =
    Map("Config_AlmOn" -> 1.0, "Config_Enable_HH" -> 1.0, "Config_HH" -> 80.0))
  private val speed = PrimitiveCM(CmType.AO, Tag("SC-01"), "speed").copy(configParams =
    Map("Config_AlmOn" -> 1.0, "Config_Min" -> 0.0, "Config_Max" -> 100.0))
  private val sw    = PrimitiveCM(CmType.DI, Tag("LS-01"), "switch")
  private val hours = runHour(Tag("RH-01"), "hours", "Running").asInstanceOf[PrimitiveCM]
    .copy(configParams = Map("Config_AlmOn" -> 1.0, "Config_MaintInterval" -> 2.0))
  private def em(setpoint: Double) = EquipmentModule("EM-01", "pump",
    controlModules = Vector(level, speed, sw, hours),
    states = Vector(State("Idle", Vector.empty),
      State("Running", Vector(Command(CmRef(Tag("SC-01")), "start", Some(CommandValue.Literal(setpoint)))))))
  private val pumping = phase("pump")(inExecute(device(emRef("EM-01"), stateRef("Running"))))

  private def running(vs: RuntimeValueSource): RuntimeValueSource =
    Vector("Reset", "Start").foreach { c =>
      vs.write(vs.tag(RuntimeTags.cmd(c)), BoolSignal(true))
      (1 to 3).foreach(_ => vs.stepOnce())
    }
    vs
  private def on(vs: ValueSource, name: String): Boolean =
    vs.read(Tag(name)).collect { case RealSignal(f) => f != 0.0f }.getOrElse(false)
  private def holds(vs: RuntimeValueSource, c: Condition): Boolean =
    ConditionEvaluator.evaluate(c, vs.snapshot.signals, 0L)

  describe("a module's fault in a run"):

    it("is raised by an analog input's limit, and cleared when the value returns"):
      val vs = running(new RuntimeValueSource(pumping, equipment = Vector(em(30.0))))
      val hh = Condition.CmFault(Tag("LT-01"), "Fault_AlmHH")
      holds(vs, hh) shouldBe false
      vs.write(Tag("LT-01"), RealSignal(90.0f))
      vs.stepOnce()
      holds(vs, hh) shouldBe true
      on(vs, RuntimeTags.cmFault("LT-01", "Fault_AlmHH")) shouldBe true
      vs.write(Tag("LT-01"), RealSignal(50.0f))
      vs.stepOnce()
      holds(vs, hh) shouldBe false

    it("is raised by an analog output commanded outside its range"):
      on(running(new RuntimeValueSource(pumping, equipment = Vector(em(30.0)))),
        RuntimeTags.cmFault("SC-01", "Fault_AlmRange")) shouldBe false
      on(running(new RuntimeValueSource(pumping, equipment = Vector(em(130.0)))),
        RuntimeTags.cmFault("SC-01", "Fault_AlmRange")) shouldBe true

    it("is raised by a run-hour meter past its maintenance interval"):
      val vs = running(new RuntimeValueSource(pumping, equipment = Vector(em(30.0))))
      on(vs, RuntimeTags.cmFault("RH-01", "Fault_AlmMaint")) shouldBe false
      vs.stepOnce(2L * 3600L * 1000L)
      on(vs, RuntimeTags.cmFault("RH-01", "Fault_AlmMaint")) shouldBe true

    it("is raised and cleared by forcing it, when the simulation has no cause for it"):
      val vs    = running(new RuntimeValueSource(pumping, equipment = Vector(em(30.0))))
      val diag  = RuntimeTags.cmFault("LS-01", "Fault_AlmDiag")
      val seen  = java.util.concurrent.ConcurrentLinkedQueue[Float]()
      vs.subscribe(Tag(diag), { case RealSignal(f) => seen.add(f); case _ => () })
      vs.write(Tag(diag), BoolSignal(true))
      holds(vs, Condition.CmFault(Tag("LS-01"), "Fault_AlmDiag")) shouldBe true
      vs.stepOnce()
      on(vs, diag) shouldBe true                      // forced stays until unforced
      vs.write(Tag(diag), BoolSignal(false))
      on(vs, diag) shouldBe false
      seen.toArray.toSeq shouldBe Seq(1.0f, 0.0f)

    it("stays raised while its cause stands, though unforced"):
      val vs = running(new RuntimeValueSource(pumping, equipment = Vector(em(130.0))))
      val range = RuntimeTags.cmFault("SC-01", "Fault_AlmRange")
      vs.write(Tag(range), BoolSignal(false))
      on(vs, range) shouldBe true

    it("is read from the unit computing it in a run of the cell"):
      val unit = ProcessUnit("U-01", "u", ConditionCatalog(Map.empty), Vector(em(130.0)),
        Phases(PhaseModelKind.StateMachine, Vector(pumping)))
      val run  = CellRun(ProcessCell("A", "a", Vector(unit)), UnitMode.standard).fold(e => fail(e), identity)
      val vs   = run.source("U-01").getOrElse(fail("no U-01"))
      Vector("Reset", "Start").foreach { c =>
        run.write(vs.tag(RuntimeTags.cmd(c)), BoolSignal(true))
        (1 to 3).foreach(_ => run.stepOnce())
      }
      on(run, RuntimeTags.cmFault("SC-01", "Fault_AlmRange")) shouldBe true
      run.write(Tag(RuntimeTags.cmFault("LS-01", "Fault_AlmDiag")), BoolSignal(true))
      on(run, RuntimeTags.cmFault("LS-01", "Fault_AlmDiag")) shouldBe true

  describe("a scenario"):

    it("forces a fault that a transition reads, and the phase leaves on it"):
      val stopOnDiag = phase("pump")(
        machine("execute")(machineSlot(subStatus("Pumping")(device(emRef("EM-01"), stateRef("Running"))))(
          transition(condRef("diag"), toOuterState("completing")))),
        completing(device(emRef("EM-01"), stateRef("Idle"))))
      val unit = ProcessUnit("U-01", "u",
        ConditionCatalog(Map("diag" -> Condition.CmFault(Tag("LS-01"), "Fault_AlmDiag"))), Vector(em(30.0)),
        Phases(PhaseModelKind.StateMachine, Vector(stopOnDiag)))
      val cell = ProcessCell("A", "a", Vector(unit))
      val sc   = scenario("diag stops the pump", "A", "U-01", "pump", ticks = 3)(
        inject(2, Tag(RuntimeTags.cmFault("LS-01", "Fault_AlmDiag")), 1.0))(expect(1, "Execute"), expect(2, "Complete"))
      Validate.scenarios(Vector(sc), Vector(cell)).isRight shouldBe true
      val result = ScenarioRunner.run(Vector(cell), sc)
      withClue(result.toString)(result.passed shouldBe true)

  describe("an interface's lost link in a run"):

    it("is FALSE until written, and read by a condition once it is"):
      val vs   = running(new RuntimeValueSource(pumping, equipment = Vector(em(30.0))))
      val lost = Condition.CommLost("Feed")
      holds(vs, lost) shouldBe false
      vs.write(Tag(RuntimeTags.commLost("Feed")), BoolSignal(true))
      holds(vs, lost) shouldBe true
