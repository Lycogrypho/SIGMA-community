package it.grypho.scala.sigma.core.behavior

/** Whether a state waits for a command or advances on its own. */
enum OuterStateKind:
  /** Waits for an operator or recipe command. */
  case Stable

  /** Runs its actions, then advances to [[OuterState.autoNext]] unprompted. */
  case Transitional

/** One outer state of a phase, as the whole system agrees to spell it (M42.1).
  *
  * @param key      the model-facing name, used by `TransitionTarget.ToOuterState`,
  *                 `PhaseSlot` lookups and the REST DTOs
  * @param label    the operator-facing name, and the one emitted into generated
  *                 code as `N: (* Label *)`
  * @param plcIndex the number emitted for this state in every backend's `CASE`
  * @param kind     whether it waits for a command or advances on its own
  * @param hasSlot  whether [[Phase]] can carry assignments for it. True for all
  *                 seventeen since M42.2; kept as the seam for a future state
  *                 that is genuinely command-only
  * @param autoNext for a transitional state, the `key` it advances to
  */
final case class OuterState(
    key:      String,
    label:    String,
    plcIndex: Int,
    kind:     OuterStateKind,
    hasSlot:  Boolean,
    autoNext: Option[String]
):
  def isStable: Boolean       = kind == OuterStateKind.Stable
  def isTransitional: Boolean = kind == OuterStateKind.Transitional

/** The single definition of SIGMA's outer states: their names, their order, their
  * PLC numbers and which of them a [[Phase]] can carry logic for.
  *
  * Before this existed, the same list was written out by hand in nineteen
  * main-source files — the validator's key set, the mutation layer's ordered
  * vector, the runtime's four separate mappings, and each backend's `CASE`
  * emission with its numbers as string literals. That is the shape that produced
  * SIGMA §1.14, §1.15 and §1.16: a list that must be updated in N places is a list that
  * will be wrong in one of them, and a state number that appears as a literal in
  * a generator cannot be renumbered with any confidence.
  *
  * It was introduced (M42.1) holding today's eleven states unchanged, so that
  * adopting it was provably a refactor — the generator tests pin emitted output
  * byte for byte, so they passed untouched or the table was wrong. Renumbering to
  * PackML and adding the six missing states was then an edit to this file, which
  * is the entire point of having written it first. That edit found five further
  * stale copies of the same table still lurking in the backends.
  */
