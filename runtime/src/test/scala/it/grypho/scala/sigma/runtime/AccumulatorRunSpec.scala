package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*
// `execute` renamed: ScalaTest's suites have a method of that name, which would shadow it.
import it.grypho.scala.sigma.core.behavior.dsl.{counter, device, emRef, execute as inExecute, phase, runHour, stateRef, totalizer}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0010 — a run steps its accumulators once a tick, as the templates do once a `Tick_1s`, and
  * writes each one's value to its signal, where conditions, the SCADA and OPC read it. */
class AccumulatorRunSpec extends AnyFunSpec with Matchers:

  private val pump = EquipmentModule("EM-01", "pump",
    controlModules = Vector(PrimitiveCM(CmType.AI, Tag("FT-01"), "flow"), PrimitiveCM(CmType.DI, Tag("LS-01"), "switch"),
      runHour(Tag("RH-01"), "hours", "Running"),
      totalizer(Tag("TOT-01"), "total", Tag("FT-01")).asInstanceOf[PrimitiveCM]
        .copy(configParams = Map("Config_LowCutoff" -> 0.5)),
      counter(Tag("CNT-01"), "strokes", Tag("LS-01"))),
    states = Vector(State("Idle", Vector(Command(CmRef(Tag("RH-01")), "reset"))), State("Running", Vector.empty)))
  private val pumping = phase("pump")(inExecute(device(emRef("EM-01"), stateRef("Running"))))

  /** `vs` in Execute: a run starts Stopped, so Reset to Idle, then Start. */
  private def running(vs: RuntimeValueSource): RuntimeValueSource =
    Vector("Reset", "Start").foreach { c =>
      vs.write(vs.tag(RuntimeTags.cmd(c)), BoolSignal(true))
      (1 to 3).foreach(_ => vs.stepOnce())
    }
    vs
  private def value(vs: ValueSource, tag: String): Double = vs.read(Tag(tag)).collect { case RealSignal(f) => f.toDouble }.getOrElse(-1.0)

  describe("a run-hour meter"):

    it("counts the seconds its EM spends in the trigger state, in hours"):
      val vs     = running(new RuntimeValueSource(pumping, equipment = Vector(pump)))
      val before = value(vs, "RH-01")
      (1 to 36).foreach(_ => vs.stepOnce())
      value(vs, "RH-01") - before shouldBe 0.01 +- 1e-6

    it("is held reset by the state commanding it, and reset at once by an operator"):
      val (_, held) = Accumulators.step(Vector(pump), Vector(EmActivation.active("EM-01", "Idle")), SignalMap.empty,
        AccumulatorState(Map("RH-01" -> 7200.0)), 1000L,
        CmExecutor.resets(ProcessUnit("U", "u", ConditionCatalog(Map.empty), Vector(pump), Phases(PhaseModelKind.StateMachine, Vector.empty)),
          Vector(EmActivation.active("EM-01", "Idle")), SignalMap.empty, 0L))
      held("RH-01") shouldBe 0.0
      val vs = running(new RuntimeValueSource(pumping, equipment = Vector(pump)))
      value(vs, "RH-01") should be > 0.0
      vs.write(vs.tag(RuntimeTags.cmReset("RH-01")), BoolSignal(true))
      value(vs, "RH-01") shouldBe 0.0

    it("starts a rebuilt run from what the last one counted"):
      val vs = running(new RuntimeValueSource(pumping, equipment = Vector(pump)))
      (1 to 10).foreach(_ => vs.stepOnce())
      val carried = new RuntimeValueSource(pumping, initial = vs.snapshot, equipment = Vector(pump))
      carried.stepOnce()
      value(carried, "RH-01") should be >= value(vs, "RH-01")

  describe("a totalizer"):

    it("adds its source's rate each second above the cut-off"):
      val vs = running(new RuntimeValueSource(pumping, equipment = Vector(pump)))
      vs.write(Tag("FT-01"), RealSignal(2.0f))
      val before = value(vs, "TOT-01")
      (1 to 5).foreach(_ => vs.stepOnce())
      value(vs, "TOT-01") - before shouldBe 10.0 +- 1e-6
      vs.write(Tag("FT-01"), RealSignal(0.4f))
      (1 to 5).foreach(_ => vs.stepOnce())
      value(vs, "TOT-01") - before shouldBe 10.0 +- 1e-6

  describe("a counter"):

    it("counts its source's rising edges"):
      val vs = running(new RuntimeValueSource(pumping, equipment = Vector(pump)))
      Vector(1f, 1f, 0f, 1f, 0f, 0f, 1f).foreach { v => vs.write(Tag("LS-01"), RealSignal(v)); vs.stepOnce() }
      value(vs, "CNT-01") shouldBe 3.0

  describe("in a run of the cell"):

    it("is read from the unit computing it"):
      val unit = ProcessUnit("U-01", "u", ConditionCatalog(Map.empty), Vector(pump), Phases(PhaseModelKind.StateMachine, Vector(pumping)))
      val run  = CellRun(ProcessCell("A", "a", Vector(unit)), UnitMode.standard).fold(e => fail(e), identity)
      run.source("U-01").foreach(running)
      (1 to 36).foreach(_ => run.stepOnce())
      value(run, "RH-01") should be > 0.0
