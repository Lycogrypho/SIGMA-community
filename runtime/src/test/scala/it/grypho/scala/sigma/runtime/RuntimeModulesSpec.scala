package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*
// `execute` renamed: ScalaTest's suites have a method of that name, which would shadow it.
import it.grypho.scala.sigma.core.behavior.dsl.{device, emRef, execute as inExecute, phase, stateRef}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0066 — a run computes its control modules each step, as the generated scan does, and an
  * operator may switch an output module to manual: its value then follows the operator's,
  * the interlock still winning. Before, `CmExecutor` was called by nothing but its spec. */
class RuntimeModulesSpec extends AnyFunSpec with Matchers:

  private val heater = PrimitiveCM(CmType.DO, Tag("HT-01"), "heater")
  private val pump   = PrimitiveCM(CmType.AO, Tag("SC-01"), "pump speed")
  private val heatEm = EquipmentModule("EM-01", "heat", controlModules = Vector(heater, pump), states = Vector(
    State("heating", Vector(Command(CmRef(Tag("HT-01")), "start"), Command(CmRef(Tag("SC-01")), "start",
      Some(CommandValue.Literal(30.0))))),
    State("idle", Vector(Command(CmRef(Tag("HT-01")), "stop")))))
  private val heat = phase("heat")(inExecute(device(emRef("EM-01"), stateRef("heating"))))

  /** `vs` in Execute: a run starts Stopped, so Reset to Idle, then Start. */
  private def running(vs: RuntimeValueSource): RuntimeValueSource =
    Vector("Reset", "Start").foreach { c =>
      vs.write(vs.tag(RuntimeTags.cmd(c)), BoolSignal(true))
      (1 to 3).foreach(_ => vs.stepOnce())
    }
    vs
  private def value(vs: ValueSource, tag: String): Option[Float] = vs.read(Tag(tag)).collect { case RealSignal(f) => f }

  describe("a run's control modules"):

    it("are computed from the EM state the phase commands"):
      val vs = running(new RuntimeValueSource(heat, equipment = Vector(heatEm)))
      vs.snapshot.phaseState.toString shouldBe "Execute"
      value(vs, "HT-01") shouldBe Some(1.0f)
      value(vs, "SC-01") shouldBe Some(30.0f)

    it("follow the operator's value in manual, and the EM's command again in auto"):
      val vs = running(new RuntimeValueSource(heat, equipment = Vector(heatEm)))
      vs.write(Tag(RuntimeTags.cmAuto("HT-01")), RealSignal(0.0f))
      value(vs, "HT-01") shouldBe Some(0.0f)
      vs.write(Tag(RuntimeTags.cmManIn("SC-01")), RealSignal(12.5f))
      vs.write(Tag(RuntimeTags.cmAuto("SC-01")), RealSignal(0.0f))
      value(vs, "SC-01") shouldBe Some(12.5f)
      value(vs, RuntimeTags.cmAuto("SC-01")) shouldBe Some(0.0f)
      vs.write(Tag(RuntimeTags.cmAuto("HT-01")), RealSignal(1.0f))
      value(vs, "HT-01") shouldBe Some(1.0f)

    it("stay off while interlocked, in manual too"):
      val locked = heatEm.copy(controlModules = Vector(heater.copy(interlock = ConditionRef("permit")), pump))
      val vs = running(new RuntimeValueSource(heat, equipment = Vector(locked),
        conditions = ConditionCatalog(Map("permit" -> Condition.Status(Tag("LS-01"))))))
      value(vs, "HT-01") shouldBe Some(0.0f)
      vs.write(Tag(RuntimeTags.cmManIn("HT-01")), RealSignal(1.0f))
      vs.write(Tag(RuntimeTags.cmAuto("HT-01")), RealSignal(0.0f))
      value(vs, "HT-01") shouldBe Some(0.0f)

    it("refuse a manual write to a module that is no output"):
      val vs = new RuntimeValueSource(heat, equipment = Vector(heatEm))
      vs.write(Tag(RuntimeTags.cmAuto("LS-99")), RealSignal(0.0f))
      vs.snapshot.refusal.map(_.reason) shouldBe Some("no output module has this name")

  describe("the numbers generated code holds, for the SCADA blocks"):
    it("publish the unit's state as PackML numbers it, and each EM's state index"):
      val vs = new RuntimeValueSource(heat, equipment = Vector(heatEm))
      value(vs, RuntimeTags.unitState) shouldBe Some(OuterStateRegistry.index("stopped").toFloat)
      value(vs, RuntimeTags.emIndex("EM-01")) shouldBe Some(0.0f)
      running(vs)
      value(vs, RuntimeTags.unitState) shouldBe Some(OuterStateRegistry.index("execute").toFloat)
      val cool = running(new RuntimeValueSource(phase("cool")(inExecute(device(emRef("EM-01"), stateRef("idle")))),
        equipment = Vector(heatEm)))
      value(cool, RuntimeTags.emIndex("EM-01")) shouldBe Some(1.0f)   // `idle`, its second state

    it("notify a subscriber when they move"):
      val vs   = new RuntimeValueSource(heat, equipment = Vector(heatEm))
      val seen = java.util.concurrent.ConcurrentLinkedQueue[Float]()
      vs.subscribe(Tag(RuntimeTags.unitState), { case RealSignal(f) => seen.add(f); case _ => () })
      running(vs)
      seen.toArray.toSeq should contain(OuterStateRegistry.index("execute").toFloat)

  describe("in a run of the cell"):
    it("read an output from the unit computing it, and share it with the others"):
      def unit(id: String, ems: Vector[EquipmentModule], ph: Phase) =
        ProcessUnit(id, id, ConditionCatalog(Map.empty), ems, Phases(PhaseModelKind.StateMachine, Vector(ph)))
      val cell = ProcessCell("A", "a", Vector(unit("U-01", Vector(heatEm), heat),
        unit("U-02", Vector.empty, phase("wait")())))
      val run = CellRun(cell, UnitMode.standard).fold(e => fail(e), identity)
      run.source("U-01").foreach(running)
      run.stepOnce()
      value(run, "HT-01") shouldBe Some(1.0f)
      run.source("U-02").flatMap(value(_, "HT-01")) shouldBe Some(1.0f)
