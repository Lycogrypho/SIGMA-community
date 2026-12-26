package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.UnitMode

/** The seventeen outer states of a PackML phase state machine (M42.4).
  *
  * A phase begins in [[PhaseState.Stopped]] and is driven by [[PhaseCommand]]s.
  * The normal production path is:
  * {{{
  *   Stopped → Resetting → Idle → Starting → Execute → Completing → Complete
  * }}}
  * with the three branches:
  * {{{
  *   * → Aborting → Aborted → Clearing → Stopped   (fault / operator abort)
  *   Execute → Holding → Held → Unholding → Execute        (operator pause)
  *   Execute → Suspending → Suspended → Unsuspending → …   (starved / blocked)
  * }}}
  * Which of them a machine may take depends on its [[core.behavior.UnitMode]].
  */
enum PhaseState:
  case Clearing, Stopped, Starting, Idle, Suspended, Execute, Stopping,
       Aborting, Aborted,
       Holding, Held, Unholding,
       Suspending, Unsuspending,
       Resetting, Completing, Complete

/** Commands that drive an ISA-88 phase state machine.
  *
  * Not every command is valid in every state; the phase state machine
  * (M1.3) decides which transitions are allowed.
  */
enum PhaseCommand:
  /** `Done` is sent by the recipe controller when the Execute-block logic
    * determines the phase is finished.  Triggers Execute → Completing.
    * Named `Done` (not `Complete`) to avoid shadowing [[PhaseState.Complete]]. */
  case Start, Stop, Reset, Hold, Unhold, Suspend, Unsuspend, Abort, Clear, Done

/** Effective output state of one control module at a given execution tick.
  *
  * Mirrors the fields of the generated CM UDT records (CM_DO / CM_DI / CM_AO / CM_AI)
  * and implements the same logic as the generated AOI Logic routines, so the runtime
  * simulation produces identical results to the PLC code.
  */
sealed trait CmOutput

/** Runtime state of a digital-output CM (DO). */
final case class DoOutput(
    commandsAutoIn: Boolean,
    valInterlock:   Boolean,
    valAct:         Boolean,
    valEff:         Boolean
) extends CmOutput

/** Runtime state of a digital-input CM (DI). */
final case class DiOutput(
    valRaw: Boolean,
    valEff: Boolean
) extends CmOutput

/** Runtime state of an analog-output CM (AO). */
final case class AoOutput(
    valAutoIn:    Double,
    valInterlock: Boolean,
    valAct:       Double,
    valEff:       Double
) extends CmOutput

/** Runtime state of an analog-input CM (AI).
  *
  * Alarm flags mirror the four-level alarm model of the CM_AI UDT:
  * `hiHi`/`hi` fire when `valEff >= Config_HH/H` (and the corresponding enable and `Config_AlmOn` are set);
  * `lo`/`loLo` fire when `valEff <= Config_L/Config_LL`.
  */
final case class AiOutput(
    valRaw: Double,
    valEff: Double,
    hiHi:   Boolean = false,
    hi:     Boolean = false,
    lo:     Boolean = false,
    loLo:   Boolean = false
) extends CmOutput

/** A numeric signal value representing one field reading.
  *
  * Digital signals follow the industrial convention: 0.0 = OFF, any
  * non-zero value = ON.  Analog signals carry their engineering value
  * (e.g. temperature in °C, level in litres).
  */
final case class SignalValue(value: Double):
  def isOn: Boolean  = value != 0.0
  def isOff: Boolean = !isOn

/** An immutable snapshot of all observable field signals at one point in time.
  *
  * Keys are instrument tag strings (the `.value` side of an opaque `Tag`).
  * Keeping raw `String` keys here lets this type remain independent of the
  * `core.behavior` model so the runtime can eventually become a standalone
  * library.
  */
final case class SignalMap(readings: Map[String, SignalValue]):
  def get(tag: String): Option[SignalValue] = readings.get(tag)
  /** Returns `SignalValue(0.0)` (OFF) for tags not present in the map. */
  def getOrOff(tag: String): SignalValue    = readings.getOrElse(tag, SignalValue(0.0))

