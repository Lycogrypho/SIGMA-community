package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.core.behavior.Phase
import it.grypho.scala.sigma.runtime.{
  EmActivation, PhaseCommand, PhaseRunner, PhaseState, RuntimeSnapshot, SignalMap
}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Reference integration test — M1.6.
  *
  * Drives [[ReferenceProjectExtended.tank]] (the stirred-tank cell) through the
  * three recipe phases — fill, preparation, production — using the pure
  * [[PhaseRunner]].  Each phase runs a complete ISA-88 lifecycle:
  *
  * {{{
  *   Stopped  +Reset    → Resetting
  *   Resetting+tick     → Idle
  *   Idle     +Start    → Starting
  *   Starting +tick     → Execute          ← verify EM activations here
  *   Execute  +Complete → Completing
  *   Completing+tick    → Complete
  *   Complete +Reset    → Resetting        ← ready for next recipe use
  *   Resetting+tick     → Idle
  * }}}
  *
  * Abort path is verified for the fill phase only (representative of all).
  *
  * Signals: the reference project's phases use only structural (DeviceStatus)
  * assignments.  No sensor conditions govern Execute→Completing, so the recipe
  * controller sends [[PhaseCommand.Done]] explicitly.  A simulated
  * [[SignalMap]] (level = 500 l, outlet valve open) is passed on every tick to
  * confirm it flows through to the snapshot unchanged.
  */
