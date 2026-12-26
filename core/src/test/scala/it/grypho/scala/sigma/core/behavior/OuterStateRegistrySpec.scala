package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M42.1 — the outer-state table's own invariants.
  *
  * These are the checks that make the coming renumber safe to perform as an edit
  * to one file. The generator specs already pin the *emitted* numbers byte for
  * byte, so they prove the table matches today's output; what they cannot catch
  * is a table that is internally inconsistent — two states sharing a number, a
  * transitional state with nowhere to advance to — because such a table can still
  * produce plausible-looking code.
  */
class OuterStateRegistrySpec extends AnyFunSpec with Matchers:

  describe("OuterStateRegistry"):

    it("names every state exactly once"):
      val keys = OuterStateRegistry.all.map(_.key)
      keys.distinct shouldBe keys

    it("gives every state its own PLC number"):
      val idx = OuterStateRegistry.all.map(_.plcIndex)
      idx.distinct shouldBe idx

    it("is ordered by PLC number, which is what makes the table readable"):
      val idx = OuterStateRegistry.all.map(_.plcIndex)
      idx shouldBe idx.sorted

    it("labels a state as its key with an initial capital"):
      OuterStateRegistry.all.foreach { s =>
        s.label shouldBe s.key.capitalize
      }

    // A transitional state that advances nowhere would stall a running phase; a
    // stable one that advances somewhere would never wait for its command.
    it("gives every transitional state somewhere to advance to, and no stable one"):
      OuterStateRegistry.all.filter(_.isTransitional).foreach { s =>
        withClue(s"${s.key}: ") { s.autoNext should not be empty }
      }
      OuterStateRegistry.all.filter(_.isStable).foreach { s =>
        withClue(s"${s.key}: ") { s.autoNext shouldBe empty }
      }

    it("advances only to states that exist"):
      OuterStateRegistry.all.flatMap(_.autoNext).foreach { target =>
        withClue(s"$target: ") { OuterStateRegistry.get(target) should not be empty }
      }

    it("refuses an unknown key rather than emitting a wrong branch number"):
      a[RuntimeException] should be thrownBy OuterStateRegistry.index("nonesuch")
      a[RuntimeException] should be thrownBy OuterStateRegistry.label("nonesuch")

  describe("the PackML state set (M42.1)"):

    // Verified against OPC 30050 §6.3.6–§6.3.8, which publishes these numbers
    // free. Pinned here because a wrong one produces self-consistent code that
    // passes every other test in this repository and is silently non-conformant.
    it("numbers every state as PackML does"):
      OuterStateRegistry.all.map(s => s.key -> s.plcIndex).toMap shouldBe Map(
        "clearing" -> 1, "stopped" -> 2, "starting" -> 3, "idle" -> 4,
        "suspended" -> 5, "execute" -> 6, "stopping" -> 7, "aborting" -> 8,
        "aborted" -> 9, "holding" -> 10, "held" -> 11, "unholding" -> 12,
        "suspending" -> 13, "unsuspending" -> 14, "resetting" -> 15,
        "completing" -> 16, "complete" -> 17
      )

    it("has all seventeen, and leaves 0 meaning no state"):
      OuterStateRegistry.all.size shouldBe 17
      OuterStateRegistry.all.map(_.plcIndex).min shouldBe 1

  describe("what a Phase can carry"):

    // The measurement M42 existed to act on: ten of the seventeen states had
    // nowhere to put logic, so a phase resting in one commanded whatever the
    // previous state left. M42.2 closed that by keying a Phase's slots, and
    // this is the assertion that says so.
    it("carries logic for every one of the seventeen states"):
      OuterStateRegistry.slotKeys.size shouldBe 17
      OuterStateRegistry.all.filterNot(_.hasSlot) shouldBe empty

    // M42.8 — decision 3: every stable state is a legal ToOuterState target, so a
    // guard can trip a phase straight to Aborted or Stopped. That is how a fault
    // is modelled, and both were already reachable at runtime via Abort and Stop.
    it("accepts every state as a transition target"):
      val phase = Phase("fill",
        execute = PhaseSlot.Machine(
          Vector(SubStatus("s1", Vector.empty)),
          OuterStateRegistry.all.map(s => Transition(ConditionRef.AlwaysTrue, TransitionTarget.ToOuterState(s.key)))
        ),
        aborting = PhaseSlot.Flat(Vector.empty))
      val cell = ProcessCell("c", "C", Vector(ProcessUnit("U-01", "U",
        ConditionCatalog(Map.empty), Vector.empty, Phases(PhaseModelKind.StateMachine, Vector(phase)))))
      Validate.processCell(cell) shouldBe Right(cell)

    it("still rejects a transition target that names no state at all"):
      val phase = Phase("fill",
        execute = PhaseSlot.Machine(
          Vector(SubStatus("s1", Vector.empty)),
          Vector(Transition(ConditionRef.AlwaysTrue, TransitionTarget.ToOuterState("nonesuch")))
        ),
        aborting = PhaseSlot.Flat(Vector.empty))
      val cell = ProcessCell("c", "C", Vector(ProcessUnit("U-01", "U",
        ConditionCatalog(Map.empty), Vector.empty, Phases(PhaseModelKind.StateMachine, Vector(phase)))))
      Validate.processCell(cell) match
        case Left(errs) => errs should contain(ValidationError.UnknownOuterStateKey("phase 'fill'", "nonesuch"))
        case Right(_)   => fail("expected an unknown outer state key")

    it("agrees with the mutation layer and the validator about which seven"):
      // Both derive from here since M42.1; this fails if either grows its own list again.
      OuterStateRegistry.slotKeySet shouldBe OuterStateRegistry.slotKeys.toSet
      OuterStateRegistry.slotKeys.forall(k => OuterStateRegistry.get(k).exists(_.hasSlot)) shouldBe true
