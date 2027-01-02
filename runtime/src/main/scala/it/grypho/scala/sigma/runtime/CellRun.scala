package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*

/** A simulation of every phased unit of one cell, on one clock (SIGMA F_0047; SIGMA DesignNotes §5.50).
  *
  * One [[RuntimeValueSource]] per unit, each under its own scope (`<cell>/<unit>/`, SIGMA F_0046)
  * and commanded on its own, as a real cell's units are. What the units share is decided
  * here, once:
  *
  *  - **the clock** — one ticker steps every unit in the same tick, in unit order, so two
  *    units' timelines line up and a run stays deterministic (SIGMA §5.15). A source's own ticker
  *    is never started;
  *  - **field signals** — a name outside every unit's scope is an instrument tag, written to
  *    every unit and read from the first (they agree): the generated code's cell globals.
  *    A source computes no field signal itself, so nothing else crosses between units.
  *
  * A scoped name goes to the unit whose scope prefixes it, and only there.
  *
  * **Interfaces between controllers of the cell** (SIGMA F_0056) are applied at the tick boundary:
  * after every unit has stepped, each producer's signal is copied to its received name when
  * it differs from the value last copied, so what a producer has at the end of tick N its
  * consumer reads at tick N+1, and a value written to the received name meanwhile survives
  * until the producer's changes — the generated input copy's rule.
  *
  * @param cell     the cell's name, which every unit's scope starts with
  * @param units    each phased unit's id and source, in the cell's order
  * **One step at a time** (SIGMA F_0121): a tick and a write take the run's lock, so a field signal
  * written mid-tick reaches every unit before or after that tick, never between two units'
  * steps. The units share one [[Notifier]], drained once the lock is released, so the listeners
  * — the OPC nodes — see each tag's values in the order they changed and never run under it.
  *
  * @param exchange producer's tag and received name of every interface member within the
  *                 cell ([[it.grypho.scala.sigma.core.behavior.CellExchange]])
  */
