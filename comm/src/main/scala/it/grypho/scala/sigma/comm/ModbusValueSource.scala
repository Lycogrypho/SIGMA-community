package it.grypho.scala.sigma.comm

import com.ghgande.j2mod.modbus.facade.ModbusTCPMaster
import com.ghgande.j2mod.modbus.procimg.{Register, SimpleRegister}
import it.grypho.scala.sigma.signals.{BoolSignal, IntSignal, ModbusRegister, RealSignal, SignalValue, Subscription, Tag, ValueSource, WordOrder, WriteResult}

import java.util.concurrent.{Executors, ScheduledFuture, TimeUnit}
import scala.collection.mutable
import scala.util.control.NonFatal

/** [[it.grypho.scala.sigma.signals.ValueSource ValueSource]] backed by a Modbus TCP device
  * (OpenPLC, CODESYS, or any Modbus slave).
  *
  * Bridges logical tags to live PLC variables via `tagMapping`.
  * Reads and writes are synchronous (Modbus request-response).  Subscriptions are
  * implemented by background polling at `pollMs` intervals. Each subscription is given
  * the current value on its first poll, as an OPC UA monitored item is, and afterwards
  * only a value that differs from the last one it was given (SIGMA F_0149). A listener that
  * throws is reported and polling goes on: it stops neither its tag nor any other.
  *
  * Float values (`RealSignal`) are stored as two consecutive 16-bit holding registers
  * (IEEE 754) in `wordOrder` (SIGMA F_0093; the interfaces' [[it.grypho.scala.sigma.signals.WordOrder WordOrder]], SIGMA F_0061),
  * and DINTs (`IntSignal`, at a `HoldingDint`) likewise (SIGMA F_0102). Tags absent from
  * the mapping are silently ignored by the single-tag operations: reads return `None`; writes and
  * subscribe are no-ops.
  *
  * The group operations read and write a set in as few requests as Modbus allows: points of one
  * kind at consecutive addresses travel in one request (FC 01, 02, 03 or 16), so a record laid
  * out contiguously is one request each way.
  *
  * Call [[disconnect]] when done to stop polling and release the TCP connection.
  *
  * @param host       Modbus slave hostname or IP address
  * @param port       Modbus TCP port (standard: 502; development/non-root: 5020)
  * @param tagMapping tag → [[it.grypho.scala.sigma.signals.ModbusRegister ModbusRegister]] mapping for this device
  * @param unitId     Modbus unit identifier (default: 1)
  * @param pollMs     Subscription polling interval in milliseconds (default: 500)
  * @param wordOrder  how a float is split over its two registers (default: high word first)
  */
