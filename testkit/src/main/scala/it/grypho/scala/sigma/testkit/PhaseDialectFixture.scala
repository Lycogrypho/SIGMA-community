package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.Assertions.fail

/** M39.5 — the project whose generated phase files every dialect reads back, its timed variants,
  * and the reader of one `CASE` branch. Shared by `PhaseDialectSpec` and the other backends' specs (SIGMA F_0161
  * step 7b). */
object PhaseDialectFixture:

  val open   = State("open",   Vector.empty)
  val closed = State("closed", Vector.empty)

  // A hyphenated id, so the normalisation the emitter applies is actually
  // exercised rather than being the identity.
  val valve = EquipmentModule("EM-01", "Inlet valve", states = Vector(open, closed))

  val phase = Phase("fill",
    execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("open")))),
    aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("closed")))))
    // M42.7 — a resting state, which no phase could author before M42.2 and which
    // therefore no generated file has ever carried an assignment for.
    .withSlot("aborted", PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("closed")))))

  val project = SigmaProject(cells = Vector(
    ProcessCell("Plant", "Plant", Vector(
      ProcessUnit("U-01", "Tank", ConditionCatalog(Map.empty), Vector(valve),
        Phases(PhaseModelKind.StateMachine, Vector(phase)))
    ))
  ))

  def fileEndingWith(files: Vector[GeneratedFile], suffix: String): String =
    files.find(_.path.endsWith(suffix)).getOrElse(fail(s"no file ending '$suffix'")).content

  // ── Named phase timers, in every dialect (SIGMA §1.20) ──────────────────────────

  /** The same project with a named timer, which no dialect test covered before —
    * which is how two backends came to emit `timer_soak >= N` in a condition
    * while declaring no such variable, producing SCL and L5X that will not
    * compile in TIA Portal or Studio 5000. */
  val timedProject =
    val soak = PhaseTimer("soak time", TimerKind.PhaseDuration)
    val perState = PhaseTimer("in execute", TimerKind.StateDuration("execute"))
    val timed = phase.copy(timers = Vector(soak, perState))
    project.copy(cells = Vector(project.cells.head.copy(units = Vector(
      project.cells.head.units.head.copy(
        phases = Phases(PhaseModelKind.StateMachine, Vector(timed)))))))

  /** The body of one `CASE` branch: the lines after its `N: (* Label *)` header,
    * up to the next such header. Taken through the dialect's own `linesOf` so
    * L5X's XML-escaped routine is unwrapped exactly as the parser unwraps it. */
  def branchBody(dialect: PhaseDialect, content: String, label: String): String =
    val header = """^(\s*)\d+:\s*\(\*""".r
    val lines  = dialect.linesOf(content)
    val from   = lines.indexWhere(_.contains(s"(* $label *)"))
    if from < 0 then fail(s"no branch for $label")
    else
      // Stop at the next header *at the same indentation*. A machine slot emits
      // its own nested `CASE` whose sub-status labels look exactly like outer
      // branch headers, so matching the pattern alone truncated the body at the
      // first sub-status — and hid everything these tests are looking for.
      val indent = header.findFirstMatchIn(lines(from)).map(_.group(1)).getOrElse("")
      lines.drop(from + 1)
        .takeWhile(l => !header.findFirstMatchIn(l).exists(_.group(1) == indent))
        .mkString("\n")

  // ── Sub-status timers, in every dialect (SIGMA §1.21) ───────────────────────────

  /** A phase whose `execute` slot is an inner machine, with a sub-status timer.
    * No backend emitted one before SIGMA §1.21 — the model accepted it, the runtime
    * counted it, and generated code ignored it, so simulation and controller
    * disagreed about a timer `Validate` had passed. */
  val subTimedProject =
    val machine = PhaseSlot.Machine(
      Vector(SubStatus("first",  Vector(DeviceStatus(EmRef("EM-01"), StateRef("open")))),
             SubStatus("second", Vector(DeviceStatus(EmRef("EM-01"), StateRef("closed"))))),
      Vector(Transition(ConditionRef("advance"), TransitionTarget.ToSubStatus("second"))))
    val timed = phase
      .copy(timers = Vector(PhaseTimer("in sub", TimerKind.SubstateDuration)))
      .withSlot("execute", machine)
    val unit = project.cells.head.units.head.copy(
      conditions = ConditionCatalog(Map("advance" -> Condition.Status(Tag("XZ-01"))), Vector("advance")),
      phases     = Phases(PhaseModelKind.StateMachine, Vector(timed)))
    project.copy(cells = Vector(project.cells.head.copy(units = Vector(unit))))
