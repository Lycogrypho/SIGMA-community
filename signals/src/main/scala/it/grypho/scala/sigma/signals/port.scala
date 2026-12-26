package it.grypho.scala.sigma.signals

import scala.util.control.NonFatal

/** Instrument tag identifying a field signal, e.g. `LT-01-03-01`. Opaque so it
  * cannot be silently swapped with a plain description string. */
opaque type Tag = String
object Tag:
  def apply(s: String): Tag = s
  extension (t: Tag) def value: String = t

/** A process-variable value at a given instant. */
sealed trait SignalValue
final case class BoolSignal(value: Boolean) extends SignalValue
final case class RealSignal(value: Float)   extends SignalValue
/** A signed 32-bit integer, a PLC's DINT (SIGMA F_0102): a checksum, a heartbeat, a counter or a code,
  * which a [[RealSignal]] holds exactly only up to 2^24. */
final case class IntSignal(value: Int)      extends SignalValue
/** A `Str` parameter's value (SIGMA F_0014): the one text a source carries. No field signal is text. */
final case class TextSignal(value: String)  extends SignalValue

/** A value as each numeric reading takes it (SIGMA F_0191), the one definition: a bool is 0 or 1, a
  * number is true when it is not zero, a REAL rounds to the nearest integer, and a text, which
  * no logic and no wire reads (SIGMA F_0014), is false and 0. In the companion, so no import is needed. */
object SignalValue:
  extension (v: SignalValue)
    def asBool: Boolean = v match
      case BoolSignal(b) => b
      case RealSignal(f) => f != 0.0f
      case IntSignal(i)  => i != 0
      case TextSignal(_) => false

    def asFloat: Float = v match
      case BoolSignal(b) => if b then 1.0f else 0.0f
      case RealSignal(f) => f
      case IntSignal(i)  => i.toFloat
      case TextSignal(_) => 0.0f

    def asDouble: Double = v match
      case BoolSignal(b) => if b then 1.0 else 0.0
      case RealSignal(f) => f.toDouble
      case IntSignal(i)  => i.toDouble
      case TextSignal(_) => 0.0

    def asInt: Int = v match
      case BoolSignal(b) => if b then 1 else 0
      case RealSignal(f) => math.round(f)
      case IntSignal(i)  => i
      case TextSignal(_) => 0

/** Handle returned by [[ValueSource.subscribe]]; call [[cancel]] to deregister. */
trait Subscription:
  def cancel(): Unit

/** What the write of one tag of a group came to (SIGMA F_0093): the ACA writes `aca.cycle` only once
  * every target of the group is [[WriteResult.Good]]. */
enum WriteResult:
  case Good
  case Bad(reason: String)

/** Port through which a reader or writer of live process values reaches them (SIGMA F_0093).
  *
  * Implementations: `MapValueSource` (opc) in memory, `RuntimeValueSource` (runtime) over the
  * simulation, and `comm`'s clients over OPC UA and Modbus TCP.
  *
  * `read` returns [[None]] for tags not yet written or not known to this source.
  */
trait ValueSource:
  def read(tag: Tag): Option[SignalValue]
  def write(tag: Tag, value: SignalValue): Unit
  def subscribe(tag: Tag, listener: SignalValue => Unit): Subscription

  /** The values of `tags` this source has, read as one set. One [[read]] per tag here; a client
    * overrides it with one request per set. */
  def readAll(tags: Seq[Tag]): Map[Tag, SignalValue] =
    tags.iterator.flatMap(t => read(t).map(t -> _)).toMap

  /** Writes `values` as one set and answers per tag. One [[write]] per tag here, a failure caught
    * as [[WriteResult.Bad]]; a client overrides it with one request per set. */
  def writeAll(values: Seq[(Tag, SignalValue)]): Map[Tag, WriteResult] =
    values.iterator.map { (t, v) =>
      t -> (try { write(t, v); WriteResult.Good }
            catch case NonFatal(e) => WriteResult.Bad(Option(e.getMessage).getOrElse(e.getClass.getSimpleName)))
    }.toMap

