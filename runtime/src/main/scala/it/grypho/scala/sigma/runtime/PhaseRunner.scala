package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.{ConditionCatalog, OuterStateRegistry, Phase, PhaseSlot, TimerKind, UnitMode}

/** Single-tick step function for the ISA-88 phase execution loop.
  *
  * Each call to [[step]] advances the simulation by one tick:
  *
  *   1. Apply the operator command (if any) via [[PhaseStateMachine.transition]].
  *      Invalid commands (not defined for the current state) are silently ignored.
  *   2. If NO command was received and the current state is transitional, auto-advance
  *      to its stable successor (Resetting → Idle, Starting → Execute, etc.).
  *      A command transition is observable for at least one tick before auto-advancing.
  *   3. Compute the [[EmActivation]] vector for the final state via
  *      [[PhaseInnerExecutor.resolve]].
  *   4. Return the updated [[RuntimeSnapshot]].
  *
  * Typical cadence for a fill phase:
  * {{{
  *   Stopped  +Reset → Resetting   (activations: phase.resetting, usually empty)
  *   Resetting+None  → Idle        (activations: empty — stable wait state)
  *   Idle     +Start → Starting    (activations: phase.starting, usually empty)
  *   Starting +None  → Execute     (activations: phase.execute)
  *   Execute  +Abort → Aborting    (activations: phase.aborting)
  *   Aborting +None  → Aborted     (activations: empty — stable wait state)
  *   Aborted  +Clear → Stopped     (activations: empty)
  * }}}
  *
  * All three sub-steps are pure; [[PhaseRunner]] itself carries no state.
  */
