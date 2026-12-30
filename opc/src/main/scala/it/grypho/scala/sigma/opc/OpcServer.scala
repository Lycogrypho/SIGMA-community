package it.grypho.scala.sigma.opc

import org.eclipse.milo.opcua.sdk.server.{EndpointConfig, OpcUaServer, OpcUaServerConfig}
import org.eclipse.milo.opcua.sdk.server.identity.{AnonymousIdentityValidator, CompositeValidator, IdentityValidator, UsernameIdentityValidator, X509IdentityValidator}
import org.eclipse.milo.opcua.stack.core.UaException
import org.eclipse.milo.opcua.stack.core.security.{CertificateManager, CertificateStore, DefaultCertificateGroup, DefaultCertificateManager, DefaultServerCertificateValidator, FileBasedTrustListManager, MemoryCertificateStore, SecurityPolicy}
import org.eclipse.milo.opcua.stack.core.transport.TransportProfile
import org.eclipse.milo.opcua.stack.core.types.builtin.{LocalizedText, NodeId}
import org.eclipse.milo.opcua.stack.core.types.enumerated.MessageSecurityMode
import org.eclipse.milo.opcua.stack.core.types.structured.UserTokenPolicy

import it.grypho.scala.sigma.comm.{OpcPki, OwnCertificate}
import java.security.cert.X509Certificate
import org.eclipse.milo.opcua.stack.transport.server.OpcServerTransportFactory
import org.eclipse.milo.opcua.stack.transport.server.tcp.{OpcTcpServerTransport, OpcTcpServerTransportConfig}

import it.grypho.scala.sigma.core.behavior.{ScadaAddresses, ScadaBlocks, ValueSource}
import it.grypho.scala.sigma.persistence.{ScadaPoints, SigmaProject}

import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import org.eclipse.milo.opcua.sdk.server.ManagedNamespaceWithLifecycle
import scala.util.control.NonFatal
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*

/** Thin lifecycle wrapper around an Eclipse Milo OPC UA server.
  *
  * Exposes an anonymous, no-security endpoint on `opc.tcp://{host}:{port}/{serverName}`, bound
  * to [[OpcServerConfig.host]] — loopback unless widened — with an empty address space. Address-space population is handled separately (SIGMA §3.4.3).
  * With [[OpcServerConfig.security]] it offers the secured endpoints that names instead (SIGMA F_0094).
  *
  * @param newServer builds the Milo server from its configuration and transports: Milo's own
  *                  constructor, except in a test that needs a construction or startup to fail
  *                  (SIGMA F_0183).
  */
