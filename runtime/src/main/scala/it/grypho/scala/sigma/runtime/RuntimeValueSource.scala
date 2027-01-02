package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.{
  AcConfig, AcPlcType, AcRecord, BoolSignal, CmType, CommandRegistry, ConditionCatalog, IntSignal, EquipmentModule, OuterStateRegistry, PackTagGroup,
  PackTagLayout, PackTagRegistry, ParamNamespace, Parameter, ParameterKind, Phase, PhaseModelKind, Phases,
  PrimitiveCM, ProcessUnit, RealSignal, RuntimeTags, TextSignal,
  SignalValue as BehaviorSignal,
  Subscription, Tag, UnitMode, ValueSource
}
import scala.collection.mutable
import scala.util.control.NonFatal

/** Tag-name constants and helpers for synthetic (non-field) nodes exposed by
  * [[RuntimeValueSource]]. */
object RuntimeValueSource:

  /** How many timeline entries a source keeps (M38.3). Bounded because a
    * simulation may be left running for hours and the recent past is what is
    * read; the oldest entry is dropped rather than the newest, since a timeline
    * that stops updating is worse than one that forgets. */
  val MaxHistory: Int = 200

  // The local names below are `RuntimeTags`' (core) — one definition shared with the OPC
  // namespace (SIGMA F_0046). A source with a `scope` publishes each under `<scope><name>`.

  /** Read-only node: current ISA-88 outer-state ordinal as `RealSignal`. */
  val PhaseStateTag: String = RuntimeTags.phaseState

  /** Read/write node: the unit mode in force, by PackML mode number (M42.12).
    *
    * Writable, because selecting a mode is exactly what an operator station does;
    * a write that [[ModeController]] refuses leaves the value where it was and
    * records the refusal on the snapshot rather than throwing — an OPC client that
    * asked at the wrong moment gets the old value back, which is the truth. */
  val PhaseModeTag: String = RuntimeTags.phaseMode

  /** Read-only node: `RealSignal(1.0)` when the EM is active, `RealSignal(0.0)` when idle. */
  def emStateTag(emId: String): String = RuntimeTags.emState(emId)

  /** The PackTags over the simulation (M42.17): `packml/<Group>/<Member>`, an
    * array element as `…/<i>` or `…/<i>/<j>` (1-based, the position among the
    * declared modes and in [[it.grypho.scala.sigma.core.behavior.OuterStateRegistry.all OuterStateRegistry.all]]), a descriptor's value as
    * `…/<i>/Value`. The `Command` members are written; `Status` and `Admin` read.
    * Integers travel as `RealSignal`, since the seam carries Bool and Real only. */
  val PackMlPrefix: String = PackTagRegistry.runtimeTagPrefix

  def packMlTag(group: PackTagGroup, member: String, index: Int*): String =
    PackTagRegistry.runtimeTag(group, member, index*)

  /** Write-only node: writing a non-zero / `true` value triggers the named [[PhaseCommand]].
    * Example: `"phase/cmd/Start"`. */
  def cmdTag(cmd: PhaseCommand): String = RuntimeTags.cmd(cmd.toString)

  /** Prefix of the parameter-value nodes (SIGMA F_0004 step 3). */
  val ParamPrefix: String = RuntimeTags.paramPrefix

  /** Read/write node: a parameter's retained value. `param/em/<emPath>.<name>` — the
    * name a condition writes for it — or `param/phase/<phase>/<name>`. Looked up in a
    * table built from the declarations, never split, since a parameter name may hold a
    * dot or a slash. A write outside the declared range is refused onto the snapshot. */
  def paramTag(key: ParamKey): String = key match
    case ParamKey.OfEm(p, n)     => RuntimeTags.paramEm(p, n)
    case ParamKey.OfPhase(ph, n) => RuntimeTags.paramPhase(ph, n)

  private[runtime] def parseCmd(tagStr: String): Option[PhaseCommand] =
    if !tagStr.startsWith(RuntimeTags.cmdPrefix) then None
    else
      val name = tagStr.stripPrefix(RuntimeTags.cmdPrefix)
      PhaseCommand.values.find(_.toString == name)

/** [[it.grypho.scala.sigma.core.behavior.ValueSource ValueSource]] backed by the M1 phase-runner simulation.
  *
  * Tag-name conventions:
  *   - Raw instrument tag (e.g. `"TT-01-01-01"`) — field signal node.
  *     `read` returns the signal value from the current [[RuntimeSnapshot]];
  *     `write` injects a value into the live signal map.
  *   - `"phase/state"` — read-only; the ISA-88 outer-state ordinal as `RealSignal`.
  *   - `"em/{emId}/state"` — read-only; `RealSignal(1.0)` when the EM has an
  *     assigned active state, `RealSignal(0.0)` when idle.
  *   - `"phase/cmd/{CommandName}"` — write-only; writing a non-zero / `true` value
  *     feeds the matching [[PhaseCommand]] to [[PhaseRunner.step]] and then
  *     auto-advances through any transitional states to the next stable state.
  *   - `"param/…"` — read/write; a parameter's retained value ([[RuntimeValueSource.paramTag]]).
  *   - `"ac/{tag}/{member}"` — read/write; a `CM_AC`'s record member (SIGMA F_0096,
  *     `RuntimeTags.acMember`).
  *
  * Every name but a raw instrument tag is published under `scope` (SIGMA F_0046): with
  * `scope = "Cell/U-01/"` the state is `Cell/U-01/phase/state`, as the OPC namespace binds
  * it, so units do not share names. A tag outside the scope is a field signal.
  *
  * @param phase         the phase the simulation starts in (device assignments per ISA-88 state)
  * @param initial       starting [[RuntimeSnapshot]]; defaults to [[RuntimeSnapshot.initial]]
  * @param siblingPhases the unit's other phases (M28).  Supplying them makes the source
  *                      sequencer-aware: a `ToPhase` arc hands control to the named sibling,
  *                      which starts from a fresh snapshot.  Left empty (the default) the
  *                      source behaves exactly as before — single-phase, hand-offs ignored.
  * @param conditions    the owning unit's condition catalog, used to evaluate inner-machine
  *                      transition guards.  Left empty (the default) no guard can ever be
  *                      true, so `Machine` slots hold their initial sub-status — the
  *                      behaviour of every caller before M28.5.
  * @param equipment     the owning unit's equipment modules, whose parameters the run
  *                      holds values for (SIGMA F_0004). Left empty, only the phases' are held.
  * @param carried       values from an earlier run of this unit, kept where still declared
  *                      and in range ([[ParamValues.carrying]]) — a reload's, so an edit
  *                      does not undo what the operator set
  * @param phaseOrder    the unit's phase names in declared order, which numbers the PackTags
  *                      `Status.Parameter` slots as the generated code and the OPC namespace
  *                      do (SIGMA F_0004 step 5). Empty: the order phases were given in here.
  * @param scope         the unit's tag scope, `RuntimeTags.unitScope(cell, unit)` (SIGMA F_0046).
  *                      Empty for a source used on its own, whose names are then the local
  *                      ones; a source an OPC namespace binds must carry its unit's.
  * @param acChecksums   each `CM_AC`'s configuration checksum by its tag, as the generated
  *                      record holds it (SIGMA F_0096; the contract's checksum). [[CellRun]] gives
  *                      the real ones; a controller missing here starts with 0, which an ACA
  *                      refuses.
  */
