package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M28.3 — cross-phase hand-off signal and [[PhaseSequencer]] orchestration. */
class PhaseSequencerSpec extends AnyFunSpec with Matchers:

  // ── Fixtures ───────────────────────────────────────────────────────────────

  private def ds(emId: String, stateName: String): DeviceStatus =
    DeviceStatus(EmRef(emId), StateRef(stateName))

  private val tank = "EM-01"

  /** Condition that is true exactly when signal "level" is on. */
  private val levelHigh = Condition.Status(Tag("level"))
  private val catalog   = ConditionCatalog(Map("levelHigh" -> levelHigh), Vector("levelHigh"))

  private def slotHandingOffTo(target: TransitionTarget): PhaseSlot =
    PhaseSlot.Machine(
      Vector(SubStatus("step1", Vector(ds(tank, "filling")))),
      Vector(Transition(ConditionRef("levelHigh"), target))
    )

  private def phase(name: String, execute: PhaseSlot = PhaseSlot.Flat()): Phase =
    Phase(name,
      execute = execute, aborting = PhaseSlot.Flat(), resetting = PhaseSlot.Flat(),
      starting = PhaseSlot.Flat(), completing = PhaseSlot.Flat(), holding = PhaseSlot.Flat(),
      held = PhaseSlot.Flat())

  private val fill  = phase("fill", slotHandingOffTo(TransitionTarget.ToPhase("drain")))
  private val drain = phase("drain", PhaseSlot.Flat(Vector(ds(tank, "draining"))))
  private val phases = Vector(fill, drain)

  private val on  = SignalMap.of("level" -> 1.0)
  private val off = SignalMap.of("level" -> 0.0)

  /** A snapshot already in Execute, so inner arcs are eligible to fire. */
  private val executing = RuntimeSnapshot.initial().copy(phaseState = PhaseState.Execute)

  // ── PhaseRunner.stepWithHandoff ─────────────────────────────────────────────

  describe("PhaseRunner.stepWithHandoff — ToPhase signal (M28.3)"):

    it("reports no hand-off while the guard condition is false"):
      val (snap, handoff) = PhaseRunner.stepWithHandoff(fill, executing, None, off, 0L, catalog)
      handoff shouldBe None
      snap.phaseState shouldBe PhaseState.Execute

    it("reports the target phase name when the guard fires"):
      val (_, handoff) = PhaseRunner.stepWithHandoff(fill, executing, None, on, 0L, catalog)
      handoff shouldBe Some("drain")

    it("settles the outgoing phase to Complete on hand-off"):
      val (snap, _) = PhaseRunner.stepWithHandoff(fill, executing, None, on, 0L, catalog)
      snap.phaseState shouldBe PhaseState.Complete

    it("clears the outgoing phase's active sub-status on hand-off"):
      val (snap, _) = PhaseRunner.stepWithHandoff(fill, executing, None, on, 0L, catalog)
      snap.activeSubStatuses.get("execute") shouldBe None

    it("step (the convenience overload) discards the hand-off request"):
      val snap = PhaseRunner.step(fill, executing, None, on, 0L, catalog)
      snap.phaseState shouldBe PhaseState.Complete

    it("does not fire from a command-driven transitional state (same guard as ToOuterState)"):
      // A command lands in Holding without auto-advancing, so the command's own
      // transition stays observable for one tick and the arc must wait.
      val holdingHandoff = phase("fill").withSlot("holding", slotHandingOffTo(TransitionTarget.ToPhase("drain")))
      val (snap, handoff) =
        PhaseRunner.stepWithHandoff(holdingHandoff, executing, Some(PhaseCommand.Hold), on, 0L, catalog)
      snap.phaseState shouldBe PhaseState.Holding
      handoff shouldBe None

    it("fires on the next tick once that transitional state has settled"):
      val holdingHandoff = phase("fill").withSlot("holding", slotHandingOffTo(TransitionTarget.ToPhase("drain")))
      val (held, _) =
        PhaseRunner.stepWithHandoff(holdingHandoff, executing, Some(PhaseCommand.Hold), on, 0L, catalog)
      // Holding auto-advances to Held (stable) — the arc on the holding slot is done,
      // so drive the Held slot instead to confirm a settled state does fire.
      val heldHandoff = phase("fill").withSlot("held", slotHandingOffTo(TransitionTarget.ToPhase("drain")))
      val (_, handoff) = PhaseRunner.stepWithHandoff(
        heldHandoff, held.copy(phaseState = PhaseState.Held), None, on, 0L, catalog)
      handoff shouldBe Some("drain")

  // ── PhaseSequencer ──────────────────────────────────────────────────────────

  describe("PhaseSequencer.initial (M28.3)"):

    it("seeds the first phase as active"):
      PhaseSequencer.initial(phases).map(_.activePhase) shouldBe Some("fill")

    it("returns None for a unit with no phases"):
      PhaseSequencer.initial(Vector.empty) shouldBe None

  describe("PhaseSequencer.step (M28.3)"):

    val start = SequencerState("fill", Map("fill" -> executing))

    it("keeps the active phase while no hand-off fires"):
      val next = PhaseSequencer.step(phases, start, None, off, 0L, catalog)
      next.activePhase shouldBe "fill"

    it("switches to the target phase when a hand-off fires"):
      val next = PhaseSequencer.step(phases, start, None, on, 0L, catalog)
      next.activePhase shouldBe "drain"

    it("retains the outgoing phase's settled snapshot for display"):
      val next = PhaseSequencer.step(phases, start, None, on, 0L, catalog)
      next.snapshots("fill").phaseState shouldBe PhaseState.Complete

    it("resets the incoming phase to a fresh snapshot on hand-off"):
      // Give "drain" leftover state from an earlier run; it must not survive.
      val stale = start.copy(snapshots = start.snapshots +
        ("drain" -> RuntimeSnapshot.initial().copy(phaseState = PhaseState.Held)))
      val next = PhaseSequencer.step(phases, stale, None, on, 0L, catalog)
      next.snapshots("drain") shouldBe RuntimeSnapshot.initial(on)

    // SIGMA F_0008 — the rule the simulation always had, now the only one: a hand-off
    // changes who is in control, not what the sensors read. This object used to
    // hand the incoming phase an empty signal map; RuntimeValueSource kept them.
    it("carries the current signal readings into the incoming phase"):
      val next = PhaseSequencer.step(phases, start, None, on, 0L, catalog)
      next.snapshots("drain").signals shouldBe on
      next.snapshots("drain").phaseState shouldBe RuntimeSnapshot.initial().phaseState

    it("runs the incoming phase on the following tick"):
      val handed = PhaseSequencer.step(phases, start, None, on, 0L, catalog)
      val ran    = PhaseSequencer.step(phases, handed, Some(PhaseCommand.Reset), off, 0L, catalog)
      ran.activePhase shouldBe "drain"
      ran.snapshots("drain").phaseState should not be PhaseState.Stopped

    it("only advances the active phase — siblings are untouched"):
      val next = PhaseSequencer.step(phases, start, None, off, 0L, catalog)
      next.snapshots.get("drain") shouldBe None

    it("drops a hand-off naming a phase absent from the model"):
      val ghostFill = phase("fill", slotHandingOffTo(TransitionTarget.ToPhase("ghost")))
      val next = PhaseSequencer.step(Vector(ghostFill, drain), start, None, on, 0L, catalog)
      next.activePhase shouldBe "fill"
      next.snapshots("fill").phaseState shouldBe PhaseState.Complete

    it("is a no-op when the active phase is not in the model"):
      val orphan = SequencerState("nosuch", Map.empty)
      PhaseSequencer.step(phases, orphan, None, on, 0L, catalog) shouldBe orphan

    it("supports a phase handing off to itself (batch loop)"):
      val looping = phase("fill", slotHandingOffTo(TransitionTarget.ToPhase("fill")))
      val next = PhaseSequencer.step(Vector(looping), start, None, on, 0L, catalog)
      next.activePhase shouldBe "fill"
      next.snapshots("fill") shouldBe RuntimeSnapshot.initial(on)

  describe("SequencerState.activeSnapshot (M28.3)"):

    it("returns a fresh snapshot for a phase that has never run"):
      SequencerState("fill").activeSnapshot shouldBe RuntimeSnapshot.initial()

    it("returns the stored snapshot once the phase has run"):
      SequencerState("fill", Map("fill" -> executing)).activeSnapshot shouldBe executing
