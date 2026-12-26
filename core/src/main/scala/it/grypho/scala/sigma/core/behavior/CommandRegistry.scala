package it.grypho.scala.sigma.core.behavior

/** One command-driven arc of the PackML state machine (M42.12).
  *
  * @param command the command that fires it, by PackML name (`"Start"`, `"Abort"`)
  * @param from    the outer-state key it leaves
  * @param to      the outer-state key it enters
  */
final case class CommandArc(command: String, from: String, to: String)

/** The single definition of which command moves a machine where.
  *
  * The companion of [[OuterStateRegistry]], and there for the same reason. Until
  * M42.12 this table existed four times over — once as a pattern match in the
  * runtime's `PhaseStateMachine`, and once as a run of hand-written
  * `IF Abort THEN State := 8; END_IF` lines in each of the three PLC backends.
  * Four copies of one table is the shape that guarantees a fix lands in some of
  * them: the pre-M42 backends let an operator abort out of `Idle` but not out of
  * `Starting`, purely because nobody wrote the line.
  *
  * A [[UnitMode]] filters this table rather than replacing it: a mode that has no
  * `Suspended` simply has no arc leading there.
  */
object CommandRegistry:

  /** The PackML command vocabulary, in the order an operator meets it. */
  val commands: Vector[String] =
    Vector("Start", "Stop", "Reset", "Hold", "Unhold", "Suspend", "Unsuspend", "Abort", "Clear", "Done")

  /** Arcs that leave exactly one state. */
  private val fromOneState: Vector[CommandArc] = Vector(
    CommandArc("Reset",     "stopped",   "resetting"),
    CommandArc("Start",     "idle",      "starting"),
    CommandArc("Reset",     "complete",  "resetting"),
    CommandArc("Done",      "execute",   "completing"),
    CommandArc("Hold",      "execute",   "holding"),
    CommandArc("Unhold",    "held",      "unholding"),
    CommandArc("Suspend",   "execute",   "suspending"),
    CommandArc("Unsuspend", "suspended", "unsuspending"),
    CommandArc("Clear",     "aborted",   "clearing")
  )

  /** States that already are stopping, or where stopping would undo an abort:
    * PackML gives Abort precedence over Stop. */
  private val stopExcluded: Set[String] =
    Set("stopping", "stopped", "aborting", "aborted", "clearing")

  /** The abort path itself, which an abort cannot re-enter. */
  private val abortExcluded: Set[String] =
    Set("aborting", "aborted", "clearing")

  private def broadcast(command: String, to: String, excluded: Set[String]): Vector[CommandArc] =
    OuterStateRegistry.all.map(_.key).filterNot(excluded).map(CommandArc(command, _, to))

  /** Every arc: the nine single-source ones, plus Stop and Abort from everywhere
    * they are accepted. */
  val arcs: Vector[CommandArc] =
    fromOneState ++ broadcast("Stop", "stopping", stopExcluded) ++ broadcast("Abort", "aborting", abortExcluded)

  private val byFrom: Map[String, Vector[CommandArc]] = arcs.groupBy(_.from).withDefaultValue(Vector.empty)

  /** The arcs leaving `stateKey`, in command order so generated code reads the
    * same way in every backend. */
  def from(stateKey: String): Vector[CommandArc] =
    byFrom(stateKey).sortBy(a => commands.indexOf(a.command))

  /** The arcs leaving `stateKey` that `mode` keeps — a mode without the target
    * state simply has no arc leading there (M42.12). */
  def from(stateKey: String, mode: UnitMode): Vector[CommandArc] =
    from(stateKey).filter(a => mode.allows(a.to))

  /** Where `command` takes a machine resting in `stateKey`, if anywhere. */
  def target(stateKey: String, command: String): Option[String] =
    byFrom(stateKey).find(_.command == command).map(_.to)

  /** The PackML `Command.CntrlCmd` number for each command (M42.13).
    *
    * Here rather than in a table of its own because the arcs and the encoding are
    * indexed by the same thing — a command — and M42.12 paid for the lesson that
    * a second table keyed alike is a second table that goes stale. `0` is
    * reserved for *no command*, mirroring how PackML's 1-based state numbering
    * frees `0` for *no state*.
    *
    * **Corroborated, not verified.** Unlike the state and mode numbers, these have
    * no free normative source: the OPC UA companion specification models commands
    * as methods rather than a tag, so OPC 30050 has nothing to check them against.
    * They agree across independent vendor libraries, and the same third-party
    * source's *state* numbers match SIGMA's verified set exactly — which is
    * corroboration and not proof. Treated like the per-mode state sets: written
    * down once, marked, and cheap to change if a normative source turns up.
    */
  private val cntrlCmdByName: Map[String, Int] = Map(
    "Reset"     -> 1,
    "Start"     -> 2,
    "Stop"      -> 3,
    "Hold"      -> 4,
    "Unhold"    -> 5,
    "Suspend"   -> 6,
    "Unsuspend" -> 7,
    "Abort"     -> 8,
    "Clear"     -> 9,
    // PackML calls this one Complete; SIGMA's command is `Done`, named to avoid
    // shadowing the `Complete` *state*. Same number, different spelling.
    "Done"      -> 10
  )

  /** The `CntrlCmd` number for `command`; `0` for one the registry does not know. */
  def cntrlCmd(command: String): Int = cntrlCmdByName.getOrElse(command, 0)

  private val commandByCntrlCmd: Map[Int, String] = cntrlCmdByName.map(_.swap)

  /** The command a `CntrlCmd` number selects, if any. `0` is *no command*. */
  def commandFor(cntrlCmd: Int): Option[String] = commandByCntrlCmd.get(cntrlCmd)
