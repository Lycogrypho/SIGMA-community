package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.{BrowsedNode, OpcClient}

import com.sun.net.httpserver.{Filter, HttpExchange, HttpHandler, HttpServer}
import it.grypho.scala.sigma.core.behavior.Subscription
import it.grypho.scala.sigma.opc.{OpcServerConfig, SigmaNamespace}
import org.eclipse.milo.opcua.stack.core.types.builtin.{DataValue, NodeId}

import java.io.OutputStream
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.{ExecutorService, LinkedBlockingQueue, Semaphore, ThreadPoolExecutor, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean
import scala.util.Using
import scala.util.control.NonFatal

/** Embedded HTTP server that bridges [[it.grypho.scala.sigma.comm.OpcClient OpcClient]] operations to a browser UI.
  *
  * Endpoints:
  *   - `GET /`           → serves the bundled `index.html` from the classpath
  *   - `GET /api/events` → Server-Sent Events stream; discovers all Variable
  *     nodes in the SIGMA namespace and pushes subscription updates as JSON
  *   - `POST /api/write` → URL-encoded body `nodeId=…&value=…`; writes the
  *     value to the addressed node via [[it.grypho.scala.sigma.comm.OpcClient.writeValue OpcClient.writeValue]]
  *   - `api/project` (all sub-paths) → Project REST API (M10 edit mode),
  *     served by the optional `projectHandler` — see
  *     [[it.grypho.scala.sigma.hmi.project.ProjectApi]]
  *   - `api/sim` (all sub-paths) → Simulation REST API (M10 simulation mode),
  *     served by the optional `simHandler` — see [[SimController]]
  *
  * The server binds to `host` (default `127.0.0.1`, loopback only).  A wider
  * address (e.g. `0.0.0.0`) is refused without `authToken` (SIGMA F_0173): the data and
  * mutation endpoints write files wherever a request names. With the token, every request to the data / mutation contexts (`/api/events`,
  * `/api/write`, `/api/project`, `/api/sim`) must carry a matching
  * `X-Sigma-Token` header, or the cookie the shell sets when opened with
  * `?token=` (SIGMA F_0117), or is rejected with 401.  The static UI shell
  * (`/` and `/sigma-ui/…`) is always served without a token.
  *
  * @param client          a connected [[it.grypho.scala.sigma.comm.OpcClient OpcClient]]
  * @param port            TCP port for the HTTP server (default 8080)
  * @param projectHandler  optional handler mounted at `/api/project`
  * @param simHandler      optional handler mounted at `/api/sim`
  * @param host            bind address (default `127.0.0.1`; a wider one needs `authToken`)
  * @param authToken       optional shared token guarding the data/mutation contexts; a blank
  *                        one is refused (SIGMA F_0133), and so is none on a non-loopback `host`
  *                        (SIGMA F_0173)
  * @param maxStreams      how many `/api/events` streams may be open at once; another answers 503
  *                        (SIGMA F_0146), since each holds a thread and an OPC subscription
  * @param streamCapacity  how many frames one stream holds unsent; a client that falls further
  *                        behind has its stream ended (SIGMA F_0146)
  */
final class HmiApi(
    client: OpcClient,
    port: Int = 8080,
    projectHandler: Option[HttpHandler] = None,
    simHandler: Option[HttpHandler] = None,
    libraryHandler: Option[HttpHandler] = None,
    layoutHandler: Option[HttpHandler] = None,
    pidHandler: Option[HttpHandler] = None,
    host: String = "127.0.0.1",
    authToken: Option[String] = None,
    maxStreams: Int = HmiApi.MaxStreams,
    streamCapacity: Int = HmiApi.StreamCapacity
):

  // SIGMA F_0133 — a blank token switched auth on and matched every request carrying an empty one.
  require(authToken.forall(_.trim.nonEmpty), "authToken is blank: give a token, or None for no auth")
  // SIGMA F_0173 — without a token, anyone who reached a widened bind could write files anywhere.
  require(authToken.isDefined || HmiApi.isLoopback(host),
    s"host '$host' is not loopback: binding beyond this machine needs an authToken")

  private var _server:   Option[HttpServer]      = None
  private var _executor: Option[ExecutorService] = None

  /** The TCP port actually bound.
    *
    * Equal to `port`, except that `port == 0` asks the OS for a free one — in
    * which case the real number is only known once [[start]] has bound the
    * socket, and is read back from the server here.  Unlike the OPC side, there
    * is no probe-then-bind race: `HttpServer` hands back the port it bound.
    *
    * Before [[start]] (or after [[stop]]) this reports the configured `port`,
    * so `0` there means "not yet decided".
    */
  def boundPort: Int = _server.map(_.getAddress.getPort).getOrElse(port)

  /** URL at which the HMI page is reachable after [[start]]. */
  def url: String = s"http://$host:$boundPort/"

  /** Start the HTTP server.
    *
    * The SIGMA node list used by the SSE handler is discovered on the first
    * `/api/events` connection and cached from then on — not here, because in
    * simulation mode the OPC client is not connected yet at `start()`.  See
    * [[sigmaVariableNodes]]. */
  def start(): Unit =
    // SIGMA F_0188 — bounded: the server reads a request's headers on a pool thread, so an unbounded
    // pool gave every slow client a thread. What bounds how long a request may take to arrive
    // is the JVM's, set by the application (`HmiApi.MaxReqTimeProperty`), never here.
    val exec = HmiApi.requestPool(maxStreams + HmiApi.RequestThreads)
    // `port` may be 0 — HttpServer then binds an OS-assigned port, readable
    // afterwards via `boundPort`.
    val s    = HttpServer.create(new InetSocketAddress(host, port), 0)
    s.setExecutor(exec)
    // Every context goes through `handle`, including the supplied ones: they
    // used to be mounted raw, so the SIGMA §1.19 guarantee — a status code, never a
    // dropped socket — held only for the handlers defined in this file. Their
    // own guards catch `Exception` and answer with a JSON body; this is the
    // backstop underneath, for what those guards do not see.
    def mount(path: String, h: HttpHandler) = s.createContext(path, handle(h.handle))

    // Data / mutation contexts — guarded by the token filter when configured.
    val guarded = List(
      s.createContext("/api/events", eventsHandler),
      s.createContext("/api/write",  writeHandler)
    ) ++ projectHandler.map(mount("/api/project", _)).toList
      ++ simHandler.map(mount("/api/sim", _)).toList
      ++ libraryHandler.map(mount("/api/library", _)).toList
      ++ layoutHandler.map(mount("/api/layout", _)).toList
      ++ pidHandler.map(mount("/api/pid", _)).toList
    // Static UI shell — always open (carries no data, bootstraps the token-bearing client).
    val open = List(
      s.createContext("/sigma-ui",   staticHandler),
      s.createContext("/logo.svg",   logoHandler),
      s.createContext("/",           indexHandler)
    )
    // SIGMA F_0116: first on every context, so a refusal by the filters below carries the
    // headers too.
    (guarded ++ open).foreach(_.getFilters.add(securityHeadersFilter))
    // SIGMA F_0035: the request-origin check runs on every bind and before the token,
    // so a cross-site or rebound request is refused even where no token is set —
    // which is the default.
    val origin = originFilter(HmiApi.isLoopback(host))
    guarded.foreach(_.getFilters.add(origin))
    authToken.foreach { token =>
      val f = tokenFilter(token)
      guarded.foreach(_.getFilters.add(f))
    }
    s.start()
    _server   = Some(s)
    _executor = Some(exec)

  /** The pool requests are handled on while started (SIGMA F_0188). */
  private[hmi] def executor: Option[ExecutorService] = _executor

  /** Stop the HTTP server and shut down the thread pool.  No-op if not started. */
  def stop(): Unit =
    _server.foreach(_.stop(0))
    _server = None
    _executor.foreach(_.shutdownNow())
    _executor = None

  // ── Handlers ──────────────────────────────────────────────────────────────

  private def staticHandler = handle { exchange =>
    // Normalize the URI path to collapse any ".." segments, then anchor to /sigma-ui/.
    HmiApi.safeStaticPath(exchange.getRequestURI.normalize().getPath) match
      case None =>
        exchange.sendResponseHeaders(403, -1)
      case Some(resPath) =>
        Option(getClass.getResourceAsStream(resPath)) match
          case None => exchange.sendResponseHeaders(404, -1)
          case Some(stream) =>
            val bytes = Using.resource(stream)(_.readAllBytes())
            val ct = if resPath.endsWith(".js") then "application/javascript" else "application/octet-stream"
            exchange.getResponseHeaders.set("Content-Type", ct)
            exchange.sendResponseHeaders(200, bytes.length.toLong)
            Using.resource(exchange.getResponseBody)(_.write(bytes))
  }

  /** Serve one fixed classpath resource — the shell's static pieces, which are
    * known at compile time and so need none of [[staticHandler]]'s path safety. */
  private def resourceHandler(resource: String, contentType: String) = handle { exchange =>
    Option(getClass.getResourceAsStream(resource)) match
      case None => exchange.sendResponseHeaders(404, -1)
      case Some(stream) =>
        val bytes = Using.resource(stream)(_.readAllBytes())
        exchange.getResponseHeaders.set("Content-Type", contentType)
        exchange.sendResponseHeaders(200, bytes.length.toLong)
        Using.resource(exchange.getResponseBody)(_.write(bytes))
  }

  /** The shell. Opened with `?token=` on a token-guarded server (SIGMA F_0117), it sets the token as
    * an `HttpOnly`, `SameSite=Strict` cookie and redirects to `/`, so the token leaves the
    * address bar and the browser's own calls carry it: the bundle's fetches, and the live
    * stream's `EventSource`, which can send no header. A wrong token answers 401 and sets
    * nothing. Without `token`, or without a token configured, the shell is served as is. */
  private def indexHandler =
    val shell = resourceHandler("/hmi/index.html", "text/html; charset=UTF-8")
    handle { exchange =>
      val offered = HttpSupport.query(exchange).get("token")
      (authToken, offered) match
        case (Some(expected), Some(g)) if HmiApi.isAuthorized(Some(g), Some(expected)) =>
          exchange.getResponseHeaders.set("Set-Cookie", HmiApi.tokenCookie(boundPort, expected))
          exchange.getResponseHeaders.set("Location", "/")
          exchange.sendResponseHeaders(303, -1)
        case (Some(_), Some(_)) =>
          HttpSupport.respondJson(exchange, 401, HttpSupport.errorJson("wrong token"))
        case _ =>
          shell.handle(exchange)
    }
  private def logoHandler  = resourceHandler("/hmi/logo.svg",   "image/svg+xml")

  /** The SIGMA variable nodes the SSE stream subscribes to, discovered once per run.
    *
    * Cached because discovery is per-server, not per-connection — this is what
    * the class comment above has always promised and what the handler used to
    * do on every request instead. [[nodesChanged]] forgets it when the server's
    * nodes change (SIGMA F_0113).
    *
    * Only a **non-empty** result is cached: a browse against a client that is
    * not connected yet (simulation mode connects lazily) yields nothing, and
    * caching that would leave the stream permanently silent for the life of the
    * server.
    */
  @volatile private var _sigmaNodes: Option[Vector[BrowsedNode]] = None

  private def sigmaVariableNodes(): Vector[BrowsedNode] =
    _sigmaNodes match
      case Some(nodes) => nodes
      case None =>
        val nsIdx = client.namespaceIndex(SigmaNamespace.NAMESPACE_URI)
        // Filtering by namespace index is the point, not an optimisation.
        // `browseVariables()` walks the whole ObjectsFolder tree, which on a
        // stock Milo server is ~174 nodes of which only a handful are SIGMA's —
        // the rest belong to the server's own diagnostics subtree. Subscribing
        // to all of them exceeded what one OPC session sustains and wedged the
        // handler before it ever wrote a byte (SIGMA §1.12).
        // M42.18 — readable ones only. The WRITE_ONLY `runtime/phase_cmd/<Name>`
        // triggers cannot be monitored, and one refused item fails the whole
        // subscription: with a phased unit loaded the stream used to send its
        // headers and then close, which from the browser looked like an idle
        // simulation — the SIGMA §1.12 symptom again, found by the PackTags frame test.
        val nodes =
          if nsIdx < 0 then Vector.empty
          else
            val sigma    = client.browseVariables().filter(_.nodeId.getNamespaceIndex.intValue == nsIdx)
            val readable = client.readable(sigma.map(_.nodeId)).toSet
            sigma.filter(n => readable(n.nodeId))
        if nodes.nonEmpty then _sigmaNodes = Some(nodes)
        nodes

  /** Every open stream, so [[nodesChanged]] can end it (SIGMA F_0113). */
  private val streams = java.util.concurrent.ConcurrentHashMap.newKeySet[HmiApi.EventStream]()

  /** One permit an open stream (SIGMA F_0146). */
  private val streamPermits = new Semaphore(maxStreams)

  /** The server's nodes changed — a simulation started, stopped or reloaded (SIGMA F_0113): forget
    * the browsed list and end every open stream. The browser's `EventSource` reconnects on its
    * own and the new connection browses again, so it subscribes to the nodes that exist now. */
  def nodesChanged(): Unit =
    _sigmaNodes = None
    streams.forEach(_.end())

  private def eventsHandler = handle { exchange =>
    // F_0027 — nothing to stream before a run or an external endpoint is connected. 204 is the one
    // answer that tells an EventSource not to come back: a stream opened and closed at once was
    // opened again every three seconds, for as long as the page stayed open.
    if !client.isConnected then exchange.sendResponseHeaders(204, -1)
    // SIGMA F_0146 — each stream holds a thread and an OPC subscription for its life: beyond the cap,
    // refuse before the headers rather than let N stalled clients hold N of each.
    else if !streamPermits.tryAcquire() then
      HttpSupport.respondJson(exchange, 503,
        HttpSupport.errorJson(s"too many open event streams (at most $maxStreams); close one and retry"))
    else
      try streamEvents(exchange)
      finally streamPermits.release()
  }

  private def streamEvents(exchange: HttpExchange): Unit =
    exchange.getResponseHeaders.set("Content-Type",  "text/event-stream; charset=UTF-8")
    exchange.getResponseHeaders.set("Cache-Control", "no-cache")
    exchange.getResponseHeaders.set("Connection",    "keep-alive")
    exchange.sendResponseHeaders(200, 0)
    val out    = exchange.getResponseBody
    val stream = new HmiApi.EventStream(streamCapacity)
    streams.add(stream)

    // Subscription setup is inside the try: the response headers are already
    // committed at this point, so an exception escaping here would leave the
    // client holding an open connection that never produces a byte — silence
    // indistinguishable from an idle stream, which is exactly how SIGMA §1.12
    // presented. Failing closed ends the response instead.
    var subs = Vector.empty[Subscription]
    try
      // M42.18 — one subscription, many items. Per-node subscriptions were
      // tolerable for a handful of CM tags and produced nothing at all once a
      // phased unit's ~160 PackTags nodes joined the browse: the SIGMA §1.12 shape
      // again, one layer down.
      subs = Vector(client.subscribeAll(sigmaVariableNodes().map(_.nodeId)) { (nodeId, dv) =>
        stream.push(HmiApi.toSseEvent(nodeId, dv))
      })
      Iterator.continually(stream.next(30000L)).takeWhile(_.isDefined).flatten.foreach { payload =>
        stream.write {
          out.write(payload.getBytes(StandardCharsets.UTF_8))
          out.flush()
        }
      }
    catch
      case _: java.io.IOException  => ()   // the client is gone, or the stream ended while it was not reading
      case _: InterruptedException => ()   // the server is stopping
      // F_0027 — a browse or a subscription that failed ended the stream without a word. One whose
      // nodes went away meanwhile (a run stopped or reloaded) has been ended, and is no failure.
      case NonFatal(e) => if !stream.isEnded then HttpSupport.logFailure(exchange, e)
    finally
      stream.end()
      streams.remove(stream)
      subs.foreach(_.cancel())
      // Closing writes the last chunk, which fails when the client is gone; the connection is then
      // released here, as the server would go on counting it.
      try out.close() catch case _: java.io.IOException => exchange.close()

  private def writeHandler = handle { exchange =>
    if exchange.getRequestMethod != "POST" then
      exchange.sendResponseHeaders(405, -1)
    else
      // SIGMA F_0034: the shared, decoding, total parser — this handler used to carry
      // its own copy that did not decode, and decoded at each call site instead.
      // Every client mistake is a 400 in the standard envelope; only a failure
      // of the write itself reaches `handle` and becomes a 500.
      val params = HttpSupport.parseQuery(HttpSupport.readBody(exchange))
      val request: Either[String, (NodeId, String)] =
        for
          rawNodeId <- params.get("nodeId").toRight("missing nodeId")
          rawValue  <- params.get("value").toRight("missing value")
          nodeId    <- parseNodeId(rawNodeId).toRight(s"nodeId must look like ns=<n>;s=<path>, got '$rawNodeId'")
        yield (nodeId, rawValue)

      request match
        // F_0027 — it was a 500: nothing is wrong with the server, there is no run to write to.
        case Right(_) if !client.isConnected =>
          HttpSupport.respondJson(exchange, 409, HttpSupport.errorJson(HmiApi.NoConnection))
        case Right((nodeId, raw)) =>
          // M42.18 — the PackTags nodes are Int32 and Boolean as the registry says,
          // and Milo refuses a Float written to either. One DataType read per
          // operator write is the price of nodes that are typed honestly. SIGMA F_0014 — a
          // String node, a Str parameter's, takes the text as typed.
          (client.readDataType(nodeId), HmiApi.parseValue(raw)) match
            case (Some(HmiApi.StringNodeId), _) =>
              client.writeValue(nodeId, raw)
              exchange.sendResponseHeaders(204, -1)
            case (_, None) =>
              HttpSupport.respondJson(exchange, 400,
                HttpSupport.errorJson(s"value must be true, false or a number, got '$raw'"))
            case (Some(dataType), Some(value)) =>
              client.writeValue(nodeId, HmiApi.coerce(value, dataType))
              exchange.sendResponseHeaders(204, -1)
            case (None, _) =>
              HttpSupport.respondJson(exchange, 400, HttpSupport.errorJson(s"no such node: ${nodeId.toParseableString}"))
        case Left(why) =>
          HttpSupport.respondJson(exchange, 400, HttpSupport.errorJson(why))
  }

  // ── Utilities ──────────────────────────────────────────────────────────────

  /** Runs `f`, guaranteeing the client a status code rather than a dropped
    * connection (SIGMA §1.19).
    *
    * Catches `Throwable`, not `Exception`. An `Error` escaping a handler leaves
    * `com.sun.net.httpserver` to close the socket with no response, which the
    * client reports as a transport failure — byte-for-byte what a browser shows
    * when a content blocker refuses the request (SIGMA §1.18), and telling those two
    * apart cost an investigation. The realistic case is not exotic:
    * [[staticHandler]] reads the whole frontend bundle into a fresh ~3.75 MB
    * array per request, so `OutOfMemoryError` is reachable under ordinary load.
    *
    * A **fatal** error is answered *and* rethrown: the client still learns the
    * request failed, while a JVM-level condition keeps propagating to the
    * thread's uncaught handler instead of being swallowed here. The exchange is
    * closed explicitly first, because a rethrow skips the server's own cleanup
    * and an unflushed 500 would defeat the purpose.
    *
    * Both paths log. Silence was half the original defect — a handler throwing
    * on every request looked exactly like a server that disliked that endpoint.
    */
  private def handle(f: HttpExchange => Unit): HttpHandler =
    (exchange: HttpExchange) =>
      try f(exchange)
      catch
        // SIGMA F_0092 — a client's mistake, answered with the limit; not a server failure to log.
        case e: HttpSupport.BodyTooLarge =>
          HttpSupport.respondThrowable(exchange, 413, e)
        case NonFatal(e) =>
          HttpSupport.logFailure(exchange, e)
          trySend(exchange, 500)
        case fatal: Throwable =>
          HttpSupport.logFailure(exchange, fatal)
          trySend(exchange, 500)
          try exchange.close() catch case _: Throwable => ()
          throw fatal

  /** Best-effort status-only response. The catch stays narrow deliberately: by
    * this point the headers may already be committed, and a failure here is
    * genuinely nothing to report. */
  private def trySend(exchange: HttpExchange, status: Int): Unit =
    try exchange.sendResponseHeaders(status, -1)
    catch case _: Exception => ()

  /** SIGMA F_0116 — sets [[HmiApi.SecurityHeaders]] on the response before any handler or later
    * filter runs; a handler may still replace one, as the P&ID's does. */
  private val securityHeadersFilter: Filter = new Filter:
    def description(): String = "SIGMA security headers"
    def doFilter(exchange: HttpExchange, chain: Filter.Chain): Unit =
      val headers = exchange.getResponseHeaders
      HmiApi.SecurityHeaders.foreach((name, value) => headers.set(name, value))
      chain.doFilter(exchange)

  /** SIGMA F_0035 — refuses requests a browser was tricked into sending; see
    * [[HmiApi.admits]] for the rule. Answers 403 in the standard envelope. */
  private def originFilter(loopbackBind: Boolean): Filter = new Filter:
    def description(): String = "SIGMA request-origin check"
    def doFilter(exchange: HttpExchange, chain: Filter.Chain): Unit =
      val headers = exchange.getRequestHeaders
      HmiApi.admits(exchange.getRequestMethod, Option(headers.getFirst("Host")),
                    Option(headers.getFirst("Origin")), loopbackBind) match
        case Right(())  => chain.doFilter(exchange)
        case Left(why)  => HttpSupport.respondJson(exchange, 403, HttpSupport.errorJson(why))

  /** A [[Filter]] that admits a request only when its `X-Sigma-Token` header, or the cookie
    * the shell sets (SIGMA F_0117), matches `token`; otherwise short-circuits with 401 and does not
    * invoke the downstream handler. */
  private def tokenFilter(token: String): Filter = new Filter:
    def description(): String = "SIGMA shared-token auth"
    def doFilter(exchange: HttpExchange, chain: Filter.Chain): Unit =
      val headers  = exchange.getRequestHeaders
      val header   = Option(headers.getFirst("X-Sigma-Token"))
      val cookies  = Option(headers.get("Cookie")).map(_.toArray.mkString(";"))
      val cookie   = HmiApi.cookieValue(cookies, HmiApi.tokenCookieName(boundPort))
      if HmiApi.isAuthorized(header, Some(token)) || HmiApi.isAuthorized(cookie, Some(token)) then
        chain.doFilter(exchange)
      else
        val body = """{"error":"unauthorized"}""".getBytes(StandardCharsets.UTF_8)
        exchange.getResponseHeaders.set("Content-Type", "application/json; charset=UTF-8")
        exchange.sendResponseHeaders(401, body.length.toLong)
        val out = exchange.getResponseBody
        out.write(body)
        out.close()

  private def parseNodeId(raw: String): Option[NodeId] =
    val pattern = """ns=(\d+);s=(.+)""".r
    raw match
      case pattern(ns, id) => ns.toIntOption.map(new NodeId(_, id))
      case _               => None

object HmiApi:

  /** SIGMA F_0116 — the policy of every response, the shell's included.
    *
    * `frame-ancestors 'none'` (and `X-Frame-Options` for a browser that predates it) stops a
    * hostile page from framing the HMI and driving same-origin clicks past the origin check.
    * Everything else comes from this server: scripts fall under `default-src 'self'`, so no
    * inline script, no `eval` and no foreign script runs. `style-src` admits inline styles
    * because the shell carries its stylesheet inline and the frontend sets `style`
    * attributes; a style cannot run code. */
  private[hmi] val ShellPolicy: String =
    "default-src 'self'; style-src 'self' 'unsafe-inline'; object-src 'none'; " +
      "base-uri 'none'; form-action 'self'; frame-ancestors 'none'"

  /** SIGMA F_0116 — the policy of a file the user uploaded, served back on this origin (the P&ID).
    * `sandbox` gives a document opened directly an opaque origin and no script, so an SVG
    * with a `<script>` cannot call the API. Shown through `<img>`, as the HMI shows it, an
    * image runs no script and the policy changes nothing. */
  private[hmi] val UploadedFilePolicy: String =
    "sandbox; default-src 'none'; script-src 'none'; style-src 'unsafe-inline'; " +
      "img-src 'self' data:; frame-ancestors 'none'"

  /** SIGMA F_0116 — set on every response before its handler runs. `nosniff` holds each response to
    * its declared type, so a body is never run as a script it was not served as. */
  private[hmi] val SecurityHeaders: Vector[(String, String)] = Vector(
    "Content-Security-Policy" -> ShellPolicy,
    "X-Frame-Options"         -> "DENY",
    "X-Content-Type-Options"  -> "nosniff",
    "Referrer-Policy"         -> "no-referrer"
  )

  /** Put on a stream's queue to end it (SIGMA F_0113); compared by reference, so no frame equals it. */
  private[hmi] val EndOfStream: String = new String("end of stream")

  /** How many `/api/events` streams may be open at once (SIGMA F_0146): a browser tab holds one. */
  val MaxStreams: Int = 16

  /** The threads the server handles requests on besides one per open stream (SIGMA F_0188): every
    * other request is short. */
  val RequestThreads: Int = 48

  /** The JDK's limit on how long a request may take to arrive, in seconds (SIGMA F_0188). It is read
    * once per JVM, when the first `HttpServer` is made, and applies to every server in the JVM,
    * so this library never sets it by itself: an application does, with [[limitRequests]]. A
    * request with no body is complete when its headers are, so the limit never cuts an
    * `/api/events` stream. */
  val MaxReqTimeProperty: String = "sun.net.httpserver.maxReqTime"

  /** The JDK's limit on how many connections one server holds open, idle ones included; it closes
    * another as soon as it is accepted (F_0026). Read when [[MaxReqTimeProperty]] is, and unlimited
    * unless set. */
  val MaxConnectionsProperty: String = "jdk.httpserver.maxConnections"

  /** How long a request may take to arrive, headers and body, before the server drops it
    * (SIGMA F_0188): a slow client otherwise holds one of its threads for as long as it likes. The
    * largest body, a 64 MiB P&ID image, arrives in it at some 4.5 Mbit/s. */
  val RequestTimeSeconds: Int = 120

  /** How many connections the server holds open (F_0026): a browser opens some six, and beyond the
    * [[MaxStreams]] + [[RequestThreads]] being served the others wait for a thread. */
  val MaxConnections: Int = 256

  /** Set the JVM's limits on requests, [[RequestTimeSeconds]] and [[MaxConnections]], leaving one that
    * is already set, as `-D` on the command line does (F_0026).
    *
    * For an application to call before the JVM's first `HttpServer`, which reads them once for every
    * server in it. `sigma ui` and [[HmiMain]] do. */
  def limitRequests(): Unit =
    requestLimits(sys.props.get).foreach((name, value) => sys.props.update(name, value))   // get-ok: Map.get as the lookup

  /** The properties [[limitRequests]] sets, given what is set now. */
  private[hmi] def requestLimits(current: String => Option[String]): Vector[(String, String)] =
    Vector(
      MaxReqTimeProperty     -> RequestTimeSeconds.toString,
      MaxConnectionsProperty -> MaxConnections.toString
    ).filter((name, _) => current(name).isEmpty)

  /** A pool of at most `threads` threads, which end after a minute idle; a request beyond them
    * waits for one. */
  private[hmi] def requestPool(threads: Int): ThreadPoolExecutor =
    val pool = new ThreadPoolExecutor(threads, threads, 60L, TimeUnit.SECONDS, new LinkedBlockingQueue[Runnable]())
    pool.allowCoreThreadTimeOut(true)
    pool

  /** How many frames one stream may hold unsent (SIGMA F_0146): at the ~160 PackTags frames a second a
    * phased unit produces, some twenty-five seconds of a client not reading. */
  val StreamCapacity: Int = 4096

  /** What a stream sends when it has had nothing to send for a while, so a proxy keeps it open. */
  private[hmi] val Keepalive: String = ": keepalive\n\n"

  /** What a write is answered while nothing is connected (F_0027). */
  private[hmi] val NoConnection: String = "no live connection: start a simulation first"

  /** One open `/api/events` stream's unsent frames (SIGMA F_0146).
    *
    * Bounded: a frame that does not fit ends the stream, rather than queueing without limit
    * behind a client that stopped reading (a suspended laptop, a stuck proxy). Ending never
    * blocks, so [[HmiApi.nodesChanged]] cannot wait on a full queue. The browser's
    * `EventSource` reconnects on its own and starts from the current values. */
  private[hmi] final class EventStream(capacity: Int):
    private val queue = new LinkedBlockingQueue[String](capacity)
    private val ended = new AtomicBoolean(false)
    private var writer: Option[Thread] = None   // the thread inside `write`; read and set under this lock

    /** Run `send`, which writes one frame to the client, unless the stream has ended (F_0027).
      *
      * A client that stopped reading blocks it once the connection's buffers are full, for as long
      * as it likes. [[end]] then interrupts it, which closes the connection's channel and makes
      * `send` fail; the interrupt does not outlive this call. */
    def write(send: => Unit): Unit =
      val open = synchronized {
        if !isEnded then writer = Some(Thread.currentThread())
        writer.isDefined
      }
      if open then
        try send
        finally synchronized {
          writer = None
          if isEnded then { val _ = Thread.interrupted() }
        }

    /** Queue `frame`; a frame that does not fit ends the stream. */
    def push(frame: String): Unit =
      if !isEnded && !queue.offer(frame) then end()

    /** End the stream: what is queued is dropped, and the writer stops at its next frame, or at
      * once when it is blocked in [[write]]. */
    def end(): Unit =
      if ended.compareAndSet(false, true) then
        queue.clear()
        val _ = queue.offer(EndOfStream)
        synchronized(writer.foreach(_.interrupt()))

    def isEnded: Boolean = ended.get // get-ok: AtomicBoolean.get, not Option.get

    /** The next frame to send, waiting up to `timeoutMs`; a keepalive when none came; `None` once
      * the stream has ended. */
    def next(timeoutMs: Long): Option[String] =
      if isEnded then None
      else
        // poll answers null on timeout: absorbed at the boundary (SIGMA F_0021).
        val frame = Option(queue.poll(timeoutMs, TimeUnit.MILLISECONDS)).getOrElse(Keepalive)
        Option.when(!(frame eq EndOfStream) && !isEnded)(frame)

  /** One `/api/events` frame, `{nodeId, value}`, in the shape `MonitoringService` parses.
    *
    * SIGMA F_0154 — the node id is escaped as the value is: it carries model names, which are free
    * text, and a raw quote, backslash or newline made every frame of that node invalid JSON.
    * The value stays a fragment of its own so a Float prints as itself, not widened to Double. */
  private[hmi] def toSseEvent(nodeId: NodeId, dv: DataValue): String =
    val nodeIdStr = s"ns=${nodeId.getNamespaceIndex.intValue};s=${nodeId.getIdentifier}"
    val valueJson = Option(dv.getValue).flatMap(v => Option(v.getValue)) match
      case Some(b: java.lang.Boolean) => if b then "true" else "false"
      // SIGMA F_0187 — NaN and Infinity are no JSON: a non-finite value is written as no value is.
      case Some(f: java.lang.Float)   => if f.isNaN || f.isInfinite then "null" else f.toString
      case Some(d: java.lang.Double)  => if d.isNaN || d.isInfinite then "null" else d.toString
      // M42.18 — the PackTags nodes are Int32. As `other` this became a JSON
      // string, which the browser's frame parser drops, so every PackTag read as
      // silence; a number is a number whatever its width.
      case Some(n: java.lang.Number)  => n.toString
      // SIGMA F_0014 — a Str parameter's text, escaped: it was interpolated raw, so a quote broke the frame.
      case Some(other)                => ujson.Str(other.toString).render()
      case None                       => "null"
    s"""data: {"nodeId":${ujson.Str(nodeIdStr).render()},"value":$valueJson}\n\n"""

  /** The value of a `POST /api/write`: `true`/`false` (any case) or a finite
    * number. Anything else is `None`, which the handler answers with 400 — it
    * used to end in `toFloat`, so `value=abc` threw and became a 500.
    *
    * A number is written as a `Float`: the SIGMA namespace exposes analogue
    * tags as `Float` (`AI`/`AO`) and digital ones as `Boolean`, so these two
    * shapes cover what the live command panel addresses. */
  private[hmi] def parseValue(raw: String): Option[AnyRef] =
    raw.trim.toLowerCase match
      case "true"  => Some(java.lang.Boolean.TRUE)
      case "false" => Some(java.lang.Boolean.FALSE)
      case n       => n.toFloatOption.filter(f => !f.isNaN && !f.isInfinite).map(java.lang.Float.valueOf)

  private val Int32NodeId   = new NodeId(0, 6)
  private val BooleanNodeId = new NodeId(0, 1)
  private[hmi] val StringNodeId = new NodeId(0, 12)

  /** A parsed value as the target node's DataType wants it (M42.18): a number to
    * an Int32 node is rounded, a number to a Boolean node is non-zero, a boolean
    * to an Int32 node is 0/1; anything else is written as parsed. */
  private[hmi] def coerce(value: AnyRef, dataType: NodeId): AnyRef = (value, dataType) match
    case (f: java.lang.Float,   `Int32NodeId`)   => java.lang.Integer.valueOf(math.round(f.floatValue))
    case (f: java.lang.Float,   `BooleanNodeId`) => java.lang.Boolean.valueOf(f.floatValue != 0.0f)
    case (b: java.lang.Boolean, `Int32NodeId`)   => java.lang.Integer.valueOf(if b then 1 else 0)
    case _                                       => value

  /** Anchor a (already URI-normalized) request path under `/sigma-ui/`.
    *
    * Returns the path only when it resolves to a resource genuinely under the
    * static prefix, so a traversal attempt such as `/sigma-ui/../hmi/index.html`
    * (which normalizes to `/hmi/index.html`) is rejected with `None`. */
  private[hmi] def safeStaticPath(normalizedPath: String): Option[String] =
    Option.when(normalizedPath.startsWith("/sigma-ui/") && !normalizedPath.contains(".."))(normalizedPath)

  /** Decide whether a request is authorized.
    *
    * When no token is configured (`expected == None`), auth is disabled and every
    * request is admitted.  Otherwise the request must carry exactly the expected
    * token, and an empty one is never it (SIGMA F_0133). */
  private[hmi] def isAuthorized(provided: Option[String], expected: Option[String]): Boolean =
    expected match
      case None    => true
      // Constant-time (SIGMA F_0035): String equality returns at the first differing
      // byte, which leaks how much of a guess was right.
      case Some(t) => provided.exists(p => p.nonEmpty &&
        java.security.MessageDigest.isEqual(p.getBytes(StandardCharsets.UTF_8), t.getBytes(StandardCharsets.UTF_8)))

  /** SIGMA F_0117 — the cookie that carries the token for the browser's own calls. Named by port: a
    * browser does not scope a cookie by port, so two HMIs on one host would otherwise
    * overwrite each other's. */
  private[hmi] def tokenCookieName(port: Int): String = s"sigma_token_$port"

  /** The `Set-Cookie` value the shell answers a right `?token=` with. `HttpOnly` keeps it from
    * scripts; `SameSite=Strict` keeps another site's requests from carrying it. No `Secure`:
    * the HMI serves plain HTTP. */
  private[hmi] def tokenCookie(port: Int, token: String): String =
    s"${tokenCookieName(port)}=${java.net.URLEncoder.encode(token, StandardCharsets.UTF_8)}; " +
      "Path=/; HttpOnly; SameSite=Strict"

  /** The URL-decoded value of cookie `name` in a `Cookie` header; `None` when it is absent or
    * not decodable. */
  private[hmi] def cookieValue(header: Option[String], name: String): Option[String] =
    header.toVector.flatMap(_.split(';').toVector).map(_.trim)
      .collectFirst { case pair if pair.startsWith(s"$name=") => pair.drop(name.length + 1) }
      .flatMap(v => scala.util.Try(java.net.URLDecoder.decode(v, StandardCharsets.UTF_8)).toOption)

  private val LoopbackNames = OpcServerConfig.LoopbackNames

  /** Whether the server is bound to loopback only — the default posture. */
  private[hmi] def isLoopback(bindHost: String): Boolean = OpcServerConfig.isLoopback(bindHost)

  /** The host name of a `Host` header or of an origin's authority, without port.
    * `[::1]:8080` keeps its brackets, so it compares equal to the bare form. */
  private def hostName(authority: String): String =
    val a = authority.trim.toLowerCase
    if a.startsWith("[") then a.takeWhile(_ != ']') + "]"
    else a.takeWhile(_ != ':')

  /** SIGMA F_0035 — whether a request to a data/mutation context is admitted.
    *
    * A loopback bind keeps the network out, not a browser on the same machine,
    * and with the default `authToken = None` nothing else stood in the way. Two
    * attacks, two checks:
    *
    *  - **DNS rebinding** — a hostile page whose name resolves to 127.0.0.1 is
    *    same-origin with itself, so the browser lets it read and write freely.
    *    Its requests still carry *its* name in `Host`. While the bind is
    *    loopback, only loopback names are admitted. On a widened bind the server
    *    cannot know its own public names, and the token is the protection there.
    *  - **Cross-site requests** — any page can POST a form or a `text/plain`
    *    body cross-origin without a preflight. A mutating request whose `Origin`
    *    is present and is not this server's own `Host` is refused, on every bind.
    *
    * Absent headers are admitted: a browser always sends `Host`, and sends
    * `Origin` on every cross-origin POST, so a request without them did not come
    * from a page — it is the CLI, a script, or a test. `Origin: null` (sandboxed
    * frames, `file:` pages) is refused on a mutation: it is a page, and not ours.
    */
  private[hmi] def admits(method: String, host: Option[String], origin: Option[String],
                          loopbackBind: Boolean): Either[String, Unit] =
    val hostOk = host.forall(h => !loopbackBind || LoopbackNames.contains(hostName(h)))
    val mutating = !Set("GET", "HEAD", "OPTIONS").contains(method.toUpperCase)
    def sameOrigin(o: String): Boolean =
      scala.util.Try(java.net.URI.create(o).getRawAuthority).toOption.flatMap(Option(_))
        .exists(auth => host.exists(_.trim.equalsIgnoreCase(auth)))
    if !hostOk then
      Left(s"Host '${host.getOrElse("")}' is not this server's: the HMI is bound to loopback")
    else if mutating && origin.exists(o => !sameOrigin(o)) then
      Left(s"cross-origin request from '${origin.getOrElse("")}' refused")
    else Right(())
