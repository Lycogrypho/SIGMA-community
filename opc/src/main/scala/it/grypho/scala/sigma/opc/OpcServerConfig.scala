package it.grypho.scala.sigma.opc

/** Configuration for [[OpcServer]].
  *
  * @param host       bind address; `"127.0.0.1"` (default) accepts connections from this
  *                   machine only. Without [[security]] the endpoint is anonymous and unencrypted, so a wider bind
  *                   — a wildcard such as `"0.0.0.0"`, or one interface's address — lets anyone
  *                   who can reach it read and write what the server serves (SIGMA F_0078). It
  *                   defaulted to `"0.0.0.0"` until then.
  * @param port       TCP port; `4840` is the IANA-assigned OPC UA default. **`0` asks the OS
  *                   for a free port**, resolved per [[OpcServer]] instance — read the result
  *                   from [[OpcServer.boundPort]] or [[OpcServer.endpointUrl]]. Because the
  *                   port is resolved per instance rather than per config, one shared `port = 0`
  *                   config hands every server it constructs a distinct port.
  * @param serverName path segment of the endpoint URL, e.g. `"sigma"` → `opc.tcp://…/sigma`
  * @param security   opt-in secured endpoints, the server's certificate and the identities it
  *                   accepts (SIGMA F_0094); `None`, the default, is the anonymous endpoint above
  */
final case class OpcServerConfig(
  host: String = OpcServerConfig.Loopback,
  port: Int = 4840,
  serverName: String = "sigma",
  security: Option[ServerSecurity] = None
):

  /** Where a client on this machine reaches the server: the bind address, or loopback when
    * that is a wildcard, which has no address of its own to connect to. */
  def connectHost: String =
    if OpcServerConfig.isWildcard(host) then OpcServerConfig.Loopback else host

  /** The host names the server's endpoints advertise. A client follows the endpoint it is
    * handed, so a wildcard bind advertises loopback for this machine and the machine's name
    * for the others; a bind to one address advertises that address. */
  def advertisedHosts: Vector[String] =
    if OpcServerConfig.isWildcard(host) then (OpcServerConfig.Loopback +: OpcServerConfig.localHostName.toVector).distinct
    else Vector(host)

  /** The endpoint URL a client on this machine connects to, at `port`. */
  def endpointUrl(port: Int): String =
    s"opc.tcp://${OpcServerConfig.urlHost(connectHost)}:$port/$serverName"

object OpcServerConfig:

  /** The default bind: this machine only. */
  val Loopback: String = "127.0.0.1"

  /** An address that binds every interface. */
  def isWildcard(host: String): Boolean =
    host == "0.0.0.0" || host == "::" || host == "[::]"

  /** The names of this machine only, as a bind address or a `Host` header gives them. */
  val LoopbackNames: Set[String] = Set(Loopback, "localhost", "::1", "[::1]")

  /** An address only this machine can reach. One definition for every server SIGMA starts:
    * the HMI's origin check and `sigma ui`'s warnings read it (SIGMA F_0078 collapsed two copies). */
  def isLoopback(host: String): Boolean = LoopbackNames.contains(host.toLowerCase)

  /** `host` as it is written in a URL: an IPv6 literal in brackets. */
  private[opc] def urlHost(host: String): String =
    if host.contains(':') && !host.startsWith("[") then s"[$host]" else host

  /** This machine's name, when the system can say; `None` leaves only loopback advertised. */
  private def localHostName: Option[String] =
    try Some(java.net.InetAddress.getLocalHost.getHostName).filter(_.nonEmpty)
    catch case _: java.io.IOException => None
