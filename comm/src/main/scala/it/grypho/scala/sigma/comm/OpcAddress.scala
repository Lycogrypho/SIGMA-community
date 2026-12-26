package it.grypho.scala.sigma.comm

import org.eclipse.milo.opcua.stack.core.types.builtin.{ByteString, NodeId}
import org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.{UInteger, Unsigned}

import java.util.{Base64, UUID}
import scala.util.Try

/** An OPC UA address as AIACE's `CM_AC` contract spells it (contract 2.1, *Addresses*; SIGMA F_0108):
  * a `NodeId`'s standard text **without its namespace index**, `s=<identifier>`, `i=<number>`,
  * `g=<guid>` or `b=<base64>`. The index belongs to the PLC entry, whose `namespace` URI is
  * resolved at connection, so a server may order its namespace table as it likes and an address
  * is never global.
  *
  * The one renderer and the one parser: SIGMA's ACA file writes with [[render]], AIACE's link
  * reads with [[parse]]. After `s=` the rest of the text is the identifier verbatim, with no
  * escaping (SIGMA's ids hold `/`, `.` and `"`). `ns=` and `nsu=` are refused, so an address has
  * one spelling. Modbus addresses are `ModbusRegister`'s, in `sigma-signals`. */
object OpcAddress:

  private val Digits = "[0-9]+".r

  /** `id`'s text without its namespace index. */
  def render(id: NodeId): String = id.getIdentifier match
    case s: String     => s"s=$s"
    case n: UInteger   => s"i=$n"
    case g: UUID       => s"g=$g"
    case b: ByteString => s"b=${Base64.getEncoder.encodeToString(Option(b.bytes()).getOrElse(Array.emptyByteArray))}"
    case other         => s"s=$other"

  /** `text` as a `NodeId` in namespace `index`, the one the PLC entry's URI resolved to; a
    * refusal names the text. */
  def parse(text: String, index: Int): Either[String, NodeId] =
    def refuse(why: String) = Left(s"'$text' is not an OPC UA address: $why")
    if index < 0 || index > 0xFFFF then refuse(s"namespace index $index is not one (its URI is not on the server?)")
    else if text.startsWith("ns=") || text.startsWith("nsu=") then
      refuse("it names its namespace, which is the PLC entry's (s=, i=, g= or b= only)")
    else
      val (kind, rest) = (text.take(2), text.drop(2))
      if rest.isEmpty && Set("s=", "i=", "g=", "b=")(kind) then refuse("its identifier is empty")
      else kind match
        case "s=" => Right(new NodeId(index, rest))
        case "i=" =>
          rest match
            case Digits() => rest.toLongOption.filter(_ <= 0xFFFFFFFFL)
                .fold(refuse("its number is above 4294967295"))(n => Right(new NodeId(index, Unsigned.uint(n))))
            case _ => refuse("its number is not a whole number")
        case "g=" => Try(UUID.fromString(rest)).toOption.filter(_.toString.equalsIgnoreCase(rest))
            .fold(refuse("its GUID is malformed"))(g => Right(new NodeId(index, g)))
        case "b=" => Try(Base64.getDecoder.decode(rest)).toOption
            .fold(refuse("its opaque identifier is not Base64"))(b => Right(new NodeId(index, ByteString.of(b))))
        case _ => refuse("it starts with none of s=, i=, g=, b=")

  /** `text` in the namespace `uri` names on `client`'s server: the index resolved at connection. */
  def parse(text: String, uri: String, client: OpcClient): Either[String, NodeId] =
    val index = client.namespaceIndex(uri)
    if index < 0 then Left(s"'$text': the server has no namespace '$uri'") else parse(text, index)
