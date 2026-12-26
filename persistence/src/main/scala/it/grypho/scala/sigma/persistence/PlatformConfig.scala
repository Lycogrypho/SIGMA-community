package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.signals.OpcUaSecurityNames

/** Target platform for code generation (M3).
  *
  * All sub-configs are optional so a project can be authored and validated
  * before every platform detail is known.  The persistence layer stores
  * whatever is provided; generators consume only the sub-configs they need.
  */
final case class PlatformConfig(
    plc:   Option[PlcConfig]   = None,
    scada: Option[ScadaConfig] = None,
    opc:   Option[OpcConfig]   = None
)

/** PLC target for IEC 61131-3 / vendor-specific code generation.
  *
  * @param brand   vendor identifier, e.g. `"Siemens TIA"`, `"Rockwell Studio 5000"`
  * @param address network address of the PLC (IP or hostname), used by the
  *                deployment tooling and the minimal OPC layer (M4)
  */
final case class PlcConfig(brand: String, address: String)

/** A PLC of the plant (SIGMA F_0048; SIGMA DesignNotes §5.51). Cells and units name the controller they
  * run on; one that names none runs on its cell's implicit controller, named after the cell.
  *
  * @param plc  this controller's platform and address; `None` follows the project's
  *             `platform.plc`, then `generate --platform`
  * @param id   three to five identifier-safe characters naming its interface blocks and the
  *             signals it sends (SIGMA F_0056); required only of an interface's ends
  * @param conn what the generated exchange needs to reach it (SIGMA F_0056)
  */
final case class Controller(
    name: String,
    plc:  Option[PlcConfig] = None,
    id:   Option[String]    = None,
    conn: Connection        = Connection()
)

/** What the generated exchange needs to reach a controller (SIGMA F_0056; SIGMA DesignNotes §5.52).
  * Everything a communication path needs belongs to the PLC, so the generator resolves a
  * connection with no placeholder — but each mechanism brings its own fields when it is
  * generated: PUT/GET's (SIGMA F_0056), then Modbus TCP's and OPC UA's (SIGMA F_0061). The address is
  * [[PlcConfig.address]], never repeated here.
  *
  * @param rack              the CPU's rack, stated for the S7 connection a consumer configures
  * @param slot              the CPU's slot, likewise
  * @param connectionIds     the connection id this controller reaches each partner through —
  *                          an S7 connection, or a Siemens `TCON` for Modbus — keyed by the
  *                          partner's name
  * @param putGetLimitBytes  the most one `GET` carries; `None` takes the generator's
  *                          conservative default
  * @param interfaceDbBase   the first DB number this controller's interface blocks take
  * @param modbusPort        the TCP port it serves Modbus on; `None` is 502
  * @param modbusUnitId      the unit id it answers to as a Modbus slave; `None` is 1
  * @param registerBase      the first holding register of the blocks it serves; `None` is 0
  * @param opcUaEndpoint     its OPC UA server's endpoint; `None` is `opc.tcp://<address>:4840`
  * @param opcUaNamespaceUri the namespace its OPC UA server publishes variables in, resolved
  *                          to an index at runtime; `None` is the brand's, where known
  * @param opcUaDevice       the CODESYS device name in its OPC UA node ids
  * @param opcUaSecurityPolicy the OPC UA security policy a client of its server asks for, one of
  *                          `OpcUaSecurityNames.Policies`; `None` is [[Connection.DefaultPolicy]]
  *                          (SIGMA F_0109)
  * @param opcUaSecurityMode the message security mode, one of `OpcUaSecurityNames.Modes`; `None`
  *                          is `SignAndEncrypt`, or `None` under policy `None`
  * @param opcUaIdentity     who that client says it is; `None` is a certificate, or anonymous
  *                          under policy `None`
  * @param opcUaUser         the user name of identity [[OpcUaIdentity.User]]: not a secret, the
  *                          password stays in the client's keystore
  */
