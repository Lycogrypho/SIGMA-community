package it.grypho.scala.sigma.comm

import it.grypho.scala.sigma.signals.Subscription
import org.eclipse.milo.opcua.sdk.client.{DiscoveryClient, OpcUaClient, OpcUaClientConfig}
import org.eclipse.milo.opcua.sdk.client.identity.{AnonymousProvider, IdentityProvider, UsernameProvider, X509IdentityProvider}
import org.eclipse.milo.opcua.sdk.client.subscriptions.{OpcUaMonitoredItem, OpcUaSubscription}
import org.eclipse.milo.opcua.stack.core.{AttributeId, UaException}
import org.eclipse.milo.opcua.stack.core.security.{CertificateValidator, DefaultClientCertificateValidator, FileBasedTrustListManager}
import org.eclipse.milo.opcua.stack.core.types.builtin.*
// `structured.*` also defines a `Vector` type — hide it so Scala's Vector wins.
import org.eclipse.milo.opcua.stack.core.types.structured.{Vector as _, *}
import org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.{UByte, Unsigned}
import org.eclipse.milo.opcua.stack.core.types.enumerated.{BrowseDirection, NodeClass, TimestampsToReturn}

import java.security.cert.X509Certificate
import java.util.concurrent.{ExecutionException, TimeUnit}
import java.util.function.Supplier
import java.util.{List as JList}
import scala.annotation.tailrec
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.control.NonFatal

/** Standard OPC UA namespace-0 node identifiers used by the client.
  *
  * Milo 1.0 hides the well-known ids behind the package-private `NodeIds0`
  * superclass of `NodeIds`, which Scala cannot reach through Java static
  * inheritance, so they are rebuilt from their fixed OPC UA numeric identifiers. */
private object StdIds:
  val ObjectsFolder:          NodeId = new NodeId(0, 85)
  val HierarchicalReferences: NodeId = new NodeId(0, 33)
  val Server_NamespaceArray:  NodeId = new NodeId(0, 2255)

/** A browsed OPC UA node as returned by [[OpcClient.browse]]. */
final case class BrowsedNode(nodeId: NodeId, browseName: String, nodeClass: NodeClass)

/** Thin wrapper over Eclipse Milo `OpcUaClient` exposing browse / read /
  * write / subscribe with blocking Scala calls (SIGMA F_0093: `HmiClient` until it moved here).
  *
  * The Milo 1.0 client is synchronous: `connect`/`read`/`write`/`browse` block
  * and throw `UaException` on failure (there are no futures to await).  Connect
  * before calling any other method.
  *
  * @param endpointUrl  OPC UA endpoint URL, e.g. `opc.tcp://127.0.0.1:4840/sigma`
  * @param security     the channel's policy and mode, the session's identity and the PKI
  *                     directory (SIGMA F_0094); [[OpcSecurity.anonymous]] is spelled where meant
  * @param discoverySeconds how long endpoint discovery may take before [[connect]] gives up;
  *                     [[OpcClient.DiscoverySeconds]] unless a caller, such as a test on a loaded
  *                     machine, needs more patience (SIGMA F_0199)
  */
