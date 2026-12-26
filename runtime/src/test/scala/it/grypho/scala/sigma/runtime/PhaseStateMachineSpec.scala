package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.{CommandRegistry, OuterStateRegistry, UnitMode}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import PhaseState.*
import PhaseCommand.*

/** The PackML state machine, all seventeen states (M42.4).
  *
  * Rewritten from the eleven-state version: `Stop` and `Clear` now route through
  * `Stopping` and `Clearing`, `Held` resumes through `Unholding` into `Execute`
  * instead of restarting via `Starting`, and the Suspend family is new. The
  * transition table is OPC 30050's; where a case here disagrees with that
  * document, the document is right.
  */
class PhaseStateMachineSpec extends AnyFunSpec with Matchers:

  def transition(s: PhaseState, c: PhaseCommand): Option[PhaseState] =
    PhaseStateMachine.transition(s, c)

  def autoNext(s: PhaseState): Option[PhaseState] =
    PhaseStateMachine.autoNext(s)

  def transition(s: PhaseState, c: PhaseCommand, m: UnitMode): Option[PhaseState] =
    PhaseStateMachine.transition(s, c, m)

  def autoNext(s: PhaseState, m: UnitMode): Option[PhaseState] =
    PhaseStateMachine.autoNext(s, m)

  private val stable       = Seq(Stopped, Idle, Execute, Held, Suspended, Complete, Aborted)
  private val transitional = Seq(Clearing, Starting, Stopping, Aborting, Holding,
                                 Unholding, Suspending, Unsuspending, Resetting, Completing)

  // ── transition — command-driven transitions ────────────────────────────────

  describe("PhaseStateMachine.transition"):

    describe("from Stopped"):
      it("Reset → Resetting"):
        transition(Stopped, Reset) shouldBe Some(Resetting)
      it("ignores Start"):
        transition(Stopped, Start) shouldBe None
      // Abort *is* accepted here. It was refused before M42, and an early draft
      // of this spec asserted it still would be — but PackML allows an abort from
      // every state bar the abort path itself, and a safety trip while stopped is
      // exactly the case that makes that right.
      it("Abort → Aborting, even from a stopped machine"):
        transition(Stopped, Abort) shouldBe Some(Aborting)
      it("ignores Stop, Hold, Unhold, Clear"):
        Seq(Stop, Hold, Unhold, Clear).foreach: cmd =>
          transition(Stopped, cmd) shouldBe None

    describe("from Idle"):
      it("Start → Starting"):
        transition(Idle, Start) shouldBe Some(Starting)
      it("Stop → Stopping"):
        transition(Idle, Stop) shouldBe Some(Stopping)
      it("Abort → Aborting"):
        transition(Idle, Abort) shouldBe Some(Aborting)
      it("ignores Reset, Hold, Unhold, Clear"):
        Seq(Reset, Hold, Unhold, Clear).foreach: cmd =>
          transition(Idle, cmd) shouldBe None

    describe("from Starting"):
      it("Stop → Stopping, even mid-startup"):
        transition(Starting, Stop) shouldBe Some(Stopping)
      it("Abort → Aborting"):
        transition(Starting, Abort) shouldBe Some(Aborting)
      it("ignores Start, Reset, Hold, Unhold, Clear"):
        Seq(Start, Reset, Hold, Unhold, Clear).foreach: cmd =>
          transition(Starting, cmd) shouldBe None

    describe("from Execute"):
      it("Done → Completing"):
        transition(Execute, Done) shouldBe Some(Completing)
      it("Hold → Holding"):
        transition(Execute, Hold) shouldBe Some(Holding)
      it("Suspend → Suspending"):
        transition(Execute, Suspend) shouldBe Some(Suspending)
      it("Stop → Stopping"):
        transition(Execute, Stop) shouldBe Some(Stopping)
      it("Abort → Aborting"):
        transition(Execute, Abort) shouldBe Some(Aborting)
      it("ignores Start, Reset, Unhold, Unsuspend, Clear"):
        Seq(Start, Reset, Unhold, Unsuspend, Clear).foreach: cmd =>
          transition(Execute, cmd) shouldBe None

    describe("from Held"):
      // The behaviour change M42 imposes: a held phase resumes rather than
      // restarts, so the starting slot does not run a second time.
      it("Unhold → Unholding, which leads back to Execute"):
        transition(Held, Unhold) shouldBe Some(Unholding)
        autoNext(Unholding) shouldBe Some(Execute)
      it("Stop → Stopping"):
        transition(Held, Stop) shouldBe Some(Stopping)
      it("Abort → Aborting"):
        transition(Held, Abort) shouldBe Some(Aborting)
      it("ignores Start, Reset, Hold, Clear"):
        Seq(Start, Reset, Hold, Clear).foreach: cmd =>
          transition(Held, cmd) shouldBe None

    describe("from Suspended"):
      it("Unsuspend → Unsuspending, which leads back to Execute"):
        transition(Suspended, Unsuspend) shouldBe Some(Unsuspending)
        autoNext(Unsuspending) shouldBe Some(Execute)
      it("Stop → Stopping"):
        transition(Suspended, Stop) shouldBe Some(Stopping)
      it("Abort → Aborting"):
        transition(Suspended, Abort) shouldBe Some(Aborting)
      it("ignores Start, Reset, Hold, Unhold, Clear"):
        Seq(Start, Reset, Hold, Unhold, Clear).foreach: cmd =>
          transition(Suspended, cmd) shouldBe None

    describe("from Complete"):
      it("Reset → Resetting"):
        transition(Complete, Reset) shouldBe Some(Resetting)
      it("Stop → Stopping"):
        transition(Complete, Stop) shouldBe Some(Stopping)
      it("ignores Start, Hold, Unhold, Clear"):
        Seq(Start, Hold, Unhold, Clear).foreach: cmd =>
          transition(Complete, cmd) shouldBe None

    describe("from Aborted"):
      it("Clear → Clearing"):
        transition(Aborted, Clear) shouldBe Some(Clearing)
      it("ignores every other command"):
        Seq(Start, Stop, Reset, Hold, Unhold, Suspend, Unsuspend, Abort).foreach: cmd =>
          transition(Aborted, cmd) shouldBe None

    describe("Abort takes precedence, and the abort path is not interruptible"):
      it("is accepted from every state except the abort path itself"):
        (stable ++ transitional).filterNot(Set(Aborting, Aborted, Clearing)).foreach: s =>
          withClue(s"$s: ") { transition(s, Abort) shouldBe Some(Aborting) }
      it("is refused once aborting, aborted or clearing"):
        Seq(Aborting, Aborted, Clearing).foreach: s =>
          withClue(s"$s: ") { transition(s, Abort) shouldBe None }
      it("Stop is refused on the abort path too — an abort is not downgraded"):
        Seq(Aborting, Aborted, Clearing).foreach: s =>
          withClue(s"$s: ") { transition(s, Stop) shouldBe None }

  // ── autoNext ───────────────────────────────────────────────────────────────

  describe("PhaseStateMachine.autoNext"):

    it("advances every transitional state to its successor"):
      autoNext(Clearing)     shouldBe Some(Stopped)
      autoNext(Resetting)    shouldBe Some(Idle)
      autoNext(Starting)     shouldBe Some(Execute)
      autoNext(Completing)   shouldBe Some(Complete)
      autoNext(Stopping)     shouldBe Some(Stopped)
      autoNext(Aborting)     shouldBe Some(Aborted)
      autoNext(Holding)      shouldBe Some(Held)
      autoNext(Unholding)    shouldBe Some(Execute)
      autoNext(Suspending)   shouldBe Some(Suspended)
      autoNext(Unsuspending) shouldBe Some(Execute)

    it("leaves every stable state waiting for a command"):
      stable.foreach: s =>
        withClue(s"$s: ") { autoNext(s) shouldBe None }

    it("agrees with the registry about which states are which"):
      PhaseState.values.foreach { s =>
        val entry = OuterStateRegistry.get(s.toString.toLowerCase)
        withClue(s"$s: ") {
          entry should not be empty
          entry.get.isTransitional shouldBe PhaseStateMachine.isTransitional(s)
        }
      }

  describe("PhaseStateMachine.isTransitional"):
    it("is true for the ten transitional states and false for the seven stable ones"):
      transitional.foreach(s => withClue(s"$s: ")(PhaseStateMachine.isTransitional(s) shouldBe true))
      stable.foreach(s => withClue(s"$s: ")(PhaseStateMachine.isTransitional(s) shouldBe false))

  // ── Sequences ──────────────────────────────────────────────────────────────

  describe("Normal production cycle"):
    it("Stopped → Resetting → Idle → Starting → Execute → Completing → Complete → Resetting"):
      transition(Stopped, Reset)  shouldBe Some(Resetting)
      autoNext(Resetting)         shouldBe Some(Idle)
      transition(Idle, Start)     shouldBe Some(Starting)
      autoNext(Starting)          shouldBe Some(Execute)
      transition(Execute, Done)   shouldBe Some(Completing)
      autoNext(Completing)        shouldBe Some(Complete)
      transition(Complete, Reset) shouldBe Some(Resetting)

  describe("Hold and resume cycle"):
    it("Execute → Holding → Held → Unholding → Execute, without re-running Starting"):
      transition(Execute, Hold) shouldBe Some(Holding)
      autoNext(Holding)         shouldBe Some(Held)
      transition(Held, Unhold)  shouldBe Some(Unholding)
      autoNext(Unholding)       shouldBe Some(Execute)

  describe("Suspend and resume cycle"):
    it("Execute → Suspending → Suspended → Unsuspending → Execute"):
      transition(Execute, Suspend)     shouldBe Some(Suspending)
      autoNext(Suspending)             shouldBe Some(Suspended)
      transition(Suspended, Unsuspend) shouldBe Some(Unsuspending)
      autoNext(Unsuspending)           shouldBe Some(Execute)

  describe("Abort and clear cycle"):
    it("Execute → Aborting → Aborted → Clearing → Stopped"):
      transition(Execute, Abort) shouldBe Some(Aborting)
      autoNext(Aborting)         shouldBe Some(Aborted)
      transition(Aborted, Clear) shouldBe Some(Clearing)
      autoNext(Clearing)         shouldBe Some(Stopped)

  // ── Mode-restricted transitions (M42.11) ───────────────────────────────────

  describe("a mode restricts which states are reachable"):

    // OPC 30050 §4.2.4: each mode has its own state configuration, and Suspended
    // in Producing but not Maintenance is the document's own example.
    it("offers Suspend in Producing"):
      transition(Execute, Suspend, UnitMode.Producing) shouldBe Some(Suspending)

    it("ignores Suspend in a mode without the Suspend family"):
      transition(Execute, Suspend, UnitMode.Maintenance) shouldBe None

    it("still offers the commands the mode does have"):
      transition(Execute, Hold, UnitMode.Maintenance)  shouldBe Some(Holding)
      transition(Execute, Abort, UnitMode.Maintenance) shouldBe Some(Aborting)
      transition(Idle, Start, UnitMode.Maintenance)    shouldBe Some(Starting)

    it("is the unrestricted machine when the mode has every state"):
      (stable ++ transitional).foreach: s =>
        PhaseCommand.values.foreach: c =>
          withClue(s"$s + $c: ") {
            transition(s, c, UnitMode.Producing) shouldBe transition(s, c)
          }

    it("advances normally when the mode has the successor"):
      autoNext(Suspending, UnitMode.Producing) shouldBe Some(Suspended)
      autoNext(Holding, UnitMode.Maintenance)  shouldBe Some(Held)

    // The stall this could produce is ruled out upstream instead: `Validate`
    // requires a mode's state set to be closed under auto-advance, so a mode
    // keeping Suspending must keep Suspended. Skipping ahead to some further
    // state would run logic the author had removed, which is the worse failure.
    it("refuses a successor the mode lacks, which validation makes unreachable"):
      autoNext(Suspending, UnitMode.Maintenance) shouldBe None

    it("has no transitional state whose successor a standard mode lacks"):
      UnitMode.standard.foreach: m =>
        transitional.filter(s => m.allows(s.toString.toLowerCase)).foreach: s =>
          withClue(s"${m.name} / $s: ") { autoNext(s, m) shouldBe autoNext(s) }

  // ── The one table (M42.12) ─────────────────────────────────────────────────

  describe("the machine and the registry are the same table"):

    // The registry exists so the three PLC backends emit the arcs this machine
    // takes, instead of each hand-writing its own near-miss of them.
    it("agrees on every state/command pair"):
      PhaseState.values.foreach: s =>
        PhaseCommand.values.foreach: c =>
          val expected = CommandRegistry.target(s.toString.toLowerCase, c.toString)
          withClue(s"$s + $c: ") {
            transition(s, c).map(_.toString.toLowerCase) shouldBe expected
          }

    it("names states the registry knows, on both ends of every arc"):
      CommandRegistry.arcs.foreach: a =>
        withClue(s"$a: ") {
          OuterStateRegistry.get(a.from) should not be empty
          OuterStateRegistry.get(a.to)   should not be empty
        }

    it("names commands the runtime has"):
      CommandRegistry.commands.toSet shouldBe PhaseCommand.values.map(_.toString).toSet

  describe("Controlled stop cycle"):
    it("Execute → Stopping → Stopped, rather than straight to Stopped"):
      transition(Execute, Stop) shouldBe Some(Stopping)
      autoNext(Stopping)        shouldBe Some(Stopped)
