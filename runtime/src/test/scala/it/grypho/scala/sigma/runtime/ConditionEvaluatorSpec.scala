package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.{Condition, Duration, ParamRef, Tag, Threshold}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class ConditionEvaluatorSpec extends AnyFunSpec with Matchers:

  val ltTag = Tag("LT-01-03-01")
  val xoTag = Tag("XV-01-03-02")

  describe("ConditionEvaluator.evaluate"):

    describe("Clock"):
      val cond1s = Condition.Clock(Duration(1000L))

      it("is false while elapsed time is below the period"):
        ConditionEvaluator.evaluate(cond1s, SignalMap.empty, elapsedMs = 999L) shouldBe false

      it("is true when elapsed time reaches the period exactly"):
        ConditionEvaluator.evaluate(cond1s, SignalMap.empty, elapsedMs = 1000L) shouldBe true

      it("is true when elapsed time exceeds the period"):
        ConditionEvaluator.evaluate(cond1s, SignalMap.empty, elapsedMs = 99999L) shouldBe true

      it("ignores the signal map and params"):
        val noisySignals = SignalMap.of("anything" -> 0.0)
        ConditionEvaluator.evaluate(cond1s, noisySignals, 2000L, Map("p" -> 1.0)) shouldBe true

    describe("Status"):
      val cond = Condition.Status(xoTag)

      it("is true when the tag signal is ON (non-zero)"):
        ConditionEvaluator.evaluate(cond, SignalMap.of(xoTag.value -> 1.0), 0L) shouldBe true

      it("is true for any non-zero value"):
        ConditionEvaluator.evaluate(cond, SignalMap.of(xoTag.value -> -0.5), 0L) shouldBe true

      it("is false when the tag signal is OFF (0.0)"):
        ConditionEvaluator.evaluate(cond, SignalMap.of(xoTag.value -> 0.0), 0L) shouldBe false

      it("is false when the tag is absent (defaults to OFF)"):
        ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L) shouldBe false

    describe("OverThreshold (strictly greater than)"):
      val literal = Condition.OverThreshold(ltTag, Threshold.Literal(100.0))

      it("is true when the value strictly exceeds the limit"):
        ConditionEvaluator.evaluate(literal, SignalMap.of(ltTag.value -> 100.1), 0L) shouldBe true

      it("is false when the value equals the limit"):
        ConditionEvaluator.evaluate(literal, SignalMap.of(ltTag.value -> 100.0), 0L) shouldBe false

      it("is false when the value is below the limit"):
        ConditionEvaluator.evaluate(literal, SignalMap.of(ltTag.value -> 99.9), 0L) shouldBe false

      it("is false when the tag is absent (signal defaults to 0.0)"):
        ConditionEvaluator.evaluate(literal, SignalMap.empty, 0L) shouldBe false

      it("resolves a Param threshold from the params map"):
        val cond    = Condition.OverThreshold(ltTag, Threshold.Param(ParamRef("Min level")))
        val signals = SignalMap.of(ltTag.value -> 250.0)
        ConditionEvaluator.evaluate(cond, signals, 0L, Map("Min level" -> 200.0)) shouldBe true

    describe("BelowThreshold (strictly less than)"):
      val literal = Condition.BelowThreshold(ltTag, Threshold.Literal(500.0))

      it("is true when the value is strictly below the limit"):
        ConditionEvaluator.evaluate(literal, SignalMap.of(ltTag.value -> 499.9), 0L) shouldBe true

      it("is false when the value equals the limit"):
        ConditionEvaluator.evaluate(literal, SignalMap.of(ltTag.value -> 500.0), 0L) shouldBe false

      it("is false when the value exceeds the limit"):
        ConditionEvaluator.evaluate(literal, SignalMap.of(ltTag.value -> 500.1), 0L) shouldBe false

      it("resolves a Param threshold from the params map"):
        val cond    = Condition.BelowThreshold(ltTag, Threshold.Param(ParamRef("Max level")))
        val signals = SignalMap.of(ltTag.value -> 800.0)
        ConditionEvaluator.evaluate(cond, signals, 0L, Map("Max level" -> 900.0)) shouldBe true

    describe("Param threshold error handling"):
      it("throws IllegalArgumentException for a missing param"):
        val cond    = Condition.OverThreshold(ltTag, Threshold.Param(ParamRef("Missing")))
        val signals = SignalMap.of(ltTag.value -> 100.0)
        an[IllegalArgumentException] should be thrownBy
          ConditionEvaluator.evaluate(cond, signals, 0L, Map.empty)

      it("includes the parameter name in the exception message"):
        val cond    = Condition.BelowThreshold(ltTag, Threshold.Param(ParamRef("Refill level")))
        val signals = SignalMap.of(ltTag.value -> 100.0)
        val ex = intercept[IllegalArgumentException]:
          ConditionEvaluator.evaluate(cond, signals, 0L, Map.empty)
        ex.getMessage should include("Refill level")

    describe("SquareWave"):
      // period = 1000 ms, dutyCycle = 0.4 → high for first 400 ms of each second
      val sw = Condition.SquareWave(Duration(1000L), 0.4)

      it("is true at elapsed=0 (start of high phase)"):
        ConditionEvaluator.evaluate(sw, SignalMap.empty, 0L) shouldBe true

      it("is true during the high part of the cycle"):
        ConditionEvaluator.evaluate(sw, SignalMap.empty, 399L) shouldBe true

      it("is false at the boundary where low phase starts"):
        ConditionEvaluator.evaluate(sw, SignalMap.empty, 400L) shouldBe false

      it("is false during the low part of the cycle"):
        ConditionEvaluator.evaluate(sw, SignalMap.empty, 700L) shouldBe false

      it("wraps around correctly at period boundary"):
        ConditionEvaluator.evaluate(sw, SignalMap.empty, 1000L) shouldBe true

      it("returns false (does not throw) when period is zero"):
        val zero = Condition.SquareWave(Duration(0L), 0.5)
        ConditionEvaluator.evaluate(zero, SignalMap.empty, 0L) shouldBe false

      it("returns false (does not throw) when period is zero at non-zero elapsed"):
        val zero = Condition.SquareWave(Duration(0L), 0.5)
        ConditionEvaluator.evaluate(zero, SignalMap.empty, 1000L) shouldBe false

    describe("PeriodicPulse"):
      val pp = Condition.PeriodicPulse(Duration(500L))

      it("is false at elapsed=0"):
        ConditionEvaluator.evaluate(pp, SignalMap.empty, 0L) shouldBe false

      it("is false before the first period"):
        ConditionEvaluator.evaluate(pp, SignalMap.empty, 499L) shouldBe false

      it("is true exactly at the period"):
        ConditionEvaluator.evaluate(pp, SignalMap.empty, 500L) shouldBe true

      it("is false one ms after the period"):
        ConditionEvaluator.evaluate(pp, SignalMap.empty, 501L) shouldBe false

      it("fires again at the second period"):
        ConditionEvaluator.evaluate(pp, SignalMap.empty, 1000L) shouldBe true

      it("returns false (does not throw) when period is zero"):
        val zero = Condition.PeriodicPulse(Duration(0L))
        ConditionEvaluator.evaluate(zero, SignalMap.empty, 0L) shouldBe false

      it("returns false (does not throw) when period is zero at non-zero elapsed"):
        val zero = Condition.PeriodicPulse(Duration(0L))
        ConditionEvaluator.evaluate(zero, SignalMap.empty, 500L) shouldBe false

    describe("PeriodicPulse — edge-triggered on period-boundary crossing"):
      // period = 250 ms; simulate 100 ms ticks that never land on an exact multiple.
      val pp = Condition.PeriodicPulse(Duration(250L))

      it("fires on the tick that crosses the first boundary (200→300 crosses 250)"):
        ConditionEvaluator.evaluate(pp, SignalMap.empty, elapsedMs = 300L, previousElapsedMs = 200L) shouldBe true

      it("does not fire on a tick that stays within the same period (300→400)"):
        ConditionEvaluator.evaluate(pp, SignalMap.empty, elapsedMs = 400L, previousElapsedMs = 300L) shouldBe false

      it("fires again on the next boundary crossing (400→500 crosses 500)"):
        ConditionEvaluator.evaluate(pp, SignalMap.empty, elapsedMs = 500L, previousElapsedMs = 400L) shouldBe true

      it("does not fire on the very first tick (0→100, no boundary yet)"):
        ConditionEvaluator.evaluate(pp, SignalMap.empty, elapsedMs = 100L, previousElapsedMs = 0L) shouldBe false

      it("fires exactly once when a single boundary is crossed over several ticks"):
        val ticks = Seq(0L, 100L, 200L, 300L, 400L)
        val fired = ticks.sliding(2).count { case Seq(prev, cur) =>
          ConditionEvaluator.evaluate(pp, SignalMap.empty, cur, previousElapsedMs = prev)
        }
        fired shouldBe 1   // only the 200→300 step crosses the 250 boundary

      it("collapses multiple boundaries crossed in one large step into a single fire"):
        // 100→900 crosses 250/500/750 — a coarse jump fires once, not three times.
        ConditionEvaluator.evaluate(pp, SignalMap.empty, elapsedMs = 900L, previousElapsedMs = 100L) shouldBe true

    describe("Negate"):
      val alwaysOff = Condition.Status(Tag("NO_SUCH_TAG"))

      it("inverts a false condition to true"):
        val cond = Condition.Negate(alwaysOff)
        ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L) shouldBe true

      it("inverts a true condition to false"):
        val on   = Condition.Status(xoTag)
        val cond = Condition.Negate(on)
        ConditionEvaluator.evaluate(cond, SignalMap.of(xoTag.value -> 1.0), 0L) shouldBe false

    describe("And"):
      val t = Condition.Status(xoTag)
      val f = Condition.Status(Tag("MISSING"))

      it("is true only when both children are true"):
        val cond = Condition.And(t, t)
        ConditionEvaluator.evaluate(cond, SignalMap.of(xoTag.value -> 1.0), 0L) shouldBe true

      it("is false when left is false"):
        val cond = Condition.And(f, t)
        ConditionEvaluator.evaluate(cond, SignalMap.of(xoTag.value -> 1.0), 0L) shouldBe false

      it("is false when right is false"):
        val cond = Condition.And(t, f)
        ConditionEvaluator.evaluate(cond, SignalMap.of(xoTag.value -> 1.0), 0L) shouldBe false

    describe("Or"):
      val t = Condition.Status(xoTag)
      val f = Condition.Status(Tag("MISSING"))

      it("is true when left is true"):
        val cond = Condition.Or(t, f)
        ConditionEvaluator.evaluate(cond, SignalMap.of(xoTag.value -> 1.0), 0L) shouldBe true

      it("is true when right is true"):
        val cond = Condition.Or(f, t)
        ConditionEvaluator.evaluate(cond, SignalMap.of(xoTag.value -> 1.0), 0L) shouldBe true

      it("is false when both children are false"):
        val cond = Condition.Or(f, f)
        ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L) shouldBe false

    describe("Xor"):
      val t = Condition.Status(xoTag)
      val f = Condition.Status(Tag("MISSING"))

      it("is false when both are true"):
        val cond = Condition.Xor(t, t)
        ConditionEvaluator.evaluate(cond, SignalMap.of(xoTag.value -> 1.0), 0L) shouldBe false

      it("is true when left is true and right is false"):
        val cond = Condition.Xor(t, f)
        ConditionEvaluator.evaluate(cond, SignalMap.of(xoTag.value -> 1.0), 0L) shouldBe true

      it("is true when left is false and right is true"):
        val cond = Condition.Xor(f, t)
        ConditionEvaluator.evaluate(cond, SignalMap.of(xoTag.value -> 1.0), 0L) shouldBe true

      it("is false when both are false"):
        val cond = Condition.Xor(f, f)
        ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L) shouldBe false

    describe("TimerOver"):
      val cond = Condition.TimerOver("t_fill", Threshold.Literal(30.0))

      it("is false when the timer count is below the threshold"):
        ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L, timerCounts = Map("t_fill" -> 29)) shouldBe false

      it("is true when the timer count equals the threshold"):
        ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L, timerCounts = Map("t_fill" -> 30)) shouldBe true

      it("is true when the timer count exceeds the threshold"):
        ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L, timerCounts = Map("t_fill" -> 99)) shouldBe true

      it("is false when the timer key is absent (defaults to 0)"):
        ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L, timerCounts = Map.empty) shouldBe false

      it("resolves a Param threshold"):
        val paramCond = Condition.TimerOver("t_fill", Threshold.Param(ParamRef("Max level")))
        ConditionEvaluator.evaluate(paramCond, SignalMap.empty, 0L,
          params = Map("Max level" -> 45.0), timerCounts = Map("t_fill" -> 45)) shouldBe true

  // ── Dot-notation inner EM parameter tags (M26.4) ──────────────────────────

  describe("ConditionEvaluator — dot-notation inner EM parameter tags (M26.4)"):

    it("Status with dot-notation tag reads from params map"):
      val cond = Condition.Status(Tag("pump01.RunFlag"))
      ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L, params = Map("pump01.RunFlag" -> 1.0)) shouldBe true

    it("Status with dot-notation tag is false when param is zero"):
      val cond = Condition.Status(Tag("pump01.RunFlag"))
      ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L, params = Map("pump01.RunFlag" -> 0.0)) shouldBe false

    it("Status with dot-notation tag is false when param is absent"):
      val cond = Condition.Status(Tag("pump01.RunFlag"))
      ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L, params = Map.empty) shouldBe false

    it("OverThreshold with dot-notation tag reads from params"):
      val cond = Condition.OverThreshold(Tag("pump01.RunHours"), Threshold.Literal(500.0))
      ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L, params = Map("pump01.RunHours" -> 750.0)) shouldBe true

    it("OverThreshold with dot-notation tag is false when param is below threshold"):
      val cond = Condition.OverThreshold(Tag("pump01.RunHours"), Threshold.Literal(500.0))
      ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L, params = Map("pump01.RunHours" -> 100.0)) shouldBe false

    it("BelowThreshold with dot-notation tag reads from params"):
      val cond = Condition.BelowThreshold(Tag("pump01.RunHours"), Threshold.Literal(500.0))
      ConditionEvaluator.evaluate(cond, SignalMap.empty, 0L, params = Map("pump01.RunHours" -> 100.0)) shouldBe true

    it("non-dot tags still resolve from signals (no regression)"):
      val cond = Condition.Status(Tag("LS-01"))
      ConditionEvaluator.evaluate(cond, SignalMap.of("LS-01" -> 1.0), 0L) shouldBe true
