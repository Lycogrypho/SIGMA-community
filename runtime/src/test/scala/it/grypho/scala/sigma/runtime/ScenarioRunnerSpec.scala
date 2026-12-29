package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Replaying a scenario and reporting what it proved (M38.7).
  *
  * The point of the feature is that a run someone verified by hand becomes a
  * test that runs in CI, so the properties that matter are: it reaches the same
  * states the interactive simulation does, an expectation that disagrees fails
  * with both sides shown, and a scenario naming something absent reports *that*
  * rather than a behavioural failure.
  */
class ScenarioRunnerSpec extends AnyFunSpec with Matchers:

  private val level = Tag("LT-01")

  private val em = EquipmentModule("EM-01", "heater",
    states = Vector(State("on", Vector.empty), State("off", Vector.empty)))

  // Execute holds until the level passes 50, then hands off to Held.
  private val catalog = ConditionCatalog(Map(
    "levelHigh" -> Condition.OverThreshold(level, Threshold.Literal(50.0))
  ))

  private val phase = Phase("Fill",
    execute = PhaseSlot.Machine(
      Vector(SubStatus("Filling", Vector(DeviceStatus(EmRef("EM-01"), StateRef("on"))))),
      Vector(Transition(ConditionRef("levelHigh"), TransitionTarget.ToOuterState("holding")))
    ),
    aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("off")))))

  private val cells = Vector(ProcessCell("cell1", "Primary", Vector(
    ProcessUnit("U-01", "Tank", catalog, Vector(em), Phases(PhaseModelKind.StateMachine, Vector(phase)))
  )))

  private def sc(
      ticks: Int = 5,
      injections: Vector[ScenarioInjection] = Vector.empty,
      expectations: Vector[ScenarioExpectation] = Vector.empty,
      phaseName: String = "Fill"
  ) = Scenario.single("smoke", "cell1", "U-01", phaseName, ticks, injections, expectations)

  describe("running a scenario"):

    it("reaches Execute after start-up, with no injections at all"):
      val r = ScenarioRunner.run(cells, sc(expectations = Vector(ScenarioExpectation(1, "Execute"))))
      r.passed shouldBe true
      r.error  shouldBe None

    it("reports both sides when an expectation disagrees"):
      val r = ScenarioRunner.run(cells, sc(expectations = Vector(ScenarioExpectation(1, "Held"))))
      r.passed shouldBe false
      val a = r.results.head
      a.expected shouldBe "Held"
      a.actual   should include("Execute")

    // The feature's reason to exist: an injection drives the logic, and the
    // scenario proves what it caused.
    it("an injection fires the guard, and the run moves on"):
      val r = ScenarioRunner.run(cells, sc(
        injections   = Vector(ScenarioInjection(2, level, 80.0)),
        expectations = Vector(ScenarioExpectation(1, "Execute"), ScenarioExpectation(3, "Held"))
      ))
      withClue(r.results.mkString("; ")):
        r.passed shouldBe true

    it("injects at the start of its tick, so cause precedes effect within one tick"):
      // Injecting at tick 2 must already have been applied when tick 2 is checked.
      val r = ScenarioRunner.run(cells, sc(
        injections   = Vector(ScenarioInjection(2, level, 80.0)),
        expectations = Vector(ScenarioExpectation(2, "Held"))
      ))
      withClue(r.results.mkString("; ")):
        r.passed shouldBe true

    it("checks a sub-status in addition to the outer state, never instead of it"):
      val r = ScenarioRunner.run(cells, sc(
        expectations = Vector(ScenarioExpectation(1, "Held", Some("Filling")))
      ))
      withClue("the sub-status matches but the outer state does not: "):
        r.passed shouldBe false

    it("is deterministic — the same scenario twice gives the same results"):
      val s = sc(injections   = Vector(ScenarioInjection(2, level, 80.0)),
                 expectations = Vector(ScenarioExpectation(3, "Held")))
      ScenarioRunner.run(cells, s) shouldBe ScenarioRunner.run(cells, s)

    // A scenario that could not run has nothing to say about the logic;
    // reporting it as a failure would look like a behavioural regression.
    it("distinguishes 'could not run' from 'ran and disagreed'"):
      val r = ScenarioRunner.run(cells, sc(phaseName = "NoSuchPhase"))
      r.passed          shouldBe false
      r.error.isDefined shouldBe true
      r.results         shouldBe empty

    it("checks an expectation at tick 0, before any tick has run"):
      val r = ScenarioRunner.run(cells, sc(expectations = Vector(ScenarioExpectation(0, "Execute"))))
      r.results should have size 1
      r.results.head.tick shouldBe 0

  describe("Validate.scenarios"):

    it("accepts a well-formed scenario"):
      Validate.scenarios(Vector(sc(expectations = Vector(ScenarioExpectation(1, "Execute")))), cells)
        .isRight shouldBe true

    it("rejects one naming a phase that does not exist"):
      Validate.scenarios(Vector(sc(phaseName = "Ghost")), cells)
        .left.getOrElse(Nil).map(_.message).mkString should include("unknown phase")

    it("rejects an injection of a tag no control module or condition uses"):
      Validate.scenarios(Vector(sc(injections = Vector(ScenarioInjection(1, Tag("NOPE"), 1.0)))), cells)
        .left.getOrElse(Nil).map(_.message).mkString should include("not a signal")

    it("rejects an unknown outer state"):
      Validate.scenarios(Vector(sc(expectations = Vector(ScenarioExpectation(1, "Sleeping")))), cells)
        .left.getOrElse(Nil).map(_.message).mkString should include("unknown outer state")

    // The dangerous one: an expectation past the end is never evaluated, so the
    // scenario would pass by omission.
    it("rejects an expectation at a tick the run never reaches"):
      Validate.scenarios(Vector(sc(ticks = 3, expectations = Vector(ScenarioExpectation(9, "Execute")))), cells)
        .left.getOrElse(Nil).map(_.message).mkString should include("only 3 ticks long")

    // F_0017 — the run neither applies an injection outside its ticks nor checks an expectation
    // there, so each passed having tested nothing; and a run of any length was accepted.
    val outOfRange = Vector(
      "injects at tick 0"               -> sc(ticks = 3, injections = Vector(ScenarioInjection(0, level, 80.0))),
      "injects at tick -2"              -> sc(ticks = 3, injections = Vector(ScenarioInjection(-2, level, 80.0))),
      "injects at tick 4"               -> sc(ticks = 3, injections = Vector(ScenarioInjection(4, level, 80.0))),
      "expects at tick -1"              -> sc(ticks = 3, expectations = Vector(ScenarioExpectation(-1, "Held"))),
      "ticks must be 1 to"              -> sc(ticks = Scenario.MaxTicks + 1),
      "ticks must be 1 to"              -> sc(ticks = 0)
    )

    it("rejects an injection or an expectation outside the run's ticks, and a run too long"):
      for (why, s) <- outOfRange do
        Validate.scenarios(Vector(s), cells).left.getOrElse(Nil).map(_.message).mkString should include(why)

    it("accepts the first and the last tick, and the longest run"):
      val s = sc(ticks = Scenario.MaxTicks,
        injections   = Vector(ScenarioInjection(1, level, 80.0), ScenarioInjection(Scenario.MaxTicks, level, 80.0)),
        expectations = Vector(ScenarioExpectation(0, "Execute"), ScenarioExpectation(Scenario.MaxTicks, "Held")))
      Validate.scenarios(Vector(s), cells).isRight shouldBe true

    it("is not needed for a run to refuse them: a run says why instead of passing"):
      for (why, s) <- outOfRange :+ ("expects at tick 9" -> sc(ticks = 3, expectations = Vector(ScenarioExpectation(9, "Execute")))) do
        val r = ScenarioRunner.run(cells, s)
        withClue(s"$why: ")(r.passed shouldBe false)
        r.error.mkString should include(why)

    it("rejects two scenarios with the same name"):
      Validate.scenarios(Vector(sc(), sc()), cells)
        .left.getOrElse(Nil).map(_.message).mkString should include("duplicate")

    // The outer-state names a scenario may assert must be the ones the runtime
    // reports, or a scenario could name a state it can never observe.
    it("accepts exactly the names PhaseState reports"):
      Validate.PhaseStateNames shouldBe PhaseState.values.map(_.toString).toSet

  // ── SIGMA F_0047 — a scenario runs the whole cell ─────────────────────────────────────────────

  // Two units of one cell reading the same level: the cell-wide signal (SIGMA DesignNotes §5.50).
  private val twoUnits = Vector(ProcessCell("cell1", "Primary", Vector(
    ProcessUnit("U-01", "Tank",  catalog, Vector(em), Phases(PhaseModelKind.StateMachine, Vector(phase))),
    ProcessUnit("U-02", "Twin",  catalog, Vector(em), Phases(PhaseModelKind.StateMachine, Vector(phase))))))

  private def both(expectations: ScenarioExpectation*) =
    Scenario("both", "cell1", Vector(ScenarioStart("U-01", "Fill"), ScenarioStart("U-02", "Fill")), 4,
      Vector(ScenarioInjection(2, level, 80.0)), expectations.toVector)

  describe("a scenario over several units"):

    it("starts every unit it names, and one injection reaches them all"):
      val r = ScenarioRunner.run(twoUnits, both(
        ScenarioExpectation(1, "Execute", unit = Some("U-01")), ScenarioExpectation(1, "Execute", unit = Some("U-02")),
        ScenarioExpectation(3, "Held", unit = Some("U-01")),    ScenarioExpectation(3, "Held", unit = Some("U-02"))))
      withClue(r.results.mkString("; ")):
        r.passed shouldBe true

    it("starts only the unit it names, whose expectations need no unit"):
      val only = Scenario("one", "cell1", Vector(ScenarioStart("U-02", "Fill")), 2,
        expectations = Vector(ScenarioExpectation(1, "Execute")))
      ScenarioRunner.run(twoUnits, only).passed shouldBe true

    it("names the unit in what it reports"):
      val r = ScenarioRunner.run(twoUnits, both(ScenarioExpectation(1, "Held", unit = Some("U-02"))))
      r.results.head.expected shouldBe "U-02: Held"
      r.results.head.actual   shouldBe "U-02: Execute/Filling"

    it("refuses, in Validate, an expectation that names no unit when several start"):
      Validate.scenarios(Vector(both(ScenarioExpectation(1, "Execute"))), twoUnits)
        .left.getOrElse(Nil).map(_.message).mkString should include("names no unit")

    it("refuses, in Validate, an expectation on a unit it does not start, and a unit started twice"):
      val wrong = Scenario("w", "cell1", Vector(ScenarioStart("U-01", "Fill"), ScenarioStart("U-01", "Fill")), 2,
        expectations = Vector(ScenarioExpectation(1, "Execute", unit = Some("U-02"))))
      val msg = Validate.scenarios(Vector(wrong), twoUnits).left.getOrElse(Nil).map(_.message).mkString
      msg should include("does not start")
      msg should include("twice")