final class CellRun private (
    val cell:     String,
    val units:    Vector[(String, RuntimeValueSource)],
    val exchange: Vector[(String, String)],
    notifier:     Notifier
) extends ValueSource:

  /** The run's lock: the ticker, a step and a write. */
  private val lock    = new AnyRef
  /** SIGMA F_0121 — ticks whose sharing or exchange threw, and the last message. */
  private var _loopFailures    = 0
  private var _lastLoopFailure = Option.empty[String]
  private var _ticker = Option.empty[java.util.concurrent.ScheduledExecutorService]
  /** The value each received name was last given by the exchange. */
  private val copied  = scala.collection.mutable.Map.empty[String, SignalValue]

  /** The source of `unit`, if it is a phased unit of this cell. */
  def source(unit: String): Option[RuntimeValueSource] = units.collectFirst { case (`unit`, vs) => vs }

  /** SIGMA F_0066 — the unit computing each output module, by tag: its value is that unit's; SIGMA F_0010 —
    * and each internal module's. */
  private val outputOwner: Map[String, RuntimeValueSource] =
    units.flatMap((_, vs) => vs.computedTags.toVector.map(_ -> vs)).toMap

  /** The source whose scope names `tag`, or that computes output module `tag`; `None` for
    * any other field signal. */
  private def owner(tag: Tag): Option[RuntimeValueSource] =
    units.collectFirst { case (_, vs) if tag.value.startsWith(vs.scope) => vs }.orElse(outputOwner.get(tag.value))

  /** `body` between two ticks, with no write meanwhile (F_0035): what it reads of several units is of one
    * moment of the run. Keep it short, since the clock waits for it. */
  private[sigma] def atBoundary[A](body: => A): A = lock.synchronized(body)

  /** The value as a tick left it, never as one in progress has it so far (F_0035). */
  def read(tag: Tag): Option[SignalValue] = atBoundary {
    owner(tag).orElse(units.headOption.map(_._2)).flatMap(_.read(tag))
  }

  def write(tag: Tag, value: SignalValue): Unit =
    notifier.holding(lock.synchronized {
      owner(tag) match
        case Some(vs) => vs.write(tag, value)
        case None     => units.foreach((_, vs) => vs.write(tag, value))
    })

  /** Write `value` and answer the tick that first reads it, the next one. Taken with the write: a
    * tick that started between the two would have been the one before (F_0035). */
  private[sigma] def inject(tag: Tag, value: SignalValue): Int =
    notifier.holding(atBoundary {
      write(tag, value)
      tickCount + 1
    })

  /** A field signal is subscribed on the first unit only: every unit receives the same
    * writes, so one notification per change is the right number. */
  def subscribe(tag: Tag, listener: SignalValue => Unit): Subscription =
    owner(tag).orElse(units.headOption.map(_._2)) match
      case Some(vs) => vs.subscribe(tag, listener)
      case None     => new Subscription { def cancel(): Unit = () }

  // ── the shared clock (SIGMA §5.15) ──────────────────────────────────────────────────────────────

  /** Step every unit once, in unit order, then apply the interfaces — one tick of the run. */
  def stepOnce(periodMs: Long = 1000L): Unit =
    notifier.holding(lock.synchronized {
      units.foreach((_, vs) => vs.stepOnce(periodMs))
      shareOutputs()
      exchangeAtBoundary()
    })

  /** SIGMA F_0121 — how many scans threw in the run, every unit's and the loop's, and the last message
    * seen. */
  def scanFailures: (Int, Option[String]) =
    val perUnit = units.map((_, vs) => vs.scanFailures)
    val (loop, loopMsg) = lock.synchronized((_loopFailures, _lastLoopFailure))
    (perUnit.map(_._1).sum + loop, loopMsg.orElse(perUnit.flatMap(_._2).lastOption))

  /** SIGMA F_0066 — every output module's value, as its unit computed it, written to the other
    * units, whose conditions may read it: the field it drives is the cell's. */
  private def shareOutputs(): Unit =
    if units.size > 1 then
      outputOwner.foreach { (t, src) =>
        src.read(Tag(t)).foreach(v => units.foreach((_, vs) => if vs ne src then vs.write(Tag(t), v)))
      }

  private def exchangeAtBoundary(): Unit = lock.synchronized {
    exchange.foreach { (tag, received) =>
      read(Tag(tag)).filterNot(v => copied.get(received).contains(v)).foreach { v =>
        copied(received) = v
        write(Tag(received), v)
      }
    }
  }

  /** Start the run's ticker. Idempotent, as [[RuntimeValueSource.startTicking]] is. */
  def startTicking(periodMs: Long = 1000L): Unit = lock.synchronized {
    if _ticker.isEmpty then
      val exec = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r =>
        val t = new TickThread(r)
        t.setDaemon(true)   // never keeps the JVM alive
        t
      }
      // Each unit's step already absorbs and counts its own exceptions; this guards the loop
      // itself, since an escaping exception would silently cancel every further tick. SIGMA F_0121:
      // counted and logged, no longer swallowed.
      exec.scheduleAtFixedRate(
        () => try stepOnce(periodMs) catch case e: Throwable => loopFailed(e),
        periodMs, periodMs, java.util.concurrent.TimeUnit.MILLISECONDS)
      _ticker = Some(exec)
  }

  /** The ticker's thread, which [[stopTicking]] must not wait for when it is the caller. */
  private final class TickThread(r: Runnable) extends Thread(r, s"sigma-sim-tick-$cell"):
    val cellRun: CellRun = CellRun.this

  /** Stop the ticker, waiting for a tick in flight: it steps the units one after another,
    * and stopping between two would leave them a tick apart. A listener called from a tick does not
    * wait (F_0035): every unit has stepped by then, and the tick waited for would be its own. */
  def stopTicking(): Unit =
    val exec = lock.synchronized { val e = _ticker; _ticker = None; e }
    val fromTick = Thread.currentThread match
      case t: TickThread => t.cellRun eq this
      case _             => false
    exec.foreach { e =>
      e.shutdown()
      if !fromTick && !e.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS) then e.shutdownNow()
    }

  def isTicking: Boolean = lock.synchronized(_ticker.isDefined)

  private def loopFailed(e: Throwable): Unit =
    val msg = Option(e.getMessage).fold(e.getClass.getName)(m => s"${e.getClass.getSimpleName}: $m")
    val changed = lock.synchronized {
      _loopFailures += 1
      val c = !_lastLoopFailure.contains(msg)
      _lastLoopFailure = Some(msg)
      c
    }
    if changed then System.err.println(s"[sigma-sim] a tick of cell $cell failed: $msg")

  /** Ticks run so far — the same for every unit, since one clock steps them all. */
  def tickCount: Int = atBoundary(units.headOption.fold(0)(_._2.tickCount))