object PhaseRunner:

  /** Advance the simulation by one tick, returning the new snapshot only.
    *
    * Convenience wrapper over [[stepWithHandoff]] for the single-phase callers that
    * have no sibling phases to hand off to; any `ToPhase` request is discarded.
    */
  def step(
    phase:            Phase,
    snapshot:         RuntimeSnapshot,
    command:          Option[PhaseCommand] = None,
    signals:          SignalMap = SignalMap.empty,
    elapsedMs:        Long = 0L,
    conditionCatalog: ConditionCatalog = ConditionCatalog(Map.empty),
    params:           Map[String, Double] = Map.empty,
    advanceTimers:    Boolean = true,
    mode:             UnitMode = UnitMode.Producing
  ): RuntimeSnapshot =
    stepWithHandoff(phase, snapshot, command, signals, elapsedMs, conditionCatalog, params,
      advanceTimers, mode)._1

  /** Advance the simulation by one tick, also reporting any cross-phase hand-off request.
    *
    * [[PhaseRunner]] stays single-phase and stateless: it cannot resolve *which* phase
    * should run next (it has no visibility of siblings), only that one was requested.
    * [[PhaseSequencer]] owns that resolution.  When a hand-off fires, the returned
    * snapshot settles to [[PhaseState.Complete]] — a terminal marker for the outgoing
    * phase, so monitoring shows it finished rather than frozen mid-run.
    *
    * @param phase            the phase definition (DeviceStatus assignments per state)
    * @param snapshot         the snapshot at the end of the previous tick
    * @param command          operator command received this tick (None = no command)
    * @param signals          fresh sensor readings for this tick
    * @param elapsedMs        milliseconds elapsed since the phase started
    * @param conditionCatalog condition definitions for inner-machine transition evaluation
    * @param params           numeric parameter values for condition evaluation
    * @param advanceTimers    whether this step advances [[it.grypho.scala.sigma.core.behavior.PhaseTimer PhaseTimer]] counts.  A timer
    *                         count is a *second*, so only the periodic tick of a live
    *                         simulation should advance them (SIGMA §5.15); an out-of-band step —
    *                         an operator command arriving between ticks — passes `false`
    *                         so it cannot inflate a timer.  Defaults to `true`, which is
    *                         correct for a caller stepping at a fixed cadence.
    * @param mode             the unit mode in force (M42.12).  It restricts which states
    *                         are reachable and may gate a command behind a condition;
    *                         defaults to [[it.grypho.scala.sigma.core.behavior.UnitMode.Producing UnitMode.Producing]], the unrestricted mode,
    *                         so a caller that does not model modes is unaffected.
    * @return                 (snapshot at the end of this tick, requested target phase name)
    */
  def stepWithHandoff(
    phase:            Phase,
    snapshot:         RuntimeSnapshot,
    command:          Option[PhaseCommand] = None,
    signals:          SignalMap = SignalMap.empty,
    elapsedMs:        Long = 0L,
    conditionCatalog: ConditionCatalog = ConditionCatalog(Map.empty),
    params:           Map[String, Double] = Map.empty,
    advanceTimers:    Boolean = true,
    mode:             UnitMode = UnitMode.Producing
  ): (RuntimeSnapshot, Option[String]) =
    val refusal  = command.flatMap(refuse(_, snapshot.phaseState, mode, conditionCatalog,
                                          signals, elapsedMs, params, snapshot.timerCounts))
    val afterCmd = command
      .filter(_ => refusal.isEmpty)
      .flatMap(cmd => PhaseStateMachine.transition(snapshot.phaseState, cmd, mode))
    // Auto-advance unless a command actually moved the machine: a command result is
    // visible for at least one tick (so aborting/holding activations are observable),
    // while a command that was refused must not freeze a transitional state — under
    // a mode guard, refusal is the normal case rather than an operator slip.
    val candidateState = afterCmd
      .getOrElse(PhaseStateMachine.autoNext(snapshot.phaseState, mode).getOrElse(snapshot.phaseState))

    val stateKey  = phaseStateKey(candidateState)
    val slot      = slotForState(phase, candidateState)
    val entered   = candidateState != snapshot.phaseState
    val subs      = if entered then entering(snapshot.activeSubStatuses, stateKey) else snapshot.activeSubStatuses
    val activeSub = subs.get(stateKey)

    // Zeroed on the way in, so the tick that enters a state is the first it counts there (F_0074).
    val timersIn =
      if entered && (startsOver(phase, stateKey) || startsOver(phase, phaseStateKey(snapshot.phaseState)))
      then zeroSubstateTimers(phase, snapshot.timerCounts)
      else snapshot.timerCounts

    // Increment timers before evaluating conditions so TimerOver fires at the right tick.
    val incrementedTimers =
      if advanceTimers then incrementTimerCounts(phase, timersIn, candidateState)
      else timersIn

    val (activations, newSub, outerKey, targetPhase) =
      PhaseInnerExecutor.step(slot, activeSub, conditionCatalog, signals, elapsedMs, params,
        timerCounts = incrementedTimers)

    // Inner arcs (ToOuterState / ToPhase) only fire from a stable state, so a
    // command-driven transition stays observable for at least one tick.
    val inStableState = PhaseStateMachine.autoNext(candidateState).isEmpty

    // A ToPhase arc ends this phase: settle to Complete and report the request upward.
    val handoff = targetPhase.filter(_ => inStableState)

    val (finalState, finalActivations, finalSubs) =
      if handoff.isDefined then
        (PhaseState.Complete, activations, updateSubs(subs, stateKey, None))
      else outerKey match
        case Some(key) if inStableState =>
          outerKeyToState(key) match
            case Some(next) =>
              val nextSlot = slotForState(phase, next)
              val nextActivations = nextSlot match
                case PhaseSlot.Flat(a) => a.map(ds => EmActivation.active(ds.device.id, ds.status.name))
                case PhaseSlot.Machine(subs, _) =>
                  subs.headOption.toVector.flatMap(_.assignments.map(ds => EmActivation.active(ds.device.id, ds.status.name)))
              val clearedSubs = entering(updateSubs(subs, stateKey, None), key)
              (next, nextActivations, clearedSubs)
            case None =>
              (candidateState, activations, updateSubs(subs, stateKey, newSub))
        case _ =>
          (candidateState, activations, updateSubs(subs, stateKey, newSub))

    // Reset all timers in the registry's reset state — Resetting; otherwise zero
    // any sub-status timer whose sub-status moved this tick (SIGMA §1.21). The key, not
    // the enum case, so the generators and the PackTags accumulators share it.
    val finalTimers =
      if finalState.toString.toLowerCase == OuterStateRegistry.resetKey then phase.timers.map(_.name -> 0).toMap
      else resetMovedSubstateTimers(phase, incrementedTimers, stateKey, subs, finalSubs)

    val next = RuntimeSnapshot(finalState, finalActivations, signals, elapsedMs,
      snapshot.cmOutputs, finalSubs, finalTimers, mode.name, refusal)
    (next, handoff)

  /** Why `cmd` cannot run now, or `None` when it may (M42.12).
    *
    * Two reasons, in the order an operator would want to hear them: the mode does
    * not offer the command at all, or it does but the condition the author put in
    * front of it is false right now. A command that is simply undefined in this
    * state is *not* a refusal — it is a button that does nothing here, which the
    * state display already explains.
    */
  private def refuse(
      cmd:       PhaseCommand,
      state:     PhaseState,
      mode:      UnitMode,
      catalog:   ConditionCatalog,
      signals:   SignalMap,
      elapsedMs: Long,
      params:    Map[String, Double],
      timers:    Map[String, Int]
  ): Option[Refusal] =
    def offered = PhaseStateMachine.transition(state, cmd, mode).isDefined
    def holds(conditionName: String) =
      catalog.byName.get(conditionName).exists: cond =>
        ConditionEvaluator.evaluate(cond, signals, elapsedMs, params,
          timerCounts = timers, catalog = catalog)

    // The target and the failing guard come out of the tests that find them, so
    // no `.get` depends on a check a later edit could separate from it (SIGMA F_0021).
    PhaseStateMachine.transition(state, cmd).flatMap: target =>
      if !offered then Some(Refusal(cmd.toString, s"mode ${mode.name} does not use state $target"))
      else mode.guardFor(cmd.toString).collect:
        case ref if !holds(ref.name) =>
          Refusal(cmd.toString, s"condition '${ref.name}' is not met in mode ${mode.name}")

  /** A runtime state's registry key. `PhaseState` and [[it.grypho.scala.sigma.core.behavior.OuterStateRegistry OuterStateRegistry]] name
    * the same seventeen states, so the mapping is the enum name lowercased rather
    * than a hand-written table that has to grow with every new state (M42.5). */
  private def phaseStateKey(s: PhaseState): String =
    val key = s.toString.toLowerCase
    if OuterStateRegistry.get(key).isDefined then key else ""

  private def outerKeyToState(key: String): Option[PhaseState] =
    Option.when(OuterStateRegistry.get(key).isDefined)(())
      .flatMap(_ => PhaseState.values.find(_.toString.equalsIgnoreCase(key)))

  /** The slot a state's assignments live in (M42.2).
    *
    * Every state has one now. Before, ten of the seventeen returned an empty slot
    * because `Phase` had nowhere to put their logic, which is why a phase resting
    * in `Aborted` kept commanding whatever `aborting` had left — the defect the
    * milestone exists to fix. */
  private[runtime] def slotForState(phase: Phase, state: PhaseState): PhaseSlot =
    phase.slot(phaseStateKey(state))

  /** The outer states in which a phase-duration timer counts, from the one table
    * that knows (SIGMA §1.20).
    *
    * This read `slotKeySet` until SIGMA §1.20 — "the states a `Phase` can carry logic
    * for", which happened to coincide with "the states a phase is running in"
    * until M42.2 gave *every* state a slot. After that a phase duration accrued
    * while the machine sat in `Stopped`, and the simulation disagreed with the
    * generated code, which had its own hand-written list. Two meanings had been
    * sharing one set; they have their own now. */
  private val activeOuterStateKeys = OuterStateRegistry.runningKeySet

  private def incrementTimerCounts(
      phase:       Phase,
      counts:      Map[String, Int],
      state:       PhaseState
  ): Map[String, Int] =
    val key = phaseStateKey(state)
    if key.isEmpty then counts
    else
      phase.timers.foldLeft(counts): (acc, timer) =>
        val shouldIncrement = timer.kind match
          case TimerKind.PhaseDuration       => activeOuterStateKeys(key)
          case TimerKind.StateDuration(k)    => key == k
          // Whether this state *has* an inner machine, not whether the previous
          // snapshot happened to record a sub-status for it (SIGMA §1.21). The
          // sub-status is assigned by `PhaseInnerExecutor` later in this same
          // step, so keying off the incoming one meant the first tick in a
          // machine slot never counted — the timer read 0 for a tick it ran.
          case TimerKind.SubstateDuration    => isMachine(phase, key)
        if shouldIncrement then acc + (timer.name -> (acc.getOrElse(timer.name, 0) + 1))
        else acc

  /** Whether the slot for `key` is an inner state machine, and so has a
    * sub-status for a [[TimerKind.SubstateDuration]] timer to measure. */
  private def isMachine(phase: Phase, key: String): Boolean =
    phase.slot(key) match
      case _: PhaseSlot.Machine => true
      case _                    => false

  /** `subs` as they are once `key` is entered (F_0074): without that state's own, so that it starts
    * from its first, unless it is the one that resumes; Resetting clears that one too. */
  private def entering(subs: Map[String, String], key: String): Map[String, String] =
    if key == OuterStateRegistry.resetKey then subs - key - OuterStateRegistry.resumeKey
    else if key == OuterStateRegistry.resumeKey then subs
    else subs - key

  /** Whether `key` has sub-statuses and starts them over each time. Every machine of a phase shares
    * the sub-status timers, so they are zeroed when such a state is entered, and when it is left:
    * Execute would otherwise resume with the time spent in Held (F_0074). */
  private def startsOver(phase: Phase, key: String): Boolean =
    key != OuterStateRegistry.resumeKey && isMachine(phase, key)

  private def zeroSubstateTimers(phase: Phase, counts: Map[String, Int]): Map[String, Int] =
    counts ++ phase.timers.collect { case t if t.kind == TimerKind.SubstateDuration => t.name -> 0 }

  /** Zero every sub-status timer whose sub-status changed this tick (SIGMA §1.21).
    *
    * "How long have we been in *this* sub-status" is what the kind means and what
    * its name promises, so the count restarts when the machine moves on. The
    * runtime counted straight through a change until then, which is what a
    * `StateDuration` timer already measures — the two kinds were the same thing.
    *
    * Entering the first sub-status is **not** a change: it is the timer starting, so
    * the tick that enters a machine slot counts as one tick in it rather than
    * resetting to zero; one that moves on, or out, in that same tick is (F_0074).
    * *Leaving* through a transition is a change too: the machine starts over when the
    * phase comes back, so carrying the old count across would report time it did not
    * spend there. Leaving by a command is [[startsOver]]'s.
    */
  private def resetMovedSubstateTimers(
      phase:  Phase,
      counts: Map[String, Int],
      key:    String,
      before: Map[String, String],
      after:  Map[String, String]
  ): Map[String, Int] =
    val first = phase.slot(key) match
      case PhaseSlot.Machine(subStatuses, _) => subStatuses.headOption.map(_.name)
      case _                                 => None
    val moved = before.get(key).orElse(first).exists(was => !after.get(key).contains(was))
    if moved then zeroSubstateTimers(phase, counts) else counts

  private def updateSubs(subs: Map[String, String], key: String, newSub: Option[String]): Map[String, String] =
    if key.isEmpty then subs
    else newSub match
      case Some(name) => subs + (key -> name)
      case None       => subs - key