final class OpcServer private[opc] (
    val config: OpcServerConfig,
    newServer: (OpcUaServerConfig, OpcServerTransportFactory) => OpcUaServer
):

  def this(config: OpcServerConfig) = this(config, new OpcUaServer(_, _))

  private var _server: Option[OpcUaServer] = None
  private var _trustList: Option[FileBasedTrustListManager] = None
  /** The namespaces the last [[loadProject]] started, shut down before the next load and at
    * [[stop]] (SIGMA F_0114). */
  private var _loaded: Vector[ManagedNamespaceWithLifecycle] = Vector.empty

  /** The server's own certificate when [[OpcServerConfig.security]] is set: made under its PKI
    * directory on first start, kept after. What a client trusts. */
  def certificate: Option[OwnCertificate] =
    config.security.map(s => s.pki.ownCertificate(OpcServer.CertificateName, applicationUri, certificateHosts))

  private def applicationUri: String = s"urn:sigma:${config.serverName}"

  private def certificateHosts: Vector[String] =
    (config.advertisedHosts ++ OpcPki.localHosts).distinct

  /** The TCP port this server binds.
    *
    * Equal to `config.port`, except that `config.port == 0` means "ask the OS for
    * a free one".  That is resolved **once, here, per instance** — not per config
    * and not per `start()` — for two reasons: `endpointUrl` must stay stable
    * across a stop/start cycle, and callers legitimately read it before `start()`.
    * Resolving per instance is also what lets one shared `port = 0` config give
    * every server it constructs a port of its own.
    *
    * The port is only looked at here, and bound by [[start]]: Milo's transport does not accept a
    * socket already bound. Another program could take it in between, which
    * `OpcServer.freePort` makes unlikely.
    */
  val boundPort: Int = if config.port != 0 then config.port else OpcServer.freePort()

  /** Where a client on this machine connects: the bind address, loopback for a wildcard. */
  def endpointUrl: String = config.endpointUrl(boundPort)

  /** Start serving. Throws `java.net.BindException`, with the system's reason, when the address or
    * the port cannot be bound (F_0027). */
  def start(): Unit =
    if _server.isDefined then throw new IllegalStateException("OpcServer already running")

    val setup = config.security.fold(OpcServer.Setup.anonymous)(secured)
    // SIGMA F_0183 — whatever fails from here on, the trust list `secured` opened is closed: the
    // construction of the configuration and of the server too, not only their startup.
    try startWith(setup)
    catch
      case e: Exception =>
        setup.trustList.foreach(OpcServer.closeQuietly)
        throw e

  private def startWith(setup: OpcServer.Setup): Unit =
    // One endpoint per advertised host name and security, all on the one bind: it advertised
    // 127.0.0.1 whatever it bound until SIGMA F_0078, so a client elsewhere was handed an endpoint
    // pointing back at itself.
    val endpoints = for
      hostname       <- config.advertisedHosts
      (policy, mode) <- setup.securities
    yield
      val b = EndpointConfig.newBuilder()
        .setBindAddress(config.host)
        .setHostname(hostname)
        .setPath(s"/${config.serverName}")
        .setSecurityPolicy(policy)
        .setSecurityMode(mode)
        .addTokenPolicies(setup.tokens*)
        .setTransportProfile(TransportProfile.TCP_UASC_UABINARY)
        .setBindPort(boundPort)
      setup.certificate.foreach(c => b.setCertificate(c))
      b.build()

    val serverConfig = OpcUaServerConfig.builder()
      .setApplicationUri(setup.applicationUri.getOrElse(applicationUri))
      .setApplicationName(LocalizedText.english("SIGMA OPC UA Server"))
      .setEndpoints(java.util.Set.copyOf(endpoints.asJava))
      .setCertificateManager(setup.certificates)
      .setIdentityValidator(setup.identities)
      .setProductUri("urn:sigma:product")
      .build()

    val server = newServer(serverConfig, OpcServer.TcpTransports)
    try server.startup().get(10, TimeUnit.SECONDS)
    catch
      case e: Exception =>
        // SIGMA F_0183 — a failed startup may have bound some endpoints and started the server's
        // parts; shutting it down releases them before the failure is reported.
        try server.shutdown().get(10, TimeUnit.SECONDS)
        catch case NonFatal(_) => ()
        throw unbound(e).getOrElse(e)
    _server = Some(server)
    _trustList = setup.trustList

  /** The certificate manager, endpoints' securities, token policies and identity validator of
    * a server with [[ServerSecurity]] (SIGMA F_0094). The server's certificate is the PKI directory's
    * `own/server.pfx`, handed to Milo in a memory store; Milo is never asked to make or renew one,
    * so the directory stays the one place it lives. */
  private def secured(s: ServerSecurity): OpcServer.Setup =
    val own       = s.pki.ownCertificate(OpcServer.CertificateName, applicationUri, certificateHosts)
    val trustList = s.pki.openTrustList()
    // SIGMA F_0183 — until `start` holds the setup, nothing else would close the trust list.
    try securedWith(s, own, trustList)
    catch
      case e: Exception =>
        OpcServer.closeQuietly(trustList)
        throw e

  private def securedWith(s: ServerSecurity, own: OwnCertificate, trustList: FileBasedTrustListManager): OpcServer.Setup =
    val quarantine = s.pki.openQuarantine()
    val store      = new MemoryCertificateStore()
    store.set(OpcServer.RsaSha256ApplicationCertificateType, new CertificateStore.Entry(own.keyPair.getPrivate, Array(own.certificate)))
    // Milo 1.2 (SIGMA F_0190): a group holds its quarantine and has no lifecycle, and no factory: the
    // PKI directory makes the server's certificate, and the store already holds it.
    val group = new DefaultCertificateGroup(trustList, store, quarantine, new DefaultServerCertificateValidator(trustList, quarantine))
    val validators = Vector(
      Option.when(s.allowAnonymous)(AnonymousIdentityValidator.INSTANCE),
      // SIGMA F_0188 — constant-time, as the HMI's token is (SIGMA F_0035): `==` returns at the first
      // differing character, which leaks how much of a guess was right.
      Option.when(s.users.nonEmpty)(new UsernameIdentityValidator(c => s.users.get(c.getUsername).exists(p =>
        java.security.MessageDigest.isEqual(p.getBytes(StandardCharsets.UTF_8), c.getPassword.getBytes(StandardCharsets.UTF_8))))),
      Option.when(s.userCertificates.nonEmpty) {
        val accepted = s.userCertificates.map(OpcPki.thumbprint).toSet
        new X509IdentityValidator(c => accepted.contains(OpcPki.thumbprint(c)))
      }
    ).flatten
    val tokens = Vector(
      Option.when(s.allowAnonymous)(OpcUaServerConfig.USER_TOKEN_POLICY_ANONYMOUS),
      Option.when(s.users.nonEmpty)(OpcUaServerConfig.USER_TOKEN_POLICY_USERNAME),
      Option.when(s.userCertificates.nonEmpty)(OpcUaServerConfig.USER_TOKEN_POLICY_X509)
    ).flatten
    OpcServer.Setup(
      certificates   = new DefaultCertificateManager(group),
      securities     = s.endpoints,
      tokens         = tokens,
      identities     = new CompositeValidator(validators*),
      certificate    = Some(own.certificate),
      applicationUri = Some(own.applicationUri),
      trustList      = Some(trustList)
    )

  /** Populates the address space from the given project.
    * Must be called after [[start]]. A second call replaces what the first published: its
    * namespaces are shut down first, so nothing reaches a run that was replaced (SIGMA F_0114).
    */
  def loadProject(project: SigmaProject): Unit =
    val server   = _server.getOrElse(throw new IllegalStateException("OpcServer not running"))
    val resolved = project.flattenAll.getOrElse(project)
    publish(new SigmaNamespace(server, resolved) +: scada(server, resolved, None, None))

  /** Populates the address space from the given project with a
    * [[it.grypho.scala.sigma.core.behavior.ValueSource ValueSource]] bridge.
    *
    * In addition to the normal CM address space, each unit gets a `runtime/`
    * subtree whose nodes are backed by `valueSource`:
    * OPC UA writes to command nodes are routed to `valueSource.write()`;
    * `valueSource.subscribe()` callbacks push values into the READ_ONLY state nodes.
    */
  def loadProject(project: SigmaProject, valueSource: ValueSource): Unit =
    loadProject(project, valueSource, None)

  /** As above, binding the runtime nodes of the `units` given — (cell name, unit id) —
    * and only those (SIGMA F_0046). Every unit still gets its nodes; an unbound unit's stay at
    * their zero, say so in their folder's Description, and route no write to
    * `valueSource`. A simulation passes the unit it runs: its runtime names are scoped
    * to that unit, and another unit's nodes must not show or command it. */
  def loadProject(project: SigmaProject, valueSource: ValueSource, units: Set[(String, String)]): Unit =
    loadProject(project, valueSource, Some(units))

  private def loadProject(
      project: SigmaProject, valueSource: ValueSource, units: Option[Set[(String, String)]]
  ): Unit =
    val server   = _server.getOrElse(throw new IllegalStateException("OpcServer not running"))
    val resolved = project.flattenAll.getOrElse(project)
    publish(new SigmaNamespace(server, resolved, Some(valueSource), units) +: scada(server, resolved, Some(valueSource), units))

  /** Shuts down the last load's namespaces, then starts `namespaces` in their place. All of them
    * or none: when one fails to start, it and those started before it are shut down and the
    * failure is thrown, so the server publishes nothing until the next load (F_0023). */
  private[opc] def publish(namespaces: Vector[ManagedNamespaceWithLifecycle]): Unit =
    unload()
    // Held before it starts: a namespace is registered first and fails after.
    try namespaces.foreach { ns =>
      _loaded = _loaded :+ ns
      ns.startup()
    }
    catch
      case NonFatal(e) =>
        unload()
        throw e

  private def unload(): Unit =
    _loaded.foreach(ns => try ns.shutdown() catch case NonFatal(_) => ())
    _loaded = Vector.empty

  /** SIGMA F_0066 — the SCADA blocks beside the per-module tree, in each controller's namespace
    * under its brand's node ids, as the controllers' own servers publish them. */
  private def scada(
      server: OpcUaServer, project: SigmaProject, vs: Option[ValueSource], units: Option[Set[(String, String)]]
  ): Vector[ManagedNamespaceWithLifecycle] =
    // SIGMA F_0097 — the configured controllers, whose rows mirror the run's `ac/<tag>/<member>`.
    val acTags = project.cells.flatMap(c => c.units.flatMap(ScadaBlocks.acTags).map(c.name -> _)).toSet
    ScadaNamespace.all(server, ScadaPoints.all(project), vs, units, acTags)

  /** Shuts the server down and waits for [[boundPort]] to actually be free again.
    *
    * `shutdown()` completing means Milo has *issued* the close, not that the OS
    * has released the listening socket.  Restarting on the same port inside that
    * window makes every endpoint fail to bind, and Milo reports the result as
    * `Bad_ConfigurationError: "No endpoints bound"` — an infrastructure failure
    * that surfaces as whatever assertion happened to run next.  Waiting here is
    * what makes a stop/start cycle on a fixed port safe.
    *
    * Best-effort and bounded: if the port is still held after
    * [[OpcServer.PortReleaseTimeoutMs]] we return anyway rather than hang, since
    * a caller that never restarts does not care.  Idempotent — calling `stop` on
    * a server that was never started does nothing.
    */
  def stop(): Unit =
    unload()
    _server.foreach { s =>
      // `finally`, not a plain sequence: a shutdown that times out must still
      // clear the handle, or the instance is wedged and `start` reports it as
      // already running for ever.
      try s.shutdown().get(10, TimeUnit.SECONDS)
      finally
        _server = None
        _trustList.foreach(OpcServer.closeQuietly)
        _trustList = None
        awaitPortRelease(System.nanoTime() + OpcServer.PortReleaseTimeoutMs * 1000000L)
    }

  /** True when [[boundPort]] can be bound right now — the direct question, asked with
    * the platform's default `SO_REUSEADDR`, as the next `start` binds. On Linux that is
    * on: a live listener still refuses the bind, and a closed connection in TIME_WAIT
    * does not (F_0044). On Windows it is off, where on could share a live port. */
  private def portIsFree: Boolean = bindRefusal.isEmpty

  /** The system's answer to binding [[boundPort]] right now, when it is a refusal. */
  private def bindRefusal: Option[java.io.IOException] =
    try
      val probe = new java.net.ServerSocket()
      try
        probe.bind(new java.net.InetSocketAddress(config.host, boundPort))
        None
      finally probe.close()
    catch case e: java.io.IOException => Some(e)

  /** Why no endpoint was bound, when that is what `failure` says (F_0027): Milo logs the system's
    * refusal and reports only `Bad_ConfigurationError`, "No endpoints bound", so the port is asked
    * again. */
  private def unbound(failure: Exception): Option[java.io.IOException] =
    val status = UaException.extractStatusCode(failure).toScala.map(_.getValue)
    if status.contains(OpcServer.ConfigurationError) then
      bindRefusal.map { e => e.addSuppressed(failure); e }
    else None

  @annotation.tailrec
  private def awaitPortRelease(deadlineNanos: Long): Unit =
    if !portIsFree && System.nanoTime() < deadlineNanos then
      Thread.sleep(OpcServer.PortReleasePollMs)
      awaitPortRelease(deadlineNanos)