object CellRun:

  /** What a unit carries into a rebuilt run (M38.4): its snapshot's signals and outer
    * state, and its parameter values. */
  final case class Carried(snapshot: RuntimeSnapshot, params: ParamValues)

  /** A run of every phased unit of `cell` (already flattened), each starting in the phase
    * `phases` gives for it or its first. Refused when `phases` names a unit the cell has
    * no phased unit for, or a phase that unit lacks — a typo must not start a different
    * simulation than the one asked for. */
  /** The run of cell `name` among `cells` (already flattened), carrying `wiring`'s
    * interfaces (SIGMA F_0056): every condition reads a received signal under its received name,
    * through [[it.grypho.scala.sigma.core.behavior.Interfaces.consumerView]] — the rewrite
    * the generators use — and the exchanges within the cell are applied at the tick
    * boundary. */
  def of(
      cells:   Vector[ProcessCell],
      name:    String,
      modes:   Vector[UnitMode],
      wiring:  InterfaceWiring      = InterfaceWiring.none,
      phases:  Map[String, String]  = Map.empty,
      carried: Map[String, Carried] = Map.empty
  ): Either[String, CellRun] =
    Interfaces.consumerView(cells, wiring.interfaces, wiring.ids).find(_.name == name)
      .toRight(s"unknown cell '$name'")
      .flatMap(apply(_, modes, phases, carried, Interfaces.cellExchange(cells, wiring, name).copies))

  def apply(
      cell:     ProcessCell,
      modes:    Vector[UnitMode],
      phases:   Map[String, String]      = Map.empty,
      carried:  Map[String, Carried]     = Map.empty,
      exchange: Vector[(String, String)] = Vector.empty
  ): Either[String, CellRun] =
    val phased   = cell.units.filter(_.phases.phases.nonEmpty)
    // SIGMA F_0121 — one queue for the run's notifications, so its units' are ordered together.
    val notifier = new Notifier
    for
      _ <- phases.keys.find(u => !phased.exists(_.id == u))
             .map(u => s"unit '$u' is not a phased unit of cell '${cell.name}'").toLeft(())
      _ <- Either.cond(phased.nonEmpty, (), s"cell '${cell.name}' has no phased unit to simulate")
      sources <- phased.foldLeft[Either[String, Vector[(String, RuntimeValueSource)]]](Right(Vector.empty)) {
        (acc, unit) => acc.flatMap(built => source(cell, unit, modes, phases.get(unit.id), carried.get(unit.id), notifier)
          .map(vs => built :+ (unit.id -> vs)))
      }
    yield new CellRun(cell.name, sources, exchange, notifier)

  private def source(
      cell: ProcessCell, unit: ProcessUnit, modes: Vector[UnitMode],
      wanted: Option[String], carried: Option[Carried], notifier: Notifier
  ): Either[String, RuntimeValueSource] =
    val all = unit.phases.phases
    // SIGMA F_0096 — each controller's checksum as the generated record holds it, so an ACA serving
    // the simulation finds the configuration it was given; through the port (SIGMA F_0160 step 5a).
    val checksums = (for
      (_, em) <- EquipmentModule.tree(unit.equipmentModules)
      cm      <- em.controlModules.collect { case c: PrimitiveCM if c.cmType == CmType.AC => c }
      a       <- cm.ac.toVector
    yield cm.tag.value -> AcEntryChecksum.current.checksum(cell, unit, cm, a)).toMap
    wanted.fold(all.headOption)(n => all.find(_.name == n))
      .toRight(s"unknown phase '${wanted.getOrElse("")}' in unit '${unit.id}'")
      .map { phase =>
        new RuntimeValueSource(
          phase,
          initial       = carried.fold(RuntimeSnapshot.initial())(c =>
                            RuntimeSnapshot.initial(c.snapshot.signals).copy(phaseState = c.snapshot.phaseState)),
          siblingPhases = all.filterNot(_.name == phase.name),
          conditions    = unit.conditions,
          modes         = modes,
          equipment     = unit.equipmentModules,
          carried       = carried.fold(ParamValues.empty)(_.params),
          phaseOrder    = all.map(_.name),
          scope         = RuntimeTags.unitScope(cell.name, unit.id),
          acChecksums   = checksums,
          notifier      = notifier)
      }
