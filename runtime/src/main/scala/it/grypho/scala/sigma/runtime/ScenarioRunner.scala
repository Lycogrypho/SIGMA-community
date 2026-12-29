package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*

/** One expectation, checked (M38.7). */
final case class AssertionResult(
    tick:     Int,
    expected: String,
    actual:   String,
    passed:   Boolean
)

/** What running one [[it.grypho.scala.sigma.core.behavior.Scenario Scenario]] proved.
  *
  * `error` is set only when the scenario could not be run at all — a missing
  * phase, or an expectation at a tick the run never reaches. That is distinct from failing: a scenario that ran and disagreed
  * has results to read, while one that never ran has nothing to say about the
  * logic, and conflating them would report a typo as a behavioural regression.
  */
final case class ScenarioResult(
    name:    String,
    passed:  Boolean,
    results: Vector[AssertionResult] = Vector.empty,
    error:   Option[String]          = None
)

/** Replays a [[it.grypho.scala.sigma.core.behavior.Scenario Scenario]] against the phase runner and checks its expectations
  * (M38.7).
  *
  * **Headless on purpose**: no OPC server, no browser, no operator. That is what
  * makes a scenario an acceptance test rather than a demo — it runs in
  * `sbt test`, in CI, and in a `sigma` command, against the same
  * [[CellRun]] the interactive simulation uses, so a scenario cannot pass against a
  * different engine from the one the HMI shows. Since SIGMA F_0047 that is the whole cell:
  * every phased unit on one clock, the scenario's starts started, injections cell-wide.
  *
  * Simulated time is deterministic (SIGMA §5.15), so a replay is reproducible: the
  * same scenario against the same model always yields the same results.
  */
object ScenarioRunner:

  /** Tick period, matching the generated `Tick_1s` contract and M24's
    * one-count-per-second timers. A scenario counts ticks, not milliseconds,
    * precisely so it does not depend on this. */
  private val PeriodMs = 1000L

  /** Run `scenario` against `cells`, in the project's `modes`.
    *
    * Injections land at the **start** of their tick and expectations are checked
    * at its **end**, so `inject(tick = 1)` and `expect(tick = 1)` describe cause
    * and effect in the order they read.
    */
  def run(
      cells:    Vector[ProcessCell],
      scenario: Scenario,
      modes:    Vector[UnitMode] = UnitMode.standard,
      wiring:   InterfaceWiring  = InterfaceWiring.none
  ): ScenarioResult =
    val built = for
      _    <- Either.cond(scenario.starts.nonEmpty, (), "the scenario starts no unit")
      _    <- scenario.tickProblems.headOption.toLeft(())   // F_0017 — skipped, they would pass unchecked
      // SIGMA F_0056 — a received signal from another cell is set by an injection on its name.
      run  <- CellRun.of(cells, scenario.cell, modes, wiring, scenario.starts.map(s => s.unit -> s.phase).toMap)
    yield run
    built match
      case Left(why) => ScenarioResult(scenario.name, passed = false, error = Some(why))
      case Right(run) =>
        // Drive each started unit out of Stopped exactly as an operator would: from
        // Stopped, `Start` alone does nothing — `Reset` reaches Idle first.
        scenario.units.foreach { u =>
          val scope = RuntimeTags.unitScope(scenario.cell, u)
          run.write(Tag(scope + RuntimeValueSource.cmdTag(PhaseCommand.Reset)), BoolSignal(true))
          run.write(Tag(scope + RuntimeValueSource.cmdTag(PhaseCommand.Start)), BoolSignal(true))
        }

        val byTick   = scenario.injections.groupBy(_.tick)
        val expected = scenario.expectations.groupBy(_.tick)
        val results  = Vector.newBuilder[AssertionResult]
        def checkAll(tick: Int): Unit =
          expected.getOrElse(tick, Vector.empty).foreach(e => results += check(run, scenario, e))

        // Tick 0 is the state after start-up and before any tick, so an
        // expectation there is legitimate and is checked before stepping.
        checkAll(0)
        for tick <- 1 to scenario.ticks do
          byTick.getOrElse(tick, Vector.empty).foreach: inj =>
            run.write(inj.tag, RealSignal(inj.value.toFloat))
          run.stepOnce(PeriodMs)
          checkAll(tick)

        val rs = results.result()
        ScenarioResult(scenario.name, passed = rs.forall(_.passed), results = rs)

  /** Compare one expectation against its unit's current state. An expectation whose unit
    * cannot be told (several started, none named) fails and says so — `Validate` refuses it
    * first, but a run must not pass it by checking some other unit. */
  private def check(run: CellRun, scenario: Scenario, e: ScenarioExpectation): AssertionResult =
    val unit = scenario.unitOf(e)
    unit.flatMap(run.source) match
      case None =>
        AssertionResult(e.tick, describe(e.outerState, e.subStatus, unit),
          s"no started unit ${unit.fold("named")(u => s"'$u'")}", passed = false)
      case Some(vs) =>
        val snap        = vs.snapshot
        val actualOuter = snap.phaseState.toString
        val actualSub   = snap.activeSubStatuses.get(actualOuter.toLowerCase)
        // A sub-status expectation is additional, not alternative: pinning one and
        // getting the right sub-status of the wrong outer state is still a failure.
        AssertionResult(
          tick     = e.tick,
          expected = describe(e.outerState, e.subStatus, e.unit),
          actual   = describe(actualOuter, actualSub, e.unit),
          passed   = actualOuter == e.outerState && e.subStatus.forall(actualSub.contains)
        )

  /** `Outer/sub`, prefixed with the unit when the expectation names one. */
  private def describe(outer: String, sub: Option[String], unit: Option[String]): String =
    unit.fold("")(u => s"$u: ") + sub.fold(outer)(s => s"$outer/$s")