final case class Connection(
    rack:              Option[Int]      = None,
    slot:              Option[Int]      = None,
    connectionIds:     Map[String, Int] = Map.empty,
    putGetLimitBytes:  Option[Int]      = None,
    interfaceDbBase:   Option[Int]      = None,
    modbusPort:        Option[Int]      = None,
    modbusUnitId:      Option[Int]      = None,
    registerBase:      Option[Int]      = None,
    opcUaEndpoint:     Option[String]   = None,
    opcUaNamespaceUri: Option[String]   = None,
    opcUaDevice:       Option[String]   = None,
    opcUaSecurityPolicy: Option[String]        = None,
    opcUaSecurityMode:   Option[String]        = None,
    opcUaIdentity:       Option[OpcUaIdentity] = None,
    opcUaUser:           Option[String]        = None
):
  /** The policy a client asks for, the default filled in. */
  def securityPolicy: String = opcUaSecurityPolicy.getOrElse(Connection.DefaultPolicy)

  private def unsecured = securityPolicy == OpcUaSecurityNames.NoSecurity

  /** The mode, the default filled in: none without a policy, else signed and encrypted. */
  def securityMode: String =
    opcUaSecurityMode.getOrElse(if unsecured then OpcUaSecurityNames.NoSecurity else "SignAndEncrypt")

  /** The identity, the default filled in: anonymous without a policy, else a certificate. */
  def identity: OpcUaIdentity =
    opcUaIdentity.getOrElse(if unsecured then OpcUaIdentity.Anonymous else OpcUaIdentity.Certificate)

  /** What is wrong with the OPC UA security fields (SIGMA F_0109): the ACA's file and the client both
    * refuse it otherwise. */
  def securityProblems: Vector[String] =
    def known(what: String, v: Option[String], among: Vector[String]) =
      v.filterNot(among.contains).map(x => s"OPC UA security $what '$x' is none of ${among.mkString(", ")}")
    val policy = known("policy", opcUaSecurityPolicy, OpcUaSecurityNames.Policies)
    val mode   = known("mode", opcUaSecurityMode, OpcUaSecurityNames.Modes)
    val pairing = Option.when(policy.isEmpty && mode.isEmpty &&
        unsecured != (securityMode == OpcUaSecurityNames.NoSecurity))(
      s"OPC UA security mode $securityMode goes with policy None and only with it, not with $securityPolicy")
    val identityNeedsChannel = Option.when(policy.isEmpty && unsecured && identity != OpcUaIdentity.Anonymous)(
      s"an OPC UA ${identity.wire} identity is sent only over a secured policy, not None")
    val user = (identity, opcUaUser.map(_.trim)) match
      case (OpcUaIdentity.User, None | Some("")) => Some("OPC UA identity user names no user")
      case (OpcUaIdentity.User, _)               => None
      case (_, Some(u)) if u.nonEmpty            => Some(s"OPC UA user '$u' is set, but the identity is ${identity.wire}")
      case _                                     => None
    (policy ++ mode ++ pairing ++ identityNeedsChannel ++ user).toVector

object Connection:
  /** The policy a controller's OPC UA server is reached with when its connection data names
    * none: a secured one, as a certificate identity needs (SIGMA F_0109). */
  val DefaultPolicy: String = "Basic256Sha256"

/** Who a client of a controller's OPC UA server says it is (SIGMA F_0109): nobody, a user whose
  * password the client keeps, or the client's certificate. */
enum OpcUaIdentity(val wire: String):
  case Anonymous   extends OpcUaIdentity("anonymous")
  case User        extends OpcUaIdentity("user")
  case Certificate extends OpcUaIdentity("certificate")

object OpcUaIdentity:
  /** The identity spelt `w` on the wire, or the refusal every reader of a project gives
    * (SIGMA F_0191): the JSON and XML codecs throw it, the HMI returns it. */
  def parse(w: String): Either[String, OpcUaIdentity] =
    values.find(_.wire == w).toRight(s"unknown OPC UA identity '$w': one of ${values.map(_.wire).mkString(", ")}")

/** SCADA target for tag, alarm and page generation.
  *
  * @param brand vendor identifier, e.g. `"Ignition"`, `"WinCC"`
  */
final case class ScadaConfig(brand: String)

/** OPC server target for tag-list export.
  *
  * @param brand vendor identifier, e.g. `"Kepware"`, `"Eclipse Milo"`
  */
final case class OpcConfig(brand: String)