final class ModbusValueSource(
  host:       String,
  port:       Int,
  tagMapping: Map[Tag, ModbusRegister],
  unitId:     Int       = 1,
  pollMs:     Long      = 500L,
  wordOrder:  WordOrder = WordOrder.HighFirst
) extends ValueSource:

  private val master = new ModbusTCPMaster(host, port, false)
  master.connect()

  /** One subscription: its listener and the last value it was given, `None` before its first
    * poll. Each subscription is its own, so one function subscribed twice is two of them.
    * `delivered` is read and written by the poll thread only. `cancelled` is set by `cancel()`
    * and read by the poll before each delivery, since a poll may hold the entry in the list it
    * took before the cancel (SIGMA F_0205). */
  private final class Entry(val listener: SignalValue => Unit):
    var delivered: Option[SignalValue] = None
    @volatile var cancelled: Boolean   = false

  private val lock      = new AnyRef
  private val listeners = mutable.HashMap.empty[Tag, Vector[Entry]]

  private val scheduler: java.util.concurrent.ScheduledExecutorService =
    Executors.newSingleThreadScheduledExecutor { r =>
      val t = new Thread(r, "modbus-poll")
      t.setDaemon(true)
      t
    }

  private val pollTask: ScheduledFuture[?] =
    scheduler.scheduleAtFixedRate(() => pollAll(), pollMs, pollMs, TimeUnit.MILLISECONDS)

  // ── ValueSource ────────────────────────────────────────────────────────────────────────

  def read(tag: Tag): Option[SignalValue] =
    tagMapping.get(tag).flatMap(readRaw)

  def write(tag: Tag, value: SignalValue): Unit =
    tagMapping.get(tag).foreach(writeRaw(_, value))

  def subscribe(tag: Tag, listener: SignalValue => Unit): Subscription =
    val entry = Entry(listener)
    lock.synchronized { listeners(tag) = listeners.getOrElse(tag, Vector.empty) :+ entry }
    new Subscription:
      def cancel(): Unit = lock.synchronized {
        entry.cancelled = true
        listeners.get(tag).foreach { es =>
          val remaining = es.filterNot(_ eq entry)
          if remaining.isEmpty then listeners.remove(tag)
          else listeners(tag) = remaining
        }
      }

  /** The mapped tags among `tags`, one request per run of consecutive points of one kind; a run
    * whose request fails leaves its tags absent. */
  override def readAll(tags: Seq[Tag]): Map[Tag, SignalValue] =
    val points = tags.distinct.flatMap(t => tagMapping.get(t).map(t -> _)).toVector
    ModbusValueSource.runs(points).flatMap(readRun).toMap

  /** The mapped tags among `values`; holding registers one FC 16 request per run of consecutive
    * addresses, coils one FC 05 each. A discrete input or an unmapped tag is
    * [[it.grypho.scala.sigma.signals.WriteResult.Bad WriteResult.Bad]]; a failed request makes its run's tags Bad. */
  override def writeAll(values: Seq[(Tag, SignalValue)]): Map[Tag, WriteResult] =
    val byTag   = values.toMap
    val mapped  = values.toVector.flatMap((t, _) => tagMapping.get(t).map(t -> _))
    val missing = values.collect { case (t, _) if !tagMapping.contains(t) =>
      t -> WriteResult.Bad(s"${t.value} is not mapped to a register") }
    val results = mapped.collect {
      case (t, ModbusRegister.DiscreteInput(_)) => Vector(t -> WriteResult.Bad("a discrete input is read-only"))
      case (t, ModbusRegister.Coil(addr)) =>
        Vector(t -> attempt(master.writeCoil(unitId, addr, byTag(t).asBool)))
    }.flatten ++
      ModbusValueSource.runs(mapped.filter((_, r) => ModbusValueSource.isHolding(r))).flatMap { run =>
        val regs = run.flatMap((t, r) => encode(r, byTag(t))).toArray
        val r    = attempt(master.writeMultipleRegisters(unitId, run.head._2.address, regs))
        run.map((t, _) => t -> r)
      }
    (missing ++ results).toMap

  /** Stops the polling thread and disconnects from the Modbus device. */
  def disconnect(): Unit =
    pollTask.cancel(false)
    scheduler.shutdown()
    master.disconnect()

  // ── Polling ────────────────────────────────────────────────────────────────────────────

  /** One poll: each subscribed tag read once, and each of its subscriptions given the value if
    * it differs from the last one that subscription was given and it is not cancelled.
    *
    * Nothing escapes: `scheduleAtFixedRate` cancels every later run after an exception, so one
    * failing listener would otherwise stop every tag, silently (SIGMA F_0149). */
  private def pollAll(): Unit =
    try
      val subscribed = lock.synchronized(listeners.toVector)
      for
        (tag, entries) <- subscribed
        reg            <- tagMapping.get(tag)
        sv             <- readRaw(reg)
        entry          <- entries
        if !entry.cancelled && !entry.delivered.contains(sv)
      do
        entry.delivered = Some(sv)
        try entry.listener(sv)
        catch case NonFatal(e) => System.err.println(s"[sigma-modbus] a listener of ${tag.value} failed: $e")
    catch case NonFatal(e) => System.err.println(s"[sigma-modbus] a poll failed: $e")

  // ── Raw Modbus operations ─────────────────────────────────────────────────
  // ModbusTCPMaster methods are already synchronized on the master instance.

  private def readRaw(reg: ModbusRegister): Option[SignalValue] =
    readRun(Vector(Tag("") -> reg)).headOption.map(_._2)

  /** One request for `run`, consecutive points of one kind (see [[ModbusValueSource.runs]]). */
  private def readRun(run: Vector[(Tag, ModbusRegister)]): Vector[(Tag, SignalValue)] =
    val start = run.head._2.address
    val n     = run.size
    try run.head._2 match
      // j2mod answers null for "no data"; Option(...) absorbs it at the call (SIGMA F_0021).
      case ModbusRegister.Coil(_) =>
        Option(master.readCoils(unitId, start, n)).toVector
          .flatMap(bv => run.zipWithIndex.map { case ((t, _), i) => t -> BoolSignal(bv.getBit(i)) })
      case ModbusRegister.DiscreteInput(_) =>
        Option(master.readInputDiscretes(unitId, start, n)).toVector
          .flatMap(bv => run.zipWithIndex.map { case ((t, _), i) => t -> BoolSignal(bv.getBit(i)) })
      case ModbusRegister.HoldingRegister(_) | ModbusRegister.HoldingDint(_) =>
        Option(master.readMultipleRegisters(unitId, start, 2 * n)).filter(_.length >= 2 * n).toVector
          .flatMap(r => run.zipWithIndex.map { case ((t, reg), i) => t -> decode(reg, r, 2 * i) })
    catch case NonFatal(_) => Vector.empty

  private def writeRaw(reg: ModbusRegister, sv: SignalValue): Unit =
    try reg match
      case ModbusRegister.Coil(addr)            => master.writeCoil(unitId, addr, sv.asBool)
      case ModbusRegister.DiscreteInput(_)      => ()  // read-only, ignore
      case ModbusRegister.HoldingRegister(addr) => master.writeMultipleRegisters(unitId, addr, encode(reg, sv))
      case ModbusRegister.HoldingDint(addr)     => master.writeMultipleRegisters(unitId, addr, encode(reg, sv))
    catch case NonFatal(_) => ()

  private def attempt(op: => Any): WriteResult =
    try { op; WriteResult.Good }
    catch case NonFatal(e) => WriteResult.Bad(Option(e.getMessage).getOrElse(e.getClass.getSimpleName))

  // ── A REAL or a DINT ↔ two 16-bit Modbus registers, in `wordOrder` ─────────────

  /** `sv` as the two registers of holding point `reg`: an IEEE 754 float, or a DINT (SIGMA F_0102). */
  private def encode(reg: ModbusRegister, sv: SignalValue): Array[Register] =
    val bits = reg match
      case _: ModbusRegister.HoldingDint => sv.asInt
      case _                            => java.lang.Float.floatToIntBits(sv.asFloat)
    val (hi, lo) = (new SimpleRegister((bits >>> 16) & 0xFFFF), new SimpleRegister(bits & 0xFFFF))
    wordOrder match
      case WordOrder.HighFirst => Array[Register](hi, lo)
      case WordOrder.LowFirst  => Array[Register](lo, hi)

  /** The value of holding point `reg`, whose two registers start at `regs(at)`. */
  private def decode(reg: ModbusRegister, regs: Array[Register], at: Int): SignalValue =
    val (first, second) = (regs(at).getValue & 0xFFFF, regs(at + 1).getValue & 0xFFFF)
    val bits = wordOrder match
      case WordOrder.HighFirst => (first << 16) | second
      case WordOrder.LowFirst  => (second << 16) | first
    reg match
      case _: ModbusRegister.HoldingDint => IntSignal(bits)
      case _                            => RealSignal(java.lang.Float.intBitsToFloat(bits))

