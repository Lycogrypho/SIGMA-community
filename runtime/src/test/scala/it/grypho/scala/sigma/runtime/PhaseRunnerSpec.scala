package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.{Condition, ConditionCatalog, ConditionRef, DeviceStatus,
  EmRef, OuterStateRegistry, Phase, PhaseSlot, PhaseTimer, StateRef, SubStatus, Tag, TimerKind,
  Transition, TransitionTarget, UnitMode}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class PhaseRunnerSpec extends AnyFunSpec with Matchers:

  // ── Fixtures ───────────────────────────────────────────────────────────────

  def ds(emId: String, stateName: String): DeviceStatus =
    DeviceStatus(EmRef(emId), StateRef(stateName))

  val heater = "EM-01"
  val mixer  = "EM-02"
  val tank   = "EM-03"

  // Fill phase: only execute + aborting defined (matches the reference project).
  val fillPhase: Phase = Phase(
    name     = "fill",
    execute  = PhaseSlot.Flat(Vector(ds(tank, "filling"))),
    aborting = PhaseSlot.Flat(Vector(ds(tank, "draining")))
  )

  // Preparation phase: execute + aborting + holding + held + resetting defined.
  val prepPhase: Phase = Phase(
    name       = "preparation",
    execute    = PhaseSlot.Flat(Vector(ds(heater, "heating"), ds(mixer, "mixing low speed"), ds(tank, "holding"))),
    aborting   = PhaseSlot.Flat(Vector(ds(heater, "off"), ds(tank, "draining"))),
    resetting  = PhaseSlot.Flat(Vector(ds(heater, "off"), ds(mixer, "off"), ds(tank, "holding"))),
    holding    = PhaseSlot.Flat(Vector(ds(heater, "heating"), ds(tank, "holding"))),
    held       = PhaseSlot.Flat(Vector(ds(heater, "heating"), ds(tank, "holding")))
  )

  val stopped: RuntimeSnapshot = RuntimeSnapshot.initial()

  def step(
    phase:   Phase,
    snap:    RuntimeSnapshot,
    command: Option[PhaseCommand] = None,
    signals: SignalMap = SignalMap.empty,
    elapsed: Long = 0L
  ): RuntimeSnapshot =
    PhaseRunner.step(phase, snap, command, signals, elapsed)

  // ── Tick model: command → transitional state; no-command → auto-advance ───

  describe("PhaseRunner.step — command creates transitional state (observable one tick)"):

    it("Reset from Stopped → Resetting (activations = resetting assignments)"):
      val s1 = step(prepPhase, stopped, Some(PhaseCommand.Reset))
      s1.phaseState  shouldBe PhaseState.Resetting
      s1.activations shouldBe Vector(
        EmActivation.active(heater, "off"),
        EmActivation.active(mixer,  "off"),
        EmActivation.active(tank,   "holding")
      )

    it("Reset from Stopped → Resetting (empty activations when phase.resetting is empty)"):
      val s1 = step(fillPhase, stopped, Some(PhaseCommand.Reset))
      s1.phaseState  shouldBe PhaseState.Resetting
      s1.activations shouldBe Vector.empty

    it("Start from Idle → Starting (empty activations — phase.starting is empty)"):
      val idle = RuntimeSnapshot(PhaseState.Idle, Vector.empty, SignalMap.empty, 0L)
      val s2   = step(fillPhase, idle, Some(PhaseCommand.Start))
      s2.phaseState  shouldBe PhaseState.Starting
      s2.activations shouldBe Vector.empty

    it("Abort from Execute → Aborting with aborting EM activations"):
      val exec = RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 0L)
      val s    = step(fillPhase, exec, Some(PhaseCommand.Abort))
      s.phaseState  shouldBe PhaseState.Aborting
      s.activations shouldBe Vector(EmActivation.active(tank, "draining"))

    it("Hold from Execute → Holding with holding EM activations"):
      val exec = RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 0L)
      val s    = step(prepPhase, exec, Some(PhaseCommand.Hold))
      s.phaseState  shouldBe PhaseState.Holding
      s.activations shouldBe Vector(
        EmActivation.active(heater, "heating"),
        EmActivation.active(tank,   "holding")
      )

  describe("PhaseRunner.step — no-command auto-advances transitional states"):

    it("Resetting + no-command → Idle (empty activations — stable wait state)"):
      val resetting = RuntimeSnapshot(PhaseState.Resetting, Vector.empty, SignalMap.empty, 0L)
      val s         = step(fillPhase, resetting)
      s.phaseState  shouldBe PhaseState.Idle
      s.activations shouldBe Vector.empty

    it("Starting + no-command → Execute with execute activations"):
      val starting = RuntimeSnapshot(PhaseState.Starting, Vector.empty, SignalMap.empty, 0L)
      val s        = step(fillPhase, starting)
      s.phaseState  shouldBe PhaseState.Execute
      s.activations shouldBe Vector(EmActivation.active(tank, "filling"))

    it("Aborting + no-command → Aborted (empty — stable wait state)"):
      val aborting = RuntimeSnapshot(PhaseState.Aborting, Vector.empty, SignalMap.empty, 0L)
      val s        = step(fillPhase, aborting)
      s.phaseState  shouldBe PhaseState.Aborted
      s.activations shouldBe Vector.empty

    it("Completing + no-command → Complete (empty — stable wait state)"):
      val completing = RuntimeSnapshot(PhaseState.Completing, Vector.empty, SignalMap.empty, 0L)
      val s          = step(fillPhase, completing)
      s.phaseState  shouldBe PhaseState.Complete
      s.activations shouldBe Vector.empty

    it("Holding + no-command → Held with held activations"):
      val holding = RuntimeSnapshot(PhaseState.Holding, Vector.empty, SignalMap.empty, 0L)
      val s       = step(prepPhase, holding)
      s.phaseState  shouldBe PhaseState.Held
      s.activations shouldBe Vector(
        EmActivation.active(heater, "heating"),
        EmActivation.active(tank,   "holding")
      )

    it("stable state + no-command → unchanged"):
      Seq(PhaseState.Stopped, PhaseState.Idle, PhaseState.Execute,
          PhaseState.Held, PhaseState.Complete, PhaseState.Aborted).foreach { ps =>
        val snap = RuntimeSnapshot(ps, Vector.empty, SignalMap.empty, 0L)
        step(fillPhase, snap).phaseState shouldBe ps
      }

  // ── Signal and elapsed-time propagation ────────────────────────────────────

  describe("PhaseRunner.step — snapshot field propagation"):

    it("fresh signals and elapsedMs are stored in the returned snapshot"):
      val signals = SignalMap.of("LT-01" -> 250.0)
      val s = step(fillPhase, stopped, Some(PhaseCommand.Reset), signals, 5000L)
      s.signals   shouldBe signals
      s.elapsedMs shouldBe 5000L

    it("invalid command is silently ignored — state unchanged"):
      val s = step(fillPhase, stopped, Some(PhaseCommand.Start)) // Start not valid from Stopped
      s.phaseState  shouldBe PhaseState.Stopped
      s.activations shouldBe Vector.empty

  // ── Hold / resume cycle ────────────────────────────────────────────────────

  describe("PhaseRunner.step — hold / resume cycle"):

    // M42.4: PackML resumes a held phase through Unholding into Execute, where
    // this used to restart it through Starting. The end state is the same; what
    // changed is that the starting slot no longer runs a second time.
    it("Execute → Holding → Held → Unholding → Execute in four steps"):
      val exec       = RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 0L)
      val holding    = step(prepPhase, exec, Some(PhaseCommand.Hold))
      val held       = step(prepPhase, holding)
      val unholding  = step(prepPhase, held, Some(PhaseCommand.Unhold))
      val resumed    = step(prepPhase, unholding)

      holding.phaseState   shouldBe PhaseState.Holding
      held.phaseState      shouldBe PhaseState.Held
      unholding.phaseState shouldBe PhaseState.Unholding
      resumed.phaseState   shouldBe PhaseState.Execute

      holding.activations shouldBe Vector(EmActivation.active(heater, "heating"), EmActivation.active(tank, "holding"))
      held.activations    shouldBe Vector(EmActivation.active(heater, "heating"), EmActivation.active(tank, "holding"))
      resumed.activations shouldBe Vector(EmActivation.active(heater, "heating"), EmActivation.active(mixer, "mixing low speed"), EmActivation.active(tank, "holding"))

  // ── Resting states carry logic (M42.2) ─────────────────────────────────────

  describe("PhaseRunner.step — a resting state commands what its slot says"):

    // The defect the milestone exists to fix. Before M42.2 a Phase had nowhere to
    // put logic for Aborted, so on reaching it the plant kept whatever `aborting`
    // had last commanded — indefinitely, and with no way to express anything else.
    it("applies the aborted slot on reaching Aborted, instead of latching aborting's"):
      val safe = fillPhase.withSlot("aborted", PhaseSlot.Flat(Vector(ds(tank, "holding"))))
      val exec = RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 0L)

      val aborting = step(safe, exec, Some(PhaseCommand.Abort))
      val aborted  = step(safe, aborting)

      aborting.phaseState shouldBe PhaseState.Aborting
      aborting.activations shouldBe Vector(EmActivation.active(tank, "draining"))

      aborted.phaseState shouldBe PhaseState.Aborted
      aborted.activations shouldBe Vector(EmActivation.active(tank, "holding"))

    it("still commands nothing in a resting state the phase does not author"):
      val exec     = RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 0L)
      val aborting = step(fillPhase, exec, Some(PhaseCommand.Abort))
      step(fillPhase, aborting).activations shouldBe Vector.empty

  // ── Phase-duration timers count only while the phase runs (SIGMA §1.20) ──────────

  describe("PhaseRunner.step — a PhaseDuration timer"):

    val timed = fillPhase.copy(timers = Vector(PhaseTimer("soak", TimerKind.PhaseDuration)))

    /** One tick from `state`, returning where it landed and what the timer reads.
      *
      * A tick is counted for the state it *lands in*, not the one it left — a
      * transitional state auto-advances within the same step, so stepping from
      * `Aborting` counts against `Aborted`. Stated here because the obvious
      * reading is the other one, and an earlier version of these tests took it. */
    def tickFrom(state: PhaseState): (PhaseState, Int) =
      val snap = RuntimeSnapshot(state, Vector.empty, SignalMap.empty, 0L)
      val next = PhaseRunner.step(timed, snap)
      (next.phaseState, next.timerCounts.getOrElse("soak", 0))

    def countAfterATickIn(state: PhaseState): Int = tickFrom(state)._2

    // The regression M42.2 introduced silently: this read `slotKeySet`, which
    // meant "states a Phase can carry logic for" and used to coincide with
    // "states the phase is running in" — until M42.2 gave every state a slot.
    // A phase duration then accrued while the machine sat in Stopped.
    it("does not count while the phase is at rest"):
      Seq(PhaseState.Stopped, PhaseState.Idle, PhaseState.Complete, PhaseState.Aborted)
        .foreach(s => withClue(s"$s: ")(countAfterATickIn(s) shouldBe 0))

    it("counts while the phase is in progress"):
      Seq(PhaseState.Execute, PhaseState.Held, PhaseState.Suspended)
        .foreach(s => withClue(s"$s: ")(countAfterATickIn(s) shouldBe 1))

    // Resetting zeroes the timers, so counting in it would race its own reset.
    it("does not count in Resetting, which is where it is zeroed"):
      countAfterATickIn(PhaseState.Resetting) shouldBe 0

    // The invariant, over every state rather than the handful sampled above: a
    // tick counts exactly when the state it lands in is one the registry calls
    // running. Asserted against the landing state because that is what the
    // runner keys on, and because it is the same table the three PLC backends
    // read — the disagreement SIGMA §1.20 fixed was that each consumer had its own.
    it("agrees with the registry about which states those are"):
      PhaseState.values.foreach: ps =>
        val (landed, count) = tickFrom(ps)
        withClue(s"$ps → $landed: ") {
          (count > 0) shouldBe OuterStateRegistry.runningKeySet(landed.toString.toLowerCase)
          }

  // ── Sub-status timers measure the current sub-status (SIGMA §1.21) ──────────────

  // Two sub-statuses with a guard between them, so the change can be driven.
  private val subTimed = fillPhase
    .copy(timers = Vector(PhaseTimer("inSub", TimerKind.SubstateDuration)))
    .withSlot("execute", PhaseSlot.Machine(
      Vector(SubStatus("first",  Vector(ds(tank, "filling"))),
             SubStatus("second", Vector(ds(tank, "draining")))),
      Vector(Transition(ConditionRef("advance"), TransitionTarget.ToSubStatus("second")))))

  private val subCatalog =
    ConditionCatalog(Map("advance" -> Condition.Status(Tag("XZ-01"))), Vector("advance"))

  private def execSnap = RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 0L)

  private def tick(snap: RuntimeSnapshot, advance: Boolean): RuntimeSnapshot =
    PhaseRunner.step(subTimed, snap, None,
      SignalMap.of("XZ-01" -> (if advance then 1.0 else 0.0)), 0L, subCatalog)

  describe("PhaseRunner.step — a SubstateDuration timer"):

    it("counts while the sub-status holds"):
      val t1 = tick(execSnap, advance = false)
      val t2 = tick(t1, advance = false)
      t1.timerCounts.getOrElse("inSub", 0) shouldBe 1
      t2.timerCounts.getOrElse("inSub", 0) shouldBe 2

    // The behaviour the name promises and `TimerKind`'s docstring states, and
    // which the runtime did not do: it counted on regardless of the sub-status
    // changing, which is what a StateDuration timer already measures.
    it("resets on the tick the sub-status changes"):
      val settled = tick(tick(execSnap, advance = false), advance = false)
      settled.activeSubStatuses.get("execute") shouldBe Some("first")
      val moved = tick(settled, advance = true)
      moved.activeSubStatuses.get("execute") shouldBe Some("second")
      moved.timerCounts.getOrElse("inSub", 0) shouldBe 0

    it("counts again from zero once the new sub-status holds"):
      val moved = tick(tick(tick(execSnap, false), false), advance = true)
      tick(moved, advance = false).timerCounts.getOrElse("inSub", 0) shouldBe 1

    it("does not count in a state whose slot is not a machine"):
      val flat = RuntimeSnapshot(PhaseState.Aborting, Vector.empty, SignalMap.empty, 0L)
      tick(flat, advance = false).timerCounts.getOrElse("inSub", 0) shouldBe 0

  // ── The sub-status a state is entered at (F_0074) ───────────────────────────

  describe("PhaseRunner.step — entering a state with sub-statuses (F_0074)"):

    def once(p: Phase, s: RuntimeSnapshot, cmd: Option[PhaseCommand] = None, advance: Boolean = false) =
      PhaseRunner.step(p, s, cmd, SignalMap.of("XZ-01" -> (if advance then 1.0 else 0.0)), 0L, subCatalog)

    // Each command, then the states that advance by themselves, up to a stable one.
    def through(p: Phase, s: RuntimeSnapshot, cmds: PhaseCommand*): RuntimeSnapshot =
      cmds.foldLeft(s)((at, c) =>
        Iterator.iterate(once(p, at, Some(c)))(once(p, _))
          .dropWhile(x => PhaseStateMachine.autoNext(x.phaseState).isDefined).next())

    def ticks(p: Phase, s: RuntimeSnapshot, n: Int): RuntimeSnapshot =
      Iterator.iterate(s)(once(p, _)).drop(n).next()

    def sub(s: RuntimeSnapshot, key: String)  = s.activeSubStatuses.get(key)
    def count(s: RuntimeSnapshot): Int        = s.timerCounts.getOrElse("inSub", 0)

    // In Execute's second sub-status for three ticks.
    def second(p: Phase) = ticks(p, once(p, execSnap, advance = true), 3)

    val sequence = subTimed.execute
    val withHeld = subTimed.withSlot("held", sequence)

    it("starts Execute again from the first sub-status after an Abort, a Stop"):
      sub(second(subTimed), "execute") shouldBe Some("second")
      Vector(Vector(PhaseCommand.Abort, PhaseCommand.Clear), Vector(PhaseCommand.Stop)).foreach { down =>
        val again = through(subTimed, second(subTimed), (down ++ Vector(PhaseCommand.Reset, PhaseCommand.Start))*)
        withClue(s"$down: ") {
          again.phaseState shouldBe PhaseState.Execute
          sub(again, "execute") shouldBe Some("first")
          count(again) shouldBe 1
        }
      }

    it("resumes Execute where it was after a Hold, its timer included"):
      val held = through(subTimed, second(subTimed), PhaseCommand.Hold)
      count(held) shouldBe 3
      val back = through(subTimed, held, PhaseCommand.Unhold)
      sub(back, "execute") shouldBe Some("second")
      count(back) shouldBe 4

    it("starts Held from its first sub-status at every Hold, and counts from there"):
      val once1 = once(withHeld, through(withHeld, second(withHeld), PhaseCommand.Hold), advance = true)
      sub(once1, "held") shouldBe Some("second")
      val twice = through(withHeld, once1, PhaseCommand.Unhold, PhaseCommand.Hold)
      twice.phaseState shouldBe PhaseState.Held
      sub(twice, "held") shouldBe Some("first")
      count(twice) shouldBe 1

    it("does not hand Held's count to the sub-status Execute resumes"):
      val back = through(withHeld, ticks(withHeld, through(withHeld, second(withHeld), PhaseCommand.Hold), 10),
        PhaseCommand.Unhold)
      sub(back, "execute") shouldBe Some("second")
      count(back) shouldBe 1

    it("nor that of a state left by the automatic advance"):
      val p = subTimed.withSlot("unholding", sequence)
      count(through(p, second(p), PhaseCommand.Hold, PhaseCommand.Unhold)) shouldBe 1

    it("starts from the first the state a transition leads to"):
      val p = withHeld.withSlot("execute", PhaseSlot.Machine(Vector(SubStatus("first")),
        Vector(Transition(ConditionRef("advance"), TransitionTarget.ToOuterState("held")))))
      val was  = execSnap.copy(activeSubStatuses = Map("held" -> "second"))
      val held = once(p, was, advance = true)
      held.phaseState shouldBe PhaseState.Held
      sub(once(p, held), "held") shouldBe Some("first")

  // ── Unit modes (M42.12) ────────────────────────────────────────────────────

  describe("PhaseRunner.step — the mode in force restricts and gates commands"):

    val exec = RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 0L)

    // A guard is authored per mode: the command variable still drives the
    // transition, but only while the author's condition holds.
    val safeToStart = ConditionCatalog(Map("safeToStart" -> Condition.Status(Tag("XZ-01"))),
                                       Vector("safeToStart"))
    val guarded = UnitMode.Producing.copy(
      commandGuards = Map("Start" -> ConditionRef("safeToStart")))

    def stepIn(mode: UnitMode, snap: RuntimeSnapshot, cmd: Option[PhaseCommand],
               signals: SignalMap = SignalMap.empty,
               catalog: ConditionCatalog = ConditionCatalog(Map.empty)): RuntimeSnapshot =
      PhaseRunner.step(fillPhase, snap, cmd, signals, 0L, catalog, Map.empty, true, mode)

    it("records the mode every tick ran in"):
      stepIn(UnitMode.Maintenance, stopped, None).mode shouldBe "Maintenance"
      step(fillPhase, stopped).mode shouldBe "Producing"

    it("takes a command the mode offers"):
      stepIn(UnitMode.Producing, exec, Some(PhaseCommand.Suspend)).phaseState shouldBe PhaseState.Suspending

    it("refuses a command whose target state the mode does not have, and says so"):
      val s = stepIn(UnitMode.Maintenance, exec, Some(PhaseCommand.Suspend))
      s.phaseState shouldBe PhaseState.Execute
      s.refusal.map(_.what) shouldBe Some("Suspend")
      s.refusal.get.reason should include("Maintenance")

    it("takes a guarded command while its condition holds"):
      val idle = RuntimeSnapshot(PhaseState.Idle, Vector.empty, SignalMap.empty, 0L)
      val s    = stepIn(guarded, idle, Some(PhaseCommand.Start), SignalMap.of("XZ-01" -> 1.0), safeToStart)
      s.phaseState shouldBe PhaseState.Starting
      s.refusal    shouldBe None

    it("refuses the same command while its condition does not, naming the condition"):
      val idle = RuntimeSnapshot(PhaseState.Idle, Vector.empty, SignalMap.empty, 0L)
      val s    = stepIn(guarded, idle, Some(PhaseCommand.Start), SignalMap.of("XZ-01" -> 0.0), safeToStart)
      s.phaseState shouldBe PhaseState.Idle
      s.refusal.get.reason should include("safeToStart")

    it("leaves an ungated command alone in the same mode"):
      val idle = RuntimeSnapshot(PhaseState.Idle, Vector.empty, SignalMap.empty, 0L)
      stepIn(guarded, idle, Some(PhaseCommand.Abort), catalog = safeToStart)
        .phaseState shouldBe PhaseState.Aborting

    it("clears the refusal on the next tick that does not refuse anything"):
      val s = stepIn(UnitMode.Maintenance, exec, Some(PhaseCommand.Suspend))
      stepIn(UnitMode.Maintenance, s, None).refusal shouldBe None

    // A command that is undefined here is not a refusal: the button simply does
    // nothing in this state, which the state display already explains.
    it("does not report a refusal for a command the state never accepts"):
      stepIn(UnitMode.Producing, stopped, Some(PhaseCommand.Start)).refusal shouldBe None

    // The hazard a guard introduces: refusal is now the steady state rather than
    // an operator slip, so a refused command must not freeze a transitional state.
    it("keeps auto-advancing while a command is being refused"):
      val starting = RuntimeSnapshot(PhaseState.Starting, Vector.empty, SignalMap.empty, 0L)
      val s = stepIn(guarded, starting, Some(PhaseCommand.Start), catalog = safeToStart)
      s.phaseState shouldBe PhaseState.Execute

  // ── Mode changes (M42.12) ──────────────────────────────────────────────────

  describe("ModeController.change"):

    import ModeController.change

    it("accepts a change from a resting state"):
      change(UnitMode.Producing, UnitMode.Maintenance, PhaseState.Idle) shouldBe Right(UnitMode.Maintenance)

    it("refuses one mid-sequence, naming the state"):
      change(UnitMode.Producing, UnitMode.Maintenance, PhaseState.Execute) match
        case Left(r) => r.reason should include("Execute")
        case Right(_) => fail("expected a mid-sequence mode change to be refused")

    it("accepts re-selecting the mode already in force, even mid-sequence"):
      change(UnitMode.Producing, UnitMode.Producing, PhaseState.Execute) shouldBe Right(UnitMode.Producing)

    // Suspended is not a resting state, so this cannot arise through the resting-state
    // rule alone — but a mode whose state set is edited can still strand a machine.
    it("refuses a target mode that lacks the state the machine is in"):
      val noHeld = UnitMode("Trim", 4, UnitMode.allStates -- Set("held", "holding", "unholding"))
      change(UnitMode.Producing, noHeld, PhaseState.Held) match
        case Left(r) => r.reason should include("Held")
        case Right(_) => fail("expected a mode without Held to refuse a held machine")

    it("refuses an unknown mode name rather than throwing"):
      change(UnitMode.Producing, "Clean", PhaseState.Idle, UnitMode.standard) match
        case Left(r) => r.reason should include("no such mode")
        case Right(_) => fail("expected an unknown mode name to be refused")

    it("resolves a known mode name"):
      change(UnitMode.Producing, "Manual", PhaseState.Stopped, UnitMode.standard) shouldBe Right(UnitMode.Manual)

  // ── Mode requests (SIGMA F_0003 16c, DECISION 1(a)) ─────────────────────────────

  describe("ModeController.request"):

    import ModeController.{ModeRequest, permits, request}

    it("applies a request in a resting state the target mode has"):
      request(UnitMode.Producing, UnitMode.Maintenance, PhaseState.Idle) shouldBe
        ModeRequest.Applied(UnitMode.Maintenance)

    it("holds a request mid-sequence rather than refusing it"):
      request(UnitMode.Producing, UnitMode.Maintenance, PhaseState.Execute) shouldBe
        ModeRequest.Pending(UnitMode.Maintenance)

    it("holds a request in a resting state the target mode lacks"):
      val noHeld = UnitMode("Trim", 4, UnitMode.allStates -- Set("held", "holding", "unholding"))
      request(UnitMode.Producing, noHeld, PhaseState.Held) shouldBe ModeRequest.Pending(noHeld)

    it("applies the mode in force at once, whatever the state"):
      request(UnitMode.Producing, UnitMode.Producing, PhaseState.Execute) shouldBe
        ModeRequest.Applied(UnitMode.Producing)

    // One rule for both: change accepts exactly where request applies.
    it("agrees with change about where a change may happen"):
      for
        target <- UnitMode.standard.filterNot(_ == UnitMode.Producing)
        state  <- PhaseState.values
      do
        withClue(s"${target.name} in $state: ") {
          permits(target, state) shouldBe ModeController.change(UnitMode.Producing, target, state).isRight
        }

  // ── Full-cycle smoke-test ──────────────────────────────────────────────────

  describe("Full-cycle smoke-test — fill phase (Stopped → Idle → Execute → Aborted → Stopped)"):

    // Eight steps since M42.4, not seven: Clear now goes through Clearing rather
    // than straight to Stopped, so the recovery path has one more scan in it.
    it("takes 8 steps covering all transitions and activations"):
      val s0 = stopped                                           // Stopped
      val s1 = step(fillPhase, s0, Some(PhaseCommand.Reset))    // → Resetting
      val s2 = step(fillPhase, s1)                              // → Idle
      val s3 = step(fillPhase, s2, Some(PhaseCommand.Start))    // → Starting
      val s4 = step(fillPhase, s3)                              // → Execute
      val s5 = step(fillPhase, s4, Some(PhaseCommand.Abort))    // → Aborting
      val s6 = step(fillPhase, s5)                              // → Aborted
      val s7 = step(fillPhase, s6, Some(PhaseCommand.Clear))    // → Clearing
      val s8 = step(fillPhase, s7)                              // → Stopped

      Seq(s0, s1, s2, s3, s4, s5, s6, s7, s8).map(_.phaseState) shouldBe Seq(
        PhaseState.Stopped, PhaseState.Resetting, PhaseState.Idle,
        PhaseState.Starting, PhaseState.Execute,
        PhaseState.Aborting, PhaseState.Aborted, PhaseState.Clearing, PhaseState.Stopped
      )
      s4.activations shouldBe Vector(EmActivation.active(tank, "filling"))
      s5.activations shouldBe Vector(EmActivation.active(tank, "draining"))
      s8.activations shouldBe Vector.empty