object SignalMap:
  val empty: SignalMap = SignalMap(Map.empty)
  /** Convenience constructor for tests and simulation stubs. */
  def of(entries: (String, Double)*): SignalMap =
    SignalMap(entries.map((k, v) => k -> SignalValue(v)).toMap)

/** The activation status of one equipment module at a given execution tick.
  *
  * `activeState` is `None` when the EM has no assigned state — for example
  * when the outer phase is [[PhaseState.Stopped]] and no step is active.
  *
  * `params` carries the phase parameters this activation writes into the EM's
  * own (M37.6), already resolved from name to value — so a consumer sees what
  * the EM was given, not the wiring that produced it, which is what generated
  * code also sees at the point of assignment.
  */
final case class EmActivation(
    emId: String,
    activeState: Option[String],
    params: Map[String, Double] = Map.empty
)

object EmActivation:
  def active(emId: String, state: String): EmActivation = EmActivation(emId, Some(state))
  def active(emId: String, state: String, params: Map[String, Double]): EmActivation =
    EmActivation(emId, Some(state), params)
  def idle(emId: String): EmActivation                  = EmActivation(emId, None)

/** Something the runtime declined to do, and why (M42.12).
  *
  * A refusal is *reported* rather than swallowed: a command gated behind a mode
  * guard is refused on most ticks by design, so an operator pressing Start and
  * seeing nothing happen needs to be told which condition is holding it — the
  * alternative is a machine that appears broken.
  *
  * @param what   what was asked for, by name (`"Start"`, `"mode Maintenance"`)
  * @param reason why it was declined, in terms an operator can act on
  */
final case class Refusal(what: String, reason: String)

/** A complete snapshot of the execution state at one simulation tick.
  *
  * This is the primary output type of the phase runner (M1.5): one
  * `RuntimeSnapshot` is produced per step, making the engine purely
  * functional and trivially loggable / replayable.
  *
  * @param phaseState        current ISA-88 outer phase state
  * @param activations       one entry per EM in the active unit
  * @param signals           field-signal readings used to evaluate this tick
  * @param elapsedMs         wall-clock milliseconds since the phase started
  * @param activeSubStatuses active inner-machine sub-status name per outer-state key
  * @param mode              the unit mode this tick ran in, by name (M42.12) — the
  *                          state alone no longer says what the machine may do next
  * @param refusal           what this tick declined, when it declined something;
  *                          cleared on every tick that does not
  */
final case class RuntimeSnapshot(
    phaseState:        PhaseState,
    activations:       Vector[EmActivation],
    signals:           SignalMap,
    elapsedMs:         Long,
    cmOutputs:         Map[String, CmOutput] = Map.empty,
    activeSubStatuses: Map[String, String]   = Map.empty,
    timerCounts:       Map[String, Int]      = Map.empty,
    mode:              String                = UnitMode.Producing.name,
    refusal:           Option[Refusal]       = None
)

object RuntimeSnapshot:
  /** Initial snapshot: phase Stopped, no activations, empty signals, t = 0. */
  def initial(signals: SignalMap = SignalMap.empty): RuntimeSnapshot =
    RuntimeSnapshot(PhaseState.Stopped, Vector.empty, signals, 0L)

/** One observed state change, for the simulation timeline (M38.3).
  *
  * Recorded when the outer state or an inner sub-status moves — not every tick,
  * because a timeline of "nothing happened" ×600 answers no question. This is
  * what makes *why did it go there* answerable: without it a run either reaches
  * the expected state or does not, with nothing visible in between.
  *
  * @param tickIndex how many ticks had elapsed when it happened
  * @param phase     the phase in control, which a `ToPhase` hand-off changes
  * @param from      outer state before, by name
  * @param to        outer state after
  * @param subStatus active inner sub-status after the change, when there is one
  */
final case class TransitionEvent(
    tickIndex: Int,
    elapsedMs: Long,
    phase:     String,
    from:      String,
    to:        String,
    subStatus: Option[String] = None
)
