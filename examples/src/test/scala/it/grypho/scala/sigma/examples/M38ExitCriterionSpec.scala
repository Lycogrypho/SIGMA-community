package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.runtime.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M38 exit criterion — a bug is found from the timeline, fixed without losing
  * the run, and the corrected behaviour captured as a scenario that fails
  * against the old model and passes against the new one.
  *
  * That last clause is the whole milestone in one sentence, so it is asserted
  * literally: the same scenario is run against both models and must disagree
  * with them differently. A scenario that passes against both would prove
  * nothing, and is the failure mode a weaker test would miss.
  */
class M38ExitCriterionSpec extends AnyFunSpec with Matchers:

  private val level = Tag("LT-01")

  private val em = EquipmentModule("EM-01", "valve",
    states = Vector(State("open", Vector.empty), State("shut", Vector.empty)))

  private val catalog = ConditionCatalog(Map(
    "levelHigh" -> Condition.OverThreshold(level, Threshold.Literal(50.0))
  ))

  /** The bug: the guard is wired to `holding` when it should reach `completing`,
    * so a full tank parks the phase instead of finishing it. */
  private def phase(target: String) = Phase("Fill",
    execute = PhaseSlot.Machine(
      Vector(SubStatus("Filling", Vector(DeviceStatus(EmRef("EM-01"), StateRef("open"))))),
      Vector(Transition(ConditionRef("levelHigh"), TransitionTarget.ToOuterState(target)))
    ),
    aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("shut")))))

  private def projectWith(target: String) = SigmaProject(cells = Vector(
    ProcessCell("cell1", "Primary", Vector(
      ProcessUnit("U-01", "Tank", catalog, Vector(em),
        Phases(PhaseModelKind.StateMachine, Vector(phase(target))))
    ))
  ))

  private val buggy = projectWith("holding")
  private val fixed = projectWith("completing")

  /** What the engineer would have done by hand: fill the tank, then look. */
  private val scenario = Scenario.single(
    name  = "fills then completes", cell = "cell1", unit = "U-01", phase = "Fill", ticks = 4,
    injections   = Vector(ScenarioInjection(2, level, 80.0)),
    expectations = Vector(ScenarioExpectation(1, "Execute"), ScenarioExpectation(3, "Complete"))
  )

  describe("M38 — the run is observable"):

    // Without this the bug is invisible: the phase simply never completes, and
    // nothing says where it went instead.
    it("the timeline shows where the run actually went"):
      val vs = new RuntimeValueSource(phase("holding"), conditions = catalog)
      vs.write(Tag(RuntimeValueSource.cmdTag(PhaseCommand.Reset)), BoolSignal(true))
      vs.write(Tag(RuntimeValueSource.cmdTag(PhaseCommand.Start)), BoolSignal(true))
      vs.write(level, RealSignal(80.0f))
      vs.stepOnce()

      val destinations = vs.history.map(_.to)
      withClue(s"timeline: ${vs.history.mkString(" | ")}"):
        // `Holding` auto-advances to `Held`, so the timeline names where the run
        // came to rest rather than the transitional state it passed through.
        destinations should contain("Held")
        destinations should not contain "Complete"

    it("reports the tick, the clock state and which conditions are true"):
      val vs = new RuntimeValueSource(phase("completing"), conditions = catalog)
      vs.conditionTruths("levelHigh") shouldBe false
      vs.write(level, RealSignal(80.0f))
      vs.conditionTruths("levelHigh") shouldBe true
      vs.tickCount shouldBe 0
      vs.stepOnce()
      vs.tickCount shouldBe 1

  describe("M38 — the scenario is the acceptance test"):

    // The criterion, stated literally.
    it("fails against the pre-fix model and passes against the fixed one"):
      val before = ScenarioRunner.run(buggy.cells, scenario)
      val after  = ScenarioRunner.run(fixed.cells, scenario)

      withClue(s"before: ${before.results.mkString(" | ")}"):
        before.passed shouldBe false
      withClue(s"after: ${after.results.mkString(" | ")}"):
        after.passed shouldBe true

    it("names both sides of the disagreement, so the failure is actionable"):
      val failed = ScenarioRunner.run(buggy.cells, scenario).results.filterNot(_.passed)
      failed should not be empty
      failed.head.expected shouldBe "Complete"
      failed.head.actual   should not be "Complete"

    it("is deterministic — the same scenario twice gives the same verdict"):
      ScenarioRunner.run(fixed.cells, scenario) shouldBe ScenarioRunner.run(fixed.cells, scenario)

  describe("M38 — scenarios travel with the project"):

    it("survives a JSON round trip"):
      val p = fixed.copy(scenarios = Vector(scenario))
      SigmaProject.decode(SigmaProject.encode(p)).getOrElse(fail("did not decode")) shouldBe p

    // Compares the scenarios rather than the whole project: the XML codec
    // normalises `ConditionCatalog.order` on the way back, which is long-settled
    // behaviour and nothing to do with M38.
    it("survives an XML round trip"):
      val p = fixed.copy(scenarios = Vector(scenario))
      SigmaProject.decodeXml(SigmaProject.encodeXml(p))
        .getOrElse(fail("did not decode")).scenarios shouldBe Vector(scenario)

    it("validates, and is rejected when it asserts past the end of the run"):
      fixed.copy(scenarios = Vector(scenario)).validate shouldBe a[Right[?, ?]]
      val tooLate = scenario.copy(expectations = Vector(ScenarioExpectation(99, "Complete")))
      fixed.copy(scenarios = Vector(tooLate)).validate.left.getOrElse(Nil)
        .map(_.message).mkString should include("only 4 ticks long")

    // A project written before M38 must still open.
    it("a version-4 document decodes, with no scenarios"):
      val v4 = SigmaProject.encode(fixed).replace(
        s""""sigmaFormatVersion":${SigmaProject.CurrentFormatVersion}""",
        """"sigmaFormatVersion":4""")
      SigmaProject.decode(v4).map(_.scenarios) shouldBe Right(Vector.empty)