final class RuntimeValueSource(
  val phase:     Phase,
  initial:       RuntimeSnapshot         = RuntimeSnapshot.initial(),
  siblingPhases: Vector[Phase]           = Vector.empty,
  conditions:    ConditionCatalog        = ConditionCatalog(Map.empty),
  modes:         Vector[UnitMode]        = UnitMode.standard,
  equipment:     Vector[EquipmentModule] = Vector.empty,
  carried:       ParamValues             = ParamValues.empty,
  phaseOrder:    Vector[String]          = Vector.empty,
  val scope:     String                  = "",
  acChecksums:   Map[String, Int]        = Map.empty,
  notifier:      Notifier                = new Notifier
) extends ValueSource:
  import RuntimeValueSource.*

  private[runtime] val lock = new AnyRef   // a spec holds it to stop between a tick's start and its change
  // SIGMA F_0008 — which phase is in control and every phase's last snapshot live in a
  // SequencerState, advanced by PhaseSequencer.advance. This class used to hold
  // `_active` and `_snapshot` itself, with its own copy of the hand-off rule.
  private var _seq       = SequencerState(phase.name, Map(phase.name -> initial))
  private var _mode      = modes.headOption.getOrElse(UnitMode.Producing)
  // SIGMA F_0003 16c — a mode requested mid-sequence, applied at the first permitted
  // state. Held here, not on the snapshot: each phase has its own snapshot, and a
  // hand-off must not drop the request.
  private var _requested = Option.empty[UnitMode]
  // M42.17 — the PackTags Command latches, what Status.StateRequested reports,
  // the Admin time accumulators, and the last value sent per subscribed PackTag
  // so a tick notifies only what moved.
  private var _cntrlCmd       = 0
  private var _unitModeReg    = modes.headOption.getOrElse(UnitMode.Producing).number
  private var _stateRequested = Option.empty[String]
  private val _times          = new PackMlTimes
  private val _lastPackMl     = mutable.HashMap.empty[Tag, BehaviorSignal]
  private val reservedByMember: Map[String, String] = PackTagRegistry.reservedConditions.map(_.swap).toMap
  private var _elapsedMs = 0L
  private var _ticker    = Option.empty[java.util.concurrent.ScheduledExecutorService]
  /** One subscription, so one function subscribed twice is two of them. `cancelled` is set by
    * `cancel()` and read before each delivery, since a delivery may hold the entry in the list it
    * took before the cancel (F_0047). */
  private final class Entry(val listener: BehaviorSignal => Unit):
    @volatile var cancelled: Boolean = false
  private val _listeners = mutable.HashMap.empty[Tag, Vector[Entry]]
  private var _tickCount = 0
  private val _history   = mutable.ArrayDeque.empty[TransitionEvent]
  // SIGMA F_0121 — scans that threw, and the last one's message.
  private var _scanFailures    = 0
  private var _lastScanFailure = Option.empty[String]
  /** The conditions already reported as too deep to evaluate. */
  private var _tooDeep         = Set.empty[String]

  /** Every phase this source can run: the starting phase plus its siblings, de-duplicated by name. */
  private val allPhases: Vector[Phase] =
    (phase +: siblingPhases).foldLeft(Vector.empty[Phase]) { (acc, p) =>
      if acc.exists(_.name == p.name) then acc else acc :+ p
    }

  // SIGMA F_0004 step 3 — every parameter's retained value, and the node each is read and
  // written under. Held for every phase, not only the active one: a phase's values
  // survive its end and a hand-off, and are there when it runs again.
  private var _params = ParamValues.seed(allPhases, equipment).carrying(carried)

  // SIGMA F_0066 — the unit's control modules, computed each step as the generated scan computes
  // them (they were not, before: `CmExecutor` mirrored the AOI logic and nothing called it),
  // and every output module's operator state — absent meaning auto, as a run starts.
  private val moduleUnit = ProcessUnit("", "", conditions, equipment, Phases(PhaseModelKind.StateMachine, Vector.empty))
  private var _manual    = Map.empty[String, CmManual]

  /** The output modules this run computes — DO and AO, a composite's command channel too —
    * by tag: a field tag a run of several units reads from the unit that computes it. */
  val outputTags: Set[String] = CmExecutor.outputTags(equipment)
  // SIGMA F_0010 — the internal modules this run steps once a tick, and what they carry between ticks.
  // A rebuilt run starts from the values its signals carried, as a retained record survives a
  // download.
  val internalTags: Set[String] = Accumulators.tags(equipment)
  // SIGMA F_0101 — every fault this run's modules raise as configured, by the name a condition reads,
  // and those forced on by a write: a fault is its cause OR its forcing.
  private val faultKeys: Map[String, (PrimitiveCM, String)] = ModuleFaults.keys(equipment)
  private var _forced  = Set.empty[String]
  private var _outputs = Map.empty[String, CmOutput]
  /** Every name this run computes — an output or an internal module by tag, and its modules'
    * faults (SIGMA F_0101): what a run of several units reads from this one. */
  val computedTags: Set[String] = outputTags ++ internalTags ++ faultKeys.keySet
  private var _accum = Accumulators.seeded(equipment, initial.signals)
  // SIGMA F_0096 — each CM_AC by tag with its configuration, and its record as the template's scan
  // leaves it, starting as a download leaves it; and the run's own clock, never reset by a
  // hand-off, whose second boundaries are the record's `Tick_1s`.
  private val controllers: Vector[(String, AcConfig)] =
    EquipmentModule.tree(equipment).flatMap((_, em) =>
      em.controlModules.collect { case c: PrimitiveCM if c.cmType == CmType.AC => c }.flatMap(c => c.ac.map(c.tag.value -> _)))
  private var _ac: Map[String, AcRecordState] =
    controllers.map((t, a) => t -> AcStep.initial(a, acChecksums.getOrElse(t, 0))).toMap
  private var _clockMs = 0L
  // SIGMA F_0066 — each EM's state names by slash path, inner EMs included, which number
  // `em/<path>/index` as the generated EM's `State` does.
  private val emStateNames: Map[String, Vector[String]] =
    EquipmentModule.tree(equipment).map((path, em) => path -> em.states.map(_.name)).toMap
  private val paramByTag: Map[String, ParamKey] =
    _params.declared.keys.map(k => paramTag(k) -> k).toMap

  // SIGMA F_0004 step 5 — the PackTags parameter slots, numbered as the generated code and the
  // OPC namespace number them (PackTagLayout, SIGMA DesignNotes §5.47): 1-based, unit order.
  private val orderedPhases: Vector[Phase] =
    val byName = allPhases.map(p => p.name -> p).toMap
    if phaseOrder.isEmpty then allPhases else phaseOrder.flatMap(n => byName.get(n))
  private val statusParamKeys: Vector[ParamKey] =
    PackTagLayout.phaseSlots(orderedPhases).map(s => ParamKey.OfPhase(s.phase, s.param.name))
  private val adminParamKeys: Vector[ParamKey] =
    PackTagLayout.emSlots(equipment).map(s => ParamKey.OfEm(s.emPath, s.param.name))
  // SIGMA F_0014 — every parameter, in the slots' order, a Str (which takes no slot) included.
  private val rowKeys: Vector[ParamKey] =
    orderedPhases.flatMap(ph => ph.parameters.map(p => ParamKey.OfPhase(ph.name, p.name))) ++
      EquipmentModule.tree(equipment).flatMap((path, em) => em.parameters.map(p => ParamKey.OfEm(path, p.name)))

  // SIGMA F_0045 — `Command.Parameter[]` as the line writes it, and the value each slot last took
  // (SIGMA DesignNotes §5.49). Both start as a copy of the values, so nothing is taken until the
  // line writes; held at the node's Float precision, so a client writing back what it read
  // is not a change.
  private var _cmdParams: Vector[Float] = statusParamKeys.map(k => _params.get(k).getOrElse(0.0).toFloat)
  private var _cmdTaken:  Vector[Float] = _cmdParams

  /** The active phase's snapshot — read and written as one field, as it was before
    * the state moved into a [[SequencerState]]. Must be used while holding [[lock]]. */
  private def _snapshot: RuntimeSnapshot = _seq.activeSnapshot
  private def _snapshot_=(s: RuntimeSnapshot): Unit = _seq = _seq.withActiveSnapshot(s)

  /** Returns the current execution snapshot (snapshot is immutable; safe to hold). */
  def snapshot: RuntimeSnapshot = lock.synchronized(_snapshot)

  /** The mode requested and not yet in force, by name (SIGMA F_0003 16c) — PackML's
    * `UnitModeRequested` while `UnitModeChangeInProcess` is true. */
  def requestedMode: Option[String] = lock.synchronized(_requested.map(_.name))

  /** Name of the phase currently in control — changes when a `ToPhase` arc hands off (M28). */
  def activePhaseName: String = lock.synchronized(_seq.activePhase)

  /** Simulated milliseconds since the active phase took control (SIGMA §5.15).  Reset to 0
    * on a `ToPhase` hand-off, so each phase times from its own entry. */
  def elapsedMs: Long = lock.synchronized(_elapsedMs)

  /** Ticks executed since the source was created (M38.1).
    *
    * Counts ticks, not milliseconds, and is **not** reset by a `ToPhase`
    * hand-off — unlike [[elapsedMs]], which times each phase from its own entry.
    * A timeline needs one clock that only ever moves forward, or two events
    * either side of a hand-off cannot be ordered. */
  def tickCount: Int = lock.synchronized(_tickCount)

  /** The state changes observed so far, oldest first (M38.3), capped at
    * [[RuntimeValueSource.MaxHistory]] — a simulation left running overnight
    * must not become a memory leak, and the recent past is what gets read. */
  def history: Vector[TransitionEvent] = lock.synchronized(_history.toVector)

  /** Every parameter's current value (SIGMA F_0004). */
  def params: ParamValues = lock.synchronized(_params)

  /** Each `CM_AC`'s record by its tag, as the last scan left it (SIGMA F_0096). */
  def acRecords: Map[String, AcRecordState] = lock.synchronized(_ac)

  /** Every parameter with its declaration and current value — a `Str`'s text on the left, any
    * other's number on the right (SIGMA F_0014) — phases' first and then EMs', each in the PackTags
    * slot order (SIGMA F_0004 step 6): what an operator screen lists. */
  def paramRows: Vector[(ParamKey, Parameter, Either[String, Double])] = lock.synchronized {
    rowKeys.flatMap(k =>
      _params.declared.get(k).flatMap { p =>
        if p.isNumeric then _params.get(k).map(v => (k, p, Right(v)))
        else _params.text(k).map(t => (k, p, Left(t)))
      })
  }

  /** Which of the unit's named conditions are true right now (M38.1).
    *
    * Evaluated on demand from the current snapshot rather than recorded per
    * tick: it is the same pure function the inner machines use, so asking costs
    * nothing until someone looks, and the answer cannot drift from the one that
    * actually gated a transition.
    *
    * A condition that throws is reported as `false` rather than propagating —
    * this is a diagnostic view, and one bad catalog entry must not take out the
    * status endpoint that would show it. That is no failure: a condition on another phase's
    * parameter throws while this one runs. One that overflows the stack is, and is counted once in
    * [[scanFailures]] (F_0035). */
  def conditionTruths: Map[String, Boolean] =
    val snap   = lock.synchronized(_snapshot)
    val ms     = lock.synchronized(_elapsedMs)
    val values = lock.synchronized(_params.forPhase(_seq.activePhase))
    conditions.byName.map { (name, cond) =>
      val truth =
        try ConditionEvaluator.evaluate(cond, snap.signals, ms, values,
              timerCounts = snap.timerCounts, catalog = conditions)
        catch
          case NonFatal(_)           => false
          case _: StackOverflowError =>
            val first = lock.synchronized { val f = !_tooDeep(name); _tooDeep += name; f }
            if first then failed(s"condition '$name' is too deep to evaluate (stack overflow)")
            false
      name -> truth
    }

  // ── simulation tick (SIGMA §5.15) ────────────────────────────────────────────────

  /** Start advancing the simulation on a periodic tick.
    *
    * Off until called, so merely constructing a source stays side-effect-free and
    * tests can drive [[PhaseRunner]] by hand.  Each tick advances the simulated clock
    * by exactly `periodMs` — never by the measured interval — so a run is reproducible
    * regardless of scheduler jitter (SIGMA §5.15).  Only ticks advance [[it.grypho.scala.sigma.core.behavior.PhaseTimer PhaseTimer]] counts,
    * making one count exactly one `periodMs`.
    *
    * Idempotent: a second call while already ticking is a no-op, not a second thread.
    *
    * @param periodMs tick period; the 1000 ms default matches the generated `Tick_1s`
    *                 contract and M24's one-count-per-second timer semantics
    */
  def startTicking(periodMs: Long = 1000L): Unit = lock.synchronized {
    if _ticker.isEmpty then
      val exec = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r =>
        val t = new Thread(r, s"sigma-sim-tick-${phase.name}")
        t.setDaemon(true)   // never keeps the JVM alive
        t
      }
      exec.scheduleAtFixedRate(
        () => tick(periodMs, _ticker.contains(exec)), periodMs, periodMs, java.util.concurrent.TimeUnit.MILLISECONDS)
      _ticker = Some(exec)
  }

  /** Stop the periodic tick.  Safe to call when never started, and safe to call twice.
    *
    * Once it returns no tick changes anything: one that had started finds its ticker gone and does
    * nothing (F_0076). It does not wait, so a listener may call it from the ticking thread; the
    * notifications of an earlier tick may still be on their way. */
  def stopTicking(): Unit =
    val exec = lock.synchronized { val e = _ticker; _ticker = None; e }
    exec.foreach(_.shutdownNow())

  /** True while a tick loop is running. */
  def isTicking: Boolean = lock.synchronized(_ticker.isDefined)

  /** Advance exactly one tick, synchronously (M38.2).
    *
    * The same step the tick loop runs, so a stepped run and a free-running one
    * produce identical histories — simulated time advances by `periodMs` either
    * way (SIGMA §5.15), never by the measured interval. That equivalence is what makes
    * stepping worth trusting: you are watching the real run, slowly, not a
    * different one.
    *
    * Independent of [[startTicking]]: stepping while ticking is allowed and
    * simply inserts an extra tick. */
  def stepOnce(periodMs: Long = 1000L): Unit = tick(periodMs)

  /** One periodic step: advance the simulated clock, run the phase, notify on change.
    * Runs on the scheduler thread — never let an exception escape, or
    * `scheduleAtFixedRate` silently cancels all further ticks. `due` is read under the lock:
    * false for a tick whose ticker was stopped, or replaced, after it had started (F_0076). */
  private def tick(periodMs: Long, due: => Boolean = true): Unit =
    try
      changing {
        if !due then Vector.empty
        else
          _elapsedMs += periodMs
          _tickCount += 1
          val moved = advance(None, advanceTimers = true) ++ accumulate(periodMs) ++ scanControllers(periodMs)
          // M42.17 — one tick is one second of the Admin accumulators (SIGMA §5.15).
          _times.tick(modeIdx, stateIdx, stateKey)
          moved ++ packMlNotifications()
      }
    catch case e: Throwable => scanFailed(e)

  /** SIGMA F_0121 — a scan that threw: counted, its message kept for the panel, and logged when the
    * message changes, so a defect repeating every tick logs once. It used to be swallowed, and a
    * run whose scans all failed showed a frozen state under a moving clock. */
  private def scanFailed(e: Throwable): Unit =
    failed(Option(e.getMessage).fold(e.getClass.getName)(m => s"${e.getClass.getSimpleName}: $m"))

  private def failed(msg: String): Unit =
    val (changed, at) = lock.synchronized {
      _scanFailures += 1
      val c = !_lastScanFailure.contains(msg)
      _lastScanFailure = Some(msg)
      (c, _tickCount)
    }
    if changed then System.err.println(s"[sigma-sim] the scan of $scope${phase.name} failed at tick $at: $msg")

  /** SIGMA F_0121 — how many scans threw, and the last one's message. */
  def scanFailures: (Int, Option[String]) = lock.synchronized((_scanFailures, _lastScanFailure))

  /** SIGMA F_0121 — makes `change` under the lock and queues its notifications there, so they keep
    * the order of the changes, then delivers them outside the lock through the [[Notifier]]. */
  private def changing(change: => Iterable[(Tag, BehaviorSignal)]): Unit =
    lock.synchronized(notifier.enqueue(change.toVector.map((t, v) => () => fireListeners(t, v))))
    notifier.drain()

  // ── ValueSource ────────────────────────────────────────────────────────────

  /** `local` as this source publishes it: under its [[scope]] (SIGMA F_0046). What a caller
    * reading or writing a runtime name passes — `vs.tag(cmdTag(PhaseCommand.Start))`. */
  def tag(local: String): Tag = Tag(scope + local)

  /** The local name of `t` when it is in this source's scope; `None` for anything else,
    * which is a field signal. With no scope every tag is local, as before SIGMA F_0046. */
  private def localOf(t: Tag): Option[String] =
    Option.when(t.value.startsWith(scope))(t.value.drop(scope.length))

  def read(tag: Tag): Option[BehaviorSignal] =
    val snap = lock.synchronized(_snapshot)
    localOf(tag) match
      case Some(PhaseStateTag) =>
        Some(RealSignal(snap.phaseState.ordinal.toFloat))
      case Some(PhaseModeTag) =>
        Some(RealSignal(lock.synchronized(_mode).number.toFloat))
      case Some(s) if s.startsWith("em/") && s.endsWith("/state") =>
        val emId   = s.stripPrefix("em/").stripSuffix("/state")
        val active = snap.activations.exists(a => a.emId == emId && a.activeState.isDefined)
        Some(RealSignal(if active then 1.0f else 0.0f))
      // SIGMA F_0066 — the two numbers generated code holds, for the SCADA blocks.
      case Some(RuntimeTags.unitState) =>
        Some(RealSignal(unitStateIndex(snap).toFloat))
      case Some(s) if s.startsWith("em/") && s.endsWith("/index") =>
        Some(RealSignal(emIndexOf(snap, s.stripPrefix("em/").stripSuffix("/index")).toFloat))
      case Some(s) if s.startsWith(RuntimeTags.cmdPrefix) =>
        None
      case Some(s) if s.startsWith(PackMlPrefix) =>
        lock.synchronized(packMlValue(s.stripPrefix(PackMlPrefix), conditionTruths))
      case Some(s) if s.startsWith(ParamPrefix) =>
        paramByTag.get(s).flatMap(k => lock.synchronized(paramSignal(k)))
      case Some(s) if s.startsWith(RuntimeTags.cmPrefix) =>
        moduleName(s).filter((t, _) => outputTags(t)).map { (t, member) =>
          val m = lock.synchronized(_manual.getOrElse(t, CmManual()))
          RealSignal((if member == "auto" then (if m.auto then 1.0 else 0.0) else m.manIn).toFloat)
        }
      case Some(s) if s.startsWith(RuntimeTags.acPrefix) =>
        lock.synchronized(acName(s).flatMap(acSignal))
      case _ =>
        snap.signals.get(tag.value).map(sv => RealSignal(sv.value.toFloat))

  def write(tag: Tag, value: BehaviorSignal): Unit =
    // SIGMA F_0101 — forcing a module's fault on or off; its cause still raises it.
    if faultKeys.contains(tag.value) then
      changing {
        _forced = if value.asBool then _forced + tag.value else _forced - tag.value
        applyFaults()
      }
    else localOf(tag) match
      // M42.12 — selecting a mode by number. An undeclared number is refused and
      // lands on the snapshot as a Refusal, so the reason reaches the operator.
      // SIGMA F_0003 16c — mid-sequence a declared mode is held and applied by `advance`
      // at the first permitted state; asking for the mode in force cancels it.
      case Some(PhaseModeTag) =>
        changing(requestMode(value.asInt) ++ packMlNotifications())
      // M42.17 — the PackTags Command: the same two paths, through the standard
      // interface. CntrlCmd and UnitMode are latches; the two *Request members
      // act once when written true, exactly as the generated handshake does.
      case Some(s) if s.startsWith(PackMlPrefix) =>
        changing(packMlWrite(s.stripPrefix(PackMlPrefix), value) ++ packMlNotifications())
      // SIGMA F_0004 — an operator setting a parameter. Takes effect at once and stays until
      // the operator or a phase push changes it; a refusal lands on the snapshot.
      case Some(s) if s.startsWith(ParamPrefix) =>
        changing(writeParam(s, value) ++ packMlNotifications())
      // SIGMA F_0066 — an operator switching an output module to manual or auto, or setting its
      // manual value; it moves the output at once, the interlock still winning.
      case Some(s) if s.startsWith(RuntimeTags.cmPrefix) =>
        changing(writeModule(s, value))
      // SIGMA F_0096 — an ACA or an operator writing a controller's record; the next scan reads it.
      case Some(s) if s.startsWith(RuntimeTags.acPrefix) =>
        changing(writeAc(s, value))
      case Some(s) if s.startsWith(RuntimeTags.cmdPrefix) =>
        val isTrigger = value.asBool
        if isTrigger then
          parseCmd(s).foreach { cmd =>
            // An operator command is an out-of-band step, so it must not advance timers —
            // a timer count is a tick, i.e. a second (SIGMA §5.15).
            changing(advance(Some(cmd), advanceTimers = false) ++ packMlNotifications())
          }
      case _ =>
        changing {
          val sv    = toRuntimeSignal(value)
          _snapshot = _snapshot.copy(signals = SignalMap(_snapshot.signals.readings + (tag.value -> sv)))
          Option.when(_listeners.contains(tag))(tag -> value)
        }

  def subscribe(tag: Tag, listener: BehaviorSignal => Unit): Subscription =
    val entry = new Entry(listener)
    lock.synchronized { _listeners(tag) = _listeners.getOrElse(tag, Vector.empty) :+ entry }
    new Subscription:
      def cancel(): Unit = lock.synchronized {
        entry.cancelled = true
        _listeners.get(tag).foreach { es =>
          val remaining = es.filterNot(_ eq entry)
          if remaining.isEmpty then _listeners.remove(tag)
          else _listeners(tag) = remaining
        }
      }

  // ── Private helpers ────────────────────────────────────────────────────────

  /** The single path by which this source's snapshot moves forward, shared by the
    * periodic tick and by an operator command so the two cannot drift apart.
    *
    * Delegates the step, the drain of transitional states and any `ToPhase`
    * hand-off to [[PhaseSequencer.advance]] — the one definition of the hand-off
    * rule (SIGMA F_0008) — resets the phase clock when control changed hands, commits the
    * result, and returns the listener notifications to fire.
    *
    * Must be called while holding [[lock]]; the returned notifications must be fired
    * *outside* it, since listeners run arbitrary user code.
    *
    * @return (tag, value) pairs to fire, empty when nothing observable changed
    */
  private def advance(
      cmd:           Option[PhaseCommand],
      advanceTimers: Boolean
  ): Vector[(Tag, BehaviorSignal)] =
    val before    = _snapshot
    val prevEmIds = before.activations.map(_.emId).toSet
    // M42.17 — Status.StateRequested: where the registry's arc for this command
    // leads from the state it was given in, or nowhere; the guard may still refuse.
    cmd.foreach(c => _stateRequested = CommandRegistry.target(stateKey, c.toString))

    val outgoing     = _seq.activePhase
    val paramsBefore = _params
    val (next, handedOff) = PhaseSequencer.advance(allPhases, _seq, cmd, before.signals, _elapsedMs,
      conditions, params = _params.forPhase(outgoing), advanceTimers = advanceTimers, mode = _mode)
    // Committed before the timeline entry, as it always was: an event across a
    // hand-off is recorded under the incoming phase, at its clock zero.
    _seq = next
    // SIGMA F_0004 — what this step commanded pushes its wired values into the EMs. Read from
    // the outgoing phase's snapshot, which a hand-off leaves settled with this step's
    // activations; the incoming one has commanded nothing yet. One push per call: the
    // drain through transitional states reads the values the call started with.
    _params = _params.pushed(next.snapshots.getOrElse(outgoing, next.activeSnapshot).activations)
    // SIGMA F_0074 — then down the hierarchy: each EM's state commands its children, passing the
    // values just pushed; a child its parent does not name keeps its last state.
    val commanded = _snapshot.activations
    val expanded  = EmHierarchy.expand(equipment, commanded, before.activations,
      (path, name) => _params.get(ParamKey.OfEm(path, name)))
    _params   = _params.pushed(expanded.drop(commanded.size))
    _snapshot = _snapshot.copy(activations = expanded)
    if handedOff then _elapsedMs = 0L                // the incoming phase times from its entry
    val s1 = _snapshot
    recordTransition(before, s1)
    // M42.17 — the drain passes through Resetting between ticks, so the tick never
    // sees it; the PLC does, for one scan. An accepted command whose arc leads
    // there is the reset, as PhaseRunner's own timer zeroing already treats it.
    if _stateRequested.contains(OuterStateRegistry.resetKey) && s1.phaseState != before.phaseState then
      _times.sinceReset = 0

    // SIGMA F_0003 16c — a held mode request takes effect once the step reaches a state
    // that permits it, before the next command can be taken in the old mode.
    val modeChange = _requested.filter(ModeController.permits(_, s1.phaseState)) match
      case Some(target) => _requested = None; applyMode(target)
      case None         => Vector.empty

    // Only notify when something observable actually moved: at 1 Hz an unconditional
    // notification would push a redundant SSE frame every second.
    val moved =
      if s1.phaseState == before.phaseState && s1.activations == before.activations then Vector.empty
      else collectNotifications(s1, prevEmIds)
    moved ++ modeChange ++ paramNotifications(paramsBefore) ++ applyModules()

  /** `cm/<tag>/<member>` as (tag, member); a tag holds no slash. */
  private def moduleName(local: String): Option[(String, String)] =
    val rest = local.stripPrefix(RuntimeTags.cmPrefix)
    val cut  = rest.lastIndexOf('/')
    Option.when(cut > 0)((rest.take(cut), rest.drop(cut + 1))).filter((_, m) => m == "auto" || m == "manIn")

  /** An operator write to a `cm/…` name: applied and the modules recomputed, or refused onto
    * the snapshot as a parameter is. Must be called while holding [[lock]]. */
  private def writeModule(local: String, value: BehaviorSignal): Vector[(Tag, BehaviorSignal)] =
    val v = value.asDouble
    // SIGMA F_0010 — an internal module's reset, which a SCADA or an operator pulses.
    internalTags.find(t => local == RuntimeTags.cmReset(t)) match
      case Some(t) => if v != 0.0 then resetModule(t) else Vector.empty
      case None    => writeOutputModule(local, v)

  private def writeOutputModule(local: String, v: Double): Vector[(Tag, BehaviorSignal)] =
    moduleName(local).filter((t, _) => outputTags(t)) match
      case None =>
        _snapshot = _snapshot.copy(refusal = Some(Refusal(s"module $local", "no output module has this name")))
        Vector.empty
      case Some((t, member)) =>
        val m = _manual.getOrElse(t, CmManual())
        _manual = _manual.updated(t, if member == "auto" then m.copy(auto = v != 0.0) else m.copy(manIn = v))
        val echo = Tag(scope + local)
        (if _listeners.contains(echo) then Vector(echo -> RealSignal(v.toFloat)) else Vector.empty) ++ applyModules()

  /** Compute every output module from the current snapshot and write what moved into its
    * signals, returning the notifications. Must be called while holding [[lock]]. */
  private def applyModules(): Vector[(Tag, BehaviorSignal)] =
    if outputTags.isEmpty && faultKeys.isEmpty then Vector.empty
    else
      val snap = _snapshot
      _outputs = CmExecutor.compute(moduleUnit, snap.activations, snap.signals, _elapsedMs,
        _params.forPhase(_seq.activePhase), _manual, _ac)
      val values = _outputs.collect {
        case (t, o: DoOutput) => t -> (if o.valAct then 1.0 else 0.0)
        case (t, o: AoOutput) => t -> o.valAct
      }
      writeSignals(values) ++ applyFaults()

  /** Every module fault as its cause and its forcing make it (SIGMA F_0101), from the modules last
    * computed, written where it moved. Must be called while holding [[lock]]. */
  private def applyFaults(): Vector[(Tag, BehaviorSignal)] =
    if faultKeys.isEmpty then Vector.empty
    else
      val signals = _snapshot.signals
      writeSignals(faultKeys.map { case (key, (cm, member)) =>
        val t  = cm.tag.value
        val on = _forced(key) || ModuleFaults.caused(cm, member, _outputs.get(t), _manual.get(t), signals, _ac.get(t))
        key -> (if on then 1.0 else 0.0)
      })

  /** Write each module value of `values` that moved into its signal, returning the
    * notifications. Must be called while holding [[lock]]. */
  private def writeSignals(values: Map[String, Double]): Vector[(Tag, BehaviorSignal)] =
    val snap  = _snapshot
    val moved = values.filter((t, v) => !snap.signals.get(t).exists(_.value == v))
    if moved.isEmpty then Vector.empty
    else
      _snapshot = snap.copy(signals = SignalMap(snap.signals.readings ++ moved.map((t, v) => t -> SignalValue(v))))
      moved.toVector.collect { case (t, v) if _listeners.contains(Tag(t)) => Tag(t) -> (RealSignal(v.toFloat): BehaviorSignal) }

  /** One tick of the internal modules (SIGMA F_0010): reset where their EMs' states command it, stepped,
    * their values written to their signals. Must be called while holding [[lock]]. */
  private def accumulate(periodMs: Long): Vector[(Tag, BehaviorSignal)] =
    if internalTags.isEmpty then Vector.empty
    else
      val snap   = _snapshot
      val resets = CmExecutor.resets(moduleUnit, snap.activations, snap.signals, _elapsedMs, _params.forPhase(_seq.activePhase))
      val (next, values) = Accumulators.step(equipment, snap.activations, snap.signals, _accum, periodMs, resets)
      _accum = next
      writeSignals(values) ++ applyFaults()   // SIGMA F_0101 — a meter's maintenance fault reads its hours

  /** One scan of every `CM_AC` (SIGMA F_0096), as the PLC runs it after the EM blocks: what its EM's
    * active state writes, the wiring, the template's scan on the run's `Tick_1s`; then the
    * modules recomputed, so an AO handed to a controller takes its applied value, and the
    * faults. Must be called while holding [[lock]]. */
  private def scanControllers(periodMs: Long): Vector[(Tag, BehaviorSignal)] =
    if controllers.isEmpty then Vector.empty
    else
      val before = _clockMs
      _clockMs += periodMs
      val second = _clockMs / 1000 != before / 1000
      val snap   = _snapshot
      val writes = CmExecutor.acWrites(moduleUnit, snap.activations, snap.signals, _elapsedMs,
        _params.forPhase(_seq.activePhase))
      val read   = (t: Tag) => snap.signals.getOrOff(t.value).value
      val prior  = _ac
      _ac = controllers.map { (t, a) =>
        val s = prior.getOrElse(t, AcRecordState()).setAll(writes.getOrElse(t, Map.empty))
        t -> AcStep.scan(AcStep.wire(s, a, read), second)
      }.toMap
      acNotifications(prior) ++ applyModules()

  /** `ac/<tag>/<member>` as (tag, member), for a controller of this run and a member of its
    * record; a tag holds no slash. */
  private def acName(local: String): Option[(String, String)] =
    val rest = local.stripPrefix(RuntimeTags.acPrefix)
    val cut  = rest.lastIndexOf('/')
    Option.when(cut > 0)((rest.take(cut), rest.drop(cut + 1)))
      .filter((t, m) => _ac.contains(t) && AcRecord.find(m).isDefined)

  /** Member `m` of controller `t`'s record, typed as the record types it: a DINT exact, which a
    * Float would not keep (a checksum). Must be called while holding [[lock]]. */
  private def acSignal(t: String, m: String): Option[BehaviorSignal] =
    for rec <- _ac.get(t); member <- AcRecord.find(m) yield member.plcType match
      case AcPlcType.Bool => BoolSignal(rec.flag(m))
      case AcPlcType.Dint => IntSignal(rec(m).toInt)
      case AcPlcType.Real => RealSignal(rec(m).toFloat)

  /** An ACA's or an operator's write to a record member: applied, or refused onto the snapshot
    * as a module write is. Must be called while holding [[lock]]. */
  private def writeAc(local: String, value: BehaviorSignal): Vector[(Tag, BehaviorSignal)] =
    acName(local) match
      case None =>
        _snapshot = _snapshot.copy(refusal = Some(Refusal(s"controller $local", "no controller of this run has this member")))
        Vector.empty
      case Some((t, m)) =>
        val prior = _ac
        _ac = _ac.updatedWith(t)(_.map(_.set(m, value.asDouble)))
        acNotifications(prior)

  /** The subscribed record members that moved since `prior`. Must be called while holding [[lock]]. */
  private def acNotifications(prior: Map[String, AcRecordState]): Vector[(Tag, BehaviorSignal)] =
    _listeners.keys.toVector.flatMap { lt =>
      for
        local  <- localOf(lt) if local.startsWith(RuntimeTags.acPrefix)
        (t, m) <- acName(local) if prior.get(t).map(_(m)) != _ac.get(t).map(_(m))
        sv     <- acSignal(t, m)
      yield lt -> sv
    }

  /** Zero internal module `t` now, as its template's reset does on the next scan. Must be called
    * while holding [[lock]]. */
  private def resetModule(t: String): Vector[(Tag, BehaviorSignal)] =
    _accum = _accum.copy(values = _accum.values.updated(t, 0.0))
    writeSignals(Map(t -> 0.0)) ++ applyFaults()

  /** An operator write to a `param/…` node: applied, or refused onto the snapshot as a
    * mode request is. Must be called while holding [[lock]]. */
  private def writeParam(tag: String, value: BehaviorSignal): Vector[(Tag, BehaviorSignal)] =
    // SIGMA F_0014 — a text goes to a Str parameter's text, any other value to the numbers.
    val result = (paramByTag.get(tag), value) match
      case (Some(key), TextSignal(t)) => _params.writtenText(key, t)
      case (Some(key), v)             => _params.written(key, v.asDouble)
      case (None, _)                  => Left(s"no parameter has node $tag")
    result match
      case Left(why) =>
        _snapshot = _snapshot.copy(refusal = Some(Refusal(s"parameter $tag", why)))
        Vector.empty
      case Right(next) =>
        val before = _params
        _params   = next
        _snapshot = _snapshot.copy(refusal = None)
        paramNotifications(before)

  /** Every subscribed `param/…` node whose value differs from `before`. Must be called
    * while holding [[lock]]. */
  private def paramNotifications(before: ParamValues): Vector[(Tag, BehaviorSignal)] =
    if before eq _params then Vector.empty
    else
      val moved = _params.values.keys.filter(k => before.get(k) != _params.get(k)) ++
                  _params.texts.keys.filter(k => before.text(k) != _params.text(k))
      moved.iterator.filter(k => _listeners.contains(tag(paramTag(k))))
        .flatMap(k => paramSignal(k).map(tag(paramTag(k)) -> _)).toVector

  /** A parameter's node value, typed by its kind (SIGMA F_0014): a `Real` a number, a `Bool` a
    * Boolean, a `Str` its text. Must be called while holding [[lock]]. */
  private def paramSignal(k: ParamKey): Option[BehaviorSignal] =
    _params.declared.get(k).map(_.kind) match
      case Some(ParameterKind.Str)  => _params.text(k).map(TextSignal(_))
      case Some(ParameterKind.Bool) => _params.get(k).map(v => BoolSignal(v != 0.0))
      case _                        => _params.get(k).map(v => RealSignal(v.toFloat))

  /** Put `mode` in force and return the notification to fire. Must be called while
    * holding [[lock]]. */
  private def applyMode(mode: UnitMode): Vector[(Tag, BehaviorSignal)] =
    _mode     = mode
    _snapshot = _snapshot.copy(mode = mode.name, refusal = None)
    Vector(tag(PhaseModeTag) -> RealSignal(mode.number.toFloat))

  /** Select a mode by number: applied, held, or refused as undeclared (M42.12,
    * SIGMA F_0003 16c). Shared by `phase/mode` and `packml/Command/UnitModeChangeRequest`.
    * Must be called while holding [[lock]]. */
  private def requestMode(wanted: Int): Vector[(Tag, BehaviorSignal)] =
    modes.find(_.number == wanted) match
      case None =>
        _snapshot = _snapshot.copy(refusal = Some(Refusal(s"mode $wanted",
          s"no mode has number $wanted; this project declares " +
          modes.map(m => s"${m.name} (${m.number})").mkString(", "))))
        Vector.empty
      case Some(target) =>
        ModeController.request(_mode, target, _snapshot.phaseState) match
          case ModeController.ModeRequest.Pending(held) =>
            _requested = Some(held)
            _snapshot  = _snapshot.copy(refusal = None)
            Vector.empty
          case ModeController.ModeRequest.Applied(accepted) =>
            _requested = None
            applyMode(accepted)

  // ── PackTags over the simulation (M42.17) ───────────────────────────────────

  private def stateKey: String = _snapshot.phaseState.toString.toLowerCase

  /** 1-based position of the mode in force among the declared modes, and of the
    * current state in the registry — the indices the Admin arrays use, in the
    * simulation and in the generated code alike. */
  private def modeIdx:  Int = math.max(0, modes.indexWhere(_.name == _mode.name)) + 1
  private def stateIdx: Int = math.max(0, OuterStateRegistry.all.indexWhere(_.key == stateKey)) + 1

  /** A `Command` write. Must be called while holding [[lock]]. */
  private def packMlWrite(path: String, value: BehaviorSignal): Vector[(Tag, BehaviorSignal)] =
    path match
      case "Command/CntrlCmd" => _cntrlCmd = value.asInt; Vector.empty
      case "Command/UnitMode" => _unitModeReg = value.asInt; Vector.empty
      case s"Command/Parameter/$i/Value" =>
        i.toIntOption.filter(n => n >= 1 && n <= _cmdParams.size).foreach { n =>
          _cmdParams = _cmdParams.updated(n - 1, value.asDouble.toFloat)
        }
        Vector.empty
      // SIGMA F_0045 — the parameters the line changed are taken first, so the command runs on them.
      case "Command/CmdChangeRequest" if value.asBool =>
        val (taken, refused) = takeCommandParams()
        val moved = CommandRegistry.commandFor(_cntrlCmd).flatMap(n => PhaseCommand.values.find(_.toString == n)) match
          case Some(cmd) => advance(Some(cmd), advanceTimers = false)
          case None =>
            _snapshot = _snapshot.copy(refusal = Some(Refusal(s"CntrlCmd ${_cntrlCmd}",
              s"no command has number ${_cntrlCmd}; 0 is no command")))
            Vector.empty
        refused.filter(_ => _snapshot.refusal.isEmpty).foreach(r => _snapshot = _snapshot.copy(refusal = Some(r)))
        taken ++ moved
      case "Command/UnitModeChangeRequest" if value.asBool => requestMode(_unitModeReg)
      case _ => Vector.empty

  /** Take every `Command.Parameter[]` slot the line changed since it last took one
    * (SIGMA F_0045, SIGMA DesignNotes §5.49), as an operator write is taken: a value outside the range
    * is refused and leaves the parameter, and the slot still counts as taken, so the same
    * value is not retried at every command. Returns the notifications and the first
    * refusal. Must be called while holding [[lock]]. */
  private def takeCommandParams(): (Vector[(Tag, BehaviorSignal)], Option[Refusal]) =
    val before  = _params
    val changed = _cmdParams.indices.filter(i => _cmdParams(i) != _cmdTaken(i))
    _cmdTaken = _cmdParams
    val refused = changed.foldLeft(Option.empty[Refusal]) { (first, i) =>
      statusParamKeys.lift(i).fold(first) { k =>
        _params.written(k, _cmdParams(i).toDouble) match
          case Right(next) => _params = next; first
          case Left(why)   => first.orElse(Some(Refusal(s"Command.Parameter[${i + 1}]", why)))
      }
    }
    (paramNotifications(before), refused)

  /** The current value of a `Status` or `Admin` member, or a `Command` latch;
    * `None` for a path that is not one, or an index out of range. Must be called
    * while holding [[lock]]. */
  private def packMlValue(path: String, truths: => Map[String, Boolean]): Option[BehaviorSignal] =
    def int(i: Long)     = Some(RealSignal(i.toFloat))
    def bool(b: Boolean) = Some(BoolSignal(b))
    def at(i: String)(f: Int => Option[Int]) = i.toIntOption.flatMap(f).map(n => RealSignal(n.toFloat))
    path.split('/').toList match
      case "Command" :: "CntrlCmd" :: Nil              => int(_cntrlCmd)
      case "Command" :: "UnitMode" :: Nil              => int(_unitModeReg)
      case "Command" :: "CmdChangeRequest" :: Nil      => bool(false)   // acts once, when written
      case "Command" :: "UnitModeChangeRequest" :: Nil => bool(false)
      case "Command" :: "Parameter" :: i :: "Value" :: Nil =>
        i.toIntOption.flatMap(n => _cmdParams.lift(n - 1)).map(RealSignal(_))
      case "Status" :: "UnitModeCurrent" :: Nil         => int(_mode.number)
      case "Status" :: "UnitModeRequested" :: Nil       => int(_requested.getOrElse(_mode).number)
      case "Status" :: "UnitSupportedModes" :: Nil      => int(UnitMode.supportedModesMask(modes))
      case "Status" :: "UnitModeChangeInProcess" :: Nil => bool(_requested.isDefined)
      case "Status" :: "StateRequested" :: Nil          => int(_stateRequested.fold(0)(OuterStateRegistry.index))
      case "Status" :: "StateChangeInProcess" :: Nil    => bool(OuterStateRegistry.get(stateKey).exists(_.isTransitional))
      case "Status" :: member :: Nil if reservedByMember.contains(member) =>
        bool(truths.getOrElse(reservedByMember(member), false))
      case "Admin" :: "ModeCurrentTime" :: i :: Nil          => at(i)(m => _times.modeCurrent.lift(m - 1))
      case "Admin" :: "ModeCumulativeTime" :: i :: Nil       => at(i)(m => _times.modeCumulative.lift(m - 1))
      case "Admin" :: "StateCurrentTime" :: i :: j :: Nil    => at(i)(m => _times.stateCurrent.lift(m - 1).flatMap(r => j.toIntOption.flatMap(s => r.lift(s - 1))))
      case "Admin" :: "StateCumulativeTime" :: i :: j :: Nil => at(i)(m => _times.stateCumulative.lift(m - 1).flatMap(r => j.toIntOption.flatMap(s => r.lift(s - 1))))
      case "Admin" :: "AccTimeSinceReset" :: Nil             => int(_times.sinceReset)
      // SIGMA F_0004 step 5 — a descriptor's Value is the parameter's retained value.
      case "Status" :: "Parameter" :: i :: "Value" :: Nil   => paramAt(statusParamKeys, i)
      case "Admin"  :: "Parameter" :: i :: "Value" :: Nil   => paramAt(adminParamKeys, i)
      case _ => None

  /** The value of the 1-based slot `i` of `keys`, or `None` out of range. Must be called
    * while holding [[lock]]. */
  private def paramAt(keys: Vector[ParamKey], i: String): Option[BehaviorSignal] =
    i.toIntOption.flatMap(n => keys.lift(n - 1)).flatMap(k => _params.get(k)).map(v => RealSignal(v.toFloat))

  /** Every subscribed PackTag whose value moved since it was last sent. Must be
    * called while holding [[lock]]; the conditions are evaluated at most once. */
  private def packMlNotifications(): Vector[(Tag, BehaviorSignal)] =
    lazy val truths = conditionTruths
    val prefix = scope + PackMlPrefix
    _listeners.keysIterator.filter(_.value.startsWith(prefix)).flatMap { t =>
      packMlValue(t.value.stripPrefix(prefix), truths)
        .filterNot(v => _lastPackMl.get(t).contains(v))
        .map { v => _lastPackMl(t) = v; t -> v }
    }.toVector

  /** The Admin time accumulators, in seconds, under the rules the generated code
    * follows (SIGMA F_0003 16d): a *current* time is zeroed when its mode, or its state
    * within the mode, is entered; a *cumulative* one never is, since PackML's
    * external reset is not modelled; `sinceReset` is zeroed in
    * [[it.grypho.scala.sigma.core.behavior.OuterStateRegistry.resetKey OuterStateRegistry.resetKey]] and counts everywhere else. */
  private final class PackMlTimes:
    private val nm = math.max(1, modes.size)
    private val ns = OuterStateRegistry.all.size
    val modeCurrent      = Array.fill(nm)(0)
    val modeCumulative   = Array.fill(nm)(0)
    val stateCurrent     = Array.fill(nm, ns)(0)
    val stateCumulative  = Array.fill(nm, ns)(0)
    var sinceReset       = 0
    private var prevMode  = -1
    private var prevState = -1

    def tick(m: Int, s: Int, key: String): Unit =
      val (mi, si) = (m - 1, s - 1)
      if mi != prevMode then modeCurrent(mi) = 0
      if mi != prevMode || si != prevState then stateCurrent(mi)(si) = 0
      if key == OuterStateRegistry.resetKey then sinceReset = 0
      modeCurrent(mi) += 1;        modeCumulative(mi) += 1
      stateCurrent(mi)(si) += 1;   stateCumulative(mi)(si) += 1
      if key != OuterStateRegistry.resetKey then sinceReset += 1
      prevMode = mi; prevState = si

  /** Append a timeline entry when the outer state or a sub-status moved (M38.3).
    *
    * Must be called while holding [[lock]]. Records nothing when neither moved,
    * which is the common case at 1 Hz — a timeline is a list of *changes*, and
    * one entry per quiet tick would bury the few that matter. */
  private def recordTransition(before: RuntimeSnapshot, after: RuntimeSnapshot): Unit =
    val stateMoved = before.phaseState != after.phaseState
    val subMoved   = before.activeSubStatuses != after.activeSubStatuses
    if stateMoved || subMoved then
      if _history.size >= RuntimeValueSource.MaxHistory then _history.removeHead()
      _history += TransitionEvent(
        tickIndex = _tickCount,
        elapsedMs = _elapsedMs,
        phase     = _seq.activePhase,
        from      = before.phaseState.toString,
        to        = after.phaseState.toString,
        // The sub-status of the state now in force; `None` for a Flat slot, which
        // is the honest answer rather than a stale value from the previous state.
        subStatus = after.activeSubStatuses.get(after.phaseState.toString.toLowerCase)
      )

  private def toRuntimeSignal(v: BehaviorSignal): SignalValue = SignalValue(v.asDouble)

  /** Collect (tag, value) pairs for listeners affected by a snapshot change.
    * Must be called while holding [[lock]]. */
  private def collectNotifications(
    snap:      RuntimeSnapshot,
    prevEmIds: Set[String]
  ): Vector[(Tag, BehaviorSignal)] =
    val buf      = mutable.ArrayBuffer.empty[(Tag, BehaviorSignal)]
    val stateTag = tag(PhaseStateTag)
    if _listeners.contains(stateTag) then
      buf += stateTag -> RealSignal(snap.phaseState.ordinal.toFloat)
    val newEmIds = snap.activations.map(_.emId).toSet
    for a <- snap.activations do
      val t = tag(emStateTag(a.emId))
      if _listeners.contains(t) then
        buf += t -> RealSignal(if a.activeState.isDefined then 1.0f else 0.0f)
    for emId <- prevEmIds if !newEmIds.contains(emId) do
      val t = tag(emStateTag(emId))
      if _listeners.contains(t) then
        buf += t -> RealSignal(0.0f)
    // SIGMA F_0066 — the unit's state and each EM's state index, as generated code numbers them.
    val unitTag = tag(RuntimeTags.unitState)
    if _listeners.contains(unitTag) then buf += unitTag -> RealSignal(unitStateIndex(snap).toFloat)
    for path <- emStateNames.keys do
      val t = tag(RuntimeTags.emIndex(path))
      if _listeners.contains(t) then buf += t -> RealSignal(emIndexOf(snap, path).toFloat)
    buf.toVector

  /** The outer state as generated code numbers it, PackML's 1-based index (SIGMA F_0066). */
  private def unitStateIndex(snap: RuntimeSnapshot): Int =
    OuterStateRegistry.index(snap.phaseState.toString.toLowerCase)

  /** The index of the state the EM at `path` is in, in its declared order; 0, its first, while
    * none is assigned — what a generated EM's `State` holds (SIGMA F_0066). */
  private def emIndexOf(snap: RuntimeSnapshot, path: String): Int =
    snap.activations.find(_.emId == path).flatMap(_.activeState)
      .map(s => emStateNames.getOrElse(path, Vector.empty).indexOf(s)).filter(_ >= 0).getOrElse(0)

  private def fireListeners(tag: Tag, value: BehaviorSignal): Unit =
    val toNotify = lock.synchronized(_listeners.getOrElse(tag, Vector.empty))
    toNotify.foreach(e => if !e.cancelled then e.listener(value))