/** How a 32-bit REAL or DINT is split over two 16-bit Modbus registers (SIGMA F_0061): the high
  * word first or the low word first. No backend swaps them by itself, so it is generated, and a
  * Modbus client reads it with the register (SIGMA F_0093). */
enum WordOrder:
  case HighFirst, LowFirst

/** Identifies a register in a Modbus device's address space.
  *
  * Modbus function-code groups:
  *   - [[ModbusRegister.Coil Coil]]                   — FC 01 (read) / 05 (write single) / 15 (write multiple); BOOL, read/write
  *   - [[ModbusRegister.DiscreteInput DiscreteInput]]  — FC 02 (read only); BOOL, read-only field input
  *   - [[ModbusRegister.HoldingRegister HoldingRegister]] — FC 03 (read) / 16 (write); a 32-bit IEEE 754 float
  *     stored as two consecutive 16-bit registers, in the client's [[WordOrder]], read/write
  *   - [[ModbusRegister.HoldingDint HoldingDint]] — FC 03 / 16 as well; a signed 32-bit DINT in two
  *     consecutive registers, in the client's [[WordOrder]], read/write (SIGMA F_0102)
  *
  * A pair of holding registers does not say what it holds, so the mapping does: the two holding
  * kinds differ only in how their 32 bits are read.
  */
sealed trait ModbusRegister:
  def address: Int

object ModbusRegister:
  case class Coil(address: Int)            extends ModbusRegister
  case class DiscreteInput(address: Int)   extends ModbusRegister
  case class HoldingRegister(address: Int) extends ModbusRegister
  case class HoldingDint(address: Int)     extends ModbusRegister

  /** Each register kind's name in an address, frozen: renaming a case must not change the text,
    * so it is never derived from the case's name (SIGMA F_0108). */
  private val Names: Vector[(String, Int => ModbusRegister)] = Vector(
    "Coil" -> (Coil(_)), "DiscreteInput" -> (DiscreteInput(_)),
    "HoldingRegister" -> (HoldingRegister(_)), "HoldingDint" -> (HoldingDint(_)))

  private def name(r: ModbusRegister): String = r match
    case _: Coil            => "Coil"
    case _: DiscreteInput   => "DiscreteInput"
    case _: HoldingRegister => "HoldingRegister"
    case _: HoldingDint     => "HoldingDint"

  private val Digits = "[0-9]+".r

  /** `r` as AIACE's `CM_AC` contract spells a Modbus address (contract 2.1, *Addresses*;
    * SIGMA F_0108): `<register>:<address>`, the address zero-based as on the wire (`HoldingDint:102`).
    * The one renderer; [[parse]] is the one parser. A REAL or DINT's second register is implied. */
  def render(r: ModbusRegister): String = s"${name(r)}:${r.address}"

  /** The highest address `r`'s kind can start at: a holding kind's value takes two registers, so
    * its second must still be in the 16-bit address space (SIGMA F_0124). */
  private def lastAddress(r: ModbusRegister): Int = r match
    case _: HoldingRegister | _: HoldingDint => 0xFFFE
    case _: Coil | _: DiscreteInput          => 0xFFFF

  /** A Modbus address's text as its register; a refusal names the text. An unknown register, a
    * negative, signed or non-decimal address, one above 65535, or a holding kind's above 65534
    * is refused. */
  def parse(text: String): Either[String, ModbusRegister] =
    def refuse(why: String) = Left(s"'$text' is not a Modbus address: $why")
    text.split(":", -1) match
      case Array(reg, addr) =>
        Names.collectFirst { case (`reg`, make) => make } match
          case None => refuse(s"'$reg' is none of ${Names.map(_._1).mkString(", ")}")
          case Some(make) => addr match
            case Digits() => addr.toIntOption.filter(_ <= 0xFFFF).map(make) match
              case None => refuse("its address is above 65535")
              case Some(r) if r.address > lastAddress(r) =>
                refuse(s"a $reg takes two registers, so its address is at most ${lastAddress(r)}")
              case Some(r) => Right(r)
            case _ => refuse("its address is not a whole number from 0")
      case _ => refuse("it is not <register>:<address>")
