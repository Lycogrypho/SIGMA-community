package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** What a running simulation can be asked about (M38.1–M38.3).
  *
  * The milestone's premise: "spot a problem" is the hard part, because a run
  * either reaches the expected state or does not, with nothing visible in
  * between. These are the three things that make the middle visible — a tick
  * count, a timeline of changes, and which conditions were true.
  */
class SimObservabilitySpec extends AnyFunSpec with Matchers:

  private val level = Tag("LT-01")

  private val em = EquipmentModule("EM-01", "heater",
    states = Vector(State("on", Vector.empty), State("off", Vector.empty)))

  private val catalog = ConditionCatalog(Map(
    "levelHigh" -> Condition.OverThreshold(level, Threshold.Literal(50.0)),
    "always"    -> Condition.Clock(Duration(0L))
  ))

  private def phase = Phase("Fill",
    execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("on")))),
    aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("off")))))

  private def source = new RuntimeValueSource(phase, conditions = catalog)

  private def send(vs: RuntimeValueSource, c: PhaseCommand): Unit =
    vs.write(Tag(RuntimeValueSource.cmdTag(c)), BoolSignal(true))

  /** Drive the phase to Execute the way an operator would: from Stopped, `Start`
    * alone does nothing — `Reset` reaches Idle first. */
  private def start(vs: RuntimeValueSource): Unit =
    send(vs, PhaseCommand.Reset)
    send(vs, PhaseCommand.Start)

  describe("stepping the clock (M38.2)"):

    it("advances exactly one tick per call, without a tick loop"):
      val vs = source
      vs.isTicking shouldBe false
      vs.tickCount shouldBe 0
      vs.stepOnce()
      vs.stepOnce()
      vs.tickCount shouldBe 2
      withClue("simulated time advances by the period, not by wall clock (SIGMA §5.15): "):
        vs.elapsedMs shouldBe 2000L

    it("honours a non-default period"):
      val vs = source
      vs.stepOnce(250L)
      vs.elapsedMs shouldBe 250L

    // The property that makes stepping trustworthy: it is the same run, slowly.
    it("produces the same history as a free-running tick loop would"):
      val stepped = source
      start(stepped)
      (1 to 5).foreach(_ => stepped.stepOnce())

      val ticked = source
      start(ticked)
      ticked.startTicking(20L)
      try
        val deadline = System.currentTimeMillis() + 30000   // SIGMA F_0199: generous, ends at the fifth tick
        while ticked.tickCount < 5 && System.currentTimeMillis() < deadline do Thread.sleep(10)
      finally ticked.stopTicking()

      withClue("a stepped run and a ticked run must reach the same state: "):
        ticked.snapshot.phaseState shouldBe stepped.snapshot.phaseState
      ticked.history.map(e => e.from -> e.to) should contain allElementsOf
        stepped.history.map(e => e.from -> e.to)

  describe("the transition timeline (M38.3)"):

    it("records a state change, with the tick it happened on"):
      val vs = source
      start(vs)
      vs.history should not be empty
      val first = vs.history.head
      first.from      shouldBe PhaseState.Stopped.toString
      first.phase     shouldBe "Fill"
      first.tickIndex shouldBe 0

    it("records nothing for a tick where nothing moved"):
      val vs = source
      start(vs)
      val settled = vs.history.size
      (1 to 5).foreach(_ => vs.stepOnce())
      withClue("a timeline of 'nothing happened' buries the entries that matter: "):
        vs.history.size shouldBe settled

    it("is ordered oldest first and bounded"):
      val vs = source
      start(vs)
      // Drive many transitions: abort back to Aborted, then reset and start again.
      (1 to 80).foreach { _ =>
        send(vs, PhaseCommand.Abort)
        send(vs, PhaseCommand.Reset)
        send(vs, PhaseCommand.Start)
      }
      vs.history.size should be <= RuntimeValueSource.MaxHistory
      vs.history.map(_.tickIndex) shouldBe vs.history.map(_.tickIndex).sorted

  describe("condition truths (M38.1)"):

    it("reports every named condition, evaluated against the current snapshot"):
      val vs = source
      vs.conditionTruths.keySet shouldBe Set("levelHigh", "always")

    it("follows an injected value"):
      val vs = source
      start(vs)
      vs.conditionTruths("levelHigh") shouldBe false
      vs.write(level, RealSignal(80.0f))
      vs.conditionTruths("levelHigh") shouldBe true
      vs.write(level, RealSignal(10.0f))
      vs.conditionTruths("levelHigh") shouldBe false

    // A diagnostic view must not be the thing that breaks: one bad catalog entry
    // would otherwise take out the status endpoint that would have shown it.
    it("reports false for a condition that cannot be evaluated, rather than throwing"):
      val bad = new RuntimeValueSource(phase,
        conditions = ConditionCatalog(Map("bad" -> Condition.TimerOver("no-such-timer", Threshold.Literal(1.0)))))
      noException should be thrownBy bad.conditionTruths
      bad.conditionTruths("bad") shouldBe false
      bad.scanFailures shouldBe (0, None)   // a condition of another phase's parameter is no failure

    // F_0035: a condition too deep to evaluate read as false, and nothing said so.
    it("reports a condition that overflows the stack as a failure of the run, once"):
      val deep = Iterator.iterate[Condition](Condition.Status(level))(Condition.Negate(_)).drop(1000000).next()
      val vs   = new RuntimeValueSource(phase, conditions = ConditionCatalog(Map("deep" -> deep)))
      vs.conditionTruths("deep") shouldBe false
      vs.conditionTruths("deep") shouldBe false
      val (count, last) = vs.scanFailures
      count shouldBe 1
      last.getOrElse("") should include("deep")
