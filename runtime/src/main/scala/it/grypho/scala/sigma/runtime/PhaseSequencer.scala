package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.{ConditionCatalog, Phase, UnitMode}

/** Which phase of a unit is in control, plus the last snapshot of every phase.
  *
  * `snapshots` retains an entry per phase that has run, so a completed or aborted
  * phase keeps its final state for display after control has moved on.  A phase
  * absent from the map has never run and starts from a fresh snapshot.
  */
final case class SequencerState(
    activePhase: String,
    snapshots:   Map[String, RuntimeSnapshot] = Map.empty
):
  /** The active phase's snapshot, or a fresh one if it has not run yet. */
  def activeSnapshot: RuntimeSnapshot =
    snapshots.getOrElse(activePhase, RuntimeSnapshot.initial())

  /** This state with the active phase's snapshot replaced — how the simulation
    * records a mode change, a refusal or an injected signal (SIGMA F_0008). */
  def withActiveSnapshot(s: RuntimeSnapshot): SequencerState =
    copy(snapshots = snapshots + (activePhase -> s))

/** Unit-level phase orchestration (M28): runs exactly one phase at a time and
  * moves control between phases when a [[it.grypho.scala.sigma.core.behavior.TransitionTarget.ToPhase]]
  * arc fires.
  *
  * This is the stateful counterpart to [[PhaseRunner]], which stays single-phase and
  * cannot see a unit's other phases.  When the active phase requests a hand-off,
  * the target becomes active **from its first state** — a phase always starts from
  * the beginning when control passes to it, regardless of any leftover state from a
  * previous run.
  *
  * **The simulation runs through here (SIGMA F_0008).** [[RuntimeValueSource]] used to
  * carry its own copy of the hand-off rule, and the two had already drifted: this
  * object reset the incoming phase's signal readings, the simulation kept them. The
  * simulation was right — a hand-off changes who is in control, not what the
  * sensors read — so that is now the one rule, in [[handOff]], and the simulation's
  * tick is [[advance]].
  *
  * A hand-off request naming a phase absent from `phases` is dropped (the active
  * phase simply keeps its settled snapshot).  `Validate` rejects such a model up
  * front, but the runtime does not assume its input was validated.
  *
  * Only one phase is active per unit; concurrent phases are out of scope (SIGMA §3.28).
  */
object PhaseSequencer:

  /** Seed state for a unit: `phases.head` in control, nothing run yet. */
  def initial(phases: Vector[Phase]): Option[SequencerState] =
    phases.headOption.map(ph => SequencerState(ph.name))

  /** Advance the active phase by one step, switching phases if a hand-off fires.
    *
    * One `PhaseRunner` step and nothing more: a transitional state is left for the
    * next call to settle. [[advance]] is the simulation's full tick.
    *
    * @param phases           every phase of the unit — the hand-off target is resolved against this
    * @param state            sequencer state at the end of the previous tick
    * @param command          operator command for the active phase this tick
    * @param signals          fresh sensor readings for this tick
    * @param elapsedMs        milliseconds elapsed since the active phase started
    * @param conditionCatalog condition definitions for inner-machine transition evaluation
    * @param params           numeric parameter values for condition evaluation
    * @return                 sequencer state at the end of this tick
    */
  def step(
      phases:           Vector[Phase],
      state:            SequencerState,
      command:          Option[PhaseCommand] = None,
      signals:          SignalMap = SignalMap.empty,
      elapsedMs:        Long = 0L,
      conditionCatalog: ConditionCatalog = ConditionCatalog(Map.empty),
      params:           Map[String, Double] = Map.empty
  ): SequencerState =
    phases.find(_.name == state.activePhase) match
      case None => state   // active phase not in the model — nothing to run
      case Some(active) =>
        val (settled, handoff) = PhaseRunner.stepWithHandoff(
          active, state.activeSnapshot, command, signals, elapsedMs, conditionCatalog, params
        )
        handOff(phases, state.withActiveSnapshot(settled), handoff, settled.signals)._1

  /** One simulation tick (SIGMA F_0008): step the active phase, drain transitional
    * states *in the mode*, and resolve a hand-off — what [[RuntimeValueSource]]
    * did inline until it delegated here.
    *
    * The drain asks the mode-aware `autoNext`, so a successor the mode lacks cannot
    * spin the loop forever; `Validate.unitModes` rules that model out, and the
    * check keeps the loop honest if one slips through.
    *
    * @param advanceTimers false for an operator command, which is an out-of-band
    *                      step: a timer count is a tick (SIGMA §5.15)
    * @return the new state, and whether control changed hands this tick — the
    *         caller resets its phase clock when it did
    */
  def advance(
      phases:           Vector[Phase],
      state:            SequencerState,
      command:          Option[PhaseCommand],
      signals:          SignalMap,
      elapsedMs:        Long,
      conditionCatalog: ConditionCatalog,
      params:           Map[String, Double] = Map.empty,
      advanceTimers:    Boolean = true,
      mode:             UnitMode = UnitMode.Producing
  ): (SequencerState, Boolean) =
    phases.find(_.name == state.activePhase) match
      case None => (state, false)
      case Some(active) =>
        def run(from: RuntimeSnapshot, cmd: Option[PhaseCommand], readings: SignalMap) =
          PhaseRunner.stepWithHandoff(active, from, cmd, readings, elapsedMs,
            conditionCatalog, params, advanceTimers, mode)
        var (settled, handoff) = run(state.activeSnapshot, command, signals)
        while handoff.isEmpty && PhaseStateMachine.autoNext(settled.phaseState, mode).isDefined do
          val stepped = run(settled, None, settled.signals)
          settled = stepped._1
          handoff = stepped._2
        handOff(phases, state.withActiveSnapshot(settled), handoff, settled.signals)

  /** Reset-on-handoff — the one definition (SIGMA F_0008).
    *
    * A hand-off to a phase in `phases` makes it active, starting from its first
    * state with the current signal readings: the plant did not change because
    * control moved. A target absent from the model is dropped. Returns whether
    * control changed hands. */
  private def handOff(
      phases:  Vector[Phase],
      settled: SequencerState,
      handoff: Option[String],
      signals: SignalMap
  ): (SequencerState, Boolean) =
    handoff.filter(name => phases.exists(_.name == name)) match
      case None => (settled, false)
      case Some(target) =>
        (settled.copy(activePhase = target,
                      snapshots   = settled.snapshots + (target -> RuntimeSnapshot.initial(signals))),
         true)
