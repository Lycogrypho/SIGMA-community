package it.grypho.scala.sigma.core.behavior

/** A PackML unit mode: the states a machine may enter while in it, and what
  * gates each command (M42.10).
  *
  * A mode is **not** merely a label on the interface. OPC 30050 §4.2.4 is
  * explicit — *"each mode has its own distinct state configuration"* — and gives
  * `Suspended`, present in Producing and absent in Maintenance, as its example.
  * So [[states]] is the subset of [[OuterStateRegistry]] this mode uses, and the
  * state machine refuses to enter anything outside it.
  *
  * What a mode does **not** change is the phase's logic: there is one set of
  * phase slots, not a phase per mode. A mode restricts which states are reachable;
  * it does not fork the model. That was decided on 2026-09-18, and it
  * is the middle of three readings — the standard's wording permits something
  * stronger, but nothing in it requires separate logic.
  *
  * @param name          operator-facing, and the key other records refer to
  * @param number        the value a controller reports as `UnitModeCurrent`.
  *                      `1` Produce, `2` Maintenance, `3` Manual are the standard
  *                      ones (OPC 30050 §4.2.4); user-defined modes start at `4`
  * @param states        registry keys this mode may enter. A mode that omits a
  *                      state cannot reach it, and a phase's slot for it is dead
  *                      weight rather than an error — the same slot may be live
  *                      in another mode
  * @param commandGuards command name → an extra condition that must hold for that
  *                      command to be accepted. Absent means "no extra condition",
  *                      which emits exactly the code SIGMA emitted before modes
  *                      existed. The condition is looked up in the *unit's*
  *                      catalog, so a mode's guard has to resolve in every unit —
  *                      see `Validate.unitModes`
  */
final case class UnitMode(
    name:          String,
    number:        Int,
    states:        Set[String],
    commandGuards: Map[String, ConditionRef] = Map.empty
):
  /** Whether a machine in this mode may be in `stateKey`. */
  def allows(stateKey: String): Boolean = states.contains(stateKey)

  /** Whether a machine in `stateKey` may switch *into* this mode: a resting state
    * this mode has (SIGMA F_0003 16c). The one definition — the runtime's
    * `ModeController` and every backend's generated mode handshake read it. */
  def acceptsChangeIn(stateKey: String): Boolean =
    UnitMode.allowsModeChange(stateKey) && allows(stateKey)

  /** The extra condition on `command`, if this mode sets one. */
  def guardFor(command: String): Option[ConditionRef] =
    commandGuards.get(command).filterNot(ConditionRef.isSentinel)

object UnitMode:

  /** Every state there is — what Producing uses. */
  val allStates: Set[String] = OuterStateRegistry.all.map(_.key).toSet

  /** Producing: the full state model, including the Suspend family. */
  val Producing: UnitMode = UnitMode("Producing", 1, allStates)

  /** Maintenance and Manual, without the Suspend family.
    *
    * **Provisional.** OPC 30050 names `Suspended` as absent from Maintenance and
    * stops there; the complete per-mode state sets are in ISA-TR88.00.02, which
    * this project does not have. These two are SIGMA's reading of that one
    * example, not a quotation — they are `states` like any other mode's, so a
    * plant that needs Suspend while servicing can simply put it back. */
  private val withoutSuspend: Set[String] =
    allStates -- Set("suspending", "suspended", "unsuspending")

  val Maintenance: UnitMode = UnitMode("Maintenance", 2, withoutSuspend)
  val Manual:      UnitMode = UnitMode("Manual",      3, withoutSuspend)

  /** The three standard modes, in number order — a project's default vocabulary. */
  val standard: Vector[UnitMode] = Vector(Producing, Maintenance, Manual)

  /** The lowest number a user-defined mode may take (OPC 30050 §4.2.4). */
  val FirstUserDefinedNumber: Int = 4

  /** States in which a mode change is accepted.
    *
    * **Provisional, and the one rule no free source gives.** OPC 30050 says
    * PackML "includes a standard manner of changing modes" and defers the detail
    * to ISA-TR88.00.02. Resting states are the common industry reading and are
    * safe by construction: a machine that is mid-sequence keeps its mode, so a
    * mode change can never pull a state out from under a running phase. Marked
    * here rather than quoted, so the next reader knows it is a choice. */
  val modeChangeStates: Set[String] = Set("stopped", "idle", "complete", "aborted", "held")

  /** Whether a mode change is accepted while in `stateKey`. */
  def allowsModeChange(stateKey: String): Boolean = modeChangeStates.contains(stateKey)

  /** PackTags `Status.UnitSupportedModes`: bit *n* set for each declared mode
    * number *n* (SIGMA F_0003 16c). **Provisional** — no free source fixes the member's
    * encoding, and a bitmask is the common vendor reading. Numbers above 30 do not
    * fit a DINT's positive range and are left out rather than wrapped into the
    * sign bit. Read by the generated code and the simulation alike. */
  def supportedModesMask(modes: Vector[UnitMode]): Long =
    modes.filter(m => m.number >= 0 && m.number <= 30).foldLeft(0L)((acc, m) => acc | (1L << m.number))
