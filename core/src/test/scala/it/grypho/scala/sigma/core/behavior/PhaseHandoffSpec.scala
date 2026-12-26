package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M28.2 — `TransitionTarget.ToPhase` model + Validate rule. */
class PhaseHandoffSpec extends AnyFunSpec with Matchers:

  // ── Shared fixtures ──────────────────────────────────────────────────────────

  private val em = EquipmentModule("EM-01", "Valve",
    states = Vector(State("open", Vector.empty), State("closed", Vector.empty))
  )

  private val catalog = ConditionCatalog(
    byName = Map("levelHigh" -> Condition.Status(Tag("LT-01"))),
    order  = Vector("levelHigh")
  )

  /** A phase with all seven slots empty unless `completing` is overridden. */
  private def emptyPhase(name: String, completing: PhaseSlot = PhaseSlot.Flat()): Phase =
    Phase(name,
      execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat(), resetting = PhaseSlot.Flat(),
      starting = PhaseSlot.Flat(), completing = completing, holding = PhaseSlot.Flat(),
      held = PhaseSlot.Flat()
    )

  /** A phase whose `completing` slot is a machine with one sub-status and one
    * outgoing transition to `target`. */
  private def phaseHandingOffTo(name: String, target: TransitionTarget): Phase =
    emptyPhase(name,
      completing = PhaseSlot.Machine(
        Vector(SubStatus("step1", Vector(DeviceStatus(EmRef("EM-01"), StateRef("closed"))))),
        Vector(Transition(ConditionRef("levelHigh"), target))
      )
    )

  private def unitWith(phases: Phase*): ProcessUnit =
    ProcessUnit("U-01", "Tank", catalog, Vector(em),
      Phases(PhaseModelKind.StateMachine, phases.toVector))

  private def cellWith(phases: Phase*): ProcessCell =
    ProcessCell("C-01", "Test Cell", Vector(unitWith(phases*)))

  // ── Model ────────────────────────────────────────────────────────────────────

  describe("TransitionTarget.ToPhase (M28.2)"):

    it("is a TransitionTarget alongside ToSubStatus and ToOuterState"):
      val t: TransitionTarget = TransitionTarget.ToPhase("drain")
      t shouldBe a[TransitionTarget]

    it("carries the target phase name"):
      TransitionTarget.ToPhase("drain").name shouldBe "drain"

  // ── Validate ─────────────────────────────────────────────────────────────────

  describe("Validate.processCell — ToPhase target resolution (M28.2)"):

    it("accepts a ToPhase targeting an existing sibling phase"):
      val cell = cellWith(phaseHandingOffTo("fill", TransitionTarget.ToPhase("drain")), emptyPhase("drain"))
      Validate.processCell(cell) shouldBe a[Right[?, ?]]

    it("reports a ToPhase targeting a phase that does not exist"):
      val cell = cellWith(phaseHandingOffTo("fill", TransitionTarget.ToPhase("ghost")), emptyPhase("drain"))
      Validate.processCell(cell) match
        case Left(errs) => errs should contain(ValidationError.UnknownPhaseTarget("phase 'fill'", "ghost"))
        case Right(_)   => fail("expected an error")

    it("allows a phase to hand off to itself (batch-loop pattern)"):
      val cell = cellWith(phaseHandingOffTo("fill", TransitionTarget.ToPhase("fill")))
      Validate.processCell(cell) shouldBe a[Right[?, ?]]

    it("still resolves ToSubStatus and ToOuterState targets unchanged"):
      val subCell   = cellWith(phaseHandingOffTo("fill", TransitionTarget.ToSubStatus("step1")))
      val outerCell = cellWith(phaseHandingOffTo("fill", TransitionTarget.ToOuterState("aborting")))
      Validate.processCell(subCell)   shouldBe a[Right[?, ?]]
      Validate.processCell(outerCell) shouldBe a[Right[?, ?]]

    it("still rejects an unknown sub-status target (no regression from the new arm)"):
      val cell = cellWith(phaseHandingOffTo("fill", TransitionTarget.ToSubStatus("nope")))
      Validate.processCell(cell) match
        case Left(errs) => errs should contain(ValidationError.UnknownSubStatus("phase 'fill'", "nope"))
        case Right(_)   => fail("expected an error")
