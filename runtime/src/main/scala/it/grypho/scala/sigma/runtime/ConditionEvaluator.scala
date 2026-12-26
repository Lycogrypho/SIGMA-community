package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.{Condition, ConditionCatalog, RuntimeTags, Threshold, TimerKind}

/** Evaluates a [[core.behavior.Condition]] against a runtime [[SignalMap]].
  *
  * All condition kinds are handled, including combinators:
  *   - `Clock`          — true when `elapsedMs` ≥ the configured period
  *   - `Status`         — true when the tag's digital signal is ON (non-zero)
  *   - `OverThreshold`  — true when the tag's value strictly exceeds the limit
  *   - `BelowThreshold` — true when the tag's value is strictly below the limit
  *   - `SquareWave`     — true during the high part of a periodic square wave
  *   - `PeriodicPulse`  — true on the tick that crosses a period boundary
  *   - `Negate`         — logical NOT of the inner condition
  *   - `And`/`Or`/`Xor` — logical combinators over two child conditions
  *   - `Ref`            — another entry of the same catalog, by name (M35.4)
  *   - `CmFault`        — a module's fault, held by the run under `fault/<tag>/<member>` (SIGMA F_0101)
  *   - `CommLost`       — an interface's lost link, the signal `iface/<name>/CommLost` (SIGMA F_0101)
  *
  * `Ref` is why [[evaluate]] takes a `catalog`: a reference is resolved against
  * the unit's own [[core.behavior.ConditionCatalog]] at evaluation time, so
  * editing a named condition changes every user of it. The parameter is defaulted
  * to an empty catalog, which is correct for the many call sites evaluating a
  * self-contained condition — a `Ref` reaching one of those throws rather than
  * quietly reading false.
  *
  * `Threshold.Param` references are resolved from the `params` map, keyed by the
  * name the condition writes: `emPath.x` for an EM's parameter, bare `x` for the
  * running phase's (SIGMA F_0004, SIGMA DesignNotes §5.44) — the map
  * [[ParamValues.forPhase]] builds. A missing entry is a programming error:
  * `Validate.processCell` should have caught it; the evaluator throws
  * [[IllegalArgumentException]] to surface the mistake at the earliest possible point.
  *
  * `PeriodicPulse` is **edge-triggered**: it fires on the tick during which the
  * elapsed time crosses into a new period, rather than only when `elapsedMs` is
  * an exact multiple of the period.  This matters when the runtime step does not
  * evenly divide the period (e.g. 100 ms ticks against a 250 ms period): exact
  * divisibility would never hold and the pulse would never fire.  The crossing
  * is detected against `previousElapsedMs`; when it is left at its default
  * (`-1`, "unknown"), the previous tick is assumed to be `elapsedMs - 1`, which
  * reproduces the exact-multiple semantics for one-shot/stateless evaluation.
  */
