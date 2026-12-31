package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0091 — what validation accepts and a user probably did not mean. */
class ModelNotesSpec extends AnyFunSpec with Matchers:

  private val unconditional = ConditionRef.AlwaysTrue

  private def notes(state: String, target: TransitionTarget, condition: ConditionRef = unconditional): Vector[String] =
    val fill = Phase.empty("fill").withSlot(state,
      PhaseSlot.Machine(Vector(SubStatus("a"), SubStatus("b")), Vector(Transition(condition, target))))
    ModelNotes.of(Vector(ProcessCell("C", "c", Vector(ProcessUnit("U1", "u", ConditionCatalog(Map.empty), Vector.empty,
      Phases(PhaseModelKind.StateMachine, Vector(Phase.empty("drain"), fill)))))))

  describe("an exit from a state that advances by itself"):

    it("is noted with its place, its target and what happens instead"):
      notes("completing", TransitionTarget.ToPhase("drain")) shouldBe Vector(
        "cell 'C' / unit 'U1' / phase 'fill' / completing: the transition to phase 'drain' has no effect, because " +
          "Completing goes on to Complete by itself. Put it in a stable state, such as Execute")

    it("is noted in every transitional state, and in no stable one"):
      OuterStateRegistry.all.foreach { s =>
        withClue(s"${s.key}: ")(notes(s.key, TransitionTarget.ToOuterState("aborting")).size shouldBe (if s.isTransitional then 1 else 0))
      }

    it("is not noted when it only changes the sub-status, or is parked"):
      notes("completing", TransitionTarget.ToSubStatus("b")) shouldBe empty
      notes("completing", TransitionTarget.ToPhase("drain"), ConditionRef.AlwaysFalse) shouldBe empty
