package it.grypho.scala.sigma.opc

import org.eclipse.milo.opcua.stack.core.AttributeId
import org.eclipse.milo.opcua.stack.core.types.builtin.{DataValue, NodeId, StatusCode, Variant}
import org.eclipse.milo.opcua.stack.core.types.structured.WriteValue
import scala.jdk.CollectionConverters.*
import it.grypho.scala.sigma.core.behavior.{BoolSignal, IntSignal, RealSignal, SignalValue, TextSignal}

/** A runtime signal as a node's value and back — one conversion for every namespace this server
  * serves (SIGMA F_0066). */
private[opc] object OpcValues:

  /** A signal as the node's declared type. The simulation's value source carries Bool, Real and
    * text (a DINT, SIGMA F_0102, only from a client); a node is typed as what it mirrors (M42.17, SIGMA F_0066), so an Int32 node must hold an
    * `Integer`, or a client reads a Float from a node whose DataType attribute promised
    * otherwise. */
  def toDataValue(sv: SignalValue, dataType: NodeId): DataValue =
    val v: AnyRef = sv match
      case BoolSignal(b) if dataType == StdNodeIds.Int32   => java.lang.Integer.valueOf(if b then 1 else 0)
      case BoolSignal(b) if dataType == StdNodeIds.Float   => java.lang.Float.valueOf(if b then 1.0f else 0.0f)
      case BoolSignal(b)                                   => java.lang.Boolean.valueOf(b)
      case RealSignal(f) if dataType == StdNodeIds.Int32   => java.lang.Integer.valueOf(math.round(f))
      case RealSignal(f) if dataType == StdNodeIds.Boolean => java.lang.Boolean.valueOf(f != 0.0f)
      case RealSignal(f)                                   => java.lang.Float.valueOf(f)
      // SIGMA F_0102 — a DINT, on whichever numeric or Boolean node it is written to.
      case IntSignal(i) if dataType == StdNodeIds.Float    => java.lang.Float.valueOf(i.toFloat)
      case IntSignal(i) if dataType == StdNodeIds.Boolean  => java.lang.Boolean.valueOf(i != 0)
      case IntSignal(i)                                    => java.lang.Integer.valueOf(i)
      // SIGMA F_0014 — a Str parameter's text, on the String node it is declared as.
      case TextSignal(s)                                   => s
    new DataValue(new Variant(v))

  /** The writes a namespace hands to its value source: the `Value` attribute's, and only those
    * the address space answered Good (SIGMA F_0112). A write it refused — a mistyped value, a
    * read-only node — must not reach the run either, or the client and the simulation
    * disagree, as a real controller never would. */
  def accepted(writeValues: java.util.List[WriteValue], statuses: java.util.List[StatusCode]): Vector[WriteValue] =
    writeValues.asScala.iterator.zip(statuses.asScala.iterator).collect {
      case (wv, status) if status.isGood && wv.getAttributeId == AttributeId.Value.uid() => wv
    }.toVector

  def fromDataValue(dv: DataValue): Option[SignalValue] =
    Option(dv.getValue).flatMap(v => Option(v.getValue)) match
      case Some(b: java.lang.Boolean) => Some(BoolSignal(b.booleanValue()))
      case Some(f: java.lang.Float)   => Some(RealSignal(f.floatValue()))
      // SIGMA F_0097 — an Int32 written stays an integer: a DINT counter or code past 2^24 would not
      // survive a Float (SIGMA F_0102), and every reader of a written value takes an IntSignal.
      case Some(i: java.lang.Integer) => Some(IntSignal(i.intValue()))
      case Some(n: java.lang.Number)  => Some(RealSignal(n.floatValue()))
      case Some(s: String)            => Some(TextSignal(s))                // Str parameters (SIGMA F_0014)
      case _                          => None
