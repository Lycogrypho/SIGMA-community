package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.persistence.SigmaProject

/** One thing a move could not take with it, or had to change on the way (M41.2).
  *
  * Moves report rather than refuse. Refusing while an element is still referenced
  * would reinstate most of the "delete and rebuild loses every device-status
  * assignment" cost this milestone exists to remove — the control module worth
  * moving is precisely the one already in use. Reporting keeps the move available
  * and makes the consequence visible, which is the bargain M39 struck for the
  * commissioning edits a reverse import cannot read back.
  *
  * Rendered through [[MoveNote.message]] for the reason `ValidationError.message`
  * exists: every consumer — the REST layer, the HMI, the tests — words a finding
  * identically, and adding a case without wording it is a compile error rather
  * than a silently missing line.
  */
enum MoveNote:
  /** A command travelled, because the destination had a state of the same name. */
  case CommandCarried(state: String, tag: String)

  /** A command could not travel: the destination has no state by that name.
    *
    * Not created there. A state is a deliberate part of an equipment module's
    * interface, and minting one to hold an orphaned command would put a state in
    * the model that nobody designed and that every backend would then emit. */
  case CommandDropped(state: String, tag: String)

  /** A phase assignment was removed because its equipment module left the unit.
    *
    * Assignments never travel: the destination unit has its own phases, and there
    * is no correspondence between one unit's `fill` and another's. */
  case AssignmentDropped(phase: String, em: String, status: String)

  /** A parent's state no longer commands a child that moved out from under it (SIGMA F_0074): an
    * EM state commands its direct children only, and the new parent commands nothing it was
    * not told to. */
  case ChildAssignmentDropped(parent: String, state: String, child: String, status: String)

  /** A control module's interlock named a condition in the unit it left, so it was
    * reset to `ConditionRef.AlwaysTrue` — the documented "no interlock", which is
    * already every control module's default, rather than an invented condition. */
  case InterlockCleared(tag: String, condition: String)

  /** A condition in the source unit still reads a tag that has just left it.
    *
    * The quiet one, and the reason moves report at all: `IoInventory` counts a
    * condition tag as an addressable signal in its own right, so nothing
    * downstream complains. Within one cell the generated code even still resolves
    * — one globals block per cell — so this surfaces only across cells, at
    * generate time, long after the move. */
  case ConditionLeftBehind(condition: String, tag: String)

  /** A scenario was repointed at the cell its unit moved to. */
  case ScenarioRepointed(scenario: String, toCell: String)

  /** The single operator-facing wording of this note. */
  def message: String = this match
    case CommandCarried(state, tag)       => s"command on '$tag' moved with state '$state'"
    case CommandDropped(state, tag)       => s"command on '$tag' dropped: the destination has no state '$state'"
    case AssignmentDropped(phase, em, st) => s"phase '$phase' no longer assigns '$em' to '$st'"
    case ChildAssignmentDropped(parent, state, child, st) =>
      s"state '$state' of '$parent' no longer puts '$child' in '$st'"
    case InterlockCleared(tag, cond)      => s"interlock '$cond' cleared on '$tag': it belongs to the unit left behind"
    case ConditionLeftBehind(cond, tag)   => s"condition '$cond' still reads '$tag', which has left this unit"
    case ScenarioRepointed(name, cell)    => s"scenario '$name' now refers to cell '$cell'"

/** The outcome of a move: the new project, and everything the move could not carry
  * unchanged (M41.2).
  *
  * A result, not a preview. A move is cheap to undo — move it back — so confirming
  * beforehand would cost a round trip on every move to guard against something the
  * notes already make visible afterwards. That is the opposite of M39's reverse
  * import, where the thing being overwritten was a commissioning edit that no
  * amount of undo could reconstruct.
  */
final case class MoveResult(project: SigmaProject, notes: Vector[MoveNote]):
  /** The notes as operator-facing lines, which is all any caller wants of them. */
  def messages: Vector[String] = notes.map(_.message)
