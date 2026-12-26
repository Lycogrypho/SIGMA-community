package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{Condition, ConditionCatalog, ProcessUnit, Tag, Threshold}

/** The one compiler of a [[it.grypho.scala.sigma.core.behavior.Condition Condition]] to the
  * PERMIT side of a boolean expression (TRUE = allowed to operate), shared by the ST, SCL and L5X
  * backends and TIA's I/O list (SIGMA F_0126). Each kept its own copy of the walk until then.
  *
  * A named reference is inlined from the scope's catalog (M35.4), and `visiting` stops a cycle
  * that slipped past validation. A permit that cannot be computed denies: a cycle and an
  * unresolved reference both compile to `FALSE`, a parameter no variable holds to
  * [[ParamVars.unresolved]]. A cycle compiled to `TRUE` until SIGMA F_0126.
  */
private[generators] object PermitExpr:

  /** What the backends spell differently.
    *
    * @param io          a field tag as the condition reads it
    * @param real        a REAL literal
    * @param timer       a phase timer's variable
    * @param timerAsReal a timer variable compared with a REAL parameter
    * @param fault       module `tag`'s fault `member`
    * @param commLost    interface `name`'s lost link
    *
    * A clock, a square wave or a pulse needs no entry: it reads the scope's unit clock, the same
    * formula on every backend ([[Temporal]], SIGMA F_0132).
    */
  final case class Dialect(
      io:          Tag => String,
      real:        Double => String,
      timer:       String => String,
      timerAsReal: String => String,
      fault:       (Tag, String) => String,
      commLost:    String => String)

  /** A unit's clock as a condition reads it (SIGMA F_0132): the milliseconds since the run started or
    * the unit's last hand-off, and the same one scan earlier, each as the backend spells it. */
  final case class UnitClock(elapsed: String, previous: String)

  /** The temporal conditions, compiled for real the same on every backend (SIGMA F_0132, decided
    * 2026-12-13). The simulation is the reference: `ConditionEvaluator` reads `elapsedMs` and
    * `previousElapsedMs` with exactly the formulas below, so [[holds]] restates them in Scala
    * and `TemporalRuntimeAgreementSpec` (examples) checks the two agree tick by tick.
    *
    * A unit's clock is a DINT of milliseconds, so a period beyond it, or one of zero (a `MOD`
    * by zero faults a PLC), compiles to a denial; validation refuses a zero period anyway. */
  object Temporal:

    /** The largest millisecond count a PLC clock holds: DINT, and the timers' maximum preset. */
    val MaxMs: Long = Int.MaxValue.toLong

    /** The names of `unit`'s clock, shared by every backend before its own spelling: the
      * milliseconds, their previous value, the restart request, and the timer. */
    final case class Names(elapsed: String, previous: String, restart: String, timer: String)

    def names(unitId: String): Names =
      val u = PlcIdentifiers.ident(unitId)
      Names(s"${u}_ElapsedMs", s"${u}_PrevElapsedMs", s"${u}_ClockRestart", s"${u}_Clock")

    /** `unit`'s clock for a [[CondScope]], each name through `spell` (SCL reaches it in a data
      * block); none for a unit that uses no temporal condition, which declares no clock. */
    def clockOf(unit: ProcessUnit, spell: String => String = identity): Option[UnitClock] =
      Option.when(uses(unit.conditions)) {
        val n = names(unit.id)
        UnitClock(spell(n.elapsed), spell(n.previous))
      }

    /** The timer's preset, the largest a TON takes: 2^31 - 1 ms. */
    val IecPreset = "T#24D20H31M23S647MS"

    /** Whether a condition of `catalog` is, or is built from, a temporal one: the units that
      * need a clock. A reference resolves within the catalog, so a catalog-level look suffices. */
    def uses(catalog: ConditionCatalog): Boolean = catalog.byName.values.exists(contains)

    /** The units of `units` that keep a clock, in order. */
    def clocked(units: Vector[ProcessUnit]): Vector[ProcessUnit] = units.filter(u => uses(u.conditions))

    private def contains(c: Condition): Boolean = c match
      case Condition.Clock(_) | Condition.SquareWave(_, _) | Condition.PeriodicPulse(_) => true
      case Condition.Negate(i)                                                       => contains(i)
      case Condition.And(l, r)                                                       => contains(l) || contains(r)
      case Condition.Or(l, r)                                                        => contains(l) || contains(r)
      case Condition.Xor(l, r)                                                       => contains(l) || contains(r)
      case _                                                                         => false

    private def outOfRange(p: Long): Boolean = p <= 0 || p > MaxMs

    /** The square wave's high time, computed as the runtime computes it. */
    private def high(p: Long, duty: Double): Long = (duty * p).toLong

    /** `c` over the clock `k`. `PeriodicPulse` compares period starts through `MOD`, not `/`:
      * Logix rounds an integer division, and the pulse must fire where the runtime's does. */
    def expr(c: Condition, k: UnitClock): String =
      val (e, r) = (k.elapsed, k.previous)
      c match
        case Condition.Clock(p) =>
          if p.millis > MaxMs then s"FALSE (* SIGMA:TODO clock period ${p.millis} ms is beyond the PLC clock *)"
          else s"($e >= ${math.max(p.millis, 0L)})"
        case Condition.SquareWave(p, duty) =>
          if outOfRange(p.millis) then s"FALSE (* SIGMA:TODO square-wave period ${p.millis} ms *)"
          else s"(($e MOD ${p.millis}) < ${high(p.millis, duty)})"
        case Condition.PeriodicPulse(p) =>
          if outOfRange(p.millis) then s"FALSE (* SIGMA:TODO pulse period ${p.millis} ms *)"
          else s"(($e > 0) AND (($e - ($e MOD ${p.millis})) > ($r - ($r MOD ${p.millis}))))"
        case other => s"FALSE (* SIGMA:TODO not a temporal condition: ${GeneratedText.comment(other.toString)} *)"

    /** [[expr]] evaluated, in the same integer arithmetic. */
    def holds(c: Condition, elapsed: Long, previous: Long): Boolean = c match
      case Condition.Clock(p)            => p.millis <= MaxMs && elapsed >= math.max(p.millis, 0L)
      case Condition.SquareWave(p, duty) => !outOfRange(p.millis) && elapsed % p.millis < high(p.millis, duty)
      case Condition.PeriodicPulse(p)    =>
        !outOfRange(p.millis) && elapsed > 0 && (elapsed - elapsed % p.millis) > (previous - previous % p.millis)
      case _                             => false

  /** A module fault as `scope` reads it, the record's member when no SCADA copy names it. */
  def scopedFault(scope: CondScope)(t: Tag, m: String): String =
    scope.io(TagReads.faultKey(t.value, m)).getOrElse(TagReads.noFault(t.value, m))

  /** A lost link as `scope` reads it. */
  def scopedCommLost(scope: CondScope)(n: String): String =
    scope.io(TagReads.commLostKey(n)).getOrElse(TagReads.noLink(n))

  def compile(c: Condition, scope: CondScope, d: Dialect, visiting: Set[String] = Set.empty): String =
    def rec(x: Condition): String = compile(x, scope, d, visiting)
    def param(name: String)(use: String => String): String =
      scope.param(name).fold(ParamVars.unresolved(name))(use)
    def cmt(s: String): String = GeneratedText.comment(s)
    c match
      case Condition.Status(t)                                => d.io(t)
      case Condition.OverThreshold(t, Threshold.Literal(v))  => s"(${d.io(t)} > ${d.real(v)})"
      case Condition.OverThreshold(t, Threshold.Param(p))    => param(p.name)(v => s"(${d.io(t)} > $v)")
      case Condition.BelowThreshold(t, Threshold.Literal(v)) => s"(${d.io(t)} < ${d.real(v)})"
      case Condition.BelowThreshold(t, Threshold.Param(p))   => param(p.name)(v => s"(${d.io(t)} < $v)")
      case Condition.Negate(inner)                            => s"NOT (${rec(inner)})"
      case Condition.And(l, r)                                => s"(${rec(l)} AND ${rec(r)})"
      case Condition.Or(l, r)                                 => s"(${rec(l)} OR ${rec(r)})"
      case Condition.Xor(l, r)                                => s"(${rec(l)} XOR ${rec(r)})"
      case Condition.TimerOver(ref, Threshold.Literal(v))     =>
        s"(${d.timer(PhaseTimers.varName(ref))} >= ${v.toLong})"
      case Condition.TimerOver(ref, Threshold.Param(p))       =>
        param(p.name)(v => s"(${d.timerAsReal(d.timer(PhaseTimers.varName(ref)))} >= $v)")
      case Condition.Ref(name) =>
        if visiting(name) then s"FALSE (* SIGMA:TODO condition cycle at '${cmt(name)}' *)"
        else scope.catalog.byName.get(name) match
          case Some(target) => compile(target, scope, d, visiting + name)
          case None         => s"FALSE (* SIGMA:TODO unresolved condition ref: ${cmt(name)} *)"
      case Condition.CmFault(t, m) => d.fault(t, m)
      case Condition.CommLost(n)   => d.commLost(n)
      // SIGMA F_0132 — against the unit's clock; a unit without one declares no temporal condition,
      // so this denial is only reached by a scope built without its unit.
      case Condition.Clock(_) | Condition.SquareWave(_, _) | Condition.PeriodicPulse(_) =>
        scope.clock.fold("FALSE (* SIGMA:TODO no unit clock in this scope *)")(Temporal.expr(c, _))
