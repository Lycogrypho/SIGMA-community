package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{Condition, Duration, ParamRef, Threshold}
import it.grypho.scala.sigma.runtime.{ConditionEvaluator, SignalMap}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0132 — the formula every backend compiles a temporal condition to agrees with the
  * simulation, tick by tick. Here, in `examples`, because only its tests see both `runtime` and
  * `generators`; in the generators package because the formula is `private[generators]`. */
class TemporalRuntimeAgreementSpec extends AnyFunSpec with Matchers:

  private val conditions = Vector(
    Condition.Clock(Duration(5000L)),
    Condition.Clock(Duration(250L)),
    Condition.SquareWave(Duration(1000L), 0.3),
    Condition.SquareWave(Duration(250L), 0.5),
    Condition.SquareWave(Duration(1000L), 0.0),
    Condition.SquareWave(Duration(1000L), 1.0),
    Condition.PeriodicPulse(Duration(1000L)),
    Condition.PeriodicPulse(Duration(250L)))

  // A step that divides every period, one that does not (100 ms against 250 ms is the
  // runtime's own edge case for the pulse), and an awkward one.
  for step <- Vector(1000L, 100L, 30L) do
    it(s"agrees with ConditionEvaluator on every tick of a ${step} ms clock"):
      conditions.foreach { c =>
        (1 to 400).foreach { i =>
          val (elapsed, previous) = (i * step, (i - 1) * step)
          withClue(s"$c at $elapsed ms (previous $previous): ") {
            PermitExpr.Temporal.holds(c, elapsed, previous) shouldBe
              ConditionEvaluator.evaluate(c, SignalMap.empty, elapsed, previousElapsedMs = previous)
          }
        }
      }

  // SIGMA F_0145 — `PermitExpr` compiles a literal threshold to `timer >= <LINT literal>`, truncated, and
  // a parameter to `<timer as REAL> >= <param>`, its whole value. The simulation truncated both.
  describe("TimerOver"):

    def plcHolds(count: Int, threshold: Threshold, params: Map[String, Double]): Boolean = threshold match
      case Threshold.Literal(v) => count >= v.toLong
      case Threshold.Param(p)   => count.toDouble >= params(p.name)

    val params = Map("Dwell" -> 5.5, "Whole" -> 5.0)
    val thresholds = Vector(Threshold.Literal(5.0), Threshold.Literal(5.5),
      Threshold.Param(ParamRef("Dwell")), Threshold.Param(ParamRef("Whole")))

    it("agrees with ConditionEvaluator for every count, a fractional parameter included"):
      for threshold <- thresholds; count <- 0 to 8 do
        val c = Condition.TimerOver("t_dwell", threshold)
        withClue(s"$threshold at count $count: ") {
          ConditionEvaluator.evaluate(c, SignalMap.empty, 0L, params, timerCounts = Map("t_dwell" -> count)) shouldBe
            plcHolds(count, threshold, params)
        }
