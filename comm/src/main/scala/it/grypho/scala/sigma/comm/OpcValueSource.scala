package it.grypho.scala.sigma.comm

import it.grypho.scala.sigma.signals.{BoolSignal, IntSignal, RealSignal, SignalValue, Subscription, Tag, TextSignal, ValueSource, WriteResult}
import org.eclipse.milo.opcua.stack.core.types.builtin.{DataValue, NodeId}

import java.lang.{Boolean => JBool, Byte => JByte, Float => JFloat, Integer => JInt, Short => JShort}

/** [[it.grypho.scala.sigma.signals.ValueSource ValueSource]] backed by a controller's OPC UA
  * server — a soft PLC (OpenPLC, CODESYS) or a hardware one (SIGMA F_0093: `SoftPlcValueSource` until
  * it moved here).
  *
  * Bridges logical tags to live PLC variables through an already-connected [[OpcClient]], using a
  * caller-supplied `tagMapping` from logical tag to `NodeId` in the server's address space.
  *
  * Tags absent from the mapping are silently ignored by the single-tag operations: reads return
  * `None`; writes are no-ops; subscribe returns a handle whose `cancel` is a no-op. The group
  * operations read and write a whole set in one request and say per tag what became of it.
  *
  * @param client     connected [[OpcClient]] pointing at the controller's OPC UA server
  * @param tagMapping tag → OPC UA NodeId mapping for this controller
  */
final class OpcValueSource(
  client:     OpcClient,
  tagMapping: Map[Tag, NodeId]
) extends ValueSource:

  import OpcValueSource.{toSignal, toVariant}

  def read(tag: Tag): Option[SignalValue] =
    tagMapping.get(tag).flatMap(nodeId => toSignal(client.readValue(nodeId)))

  def write(tag: Tag, value: SignalValue): Unit =
    tagMapping.get(tag).foreach(nodeId => client.writeValue(nodeId, toVariant(value)))

  def subscribe(tag: Tag, listener: SignalValue => Unit): Subscription =
    tagMapping.get(tag) match
      case None         => new Subscription { def cancel(): Unit = () }
      case Some(nodeId) => client.subscribe(nodeId, dv => toSignal(dv).foreach(listener))

  /** The mapped tags among `tags`, read in one request; a node whose status is bad is absent. */
  override def readAll(tags: Seq[Tag]): Map[Tag, SignalValue] =
    val mapped = tags.distinct.flatMap(t => tagMapping.get(t).map(t -> _)).toVector
    mapped.map(_._1).zip(client.readValues(mapped.map(_._2)))
      .flatMap((t, dv) => Option.when(dv.getStatusCode.isGood)(dv).flatMap(toSignal).map(t -> _))
      .toMap

  /** The mapped tags among `values`, written in one request; an unmapped tag is
    * [[it.grypho.scala.sigma.signals.WriteResult.Bad WriteResult.Bad]] without reaching the server. */
  override def writeAll(values: Seq[(Tag, SignalValue)]): Map[Tag, WriteResult] =
    val (mapped, unmapped) = values.toVector.partition((t, _) => tagMapping.contains(t))
    val sent = mapped.flatMap((t, v) => tagMapping.get(t).map(id => (t, id, toVariant(v))))
    val statuses = client.writeValues(sent.map((_, id, v) => id -> v))
    sent.map(_._1).zip(statuses).map { (t, s) =>
      t -> (if s.isGood then WriteResult.Good else WriteResult.Bad(s.toString))
    }.toMap ++ unmapped.map((t, _) => t -> WriteResult.Bad(s"${t.value} is not mapped to a node"))

  // ── Conversions ─────────────────────────────────────────────────────────────────────────

object OpcValueSource:

  /** A node's value as a signal: a Boolean, a Float, a signed integer of 32 bits or fewer as an
    * [[it.grypho.scala.sigma.signals.IntSignal IntSignal]] (SIGMA F_0102), a String; anything else
    * absent. */
  private[comm] def toSignal(dv: DataValue): Option[SignalValue] =
    Option(dv.getValue).flatMap(v => Option(v.getValue)) match
      case Some(b: JBool)  => Some(BoolSignal(b.booleanValue()))
      case Some(f: JFloat) => Some(RealSignal(f.floatValue()))
      case Some(i: JInt)   => Some(IntSignal(i.intValue()))   // a DINT (SIGMA F_0102)
      case Some(i: JShort) => Some(IntSignal(i.intValue()))
      case Some(i: JByte)  => Some(IntSignal(i.intValue()))
      case Some(s: String) => Some(TextSignal(s))   // a Str parameter (SIGMA F_0014)
      case _               => None

  /** A signal as the value written to a node: an IntSignal is an Int32. */
  private[comm] def toVariant(sv: SignalValue): AnyRef = sv match
    case BoolSignal(v) => JBool.valueOf(v)
    case RealSignal(v) => JFloat.valueOf(v)
    case IntSignal(v)  => JInt.valueOf(v)
    case TextSignal(v) => v