object ConditionEvaluator:

  /** Evaluate `cond` against the given runtime context.
    *
    * @param cond              condition from the unit's [[core.behavior.ConditionCatalog]]
    * @param signals           current field-signal snapshot
    * @param elapsedMs         milliseconds elapsed since the phase started (used by Clock / SquareWave / PeriodicPulse)
    * @param params            parameter values by the name a condition writes (`emPath.x`, or bare `x`)
    * @param previousElapsedMs elapsed time at the previous tick, for edge-triggered
    *                          `PeriodicPulse`; `-1` (default) means "unknown" and is
    *                          treated as `elapsedMs - 1`
    */
  def evaluate(
      cond:              Condition,
      signals:           SignalMap,
      elapsedMs:         Long,
      params:            Map[String, Double] = Map.empty,
      previousElapsedMs: Long                = -1L,
      timerCounts:       Map[String, Int]    = Map.empty,
      catalog:           ConditionCatalog    = ConditionCatalog(Map.empty)
  ): Boolean =
    evalIn(cond, signals, elapsedMs, params, previousElapsedMs, timerCounts, catalog, Set.empty)

  /** As [[evaluate]], carrying the set of reference names already being resolved.
    *
    * `visiting` exists only to turn a cyclic catalog into a diagnosable throw
    * rather than a `StackOverflowError`. `Validate` rejects cycles, so reaching
    * this is a programming error — but an overflow names neither the condition
    * nor the loop, which is the whole difficulty when one does occur.
    */
  private def evalIn(
      cond:              Condition,
      signals:           SignalMap,
      elapsedMs:         Long,
      params:            Map[String, Double],
      previousElapsedMs: Long,
      timerCounts:       Map[String, Int],
      catalog:           ConditionCatalog,
      visiting:          Set[String]
  ): Boolean =
    def evaluate(
        cond:              Condition,
        signals:           SignalMap,
        elapsedMs:         Long,
        params:            Map[String, Double] = Map.empty,
        previousElapsedMs: Long                = -1L,
        timerCounts:       Map[String, Int]    = Map.empty
    ): Boolean =
      evalIn(cond, signals, elapsedMs, params, previousElapsedMs, timerCounts, catalog, visiting)
    cond match
      case Condition.Clock(period) =>
        elapsedMs >= period.millis

      case Condition.Status(tag) =>
        if tag.value.contains('.') then params.getOrElse(tag.value, 0.0) != 0.0
        else signals.getOrOff(tag.value).isOn

      case Condition.OverThreshold(tag, threshold) =>
        val tagValue = if tag.value.contains('.') then params.getOrElse(tag.value, 0.0)
                       else signals.getOrOff(tag.value).value
        tagValue > resolveThreshold(threshold, params)

      case Condition.BelowThreshold(tag, threshold) =>
        val tagValue = if tag.value.contains('.') then params.getOrElse(tag.value, 0.0)
                       else signals.getOrOff(tag.value).value
        tagValue < resolveThreshold(threshold, params)

      case Condition.SquareWave(period, dutyCycle) =>
        period.millis > 0 && elapsedMs % period.millis < (dutyCycle * period.millis).toLong

      case Condition.PeriodicPulse(period) =>
        period.millis > 0 && elapsedMs > 0 && {
          val prev = if previousElapsedMs < 0 then elapsedMs - 1 else previousElapsedMs
          // Fire when the integer period index advances since the previous tick.
          elapsedMs / period.millis > prev / period.millis
        }

      // SIGMA F_0145 — the PLC's rule (`PermitExpr`): a literal is a LINT, so truncated; a parameter is
      // compared as REAL with its whole value. Truncating it too held at 5 against 5.5.
      case Condition.TimerOver(timerRef, threshold) =>
        val count = timerCounts.getOrElse(timerRef, 0)
        threshold match
          case Threshold.Literal(v) => count >= v.toLong
          case Threshold.Param(_)   => count.toDouble >= resolveThreshold(threshold, params)

      // SIGMA F_0101 — a module's fault and an interface's lost link, read where the run keeps them:
      // the module's computed or forced fault, and a signal an injection writes.
      case Condition.CmFault(tag, member) =>
        signals.getOrOff(RuntimeTags.cmFault(tag.value, member)).isOn

      case Condition.CommLost(name) =>
        signals.getOrOff(RuntimeTags.commLost(name)).isOn

      case Condition.Negate(inner) =>
        !evaluate(inner, signals, elapsedMs, params, previousElapsedMs, timerCounts)

      case Condition.And(left, right) =>
        evaluate(left, signals, elapsedMs, params, previousElapsedMs, timerCounts) &&
          evaluate(right, signals, elapsedMs, params, previousElapsedMs, timerCounts)

      case Condition.Or(left, right) =>
        evaluate(left, signals, elapsedMs, params, previousElapsedMs, timerCounts) ||
          evaluate(right, signals, elapsedMs, params, previousElapsedMs, timerCounts)

      case Condition.Xor(left, right) =>
        evaluate(left, signals, elapsedMs, params, previousElapsedMs, timerCounts) ^
          evaluate(right, signals, elapsedMs, params, previousElapsedMs, timerCounts)

      // M35.4 — a named reference resolves against the unit's own catalog.
      case Condition.Ref(name) =>
        if visiting(name) then
          throw IllegalArgumentException(
            s"Condition reference cycle at '$name' (chain: ${visiting.mkString(", ")}) — " +
            "verify Validate.processCell was run"
          )
        val target = catalog.byName.getOrElse(name,
          throw IllegalArgumentException(
            s"Condition '$name' not found in the catalog — verify Validate.processCell was run"
          )
        )
        evalIn(target, signals, elapsedMs, params, previousElapsedMs, timerCounts,
               catalog, visiting + name)

  private def resolveThreshold(t: Threshold, params: Map[String, Double]): Double =
    t match
      case Threshold.Literal(v) => v
      case Threshold.Param(ref) =>
        params.getOrElse(ref.name,
          throw IllegalArgumentException(
            s"Parameter '${ref.name}' not found in runtime params — verify Validate.processCell was run"
          )
        )
