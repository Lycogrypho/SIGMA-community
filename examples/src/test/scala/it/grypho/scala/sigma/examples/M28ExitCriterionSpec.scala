package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.StGenerator
import it.grypho.scala.sigma.persistence.{Codecs, SigmaProject}
import it.grypho.scala.sigma.runtime.{
  PhaseCommand, PhaseSequencer, PhaseState, RuntimeSnapshot, SequencerState, SignalMap
}
import it.grypho.scala.sigma.testkit.M28ExitCriterionFixture.*
import Codecs.given
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import upickle.default.*

/** M28 exit criterion — unit-level phase sequencer, end to end.
  *
  * A unit has two phases, "fill" and "drain"; "fill"'s Execute machine carries a
  * `ToPhase("drain")` transition guarded by a level condition.  This spec walks the
  * whole chain on that one project:
  *
  *   1. the model validates, and a dangling `ToPhase` target is rejected
  *   2. the project round-trips through the JSON and XML codecs
  *   3. the sequencer runs "fill", reaches the guard, and hands off
  *   4. "drain" becomes active from its initial state, ready to run on the next tick
  *   5. the generated ST emits one dispatch construct that calls a single phase FB
  *      per scan and switches on the hand-off
  */
class M28ExitCriterionSpec extends AnyFunSpec with Matchers:

  // ── 1. Model validates; dangling targets are rejected ──────────────────────

  describe("1 — model + validation"):

    it("the two-phase hand-off project passes Validate.processCell"):
      Validate.processCell(cell) shouldBe Right(cell)

    it("a ToPhase target naming an unknown phase is rejected"):
      val ghost = fill.withSlot("completing", PhaseSlot.Machine(
        Vector(SubStatus("settle", Vector.empty)),
        Vector(Transition(ConditionRef("levelHigh"), TransitionTarget.ToPhase("nosuch")))
      ))
      val badUnit = unit.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(ghost, drain)))
      Validate.processCell(ProcessCell("C", "", Vector(badUnit))) match
        case Left(errs) => errs.exists(_.toString.contains("nosuch")) shouldBe true
        case Right(_)   => fail("expected a validation error for the dangling ToPhase target")

  // ── 2. Persistence round-trip ──────────────────────────────────────────────

  describe("2 — persistence"):

    it("round-trips through the JSON codec"):
      SigmaProject.decode(write(project)) shouldBe Right(project)

    it("round-trips through the XML codec"):
      SigmaProject.decodeXml(SigmaProject.encodeXml(project)) shouldBe Right(project)

  // ── 3 + 4. Runtime hand-off ────────────────────────────────────────────────

  describe("3 + 4 — sequencer hand-off"):

    val phases  = unit.phases.phases
    val levelOn = SignalMap.of(lt.value -> 1.0)

    /** "fill" sitting in Execute, the stable state where its hand-off arc lives. */
    val atExecute = SequencerState("fill",
      Map("fill" -> RuntimeSnapshot.initial().copy(phaseState = PhaseState.Execute)))

    it("starts with the unit's first phase in control"):
      PhaseSequencer.initial(phases).map(_.activePhase) shouldBe Some("fill")

    it("holds 'fill' while the level guard is false"):
      val next = PhaseSequencer.step(phases, atExecute, None, SignalMap.of(lt.value -> 0.0), 0L, catalog)
      next.activePhase shouldBe "fill"

    it("hands off to 'drain' once the level guard fires"):
      val next = PhaseSequencer.step(phases, atExecute, None, levelOn, 0L, catalog)
      next.activePhase shouldBe "drain"

    it("settles the outgoing 'fill' to Complete"):
      val next = PhaseSequencer.step(phases, atExecute, None, levelOn, 0L, catalog)
      next.snapshots("fill").phaseState shouldBe PhaseState.Complete

    // Its initial state, with the level reading carried over: the tank did not
    // empty because control moved (the one hand-off rule since SIGMA F_0008).
    it("'drain' begins from its initial state"):
      val next = PhaseSequencer.step(phases, atExecute, None, levelOn, 0L, catalog)
      next.snapshots("drain") shouldBe RuntimeSnapshot.initial(levelOn)

    it("'drain' runs on the following tick"):
      val handed = PhaseSequencer.step(phases, atExecute, None, levelOn, 0L, catalog)
      // Reset is the ISA-88 command valid from Stopped; it drives Stopped → Resetting.
      val ran    = PhaseSequencer.step(phases, handed, Some(PhaseCommand.Reset), levelOn, 0L, catalog)
      ran.activePhase shouldBe "drain"
      ran.snapshots("drain").phaseState shouldBe PhaseState.Resetting

  // ── 5. Generated ST dispatch ───────────────────────────────────────────────

  describe("5 — generated ST"):

    val files = StGenerator.generate(project)

    def content(name: String): String =
      files.find(_.path == s"st/TankCell/$name").getOrElse(fail(s"missing $name")).content

    it("emits exactly one dispatch PROGRAM for the unit"):
      files.count(_.path.contains("phase_sequencer")) shouldBe 1

    it("the dispatch calls a single phase FB per scan"):
      val seq = content("phase_sequencer_U_01.st")
      seq should include("CASE ActivePhase OF")
      seq should include("fb_fill(")
      seq should include("fb_drain(")

    it("the dispatch switches phase on the hand-off request"):
      val seq = content("phase_sequencer_U_01.st")
      seq should include("IF fb_fill.RequestedPhase <> 0 THEN")
      seq should include("ActivePhase  := fb_fill.RequestedPhase;")

    it("the 'fill' FB raises the hand-off and settles to Complete"):
      // "drain" is the 2nd phase → RequestedPhase 2; State 6 = Complete
      content("phase_U_01_fill.st") should include("RequestedPhase := 2; State := 17;")

    it("the incoming phase is reset for one scan after a hand-off"):
      content("phase_sequencer_U_01.st") should include("ResetPending := TRUE;")
      content("phase_U_01_drain.st")     should include("IF ResetPhase THEN")
