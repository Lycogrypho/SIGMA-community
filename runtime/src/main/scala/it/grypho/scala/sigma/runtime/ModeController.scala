package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.UnitMode

/** Decides where a unit-mode change may happen (M42.12), and whether a request is
  * applied now or held until then (SIGMA F_0003 16c).
  *
  * A mode change is not a command to the state machine: it re-declares which of
  * the seventeen states the machine may enter from now on. Doing that mid-sequence
  * would pull the state set out from under a running phase — so it is accepted
  * only from a resting state, and only into a mode that has the state the machine
  * is actually in.
  *
  * Every refusal carries a [[Refusal]] rather than a bare `None`: an operator who
  * turns the mode selector and sees nothing move needs to be told whether the
  * machine is busy, the mode unknown, or the target mode simply has nowhere to
  * put the current state.
  *
  * Pure, like the rest of the runtime: the caller owns the current mode.
  */
object ModeController:

  /** The outcome of a mode request (SIGMA F_0003 16c): applied now, or held until the
    * machine reaches a state the requested mode may be entered in. */
  enum ModeRequest:
    case Applied(mode: UnitMode)
    case Pending(mode: UnitMode)

  /** Whether the machine may switch into `target` while in `state`: a resting
    * state, and one `target` has. The one rule for where a change happens —
    * [[change]], [[request]] and the generated PLC code all follow it. */
  def permits(target: UnitMode, state: PhaseState): Boolean =
    target.acceptsChangeIn(state.toString.toLowerCase)

  /** Request `requested` while in `state` (decision 1(a), 2026-10-04).
    *
    * Mid-sequence the request is *held*, not refused: PackML's
    * `UnitModeChangeInProcess` exists because a change is taken at the next point
    * the machine permits it, and the PLC and the simulation share one behaviour
    * (M42.12). The caller keeps the pending mode and re-checks [[permits]] as the
    * state moves. Asking for the mode in force is applied at once — which is also
    * how a held request is cancelled. */
  def request(current: UnitMode, requested: UnitMode, state: PhaseState): ModeRequest =
    if requested.name == current.name || permits(requested, state) then ModeRequest.Applied(requested)
    else ModeRequest.Pending(requested)

  /** Change from `current` to `requested` while the machine sits in `state`.
    *
    * Asking for the mode already in force is always accepted — it changes nothing,
    * so refusing it would report a problem that does not exist.
    *
    * @return the mode now in force, or why the change was declined
    */
  def change(current: UnitMode, requested: UnitMode, state: PhaseState): Either[Refusal, UnitMode] =
    val stateKey = state.toString.toLowerCase
    if requested.name == current.name then Right(current)
    else if !UnitMode.allowsModeChange(stateKey) then
      Left(Refusal(s"mode ${requested.name}",
        s"the machine is in $state; a mode change needs a resting state " +
        s"(${UnitMode.modeChangeStates.toVector.sorted.mkString(", ")})"))
    else if !requested.allows(stateKey) then
      Left(Refusal(s"mode ${requested.name}",
        s"mode ${requested.name} does not have state $state, which the machine is in"))
    else Right(requested)  // exactly where permits(requested, state) holds

  /** As [[change]], resolving the target mode by name against the project's vocabulary.
    *
    * An unknown name is a refusal, not an exception: it reaches here from an HMI
    * selector or an OPC write, neither of which SIGMA controls.
    */
  def change(
      current:   UnitMode,
      requested: String,
      state:     PhaseState,
      modes:     Vector[UnitMode]
  ): Either[Refusal, UnitMode] =
    modes
      .find(_.name == requested)
      .toRight(Refusal(s"mode $requested",
        s"no such mode; this project declares ${modes.map(_.name).mkString(", ")}"))
      .flatMap(change(current, _, state))