object OpcServer:
  /** Upper bound on the post-shutdown wait for the listening socket to be released. */
  val PortReleaseTimeoutMs: Long = 3000L
  private val PortReleasePollMs: Long = 20L

  /** The ports [[freePort]] chooses from: 10000 to 32767. */
  private val FirstFreePort: Int = 10000
  private val FreePorts: Int     = 22768

  /** How many [[freePort]] tries before it asks the system. */
  private val FreePortTries: Int = 500

  /** From a random start, so that two programs seldom try the same port. */
  private val nextFreePort = new java.util.concurrent.atomic.AtomicInteger(scala.util.Random.nextInt(FreePorts))

  /** A port nothing is bound to now, for a server that binds it later; never the same twice in a row.
    *
    * Not the system's own choice, `ServerSocket(0)`: the system soon gives a port it has just given
    * to the next program that asks, or to an outgoing connection, and a server that had not bound it
    * yet lost it (F_0057). These are below the range Linux and macOS choose from. Windows can be set to
    * choose from all of them, but takes them in order, far from here most of the time. */
  private[sigma] def freePort(): Int =
    def isFree(port: Int): Boolean =
      try { new java.net.ServerSocket(port).close(); true }
      catch case _: java.io.IOException => false
    Iterator.continually(FirstFreePort + Math.floorMod(nextFreePort.getAndIncrement(), FreePorts))
      .take(FreePortTries).find(isFree).getOrElse {
        val probe = new java.net.ServerSocket(0)
        try probe.getLocalPort finally probe.close()
      }

  /** `Bad_ConfigurationError`, by its fixed OPC UA value: Milo's `StatusCodes` inherits it from a
    * package-private class Scala cannot reach. */
  private val ConfigurationError: Long = 0x80890000L

  /** Milo 1.0 extracts the network layer behind a pluggable transport: the server asks the
    * factory for a transport per endpoint profile — we serve only opc.tcp, so every profile
    * maps to a default TCP transport. */
  private val TcpTransports: OpcServerTransportFactory =
    (_: TransportProfile) => new OpcTcpServerTransport(OpcTcpServerTransportConfig.newBuilder().build())

  /** Closes a trust list, stopping its directory watcher; a failure to close is not worth more
    * than the failure being reported or the stop under way. */
  private def closeQuietly(trustList: FileBasedTrustListManager): Unit =
    try trustList.close() catch case _: java.io.IOException => ()

  /** The name of the server's certificate under its PKI directory's `own/`. */
  val CertificateName: String = "server"

  /** `RsaSha256ApplicationCertificateType` (ns 0, i 12560): rebuilt from its fixed number,
    * because Milo's `NodeIds` inherits it from a package-private class Scala cannot reach. */
  private val RsaSha256ApplicationCertificateType: NodeId = new NodeId(0, 12560)

  /** What a server's security amounts to for Milo: the anonymous server's, or [[ServerSecurity]]'s. */
  private final case class Setup(
    certificates: CertificateManager,
    securities: Vector[(SecurityPolicy, MessageSecurityMode)],
    tokens: Vector[UserTokenPolicy],
    identities: IdentityValidator,
    certificate: Option[X509Certificate],
    applicationUri: Option[String],
    trustList: Option[FileBasedTrustListManager]
  )

  private object Setup:
    /** SIGMA §5.64: no security, anonymous. The certificate manager holds no group: there is no
      * certificate, trust list or validator to wire up. */
    def anonymous: Setup = Setup(
      certificates   = new DefaultCertificateManager(),
      securities     = Vector(SecurityPolicy.None -> MessageSecurityMode.None),
      tokens         = Vector(OpcUaServerConfig.USER_TOKEN_POLICY_ANONYMOUS),
      identities     = AnonymousIdentityValidator.INSTANCE,
      certificate    = None,
      applicationUri = None,
      trustList      = None
    )