object ModbusValueSource:

  /** A point of two holding registers, a REAL or a DINT. */
  private[comm] def isHolding(r: ModbusRegister): Boolean = r match
    case _: ModbusRegister.HoldingRegister | _: ModbusRegister.HoldingDint => true
    case _                                                                 => false

  /** Bits per FC 01/02 request and 32-bit points per FC 03/16 request (125 registers, 123 for a
    * write). */
  private val MaxBits   = 2000
  private val MaxFloats = 61

  /** `points` grouped into runs one request can carry: one kind, each address the previous one's
    * plus its width (1 for a bit, 2 for a REAL or a DINT), within the protocol's count limit. REALs
    * and DINTs are one kind: both are holding registers, so a record mixing them is one request. */
  private[comm] def runs(points: Vector[(Tag, ModbusRegister)]): Vector[Vector[(Tag, ModbusRegister)]] =
    def kind(r: ModbusRegister): Int = r match
      case _: ModbusRegister.Coil          => 0
      case _: ModbusRegister.DiscreteInput => 1
      case _                               => 2   // HoldingRegister, HoldingDint
    points.groupBy(p => kind(p._2)).toVector.sortBy(_._1).flatMap { (k, ps) =>
      val (width, max) = if k == 2 then (2, MaxFloats) else (1, MaxBits)
      ps.sortBy(_._2.address).foldLeft(Vector.empty[Vector[(Tag, ModbusRegister)]]) {
        (acc, p) => acc.lastOption match
          case Some(run) if run.last._2.address + width == p._2.address && run.size < max =>
            acc.init :+ (run :+ p)
          case _ => acc :+ Vector(p)
      }
    }