final class OpcClient(val endpointUrl: String, val security: OpcSecurity,
                      val discoverySeconds: Long = OpcClient.DiscoverySeconds):

  /** Held by [[connect]] and [[disconnect]], one at a time (F_0034): two threads that connected at once
    * each opened a session, and only the last one was ever closed. */
  private val lifecycle = new Object
  @volatile private var _client: Option[OpcUaClient] = None
  /** Guarded by [[lifecycle]]. */
  private var _trustList: Option[FileBasedTrustListManager] = None

  private def client: OpcUaClient =
    _client.getOrElse(throw IllegalStateException("OpcClient not connected — call connect() first"))

  /** True from a [[connect]] that succeeded to the next [[disconnect]]. A session the server dropped
    * meanwhile still counts: Milo reopens it by itself (F_0027). */
  def isConnected: Boolean = _client.isDefined

  /** Discover the server's endpoints, pick the one [[security]] asks for, and open a session.
    *
    * Throws [[EndpointNotOffered]] when the server has no such endpoint (listing what it has),
    * [[ServerCertificateRefused]] when its certificate is not in the trust list (it is then in
    * `rejected/`), and [[IdentityRefused]] when it refuses the identity. Nothing is retried.
    *
    * A client already connected is disconnected first, its subscriptions with it: a second
    * `connect` replaces the session rather than leaving the first one open (SIGMA F_0150). Called from
    * several threads, it connects one after the other, and the last session stays (F_0034). */
  def connect(): Unit = lifecycle.synchronized {
    disconnect()
    val offered  = discover()
    val host     = OpcSecurity.hostOf(endpointUrl).getOrElse("")
    val endpoint = security.select(offered, host).getOrElse(
      throw EndpointNotOffered(endpointUrl, security.wanted, offered.map(OpcSecurity.describe))
    )
    val own       = security.ownCertificate
    val trustList = security.pki.map(_.openTrustList())
    val validator = for p <- security.pki; t <- trustList yield
      RecordingValidator(new DefaultClientCertificateValidator(t, p.openQuarantine()))
    val builder = OpcUaClientConfig.builder()
      .setEndpoint(endpoint)
      .setApplicationName(LocalizedText.english("SIGMA comm"))
      .setApplicationUri(own.fold(security.applicationUri)(_.applicationUri))
      .setProductUri(OpcClient.ProductUri)
      .setIdentityProvider(identityProvider(validator))
    // Milo 1.2 (SIGMA F_0190): one identity, its chain leaf first; the URI above stays explicit, as
    // 1.2 would otherwise take it from the certificate's SAN.
    own.foreach(o => builder.setCertificateIdentity(o.keyPair, o.certificate))
    validator.foreach(builder.setCertificateValidator)
    var created: Option[OpcUaClient] = None
    try
      val c = OpcUaClient.create(builder.build())
      created = Some(c)
      c.connect()
      _client = Some(c)
      _trustList = trustList
    catch
      case NonFatal(e) =>
        created.foreach(close)
        trustList.foreach(_.close())
        throw refusal(e, validator).getOrElse(e)
  }

  /** Disconnect and release the client.  No-op if not connected. Waits for a [[connect]] in progress
    * on another thread, and at most [[OpcClient.DisconnectSeconds]] for the server. */
  def disconnect(): Unit = lifecycle.synchronized {
    _client.foreach(c => try close(c) finally _client = None)
    _trustList.foreach(t => try t.close() catch case NonFatal(_) => ())
    _trustList = None
  }

  /** Close `c`, whatever it answers. Milo's own `disconnect` waits without a limit, which would keep
    * every later [[connect]] out (F_0034). */
  private def close(c: OpcUaClient): Unit =
    try c.disconnectAsync().get(OpcClient.DisconnectSeconds, TimeUnit.SECONDS)
    catch
      case _: InterruptedException => Thread.currentThread.interrupt()
      case _: Exception            => ()

  private def discover(): Vector[EndpointDescription] =
    try DiscoveryClient.getEndpoints(endpointUrl).get(discoverySeconds, TimeUnit.SECONDS).asScala.toVector
    catch case e: ExecutionException => throw Option(e.getCause).getOrElse(e)

  private def identityProvider(validator: Option[CertificateValidator]): IdentityProvider =
    security.identity match
      case OpcIdentity.Anonymous => AnonymousProvider.INSTANCE
      case OpcIdentity.UserName(user, password) =>
        val secret: Supplier[Array[Byte]] = () => OpcClient.utf8(password)
        validator.fold(new UsernameProvider(user, secret))(v => new UsernameProvider(user, secret, v))
      case OpcIdentity.X509(certificate, key) => new X509IdentityProvider(certificate, key)

  /** What a failed connection means, when it is a refusal [[OpcRefused]] names. */
  private def refusal(e: Throwable, validator: Option[RecordingValidator]): Option[OpcRefused] =
    val refused: Option[OpcRefused] = validator.flatMap(_.refused).map { (cert, reason) =>
      ServerCertificateRefused(OpcPki.subject(cert), OpcPki.thumbprint(cert), reason)
    }.orElse {
      UaException.extractStatusCode(e).toScala
        .filter(s => OpcClient.IdentityStatuses.contains(s.getValue))
        .map(s => IdentityRefused(security.identity.toString, s.toString))
    }
    refused.foreach(_.initCause(e))
    refused

  /** Look up the index of `uri` in the server's namespace array.
    * Returns `-1` if the URI is not registered, or if the server does not answer the read with
    * a good array of strings (SIGMA F_0150).
    */
  def namespaceIndex(uri: String): Int =
    val readId = new ReadValueId(
      StdIds.Server_NamespaceArray,
      AttributeId.Value.uid(), null, QualifiedName.NULL_VALUE // null-ok: Milo indexRange, "whole value"
    )
    val dv = client.read(0.0, TimestampsToReturn.Neither, JList.of(readId)).getResults()(0)
    Option.when(dv.getStatusCode.isGood)(dv.getValue.getValue)
      .collect { case ns: Array[String] => ns.indexOf(uri) }
      .getOrElse(-1)

  /** Browse the direct children of `parentNodeId` (forward, hierarchical): all of them, also from a
    * server that returns a few at a time (F_0034). Throws when it refuses to go on after some. */
  def browse(parentNodeId: NodeId = StdIds.ObjectsFolder): Vector[BrowsedNode] =
    val desc = new BrowseDescription(
      parentNodeId,
      BrowseDirection.Forward,
      StdIds.HierarchicalReferences,
      true,
      Unsigned.uint(3),   // NodeClass mask: Object | Variable
      Unsigned.uint(63)   // BrowseResultMask: All
    )
    val c = client   // one session for every page: a continuation point belongs to it
    @tailrec def pages(page: BrowseResult, before: Vector[ReferenceDescription]): Vector[ReferenceDescription] =
      val all = before ++ Option(page.getReferences).fold(Vector.empty)(_.toVector)
      Option(page.getContinuationPoint).filterNot(_.isNullOrEmpty) match
        case None       => all
        case Some(more) =>
          val next = c.browseNext(false, JList.of(more)).getResults()(0)
          if !next.getStatusCode.isGood then
            throw IllegalStateException(s"Browse of $parentNodeId stopped after ${all.size} nodes: ${next.getStatusCode}")
          pages(next, all)
    pages(c.browse(desc), Vector.empty).flatMap { ref =>
      ref.getNodeId.toNodeId(c.getNamespaceTable).toScala.map { nodeId =>
        BrowsedNode(nodeId, ref.getBrowseName.getName, ref.getNodeClass)
      }
    }

  /** Recursively browse from `parentNodeId` and return only Variable nodes, each once, however many
    * folders hold it. */
  def browseVariables(parentNodeId: NodeId = StdIds.ObjectsFolder): Vector[BrowsedNode] =
    OpcClient.variablesUnder(parentNodeId)(browse(_))

  /** Read the Value attribute of `nodeId`. */
  def readValue(nodeId: NodeId): DataValue =
    readValues(Vector(nodeId))(0)

  /** The Value attribute of every node in `nodeIds`, in their order, from **one** Read request
    * (SIGMA F_0093): the set is coherent as the server sampled it. */
  def readValues(nodeIds: Vector[NodeId]): Vector[DataValue] =
    if nodeIds.isEmpty then Vector.empty
    else
      val ids = nodeIds.map(id => new ReadValueId(id, AttributeId.Value.uid(), null, QualifiedName.NULL_VALUE)) // null-ok: Milo indexRange
      client.read(0.0, TimestampsToReturn.Neither, JList.of(ids*)).getResults.toVector

  /** The DataType attribute of `nodeId`, or `None` when the node does not exist
    * or the read is refused (M42.18). What a writer must know before writing: the
    * server rejects a Float on an Int32 node. */
  def readDataType(nodeId: NodeId): Option[NodeId] =
    val readId = new ReadValueId(nodeId, AttributeId.DataType.uid(), null, QualifiedName.NULL_VALUE) // null-ok: Milo indexRange
    val result = client.read(0.0, TimestampsToReturn.Neither, JList.of(readId)).getResults()(0)
    Option.when(result.getStatusCode.isGood)(result.getValue.getValue).collect { case id: NodeId => id }

  /** Write `value` (Boolean, java.lang.Integer or java.lang.Float) to the Value
    * attribute of `nodeId`.  Throws if the server returns a bad status code.
    */
  def writeValue(nodeId: NodeId, value: AnyRef): Unit =
    val status = writeValues(Vector(nodeId -> value))(0)
    if !status.isGood then
      throw IllegalStateException(s"Write failed: $status")

  /** Write every `(node, value)` pair in **one** Write request (SIGMA F_0093) and return each
    * one's status, in their order. Nothing is thrown for a bad status: the caller decides — the
    * ACA writes `aca.cycle` in a second request only once all of a group's are Good. A multi-node
    * write is not ordered on every server, which is why that second request exists. */
  def writeValues(values: Vector[(NodeId, AnyRef)]): Vector[StatusCode] =
    if values.isEmpty then Vector.empty
    else
      val wvs = values.map((id, v) => new WriteValue(id, AttributeId.Value.uid(), null, new DataValue(new Variant(v)))) // null-ok: Milo indexRange
      client.write(JList.of(wvs*)).getResults.toVector

  /** The nodes among `nodeIds` whose AccessLevel has CurrentRead, from one
    * batched read of the attribute (M42.18).
    *
    * [[subscribeAll]] refuses a node that cannot be read. The SIGMA namespace has
    * ten such nodes per phased unit — the WRITE_ONLY `runtime/phase_cmd/<Name>`
    * triggers — so a bridge that subscribes to "every variable" must first ask
    * which of them it may watch. */
  def readable(nodeIds: Vector[NodeId]): Vector[NodeId] =
    if nodeIds.isEmpty then Vector.empty
    else
      val ids = nodeIds.map(id => new ReadValueId(id, AttributeId.AccessLevel.uid(), null, QualifiedName.NULL_VALUE)) // null-ok: Milo indexRange
      val results = client.read(0.0, TimestampsToReturn.Neither, JList.of(ids*)).getResults.toVector
      nodeIds.zip(results).collect {
        case (id, dv) if dv.getStatusCode.isGood && Option(dv.getValue.getValue).exists {
          case b: UByte => (b.intValue & 1) != 0   // bit 0: CurrentRead
          case _        => false
        } => id
      }

  /** Subscribe to Value changes on every node in `nodeIds` through **one** OPC UA
    * subscription carrying one monitored item per node (M42.18). Hand it
    * [[readable]] nodes: one that is not fails the whole call, and the server
    * then holds no subscription.
    *
    * [[subscribe]] creates a subscription *per node*, which is fine for the few
    * tags a value source watches and wrong for the SSE bridge: a phased unit's
    * PackTags are ~160 variables, and one subscription each is ~160 round trips
    * and ~160 server-side publish queues, where OPC UA means one of each with
    * many items. `consumer` receives the node's id with each value; it runs on
    * the Milo delivery thread — keep it short and non-blocking.
    */
  def subscribeAll(nodeIds: Vector[NodeId])(consumer: (NodeId, DataValue) => Unit): Subscription =
    // SIGMA F_0190 — Milo 1.2's server accepts a monitored item on a node it cannot read and reports
    // the denial only in each published value's status; the refusal SIGMA F_0150 relies on is made
    // here, before the server holds anything.
    val readableIds = readable(nodeIds).toSet
    val unreadable  = nodeIds.filterNot(readableIds)
    if unreadable.nonEmpty then
      throw IllegalArgumentException(s"cannot monitor ${unreadable.mkString(", ")}: not readable")
    val sub = new OpcUaSubscription(client, 1000.0)
    sub.create()
    // A subscription whose items fail to synchronise is deleted before the failure is thrown:
    // it exists on the server from `create`, and the caller never gets a handle to cancel it
    // (SIGMA F_0150).
    try
      nodeIds.foreach { id =>
        val item = OpcUaMonitoredItem.newDataItem(id)
        item.setDataValueListener((_: OpcUaMonitoredItem, dv: DataValue) => consumer(id, dv))
        sub.addMonitoredItem(item)
      }
      sub.synchronizeMonitoredItems()
    catch
      case NonFatal(e) =>
        try sub.delete() catch case NonFatal(_) => ()
        throw e
    new Subscription:
      def cancel(): Unit =
        try sub.delete()
        catch case _: Exception => ()

  /** Subscribe to Value changes on `nodeId`.
    *
    * `consumer` is invoked on the Milo delivery thread — keep it short and
    * non-blocking.  Returns a `Subscription` whose `cancel()` method deletes the
    * underlying OPC UA subscription (and its monitored item).
    */
  def subscribe(nodeId: NodeId, consumer: DataValue => Unit): Subscription =
    subscribeAll(Vector(nodeId))((_, dv) => consumer(dv))

