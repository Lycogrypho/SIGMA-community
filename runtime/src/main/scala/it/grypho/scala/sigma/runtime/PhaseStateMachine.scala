package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.{CommandRegistry, UnitMode}

import PhaseState.*
import PhaseCommand.*

/** Pure PackML phase state machine — all seventeen states (M42.4).
  *
  * Two complementary functions cover all state transitions:
  *
  *   - [[transition]] handles operator / external commands (Start, Hold, Abort…)
  *     and returns the next state, or `None` when the command is not valid in the
  *     current state (the caller should silently ignore it).
  *
  *   - [[autoNext]] handles the auto-transitions that fire when a *transitional*
  *     state's actions complete: Resetting → Idle, Starting → Execute, etc.
  *     Stable states (Stopped, Idle, Execute, Held, Suspended, Complete,
  *     Aborted) return `None` — they wait for an operator command.
  *
  * Both functions are pure: same inputs always produce the same output, with no
  * mutation or I/O.  The phase runner (M1.5) is responsible for calling them at
  * the right times.
  *
  * === What M42 changed, and why it is not a simplification any more ===
  * Before M42 this machine had eleven states and two documented departures from
  * the standard: `Stop` went straight to `Stopped`, and `Held` + `Restart` went
  * to `Starting`. Both are now conformant, which costs two behaviour changes
  * worth knowing about:
  *
  *   - **A held phase resumes rather than restarts.** `Unhold` (which replaces
  *     `Restart`) goes `Held → Unholding → Execute`, so the `starting` slot does
  *     not run a second time.
  *   - **`Stop` and `Clear` are two-step**, through `Stopping` and `Clearing`.
  *     Both transitional states auto-advance, so the end state is unchanged and
  *     the cost is one scan cycle each.
  *
  * `Suspend` / `Unsuspend` are new and are the external-cause counterpart of
  * `Hold`: a machine suspends because it is starved or blocked, rather than
  * because an operator asked it to pause.
  */
object PhaseStateMachine:

  /** Apply an operator command to the current state, in `mode` (M42.11).
    *
    * A mode declares the states it uses, so a command whose target the mode does
    * not have is ignored exactly as an undefined one is — `Suspend` in a mode
    * without `Suspended` is not an error, it is a command that mode does not
    * offer. Guards are *not* evaluated here: this function is pure over the state
    * machine, and a guard is a condition over plant signals, which only the runner
    * can read. `PhaseRunner` checks the guard before calling.
    *
    * @return `Some(nextState)` when the command is valid in this mode; `None` to
    *         ignore it.
    */
  def transition(state: PhaseState, cmd: PhaseCommand, mode: UnitMode): Option[PhaseState] =
    transition(state, cmd).filter(next => mode.allows(next.toString.toLowerCase))

  /** Apply an operator command with no mode restriction — the full state model.
    *
    * The arcs come from [[core.behavior.CommandRegistry]] rather than a pattern
    * match here, because the three PLC backends have to emit exactly this table
    * and used not to agree with it (M42.12).
    *
    * @return `Some(nextState)` when the command is valid; `None` to ignore it.
    */
  def transition(state: PhaseState, cmd: PhaseCommand): Option[PhaseState] =
    CommandRegistry.target(state.toString.toLowerCase, cmd.toString).flatMap(byKey.get) // get-ok: Map.get as a function

  private val byKey: Map[String, PhaseState] =
    PhaseState.values.map(s => s.toString.toLowerCase -> s).toMap

  /** Auto-transition fired when the current transitional state's actions complete.
    *
    * @return `Some(nextState)` for the five transitional states;
    *         `None` for the six stable states that wait for a command.
    */
  def autoNext(state: PhaseState): Option[PhaseState] =
    state match
      case Resetting    => Some(Idle)
      case Starting     => Some(Execute)
      case Completing   => Some(Complete)
      case Aborting     => Some(Aborted)
      case Clearing     => Some(Stopped)
      case Stopping     => Some(Stopped)
      case Holding      => Some(Held)
      case Unholding    => Some(Execute)
      case Suspending   => Some(Suspended)
      case Unsuspending => Some(Execute)
      case _            => None

  /** `true` for the transitional states that auto-advance when done. */
  def isTransitional(state: PhaseState): Boolean = autoNext(state).isDefined

  /** Where a transitional state advances to *in `mode`* (M42.11).
    *
    * `None` when the mode does not have the successor — which `Validate.unitModes`
    * makes unreachable rather than this function papering over: a mode's state set
    * must be *closed under auto-advance*, so a mode that keeps `Suspending` must
    * keep `Suspended` too. Skipping ahead to some further state instead would mean
    * a machine silently running a state the author had removed, which is worse
    * than the stall it avoids. */
  def autoNext(state: PhaseState, mode: UnitMode): Option[PhaseState] =
    autoNext(state).filter(next => mode.allows(next.toString.toLowerCase))

  /** Whether a machine in `state` may change mode (M42.11).
    *
    * Delegates to [[it.grypho.scala.sigma.core.behavior.UnitMode.allowsModeChange UnitMode.allowsModeChange]], which carries the caveat: the
    * rule is SIGMA's reading, not a quotation, because no free source publishes
    * the standard's. */
  def allowsModeChange(state: PhaseState): Boolean =
    UnitMode.allowsModeChange(state.toString.toLowerCase)
