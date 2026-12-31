package it.grypho.scala.sigma.runtime

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.{
  BoolSignal, CommandRegistry, Condition, ConditionCatalog, ConditionRef, DeviceStatus, EmRef, EquipmentModule,
  OuterStateRegistry, PackTagGroup, ParamRef, Parameter, Phase, PhaseSlot, PhaseTimer, RealSignal,
  SignalValue as BehaviorSignal,
  StateRef, SubStatus, Subscription, Tag, Threshold, TimerKind, Transition, TransitionTarget, UnitMode
}
import RuntimeValueSource.*

class RuntimeValueSourceSpec extends AnyFunSpec with Matchers:

  // ── Fixtures ───────────────────────────────────────────────────────────────

  private def ds(emId: String, stateName: String): DeviceStatus =
    DeviceStatus(EmRef(emId), StateRef(stateName))

  val heater = "EM-01"
  val tank   = "EM-03"

  val fillPhase: Phase = Phase(
    name     = "fill",
    execute  = PhaseSlot.Flat(Vector(ds(tank, "filling"))),
    aborting = PhaseSlot.Flat(Vector(ds(tank, "draining")))
  )

  val prepPhase: Phase = Phase(
    name     = "preparation",
    execute  = PhaseSlot.Flat(Vector(ds(heater, "heating"), ds(tank, "holding"))),
    aborting = PhaseSlot.Flat(Vector(ds(heater, "off"),     ds(tank, "draining")))
  )

  private def ttTag: Tag = Tag("TT-01")
  private def htTag: Tag = Tag("HT-01")
  private def ltTag: Tag = Tag("LT-01")

  private def phaseSt: Tag             = Tag(PhaseStateTag)
  private def modeTag: Tag             = Tag(PhaseModeTag)
  private def emSt(emId: String): Tag  = Tag(emStateTag(emId))
  private def cmd(c: PhaseCommand): Tag = Tag(cmdTag(c))

  private def rvs(
    phase: Phase            = fillPhase,
    initial: RuntimeSnapshot = RuntimeSnapshot.initial()
  ): RuntimeValueSource = RuntimeValueSource(phase, initial)

  // ── read — phase state ────────────────────────────────────────────────────

  describe("read — phase state"):

    it("returns Stopped ordinal for the initial snapshot"):
      rvs().read(phaseSt) shouldBe Some(RealSignal(PhaseState.Stopped.ordinal.toFloat))

    it("reflects the state embedded in a custom initial snapshot"):
      val snap = RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 0L)
      rvs(fillPhase, snap).read(phaseSt) shouldBe Some(RealSignal(PhaseState.Execute.ordinal.toFloat))

  // ── read — EM state ───────────────────────────────────────────────────────

  // ── read / write — the mode in force (M42.12) ─────────────────────────────

  describe("the mode in force"):

    it("reads the first declared mode before anyone selects one"):
      rvs().read(modeTag) shouldBe Some(RealSignal(UnitMode.Producing.number.toFloat))

    it("accepts a selection by number from a resting state"):
      val vs = rvs()
      vs.write(modeTag, RealSignal(UnitMode.Maintenance.number.toFloat))
      vs.read(modeTag)       shouldBe Some(RealSignal(2.0f))
      vs.snapshot.mode       shouldBe "Maintenance"
      vs.snapshot.refusal    shouldBe None

    // SIGMA F_0003 16c, DECISION 1(a) — a request mid-sequence is held, not refused, and
    // takes effect at the first state the requested mode permits a change in.
    it("holds a request mid-sequence, leaving the mode in force"):
      val vs = rvs(initial = RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 0L))
      vs.write(modeTag, RealSignal(2.0f))
      vs.read(modeTag)      shouldBe Some(RealSignal(1.0f))
      vs.requestedMode      shouldBe Some("Maintenance")
      vs.snapshot.refusal   shouldBe None

    it("applies a held request once the machine reaches a resting state, and notifies"):
      val vs   = rvs(initial = RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 0L))
      var seen = Vector.empty[BehaviorSignal]
      vs.subscribe(modeTag, s => seen = seen :+ s)
      vs.write(modeTag, RealSignal(2.0f))
      seen shouldBe empty
      vs.write(cmd(PhaseCommand.Stop), BoolSignal(true))
      vs.snapshot.phaseState shouldBe PhaseState.Stopped
      vs.read(modeTag)       shouldBe Some(RealSignal(2.0f))
      vs.snapshot.mode       shouldBe "Maintenance"
      vs.requestedMode       shouldBe None
      seen                   shouldBe Vector(RealSignal(2.0f))

    it("cancels a held request when the mode in force is asked for again"):
      val vs = rvs(initial = RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 0L))
      vs.write(modeTag, RealSignal(2.0f))
      vs.write(modeTag, RealSignal(1.0f))
      vs.requestedMode shouldBe None
      vs.write(cmd(PhaseCommand.Stop), BoolSignal(true))
      vs.read(modeTag) shouldBe Some(RealSignal(1.0f))

    it("keeps holding through a resting state the requested mode does not have"):
      val noStopped = UnitMode("NoStop", 4, UnitMode.allStates - "stopped")
      val vs = RuntimeValueSource(fillPhase,
        RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 0L),
        modes = UnitMode.standard :+ noStopped)
      vs.write(modeTag, RealSignal(4.0f))
      vs.write(cmd(PhaseCommand.Stop), BoolSignal(true))
      vs.snapshot.phaseState shouldBe PhaseState.Stopped
      vs.read(modeTag)       shouldBe Some(RealSignal(1.0f))
      vs.requestedMode       shouldBe Some("NoStop")

    it("refuses a number no mode has, rather than silently ignoring the write"):
      val vs = rvs()
      vs.write(modeTag, RealSignal(99.0f))
      vs.read(modeTag) shouldBe Some(RealSignal(1.0f))
      vs.snapshot.refusal.get.reason should include("no mode has number 99")

    it("notifies subscribers when the mode actually changes"):
      val vs   = rvs()
      var seen = Vector.empty[BehaviorSignal]
      vs.subscribe(modeTag, s => seen = seen :+ s)
      vs.write(modeTag, RealSignal(3.0f))
      seen shouldBe Vector(RealSignal(3.0f))

    // What the mode is *for*: a machine in Maintenance cannot enter Suspending, so
    // the command that would take it there does nothing but report why.
    it("runs the phase in the selected mode"):
      val vs = rvs(initial = RuntimeSnapshot(PhaseState.Idle, Vector.empty, SignalMap.empty, 0L))
      vs.write(modeTag, RealSignal(2.0f))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.snapshot.phaseState shouldBe PhaseState.Execute
      vs.write(cmd(PhaseCommand.Suspend), BoolSignal(true))
      vs.snapshot.phaseState          shouldBe PhaseState.Execute
      vs.snapshot.refusal.map(_.what) shouldBe Some("Suspend")

  // ── the PackTags over the simulation (M42.17) ─────────────────────────────

  describe("the PackTags over the simulation"):

    def pt(path: String): Tag = Tag(s"packml/$path")

    it("reports the mode in force, the supported-modes mask and no change in progress"):
      val vs = rvs()
      vs.read(pt("Status/UnitModeCurrent"))         shouldBe Some(RealSignal(1.0f))
      vs.read(pt("Status/UnitModeRequested"))       shouldBe Some(RealSignal(1.0f))
      vs.read(pt("Status/UnitSupportedModes"))      shouldBe Some(RealSignal(14.0f))   // bits 1, 2, 3
      vs.read(pt("Status/UnitModeChangeInProcess")) shouldBe Some(BoolSignal(false))
      vs.read(pt("Status/StateChangeInProcess"))    shouldBe Some(BoolSignal(false))
      vs.read(pt("Status/MachSpeed"))               shouldBe None   // a stub: the node holds it, not the runtime

    // DECISION 2 — the standard interface drives the machine: CntrlCmd is a latch,
    // CmdChangeRequest acts once when written true, exactly as the PLC handshake.
    it("drives the phase through Command.CntrlCmd and CmdChangeRequest, one request per command"):
      val vs = rvs()
      vs.write(pt("Command/CntrlCmd"), RealSignal(CommandRegistry.cntrlCmd("Reset").toFloat))
      vs.snapshot.phaseState shouldBe PhaseState.Stopped          // the latch alone does nothing
      vs.write(pt("Command/CmdChangeRequest"), BoolSignal(true))
      vs.snapshot.phaseState shouldBe PhaseState.Idle             // Resetting, drained to Idle
      vs.read(pt("Status/StateRequested"))   shouldBe Some(RealSignal(OuterStateRegistry.index("resetting").toFloat))
      vs.read(pt("Command/CmdChangeRequest")) shouldBe Some(BoolSignal(false))
      vs.write(pt("Command/CntrlCmd"), RealSignal(CommandRegistry.cntrlCmd("Start").toFloat))
      vs.snapshot.phaseState shouldBe PhaseState.Idle
      vs.write(pt("Command/CmdChangeRequest"), BoolSignal(true))
      vs.snapshot.phaseState shouldBe PhaseState.Execute

    it("refuses a CntrlCmd number no command has, and says so"):
      val vs = rvs()
      vs.write(pt("Command/CntrlCmd"), RealSignal(42.0f))
      vs.write(pt("Command/CmdChangeRequest"), BoolSignal(true))
      vs.snapshot.phaseState shouldBe PhaseState.Stopped
      vs.snapshot.refusal.map(_.what) shouldBe Some("CntrlCmd 42")

    it("requests a mode through Command.UnitMode and UnitModeChangeRequest, held mid-sequence"):
      val resting = rvs()
      resting.write(pt("Command/UnitMode"), RealSignal(2.0f))
      resting.write(pt("Command/UnitModeChangeRequest"), BoolSignal(true))
      resting.read(pt("Status/UnitModeCurrent")) shouldBe Some(RealSignal(2.0f))
      val busy = rvs(initial = RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 0L))
      busy.write(pt("Command/UnitMode"), RealSignal(2.0f))
      busy.write(pt("Command/UnitModeChangeRequest"), BoolSignal(true))
      busy.read(pt("Status/UnitModeCurrent"))         shouldBe Some(RealSignal(1.0f))
      busy.read(pt("Status/UnitModeRequested"))       shouldBe Some(RealSignal(2.0f))
      busy.read(pt("Status/UnitModeChangeInProcess")) shouldBe Some(BoolSignal(true))

    it("reports a transitional state as a change in progress"):
      val vs = rvs(initial = RuntimeSnapshot(PhaseState.Starting, Vector.empty, SignalMap.empty, 0L))
      vs.read(pt("Status/StateChangeInProcess")) shouldBe Some(BoolSignal(true))

    // SIGMA F_0003 16d's rules, in the simulation: seconds per tick, indexed by the
    // mode's and the state's *position* (Stopped is the registry's 2nd, Idle its 4th).
    it("counts the Admin times in seconds, by position, and zeroes AccTimeSinceReset on a reset"):
      val vs = rvs()
      (1 to 3).foreach(_ => vs.stepOnce())
      vs.read(pt("Admin/ModeCurrentTime/1"))       shouldBe Some(RealSignal(3.0f))
      vs.read(pt("Admin/ModeCumulativeTime/1"))    shouldBe Some(RealSignal(3.0f))
      vs.read(pt("Admin/StateCurrentTime/1/2"))    shouldBe Some(RealSignal(3.0f))
      vs.read(pt("Admin/StateCumulativeTime/1/2")) shouldBe Some(RealSignal(3.0f))
      vs.read(pt("Admin/AccTimeSinceReset"))       shouldBe Some(RealSignal(3.0f))
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))                   // → Resetting → Idle
      vs.read(pt("Admin/AccTimeSinceReset"))       shouldBe Some(RealSignal(0.0f))
      vs.stepOnce()
      vs.read(pt("Admin/StateCurrentTime/1/4"))    shouldBe Some(RealSignal(1.0f))
      vs.read(pt("Admin/StateCurrentTime/1/2"))    shouldBe Some(RealSignal(3.0f))   // left as it was
      vs.read(pt("Admin/AccTimeSinceReset"))       shouldBe Some(RealSignal(1.0f))
      vs.read(pt("Admin/StateCurrentTime/1/99"))   shouldBe None

    it("notifies a subscribed PackTag only when its value moves"):
      val vs   = rvs()
      var seen = Vector.empty[BehaviorSignal]
      vs.subscribe(pt("Status/UnitModeCurrent"), s => seen = seen :+ s)
      vs.stepOnce()
      vs.write(pt("Command/UnitMode"), RealSignal(3.0f))
      vs.write(pt("Command/UnitModeChangeRequest"), BoolSignal(true))
      vs.stepOnce()
      seen shouldBe Vector(RealSignal(1.0f), RealSignal(3.0f))

  describe("read — EM state"):

    it("returns 0.0 (idle) when activations list is empty"):
      rvs().read(emSt(tank)) shouldBe Some(RealSignal(0.0f))

    it("returns 1.0 (active) when the EM appears in activations"):
      val snap = RuntimeSnapshot(
        PhaseState.Execute,
        Vector(EmActivation.active(tank, "filling")),
        SignalMap.empty, 0L
      )
      rvs(fillPhase, snap).read(emSt(tank)) shouldBe Some(RealSignal(1.0f))

    it("returns 0.0 for an EM not mentioned in activations"):
      val snap = RuntimeSnapshot(
        PhaseState.Execute,
        Vector(EmActivation.active(tank, "filling")),
        SignalMap.empty, 0L
      )
      rvs(fillPhase, snap).read(emSt(heater)) shouldBe Some(RealSignal(0.0f))

  // ── read — signal tags ────────────────────────────────────────────────────

  describe("read — signal tags"):

    it("returns None for an unknown tag"):
      rvs().read(ttTag) shouldBe None

    it("returns RealSignal for a tag pre-loaded into the initial snapshot"):
      val initial = RuntimeSnapshot.initial(SignalMap.of("TT-01" -> 42.0))
      rvs(fillPhase, initial).read(ttTag) shouldBe Some(RealSignal(42.0f))

    it("cmd tag returns None (write-only)"):
      rvs().read(cmd(PhaseCommand.Start)) shouldBe None

  // ── write — signal tags ───────────────────────────────────────────────────

  describe("write — signal tags"):

    it("stores a RealSignal that is later returned by read"):
      val vs = rvs()
      vs.write(ttTag, RealSignal(25.0f))
      vs.read(ttTag) shouldBe Some(RealSignal(25.0f))

    it("stores BoolSignal(true) as RealSignal(1.0)"):
      val vs = rvs()
      vs.write(htTag, BoolSignal(true))
      vs.read(htTag) shouldBe Some(RealSignal(1.0f))

    it("stores BoolSignal(false) as RealSignal(0.0)"):
      val vs = rvs()
      vs.write(htTag, BoolSignal(false))
      vs.read(htTag) shouldBe Some(RealSignal(0.0f))

    it("overwrites a previous value"):
      val initial = RuntimeSnapshot.initial(SignalMap.of("TT-01" -> 20.0))
      val vs = rvs(fillPhase, initial)
      vs.write(ttTag, RealSignal(30.0f))
      vs.read(ttTag) shouldBe Some(RealSignal(30.0f))

    it("notifies subscriber when a signal tag is written"):
      val vs = rvs()
      var received: Option[BehaviorSignal] = None
      vs.subscribe(ttTag, v => received = Some(v))
      vs.write(ttTag, RealSignal(35.5f))
      received shouldBe Some(RealSignal(35.5f))

    it("does not notify when a different tag is written"):
      val vs = rvs()
      var notified = false
      vs.subscribe(ttTag, _ => notified = true)
      vs.write(htTag, BoolSignal(true))
      notified shouldBe false

    // F_0047: the first listener cancels the second from inside the delivery reaching both, so the
    // delivery already holds the second in its list when it reaches it.
    it("gives a cancelled subscription nothing, even in the delivery that cancelled it"):
      val vs = rvs()
      val a  = new java.util.concurrent.atomic.AtomicReference[Subscription]()
      var toX = 0; var toA = 0
      vs.subscribe(ttTag, { _ => toX += 1; Option(a.get).foreach(_.cancel()) })
      a.set(vs.subscribe(ttTag, _ => toA += 1))
      vs.write(ttTag, RealSignal(35.5f))
      toX shouldBe 1
      toA shouldBe 0

    it("keeps two subscriptions of one function apart"):
      val vs = rvs()
      var count = 0
      val f: BehaviorSignal => Unit = _ => count += 1
      val first = vs.subscribe(ttTag, f)
      vs.subscribe(ttTag, f)
      vs.write(ttTag, RealSignal(35.5f))
      count shouldBe 2
      first.cancel()
      vs.write(ttTag, RealSignal(36.5f))
      count shouldBe 3

  // ── write — command tags (state machine advance) ──────────────────────────

  describe("write — command tags"):

    it("Reset from Stopped auto-advances to Idle"):
      val vs = rvs()
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.read(phaseSt) shouldBe Some(RealSignal(PhaseState.Idle.ordinal.toFloat))

    it("Reset then Start auto-advances to Execute"):
      val vs = rvs()
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.read(phaseSt) shouldBe Some(RealSignal(PhaseState.Execute.ordinal.toFloat))

    it("EMs become active after Reset + Start on prepPhase"):
      val vs = rvs(prepPhase)
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.read(emSt(heater)) shouldBe Some(RealSignal(1.0f))
      vs.read(emSt(tank))   shouldBe Some(RealSignal(1.0f))

    it("false trigger value does not advance the state machine"):
      val vs = rvs()
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(false))
      vs.read(phaseSt) shouldBe Some(RealSignal(PhaseState.Stopped.ordinal.toFloat))

    it("zero RealSignal trigger value does not advance the state machine"):
      val vs = rvs()
      vs.write(cmd(PhaseCommand.Reset), RealSignal(0.0f))
      vs.read(phaseSt) shouldBe Some(RealSignal(PhaseState.Stopped.ordinal.toFloat))

    it("invalid command for current state is silently ignored"):
      val vs = rvs()
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))  // Start invalid from Stopped
      vs.read(phaseSt) shouldBe Some(RealSignal(PhaseState.Stopped.ordinal.toFloat))

    it("phase state subscriber is notified when a command changes state"):
      val vs = rvs()
      var received: Option[BehaviorSignal] = None
      vs.subscribe(phaseSt, v => received = Some(v))
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      received shouldBe Some(RealSignal(PhaseState.Idle.ordinal.toFloat))

    it("EM state subscriber is notified when EM becomes active"):
      val vs = rvs(prepPhase)
      var received: Option[BehaviorSignal] = None
      vs.subscribe(emSt(heater), v => received = Some(v))
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      received shouldBe Some(RealSignal(1.0f))

    it("EM state subscriber is notified with 0.0 when EM goes idle (Abort after Execute)"):
      val vs = rvs(prepPhase)
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      var received: Option[BehaviorSignal] = None
      vs.subscribe(emSt(heater), v => received = Some(v))
      vs.write(cmd(PhaseCommand.Abort), BoolSignal(true))  // Execute → Aborting → Aborted
      received shouldBe Some(RealSignal(0.0f))

  // ── end-to-end: write command → tick → read state and signals ─────────────

  describe("end-to-end"):

    it("full cycle: Reset → Idle → Start → Execute; signals readable"):
      val initial = RuntimeSnapshot.initial(SignalMap.of("LT-01" -> 100.0))
      val vs = rvs(fillPhase, initial)
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.read(phaseSt)  shouldBe Some(RealSignal(PhaseState.Execute.ordinal.toFloat))
      vs.read(emSt(tank)) shouldBe Some(RealSignal(1.0f))
      vs.read(ltTag)    shouldBe Some(RealSignal(100.0f))

    it("signal written before command is still readable after command"):
      val vs = rvs()
      vs.write(ttTag, RealSignal(35.5f))
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.read(ttTag) shouldBe Some(RealSignal(35.5f))

    it("signal injected via write is carried in the live snapshot"):
      val vs = rvs()
      vs.write(ttTag, RealSignal(55.0f))
      vs.snapshot.signals.get("TT-01") shouldBe Some(SignalValue(55.0))

  // ── cross-phase hand-off in simulation (M28.5) ─────────────────────────────

  describe("sequencer-aware simulation (M28.5)"):

    // Guard is true exactly when the injected LT-01 signal is on.
    val seqCatalog = ConditionCatalog(
      Map("levelHigh" -> Condition.Status(Tag("LT-01"))), Vector("levelHigh"))

    // "fill" hands off to "preparation" from Execute as soon as "levelHigh" is true.
    val handoffFill: Phase = fillPhase.withSlot("execute",
      PhaseSlot.Machine(
        Vector(SubStatus("step1", Vector(ds(tank, "filling")))),
        Vector(Transition(ConditionRef("levelHigh"), TransitionTarget.ToPhase("preparation")))
      )
    )

    it("reports the starting phase before any hand-off"):
      rvs().activePhaseName shouldBe "fill"

    it("ignores hand-offs when no sibling phases are supplied (single-phase default)"):
      val vs = RuntimeValueSource(handoffFill)
      vs.write(ltTag, RealSignal(1.0f))
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.activePhaseName shouldBe "fill"

    it("switches the active phase when a ToPhase arc fires"):
      val vs = RuntimeValueSource(handoffFill, siblingPhases = Vector(prepPhase), conditions = seqCatalog)
      vs.write(ltTag, RealSignal(1.0f))
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.activePhaseName shouldBe "preparation"

    it("the incoming phase starts from a fresh snapshot"):
      val vs = RuntimeValueSource(handoffFill, siblingPhases = Vector(prepPhase), conditions = seqCatalog)
      vs.write(ltTag, RealSignal(1.0f))
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.snapshot.phaseState shouldBe PhaseState.Stopped
      vs.snapshot.activations shouldBe Vector.empty

    it("carries injected signals across the hand-off"):
      val vs = RuntimeValueSource(handoffFill, siblingPhases = Vector(prepPhase), conditions = seqCatalog)
      vs.write(ltTag, RealSignal(1.0f))
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.snapshot.signals.get("LT-01") shouldBe Some(SignalValue(1.0))

    it("stays on the starting phase while the guard is false"):
      val vs = RuntimeValueSource(handoffFill, siblingPhases = Vector(prepPhase), conditions = seqCatalog)
      vs.write(ltTag, RealSignal(0.0f))
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.activePhaseName shouldBe "fill"

    it("resets the simulated clock on hand-off so the incoming phase times from entry"):
      val vs = RuntimeValueSource(handoffFill, siblingPhases = Vector(prepPhase), conditions = seqCatalog)
      vs.write(ltTag, RealSignal(1.0f))
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.activePhaseName shouldBe "preparation"
      vs.elapsedMs shouldBe 0L

    it("drops a hand-off naming a phase that was not supplied"):
      val ghost = fillPhase.withSlot("execute", PhaseSlot.Machine(
        Vector(SubStatus("step1", Vector(ds(tank, "filling")))),
        Vector(Transition(ConditionRef("levelHigh"), TransitionTarget.ToPhase("ghost")))
      ))
      val vs = RuntimeValueSource(ghost, siblingPhases = Vector(prepPhase), conditions = seqCatalog)
      vs.write(ltTag, RealSignal(1.0f))
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.activePhaseName shouldBe "fill"

  // ── simulation tick driver (1.7) ───────────────────────────────────────────

  describe("simulation tick driver (1.7)"):

    /** Poll until `p` holds or the budget runs out — keeps tick tests off fixed sleeps.
      *
      * The budget is wall-clock slack, not a property under test: each tick advances simulated
      * time by exactly its period, so what these tests wait for needs a handful of ticks (~100 ms
      * alone). It was 3 s, and a JVM stalled for seconds under the full suite's parallel load
      * failed "a hand-off fired by a tick" twice (SIGMA F_0094). Every use waits for something to become true, so a larger budget costs
      * a green run nothing. */
    def eventually(budgetMs: Long = 30000L)(p: => Boolean): Boolean =   // SIGMA F_0199: claude/testing.md's 30 s
      val deadline = System.currentTimeMillis() + budgetMs
      var ok       = p
      while !ok && System.currentTimeMillis() < deadline do
        Thread.sleep(10)
        ok = p
      ok

    val timerName = "dwell"

    /** No timers, no guards: sits in Execute, so every tick is observably a no-op.
      * Used wherever a test is about the clock or the ticker itself, so it cannot be
      * perturbed by a phase transition firing underneath it. */
    val plainPhase: Phase = Phase("plain",
      execute  = PhaseSlot.Flat(Vector(ds(tank, "filling"))),
      aborting = PhaseSlot.Flat())

    /** Counts seconds in Execute and never leaves it — the timer grows unbounded. */
    val countingPhase: Phase = plainPhase.copy(
      name   = "counting",
      timers = Vector(PhaseTimer(timerName, TimerKind.PhaseDuration)))

    /** Counts seconds in Execute and aborts once the timer passes 2. */
    val timedPhase: Phase = Phase(
      name     = "timed",
      execute  = PhaseSlot.Machine(
        Vector(SubStatus("running", Vector(ds(tank, "filling")))),
        Vector(Transition(ConditionRef("dwellDone"), TransitionTarget.ToOuterState("aborting")))
      ),
      aborting = PhaseSlot.Flat(Vector(ds(tank, "draining"))),
      timers   = Vector(PhaseTimer(timerName, TimerKind.PhaseDuration))
    )
    val timedCatalog = ConditionCatalog(
      Map("dwellDone" -> Condition.TimerOver(timerName, Threshold.Literal(2.0))),
      Vector("dwellDone"))

    /** Drive `vs` into Execute without leaving a running ticker. */
    def intoExecute(vs: RuntimeValueSource): Unit =
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))

    it("is off until started, so construction stays side-effect free"):
      val vs = RuntimeValueSource(plainPhase)
      vs.isTicking shouldBe false

    it("advances the simulated clock by exactly the tick period"):
      val vs = RuntimeValueSource(plainPhase)
      try
        intoExecute(vs)
        vs.startTicking(30L)
        eventually()(vs.elapsedMs >= 90L) shouldBe true
        // Simulated, not wall-clock: always a whole number of periods.
        (vs.elapsedMs % 30L) shouldBe 0L
      finally vs.stopTicking()

    it("advances phase timers once per tick, with no operator input"):
      val vs = RuntimeValueSource(countingPhase)
      try
        intoExecute(vs)
        vs.snapshot.timerCounts.getOrElse(timerName, 0) shouldBe 0
        vs.startTicking(30L)
        eventually()(vs.snapshot.timerCounts.getOrElse(timerName, 0) >= 3) shouldBe true
      finally vs.stopTicking()

    it("fires a TimerOver guard from ticks alone"):
      val vs = RuntimeValueSource(timedPhase, conditions = timedCatalog)
      try
        intoExecute(vs)
        vs.snapshot.phaseState shouldBe PhaseState.Execute
        vs.startTicking(30L)
        // dwell passes 2 → the arc drives Execute → Aborting → (auto) Aborted
        eventually()(vs.snapshot.phaseState == PhaseState.Aborted) shouldBe true
      finally vs.stopTicking()

    it("an operator command does not advance timers"):
      val vs = RuntimeValueSource(countingPhase)
      intoExecute(vs)
      // Several out-of-band commands; none is a tick, so no second has passed.
      vs.write(cmd(PhaseCommand.Hold), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Unhold), BoolSignal(true))
      vs.snapshot.timerCounts.getOrElse(timerName, 0) shouldBe 0

    it("notifies subscribers when a tick changes the phase state"):
      val vs   = RuntimeValueSource(timedPhase, conditions = timedCatalog)
      val seen = new java.util.concurrent.atomic.AtomicInteger(0)
      try
        intoExecute(vs)
        vs.subscribe(phaseSt, _ => seen.incrementAndGet())
        vs.startTicking(30L)
        eventually()(seen.get() > 0) shouldBe true
      finally vs.stopTicking()

    it("does not notify on ticks that change nothing"):
      val vs   = RuntimeValueSource(plainPhase)
      val seen = new java.util.concurrent.atomic.AtomicInteger(0)
      try
        intoExecute(vs)
        vs.subscribe(phaseSt, _ => seen.incrementAndGet())
        vs.startTicking(20L)
        eventually()(vs.elapsedMs >= 100L) shouldBe true   // several ticks have run
        seen.get() shouldBe 0
      finally vs.stopTicking()

    it("stopTicking halts advancement"):
      val vs = RuntimeValueSource(plainPhase)
      try
        intoExecute(vs)
        vs.startTicking(20L)
        eventually()(vs.elapsedMs > 0L) shouldBe true
        vs.stopTicking()
        vs.isTicking shouldBe false
        val frozen = vs.elapsedMs
        // SIGMA F_0199 — the window measured in ticks, not a sleep: a witness ticking at the same
        // period under the same load runs five, in which a live ticker would have run too.
        val witness = RuntimeValueSource(plainPhase)
        try
          intoExecute(witness)
          witness.startTicking(20L)
          eventually()(witness.elapsedMs >= 100L) shouldBe true
        finally witness.stopTicking()
        vs.elapsedMs shouldBe frozen
      finally vs.stopTicking()

    // F_0076 — the test holds the lock until a tick waits for it, so the stop always comes between
    // the tick's start and its change.
    it("stopTicking halts a tick that has started and changed nothing yet"):
      val vs = RuntimeValueSource(plainPhase.copy(name = "stop-race"))
      def ticker = Thread.getAllStackTraces.keySet.toArray(Array.empty[Thread]).find(_.getName == "sigma-sim-tick-stop-race")
      try
        val before = vs.lock.synchronized {
          vs.startTicking(5L)
          eventually()(ticker.exists(_.getState == Thread.State.BLOCKED)) shouldBe true
          vs.stopTicking()
          vs.elapsedMs
        }
        eventually()(ticker.isEmpty) shouldBe true
        vs.elapsedMs shouldBe before
        vs.tickCount shouldBe 0
      finally vs.stopTicking()

    it("startTicking is idempotent — a second call does not double the rate"):
      val vs = RuntimeValueSource(plainPhase)
      try
        intoExecute(vs)
        vs.startTicking(30L)
        vs.startTicking(30L)
        vs.isTicking shouldBe true
        eventually()(vs.elapsedMs >= 60L) shouldBe true
        // One ticker only: the clock is a whole number of periods, never 2× per firing.
        (vs.elapsedMs % 30L) shouldBe 0L
      finally vs.stopTicking()

    it("stopTicking is safe when never started, and when called twice"):
      val vs = RuntimeValueSource(plainPhase)
      noException should be thrownBy { vs.stopTicking(); vs.stopTicking() }

    it("restarts cleanly after a stop"):
      val vs = RuntimeValueSource(plainPhase)
      try
        intoExecute(vs)
        vs.startTicking(20L)
        eventually()(vs.elapsedMs > 0L) shouldBe true
        vs.stopTicking()
        val afterStop = vs.elapsedMs
        vs.startTicking(20L)
        vs.isTicking shouldBe true
        eventually()(vs.elapsedMs > afterStop) shouldBe true
      finally vs.stopTicking()

    it("a hand-off fired by a tick switches phase"):
      // "fill" hands to "preparation" once the dwell timer passes 2, on ticks alone.
      val handoff = Phase("fill",
        execute  = PhaseSlot.Machine(
          Vector(SubStatus("filling", Vector(ds(tank, "filling")))),
          Vector(Transition(ConditionRef("dwellDone"), TransitionTarget.ToPhase("preparation")))
        ),
        aborting = PhaseSlot.Flat(),
        timers   = Vector(PhaseTimer(timerName, TimerKind.PhaseDuration)))
      val vs = RuntimeValueSource(handoff, siblingPhases = Vector(prepPhase), conditions = timedCatalog)
      try
        intoExecute(vs)
        vs.activePhaseName shouldBe "fill"
        vs.startTicking(30L)
        eventually()(vs.activePhaseName == "preparation") shouldBe true
        // The clock reset itself is asserted deterministically in the M28.5 block
        // (command-driven hand-off); reading it here would race the next tick.
      finally vs.stopTicking()

  // ── parameter values (SIGMA F_0004 step 3) ──────────────────────────────────────

  describe("parameter values (SIGMA F_0004)"):

    // "heat" wires its `setpoint` into the heater's `target` and aborts once the
    // temperature passes the heater's target — a condition on an EM parameter.
    val heaterEm = EquipmentModule(heater, "heater",
      parameters = Vector(Parameter("target", "degC", 0.0, 100.0)))
    val heat = Phase("heat",
      execute  = PhaseSlot.Machine(
        Vector(SubStatus("heating",
          Vector(DeviceStatus(EmRef(heater), StateRef("heating"), Map("setpoint" -> "target"))))),
        Vector(Transition(ConditionRef("hot"), TransitionTarget.ToOuterState("aborting")))),
      aborting   = PhaseSlot.Flat(),
      parameters = Vector(Parameter("setpoint", "degC", 20.0, 90.0, Some(60.0))))
    val catalog = ConditionCatalog(Map(
      "hot"  -> Condition.OverThreshold(ttTag, Threshold.Param(ParamRef(s"$heater.target"))),
      "warm" -> Condition.OverThreshold(ttTag, Threshold.Param(ParamRef("setpoint")))))

    val setpointTag = Tag(paramTag(ParamKey.OfPhase("heat", "setpoint")))
    val targetTag   = Tag(paramTag(ParamKey.OfEm(heater, "target")))

    def source(): RuntimeValueSource =
      RuntimeValueSource(heat, conditions = catalog, equipment = Vector(heaterEm))
    def run(vs: RuntimeValueSource): Unit =
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))

    it("names its nodes the way a condition names the parameter"):
      setpointTag.value shouldBe "param/phase/heat/setpoint"
      targetTag.value   shouldBe s"param/em/$heater.target"

    it("starts every parameter at its initial value, or its minimum when none was authored"):
      val vs = source()
      vs.read(setpointTag) shouldBe Some(RealSignal(60.0f))
      vs.read(targetTag)   shouldBe Some(RealSignal(0.0f))

    it("pushes a wired phase value into the EM when the assignment is in force"):
      val vs = source()
      run(vs)
      vs.snapshot.activations shouldBe Vector(EmActivation(heater, Some("heating"), Map("target" -> 60.0)))
      vs.read(targetTag)      shouldBe Some(RealSignal(60.0f))

    it("applies an operator write, which the next step pushes on"):
      val vs = source()
      run(vs)
      vs.write(setpointTag, RealSignal(75.0f))
      vs.read(setpointTag) shouldBe Some(RealSignal(75.0f))
      vs.stepOnce()
      vs.read(targetTag)   shouldBe Some(RealSignal(75.0f))

    it("evaluates a condition on an EM parameter rather than throwing"):
      val vs = source()
      run(vs)
      vs.write(ttTag, RealSignal(50.0f))
      vs.stepOnce()
      vs.snapshot.phaseState shouldBe PhaseState.Execute    // 50 is under the target of 60
      vs.write(ttTag, RealSignal(70.0f))
      vs.stepOnce()
      vs.snapshot.phaseState shouldBe PhaseState.Aborted

    it("reads a bare name as the running phase's parameter"):
      val vs = source()
      vs.write(ttTag, RealSignal(65.0f))
      vs.conditionTruths("warm") shouldBe true
      vs.write(setpointTag, RealSignal(70.0f))
      vs.conditionTruths("warm") shouldBe false

    it("refuses a write outside the declared range, keeping the value and saying why"):
      val vs = source()
      vs.write(setpointTag, RealSignal(95.0f))
      vs.read(setpointTag) shouldBe Some(RealSignal(60.0f))
      vs.snapshot.refusal.map(_.reason.contains("20.0..90.0")) shouldBe Some(true)

    it("refuses a write to a parameter node nothing declares"):
      val vs = source()
      vs.write(Tag("param/phase/heat/ghost"), RealSignal(1.0f))
      vs.snapshot.refusal.map(_.what) shouldBe Some("parameter param/phase/heat/ghost")

    it("keeps every value through a phase ending and starting again"):
      val vs = source()
      run(vs)
      vs.write(setpointTag, RealSignal(75.0f))
      vs.stepOnce()
      vs.write(cmd(PhaseCommand.Abort), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Clear), BoolSignal(true))
      vs.write(targetTag, RealSignal(30.0f))         // nothing pushes while resting
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.read(setpointTag) shouldBe Some(RealSignal(75.0f))
      vs.read(targetTag)   shouldBe Some(RealSignal(30.0f))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.read(targetTag)   shouldBe Some(RealSignal(75.0f))   // the push resumes

    it("carries the values of an earlier run into a rebuilt one"):
      val first = source()
      first.write(setpointTag, RealSignal(80.0f))
      val rebuilt = RuntimeValueSource(heat, conditions = catalog, equipment = Vector(heaterEm),
                                       carried = first.params)
      rebuilt.read(setpointTag) shouldBe Some(RealSignal(80.0f))

    it("notifies a subscriber when a push moves a value"):
      val vs   = source()
      var seen = Vector.empty[BehaviorSignal]
      vs.subscribe(targetTag, s => seen = seen :+ s)
      run(vs)
      seen shouldBe Vector(RealSignal(60.0f))

    // SIGMA F_0004 step 5 — the PackTags descriptors report the same values, slot by slot.
    def statusValue(i: Int) = Tag(packMlTag(PackTagGroup.Status, "Parameter", i) + "/Value")
    def adminValue(i: Int)  = Tag(packMlTag(PackTagGroup.Admin, "Parameter", i) + "/Value")

    it("reports each parameter's value through its PackTags descriptor, a push included"):
      val vs = source()
      vs.read(statusValue(1)) shouldBe Some(RealSignal(60.0f))   // heat.setpoint
      vs.read(adminValue(1))  shouldBe Some(RealSignal(0.0f))    // EM-01.target
      run(vs)
      vs.read(adminValue(1))  shouldBe Some(RealSignal(60.0f))
      vs.read(statusValue(2)) shouldBe None                      // no second slot

    it("notifies a PackTags subscriber when a value moves"):
      val vs   = source()
      var seen = Vector.empty[BehaviorSignal]
      vs.subscribe(adminValue(1), s => seen = seen :+ s)
      run(vs)
      seen should contain(RealSignal(60.0f))

    it("numbers the slots in the unit's phase order, whichever phase the run started in"):
      val other = Phase("cool", PhaseSlot.Flat(), PhaseSlot.Flat(),
        parameters = Vector(Parameter("limit", "degC", 0.0, 50.0, Some(5.0))))
      // Started in "heat", but the unit declares "cool" first.
      val vs = RuntimeValueSource(heat, siblingPhases = Vector(other), conditions = catalog,
        equipment = Vector(heaterEm), phaseOrder = Vector("cool", "heat"))
      vs.read(statusValue(1)) shouldBe Some(RealSignal(5.0f))
      vs.read(statusValue(2)) shouldBe Some(RealSignal(60.0f))

    // SIGMA F_0045 — a line controller's values, taken at the next command, and only the slots
    // it changed (decided 2026-10-15, SIGMA DesignNotes §5.49).
    def commandValue(i: Int) = Tag(packMlTag(PackTagGroup.Command, "Parameter", i) + "/Value")
    def command(vs: RuntimeValueSource, name: String): Unit =
      vs.write(Tag(packMlTag(PackTagGroup.Command, "CntrlCmd")), RealSignal(CommandRegistry.cntrlCmd(name).toFloat))
      vs.write(Tag(packMlTag(PackTagGroup.Command, "CmdChangeRequest")), BoolSignal(true))

    it("starts Command.Parameter as a copy of the values"):
      source().read(commandValue(1)) shouldBe Some(RealSignal(60.0f))

    it("takes a value the line wrote at the next command, not before, and runs on it"):
      val vs = source()
      vs.write(commandValue(1), RealSignal(70.0f))
      vs.read(commandValue(1)) shouldBe Some(RealSignal(70.0f))
      vs.read(setpointTag)     shouldBe Some(RealSignal(60.0f))    // written, not yet taken
      command(vs, "Reset")
      vs.read(setpointTag)     shouldBe Some(RealSignal(70.0f))
      command(vs, "Start")
      vs.read(targetTag)       shouldBe Some(RealSignal(70.0f))    // the phase pushes the taken value

    it("leaves an operator's value alone when the line did not change the slot"):
      val vs = source()
      vs.write(setpointTag, RealSignal(75.0f))
      command(vs, "Reset")
      vs.read(setpointTag) shouldBe Some(RealSignal(75.0f))

    it("refuses a slot outside the range, keeps the value, and does not retry it"):
      val vs = source()
      vs.write(commandValue(1), RealSignal(95.0f))
      command(vs, "Reset")
      vs.read(setpointTag) shouldBe Some(RealSignal(60.0f))
      vs.snapshot.refusal.map(_.what) shouldBe Some("Command.Parameter[1]")
      vs.write(setpointTag, RealSignal(65.0f))
      command(vs, "Start")
      vs.read(setpointTag) shouldBe Some(RealSignal(65.0f))

    it("notifies the parameter's node when a command takes a value"):
      val vs   = source()
      var seen = Vector.empty[BehaviorSignal]
      vs.subscribe(setpointTag, s => seen = seen :+ s)
      vs.write(commandValue(1), RealSignal(70.0f))
      command(vs, "Reset")
      seen shouldBe Vector(RealSignal(70.0f))

  // ── SIGMA F_0043 — conditions built from references ─────────────────────────────────────

  describe("conditions built from references (SIGMA F_0043)"):

    val refCatalog = ConditionCatalog(Map(
      "levelHigh" -> Condition.Status(ltTag),
      "full"      -> Condition.Ref("levelHigh")))
    val refPhase = Phase("fill",
      execute  = PhaseSlot.Machine(
        Vector(SubStatus("filling", Vector(ds(tank, "filling"))), SubStatus("settled", Vector(ds(tank, "holding")))),
        Vector(Transition(ConditionRef("full"), TransitionTarget.ToSubStatus("settled")))),
      aborting = PhaseSlot.Flat())

    it("reports a referencing condition's truth, not false"):
      val vs = RuntimeValueSource(refPhase, conditions = refCatalog)
      vs.write(ltTag, RealSignal(1.0f))
      vs.conditionTruths("full") shouldBe true

    it("advances an inner machine on a tick when the guard is a reference"):
      val vs = RuntimeValueSource(refPhase, conditions = refCatalog)
      vs.write(cmd(PhaseCommand.Reset), BoolSignal(true))
      vs.write(cmd(PhaseCommand.Start), BoolSignal(true))
      vs.write(ltTag, RealSignal(1.0f))
      vs.stepOnce()
      vs.snapshot.activeSubStatuses.get("execute") shouldBe Some("settled")