object OuterStateRegistry:

  import OuterStateKind.*

  /** Every outer state, in PLC-number order.
    *
    * Numbers are **PackML's**, verified against the OPC Foundation's published
    * companion specification (OPC 30050 §6.3.6–§6.3.8), not SIGMA's own scheme —
    * so a generated controller's `State` means the same to SIGMA and to any
    * PackML-aware client. Being 1-based also frees `0`: a zeroed data block now
    * reads as *no state* rather than as `Stopped`, which is a legitimate state
    * and made an uninitialised controller indistinguishable from a stopped one.
    *
    * Every state carries a slot since M42.2: a [[Phase]] keys its slots by these
    * names, so there is no longer a state an engineer cannot author. `hasSlot`
    * remains as the seam for a future state that is genuinely command-only. */
  val all: Vector[OuterState] = Vector(
    OuterState("clearing",     "Clearing",      1, Transitional, hasSlot = true, Some("stopped")),
    OuterState("stopped",      "Stopped",       2, Stable,       hasSlot = true, None),
    OuterState("starting",     "Starting",      3, Transitional, hasSlot = true,  Some("execute")),
    OuterState("idle",         "Idle",          4, Stable,       hasSlot = true, None),
    OuterState("suspended",    "Suspended",     5, Stable,       hasSlot = true, None),
    OuterState("execute",      "Execute",       6, Stable,       hasSlot = true,  None),
    OuterState("stopping",     "Stopping",      7, Transitional, hasSlot = true, Some("stopped")),
    OuterState("aborting",     "Aborting",      8, Transitional, hasSlot = true,  Some("aborted")),
    OuterState("aborted",      "Aborted",       9, Stable,       hasSlot = true, None),
    OuterState("holding",      "Holding",      10, Transitional, hasSlot = true,  Some("held")),
    OuterState("held",         "Held",         11, Stable,       hasSlot = true,  None),
    OuterState("unholding",    "Unholding",    12, Transitional, hasSlot = true, Some("execute")),
    OuterState("suspending",   "Suspending",   13, Transitional, hasSlot = true, Some("suspended")),
    OuterState("unsuspending", "Unsuspending", 14, Transitional, hasSlot = true, Some("execute")),
    OuterState("resetting",    "Resetting",    15, Transitional, hasSlot = true,  Some("idle")),
    OuterState("completing",   "Completing",   16, Transitional, hasSlot = true,  Some("complete")),
    OuterState("complete",     "Complete",     17, Stable,       hasSlot = true, None)
  )

  private val byKeyMap: Map[String, OuterState] = all.map(s => s.key -> s).toMap

  /** The state named `key`, if there is one. */
  def get(key: String): Option[OuterState] = byKeyMap.get(key)

  /** The states a [[Phase]] can carry assignments for, in PLC order. */
  val withSlots: Vector[OuterState] = all.filter(_.hasSlot)

  /** Keys of the states a [[Phase]] can carry assignments for — what
    * `TransitionTarget.ToOuterState` and the mutation layer accept. */
  val slotKeys: Vector[String] = withSlots.map(_.key)

  /** Same, as a set, for the validators that only ask "is this one of them?". */
  val slotKeySet: Set[String] = slotKeys.toSet

  /** States in which the phase is *running*, for a `TimerKind.PhaseDuration`
    * timer (SIGMA §1.20).
    *
    * Excluded, and why each: the four resting states (`stopped`, `idle`,
    * `complete`, `aborted`) because the phase is not doing anything there;
    * `resetting` because it is where the timers are zeroed, so counting in it
    * would race its own reset; and `stopping` and `clearing` because the phase is
    * being taken down rather than run.
    *
    * Held in one place because it was in three, and they disagreed. `StGenerator`
    * listed six keys by hand, `PhaseRunner` reused [[slotKeySet]] — which M42.2
    * silently widened from "the states with logic" to *all seventeen*, so a phase
    * duration accrued while the machine sat in `Stopped`. TIA and Rockwell had no
    * copy at all, which is the defect SIGMA §1.20 names. */
  val runningKeys: Vector[String] =
    all.map(_.key).filterNot(Set(
      "stopped", "idle", "complete", "aborted",   // at rest
      "resetting",                                 // zeroes the timers
      "stopping", "clearing"                       // coming down, not running
    ))

  /** Same, as a set, for the per-state test every consumer actually performs. */
  val runningKeySet: Set[String] = runningKeys.toSet

  /** The state that zeroes accumulated time: every phase timer, and PackTags'
    * `Admin.AccTimeSinceReset` (SIGMA F_0003 16d, M42.17). One constant here because the
    * runtime and the generators both count, and `runtime` cannot see
    * `generators` — each would otherwise spell the state itself. */
  val resetKey: String = "resetting"

  /** The state whose sub-status survives being left (F_0074): entered again after a Hold or a
    * Suspend, it resumes where it was, and [[resetKey]] is what clears it. Every other state starts
    * from its first sub-status each time it is entered. Here for the reason [[resetKey]] is. */
  val resumeKey: String = "execute"

  /** The PLC number emitted for `key`.
    *
    * Throws for an unknown key, deliberately: a generator asking for a state that
    * does not exist is a programming error, and returning a default would emit a
    * `CASE` branch pointing somewhere arbitrary. */
  def index(key: String): Int =
    get(key).getOrElse(sys.error(s"unknown outer state '$key'")).plcIndex

  /** The label emitted for `key`, under the same rule as [[index]]. */
  def label(key: String): String =
    get(key).getOrElse(sys.error(s"unknown outer state '$key'")).label
