package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.{ConditionCatalog, ConditionRef, DeviceStatus, Phase, PhaseSlot, Transition, TransitionTarget}

/** Resolves the active [[EmActivation]] vector for a `Phase` in a given
  * [[PhaseState]].
  *
  * Each ISA-88 outer state that carries active EM behaviour has a corresponding
  * field on `Phase` (`execute`, `aborting`, etc.).  This object maps the current
  * state to that field and converts each `DeviceStatus` entry to an [[EmActivation]].
  *
  * The six stable wait states (Stopped, Idle, Complete, Aborted) carry no device
  * assignments; the returned vector is empty — the phase runner leaves EMs in
  * whatever state they were last assigned.
  */
object PhaseInnerExecutor:

  /** Return the [[EmActivation]] vector that the phase specifies for `state`.
    *
    * Only EMs explicitly listed in that state's `DeviceStatus` assignments appear
    * in the result.  EMs not mentioned are implicitly idle; the phase runner
    * (M1.5) is responsible for merging with the full EM list.
    */
  def resolve(
      phase: Phase,
      state: PhaseState,
      params: Map[String, Double] = Map.empty
  ): Vector[EmActivation] =
    import PhaseState.*
    val assignments = state match
      case Execute    => phase.execute.assignments
      case Aborting   => phase.aborting.assignments
      case Resetting  => phase.resetting.assignments
      case Starting   => phase.starting.assignments
      case Completing => phase.completing.assignments
      case Holding    => phase.holding.assignments
      case Held       => phase.held.assignments
      case _          => Vector.empty   // Stopped, Idle, Complete, Aborted
    assignments.map(activationOf(_, params))

  /** One assignment, with its parameter wiring resolved to values (M37.6).
    *
    * The simulation holds a value for every declared parameter (SIGMA F_0004, [[ParamValues]]),
    * so a wired name finds one. A caller passing no values gets the wiring **omitted
    * rather than defaulted**: the EM keeps whatever it had, as a retained PLC input
    * does — inventing a zero here would make simulation disagree with the PLC. */
  private def activationOf(ds: DeviceStatus, params: Map[String, Double]): EmActivation =
    EmActivation.active(
      ds.device.id,
      ds.status.name,
      ds.params.flatMap((from, to) => params.get(from).map(to -> _))
    )

  /** Step one tick of an inner machine slot.
    *
    * For a `Flat` slot, returns the flat activations with no sub-status tracking.
    * For a `Machine` slot, evaluates the first matching transition and advances the
    * active sub-status (or fires a `ToOuterState` / `ToPhase` arc).
    *
    * @return (activations, newActiveSubStatus, outerStateKey, targetPhase)
    *         - `newActiveSubStatus` is `None` for Flat slots or after a `ToOuterState`/`ToPhase` arc fires
    *         - `outerStateKey` is `Some(key)` only when a `ToOuterState` arc fires
    *         - `targetPhase` is `Some(name)` only when a `ToPhase` arc fires (M28); resolving it is
    *           the caller's job — this object has no visibility of sibling phases
    */
  def step(
      slot:            PhaseSlot,
      activeSubStatus: Option[String],
      catalog:         ConditionCatalog,
      signals:         SignalMap,
      elapsedMs:       Long,
      params:          Map[String, Double] = Map.empty,
      timerCounts:     Map[String, Int]   = Map.empty
  ): (Vector[EmActivation], Option[String], Option[String], Option[String]) =
    slot match
      case PhaseSlot.Flat(assignments) =>
        (assignments.map(activationOf(_, params)), None, None, None)
      case PhaseSlot.Machine(subStatuses, transitions) =>
        if subStatuses.isEmpty then (Vector.empty, None, None, None)
        else
          val currentSS = activeSubStatus
            .flatMap(name => subStatuses.find(_.name == name))
            .getOrElse(subStatuses.head)
          val activations = currentSS.assignments.map(activationOf(_, params))
          val fired = transitions.find: t =>
            // ConditionRef.AlwaysTrue is a sentinel, not a catalog entry: an unguarded
            // arc always fires. Interlocks have special-cased it since M11; without the
            // same treatment here a "just advance" arc would look up a name that is
            // deliberately absent from the catalog, and be silently dead.
            if t.condition == ConditionRef.AlwaysTrue then true
            else catalog.byName.get(t.condition.name).exists: cond =>
              // The catalog goes in too, or a `Ref` inside the guard resolves against
              // the empty default and throws (SIGMA F_0043).
              ConditionEvaluator.evaluate(cond, signals, elapsedMs, params,
                timerCounts = timerCounts, catalog = catalog)
          fired match
            case None =>
              (activations, Some(currentSS.name), None, None)
            case Some(Transition(_, TransitionTarget.ToSubStatus(name))) =>
              (activations, Some(name), None, None)
            case Some(Transition(_, TransitionTarget.ToOuterState(key))) =>
              (activations, None, Some(key), None)
            case Some(Transition(_, TransitionTarget.ToPhase(name))) =>
              (activations, None, None, Some(name))
