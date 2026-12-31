package it.grypho.scala.sigma.core.behavior

/** What a model holds that is allowed and probably not meant (F_0091). [[Validate]] refuses what cannot
  * be right; a note refuses nothing, and is shown beside the outcome by `sigma validate` and by a
  * generate run.
  */
object ModelNotes:

  /** One line for each thing to note in `cells`, which are flattened, so that a class-bound unit's
    * phases are seen. */
  def of(cells: Iterable[ProcessCell]): Vector[String] =
    for
      cell  <- cells.toVector
      unit  <- cell.units
      phase <- unit.phases.phases
      note  <- exitsWithoutEffect(phase)
    yield s"cell '${cell.name}' / unit '${unit.id}' / phase '${phase.name}' / $note"

  /** The transitions of `phase` that leave a transitional state. It advances by itself, so such an exit
    * moves nothing: the simulation and the generated code only start the sub-statuses again (F_0069).
    * One that is parked on `AlwaysFalse` is never taken, wherever it stands. */
  private def exitsWithoutEffect(phase: Phase): Vector[String] =
    for
      state      <- OuterStateRegistry.all.filter(_.isTransitional)
      next       <- state.autoNext.map(OuterStateRegistry.label).toVector
      transition <- transitions(phase.slot(state.key))
      if transition.condition != ConditionRef.AlwaysFalse
      target     <- exit(transition.target)
    yield s"${state.key}: the transition to $target has no effect, because ${state.label} goes on to $next " +
      "by itself. Put it in a stable state, such as Execute"

  private def transitions(slot: PhaseSlot): Vector[Transition] = slot match
    case PhaseSlot.Machine(_, transitions) => transitions
    case _: PhaseSlot.Flat                 => Vector.empty

  /** `target` in words, when it leaves the state. */
  private def exit(target: TransitionTarget): Option[String] = target match
    case TransitionTarget.ToSubStatus(_)    => None
    case TransitionTarget.ToOuterState(key) => Some(s"state '$key'")
    case TransitionTarget.ToPhase(name)     => Some(s"phase '$name'")