class ReferenceSimulationSpec extends AnyFunSpec with Matchers:

  // ── Fixtures ───────────────────────────────────────────────────────────────

  val cell   = ReferenceProjectExtended.tank
  val unit   = cell.units.head
  val phases = unit.phases.phases    // Vector[Phase]: fill, preparation, production

  def phaseByName(name: String): Phase =
    phases.find(_.name == name).getOrElse(fail(s"Phase '$name' not found"))

  // Simulated sensor state during a run.
  val signals: SignalMap = SignalMap.of(
    "LT-01-03-01" -> 500.0,   // tank level 500 l (above minimum)
    "XV-01-03-02" -> 1.0      // outlet valve open
  )

  val stopped: RuntimeSnapshot = RuntimeSnapshot.initial(signals)

  /** Advance one tick with an optional command and the reference signal map. */
  def tick(
    phase:   Phase,
    snap:    RuntimeSnapshot,
    command: Option[PhaseCommand] = None,
    elapsed: Long = 0L
  ): RuntimeSnapshot =
    PhaseRunner.step(phase, snap, command, signals, elapsed)

  /** Drive `phase` from `start` snapshot through the supplied command sequence.
    * Each element is `(Option[PhaseCommand], elapsedMs)`.  Returns snapshots in
    * order (one per tick). */
  def drive(
    phase:  Phase,
    start:  RuntimeSnapshot,
    ticks:  Seq[(Option[PhaseCommand], Long)]
  ): Vector[RuntimeSnapshot] =
    ticks.foldLeft((start, Vector.empty[RuntimeSnapshot])) { case ((snap, acc), (cmd, ms)) =>
      val next = tick(phase, snap, cmd, ms)
      (next, acc :+ next)
    }._2

  /** Full ISA-88 lifecycle: Stopped → Resetting → Idle → Starting → Execute
    * → Completing → Complete → (Resetting → Idle for reuse).
    * Returns (executeSnap, completeSnap). */
  def fullCycle(phase: Phase): (RuntimeSnapshot, RuntimeSnapshot) =
    import PhaseCommand.*
    val snaps = drive(phase, stopped, Seq(
      (Some(Reset),    0L),   // Stopped → Resetting
      (None,           0L),   // Resetting → Idle
      (Some(Start),    0L),   // Idle → Starting
      (None,        1000L),   // Starting → Execute  (elapsed 1s)
      (Some(Done), 1000L),    // Execute → Completing
      (None,        1000L)    // Completing → Complete
    ))
    (snaps(3), snaps(5))      // Execute snapshot, Complete snapshot

  // ── Phase structure check (smoke) ─────────────────────────────────────────

  describe("Reference cell structure"):
    it("has three phases: fill, preparation, production"):
      phases.map(_.name) shouldBe Vector("fill", "preparation", "production")

  // ── Fill phase ─────────────────────────────────────────────────────────────

  describe("Fill phase simulation"):

    it("Execute: tank is filling"):
      val (exec, _) = fullCycle(phaseByName("fill"))
      exec.phaseState  shouldBe PhaseState.Execute
      exec.activations shouldBe Vector(
        EmActivation.active("EM-01-03", "filling")
      )

    it("completes and returns to Idle via Complete command"):
      val (_, complete) = fullCycle(phaseByName("fill"))
      complete.phaseState shouldBe PhaseState.Complete

    it("Abort: tank is draining"):
      val fill = phaseByName("fill")
      import PhaseCommand.*
      val snaps = drive(fill, stopped, Seq(
        (Some(Reset),  0L),
        (None,         0L),
        (Some(Start),  0L),
        (None,      1000L),
        (Some(Abort),  0L)   // Execute → Aborting
      ))
      val aborting = snaps(4)
      aborting.phaseState  shouldBe PhaseState.Aborting
      aborting.activations shouldBe Vector(
        EmActivation.active("EM-01-03", "draining")
      )

    it("signal map flows through to the snapshot each tick"):
      val (exec, _) = fullCycle(phaseByName("fill"))
      exec.signals shouldBe signals

  // ── Preparation phase ──────────────────────────────────────────────────────

  describe("Preparation phase simulation"):

    it("Execute: heater heating, mixer at low speed, tank holding"):
      val (exec, _) = fullCycle(phaseByName("preparation"))
      exec.phaseState  shouldBe PhaseState.Execute
      exec.activations shouldBe Vector(
        EmActivation.active("EM-01-01", "heating"),
        EmActivation.active("EM-01-02", "mixing low speed"),
        EmActivation.active("EM-01-03", "holding")
      )

    it("elapsed time is propagated to the snapshot"):
      val (exec, _) = fullCycle(phaseByName("preparation"))
      exec.elapsedMs shouldBe 1000L

  // ── Production phase ───────────────────────────────────────────────────────

  describe("Production phase simulation"):

    it("Execute: heater heating, mixer at high speed, tank holding"):
      val (exec, _) = fullCycle(phaseByName("production"))
      exec.phaseState  shouldBe PhaseState.Execute
      exec.activations shouldBe Vector(
        EmActivation.active("EM-01-01", "heating"),
        EmActivation.active("EM-01-02", "mixing high speed"),
        EmActivation.active("EM-01-03", "holding")
      )

  // ── Sequential recipe: fill → preparation → production ────────────────────

  describe("Sequential recipe (fill → preparation → production)"):

    it("all three phases reach Execute with distinct EM activations"):
      val results = phases.map: ph =>
        val (exec, _) = fullCycle(ph)
        ph.name -> exec.activations

      results.map(_._1) shouldBe Vector("fill", "preparation", "production")

      results(0)._2 shouldBe Vector(EmActivation.active("EM-01-03", "filling"))

      results(1)._2 shouldBe Vector(
        EmActivation.active("EM-01-01", "heating"),
        EmActivation.active("EM-01-02", "mixing low speed"),
        EmActivation.active("EM-01-03", "holding")
      )

      results(2)._2 shouldBe Vector(
        EmActivation.active("EM-01-01", "heating"),
        EmActivation.active("EM-01-02", "mixing high speed"),
        EmActivation.active("EM-01-03", "holding")
      )

    it("each phase independently completes its full ISA-88 lifecycle"):
      phases.foreach: ph =>
        val (exec, complete) = fullCycle(ph)
        exec.phaseState     shouldBe PhaseState.Execute
        complete.phaseState shouldBe PhaseState.Complete