object OpcClient:

  /** The product URI a client session announces. */
  val ProductUri: String = "urn:sigma:product"

  /** How long endpoint discovery may take before `connect` gives up, unless the client is made
    * with another bound. */
  val DiscoverySeconds: Long = 10L

  /** How long `disconnect` waits for the session to close: twice the 5 s Milo 1.2 gives the server. */
  private val DisconnectSeconds: Long = 10L

  /** The variables under `root`, each once and in the order met, through `browse` (a node's direct
    * children) and not into the nodes of `skip`. An address space is a graph: folders may hold each
    * other, so a node already met is not entered again (F_0034). */
  private[sigma] def variablesUnder(root: NodeId, skip: Set[NodeId] = Set.empty)(
      browse: NodeId => Vector[BrowsedNode]): Vector[BrowsedNode] =
    @tailrec def go(todo: List[BrowsedNode], met: Set[NodeId], found: Vector[BrowsedNode]): Vector[BrowsedNode] =
      todo match
        case Nil                              => found
        case n :: rest if met(n.nodeId)       => go(rest, met, found)
        case n :: rest => n.nodeClass match
          case NodeClass.Variable => go(rest, met + n.nodeId, found :+ n)
          case NodeClass.Object   => go(browse(n.nodeId).toList ::: rest, met + n.nodeId, found)
          case _                  => go(rest, met, found)
    go(browse(root).toList, skip + root, Vector.empty)

  /** The status codes by which a server refuses a session's identity: Bad_UserAccessDenied,
    * Bad_IdentityTokenInvalid, Bad_IdentityTokenRejected. Their fixed OPC UA values, because
    * Milo's `StatusCodes` inherits them from a package-private class Scala cannot reach (as
    * `StdIds` explains for `NodeIds`). */
  private val IdentityStatuses: Set[Long] = Set(0x801F0000L, 0x80200000L, 0x80210000L)

  private def utf8(chars: Array[Char]): Array[Byte] =
    val buf = java.nio.charset.StandardCharsets.UTF_8.encode(java.nio.CharBuffer.wrap(chars))
    val out = new Array[Byte](buf.remaining)
    buf.get(out)
    out

/** Milo's validator, remembering the certificate it refused and why: what a failed connection
  * is reported with (SIGMA F_0094). Milo itself puts the certificate in `rejected/`. */
private final class RecordingValidator(inner: CertificateValidator) extends CertificateValidator:

  @volatile private var _refused: Option[(X509Certificate, String)] = None

  def refused: Option[(X509Certificate, String)] = _refused

  def validateCertificateChain(chain: JList[X509Certificate], applicationUri: String, validHostNames: Array[String]): Unit =
    try inner.validateCertificateChain(chain, applicationUri, validHostNames)
    catch
      case e: UaException =>
        _refused = chain.asScala.headOption.map(_ -> e.getMessage)
        throw e
