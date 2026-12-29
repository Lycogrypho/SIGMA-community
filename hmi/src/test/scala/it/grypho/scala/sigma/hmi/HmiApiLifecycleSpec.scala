package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.{OpcClient, OpcSecurity}

import com.sun.net.httpserver.HttpExchange
import it.grypho.scala.sigma.hmi.project.TestProjectFixture
import org.scalatest.funspec.AnyFunSpec

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}

/** Verifies that [[HmiApi]] / [[HmiServer]] start and stop cleanly and that the
  * thread-pool executor is properly released so a restart on the same port
  * succeeds without "address already in use" or leaked threads.
  */
class HmiApiLifecycleSpec extends AnyFunSpec:

  // port = 0 throughout: Windows' dynamic port range covers the whole 1024+
  // space, so any hardcoded port can be handed to an outbound socket mid-run
  // and make bind fail under load (SIGMA §1.11). Read the real port back after start.
  private def httpStatus(boundPort: Int, path: String): Int =
    val http = HttpClient.newHttpClient()
    val req  = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$boundPort$path")).GET().build()
    http.send(req, HttpResponse.BodyHandlers.ofString()).statusCode()

  describe("HmiApi executor lifecycle"):

    it("responds to requests while running"):
      val server = new HmiServer(TestProjectFixture.project, None, port = 0)
      server.start()
      try assert(httpStatus(server.boundPort, "/api/project") == 200)
      finally server.stop()

    it("reports the OS-assigned port after start and the configured one before"):
      val server = new HmiServer(TestProjectFixture.project, None, port = 0)
      assert(server.boundPort == 0, "before start there is no bound port yet")
      server.start()
      try
        assert(server.boundPort > 0, "after start the real port must be readable")
        assert(server.url == s"http://127.0.0.1:${server.boundPort}/")
      finally server.stop()

    it("can restart on the same port after stop (executor shut down, port released)"):
      // Deliberately re-binds one *fixed* port: that is the property under test,
      // so it cannot use port 0 (which would hand out a different port each
      // start). The number comes from an OS assignment rather than a literal, so
      // it is known free at the moment it is claimed.
      val probe = new HmiServer(TestProjectFixture.project, None, port = 0)
      probe.start()
      val reused = probe.boundPort
      probe.stop()

      val server = new HmiServer(TestProjectFixture.project, None, port = reused)
      server.start()
      server.stop()
      server.start()
      try
        assert(server.boundPort == reused, "restart must rebind the same port")
        assert(httpStatus(reused, "/api/project") == 200, "server should respond after restart")
      finally server.stop()

    // SIGMA F_0188 — a slow client holds a pool thread while its headers arrive; a cached pool gave
    // every one a thread, without bound.
    it("handles requests on a pool bounded by the streams and the other requests"):
      val api = new HmiApi(OpcTestClient("opc.tcp://127.0.0.1:4840/unused"), port = 0,
        maxStreams = 3)
      api.start()
      try api.executor match
        case Some(p: java.util.concurrent.ThreadPoolExecutor) =>
          assert(p.getMaximumPoolSize == 3 + HmiApi.RequestThreads)
          assert(p.allowsCoreThreadTimeOut, "idle threads end")
        case other => fail(s"not a bounded pool: $other")
      finally api.stop()

    it("stop is idempotent — calling stop twice does not throw"):
      val server = new HmiServer(TestProjectFixture.project, None, port = 0)
      server.start()
      server.stop()
      server.stop()

  // SIGMA §1.19. The contract is narrow and worth stating: a handler that blows up
  // owes the client a *status code*. Dropping the socket instead is not merely
  // impolite — it is byte-for-byte what SIGMA §1.18's content blocker looked like from
  // the browser, and telling those two apart cost an investigation.
  describe("a handler that throws (SIGMA §1.19)"):

    /** An [[HmiApi]] on an OS-assigned port whose `/api/project` handler always
      * throws. The OPC endpoint is never connected — these tests exercise the
      * handler wrapper, which runs long before any OPC call. */
    def withFailingHandler[A](boom: () => Unit)(body: Int => A): A =
      val api = new HmiApi(
        OpcTestClient("opc.tcp://127.0.0.1:4840/unused"),
        port = 0,
        projectHandler = Some((_: HttpExchange) => boom())
      )
      api.start()
      try body(api.boundPort)
      finally api.stop()

    // An Exception already answered 500 before SIGMA §1.19; kept so the fix is shown
    // not to have moved the case that worked.
    it("answers 500 for an Exception"):
      withFailingHandler(() => throw new RuntimeException("boom")) { p =>
        assert(httpStatus(p, "/api/project") == 500)
      }

    // The regression that matters. `OutOfMemoryError` is a VirtualMachineError,
    // so `catch case e: Exception` let it past — and it is reachable in ordinary
    // use, because every bundle request allocates a fresh ~3.75 MB array.
    it("answers 500 for an Error rather than dropping the connection"):
      for e <- Seq(
                 () => throw new OutOfMemoryError("simulated"),
                 () => throw new StackOverflowError("simulated"),
                 () => throw new AssertionError("simulated")
               )
      do withFailingHandler(e) { p =>
        withClue("a dropped socket surfaces as an IOException from the client, not a status: "):
          assert(httpStatus(p, "/api/project") == 500)
      }

    // A fatal error is rethrown after the response, so it reaches the pool
    // thread's uncaught handler. That must cost one worker, not the server.
    it("keeps serving other routes after a fatal error killed a worker thread"):
      withFailingHandler(() => throw new OutOfMemoryError("simulated")) { p =>
        assert(httpStatus(p, "/api/project") == 500)
        assert(httpStatus(p, "/") == 200, "the UI shell must still be served")
        assert(httpStatus(p, "/api/project") == 500, "and the failing route still answers")
      }

    // SIGMA F_0188 — a route's own catch answered 500 with the exception's message, which can carry
    // an absolute path or a project's content; the client gets a generic one, the log the detail.
    it("answers a route's 500 without the exception's message"):
      val secret = "cannot read C:\\Users\\someone\\plant\\project.json"
      val server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0)
      server.createContext("/api/pid", new LayoutApi(() => throw new IllegalStateException(secret), new AnyRef).pidHandler)
      server.start()
      try
        val resp = java.net.http.HttpClient.newHttpClient().send(
          java.net.http.HttpRequest.newBuilder(java.net.URI.create(s"http://127.0.0.1:${server.getAddress.getPort}/api/pid")).GET().build(),
          java.net.http.HttpResponse.BodyHandlers.ofString())
        assert(resp.statusCode() == 500)
        assert(!resp.body().contains("someone"), resp.body())
        assert(resp.body().contains(HttpSupport.InternalErrorMessage), resp.body())
      finally server.stop(0)

  describe("HmiApi.safeStaticPath (traversal guard)"):

    it("accepts a normal path under /sigma-ui/"):
      assert(HmiApi.safeStaticPath("/sigma-ui/main.js").contains("/sigma-ui/main.js"))

    it("rejects a path outside /sigma-ui/ (post-normalization escape)"):
      // A request /sigma-ui/../hmi/index.html normalizes to /hmi/index.html.
      assert(HmiApi.safeStaticPath("/hmi/index.html").isEmpty)

    it("rejects the root path"):
      assert(HmiApi.safeStaticPath("/").isEmpty)

    it("rejects a residual '..' segment defensively"):
      assert(HmiApi.safeStaticPath("/sigma-ui/../secret").isEmpty)

  describe("HmiApi.isAuthorized (token guard logic)"):

    it("admits any request when no token is configured"):
      assert(HmiApi.isAuthorized(None, None))
      assert(HmiApi.isAuthorized(Some("anything"), None))

    it("admits only the exact token when one is configured"):
      assert(HmiApi.isAuthorized(Some("s3cret"), Some("s3cret")))

    it("rejects a missing or wrong token when one is configured"):
      assert(!HmiApi.isAuthorized(None, Some("s3cret")))
      assert(!HmiApi.isAuthorized(Some("nope"), Some("s3cret")))

    // SIGMA F_0133 — `sigma ui --token "$UNSET"` configured an empty token, which an empty
    // `Cookie: sigma_token_<port>=` matched: auth reported on, and every request admitted.
    it("never admits an empty token, even against an empty configured one"):
      assert(!HmiApi.isAuthorized(Some(""), Some("")))
      assert(!HmiApi.isAuthorized(Some(""), Some("s3cret")))

    it("refuses a blank configured token at construction"):
      for blank <- Seq("", "   ") do
        assertThrows[IllegalArgumentException]:
          new HmiServer(TestProjectFixture.project, None, port = 0, authToken = Some(blank))

  describe("shared-token auth (integration)"):

    def send(boundPort: Int, path: String, token: Option[String]): Int =
      val http = HttpClient.newHttpClient()
      val b    = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$boundPort$path")).GET()
      token.foreach(t => b.header("X-Sigma-Token", t))
      http.send(b.build(), HttpResponse.BodyHandlers.ofString()).statusCode()

    it("guards the data/mutation contexts but leaves the UI shell open"):
      val server = new HmiServer(TestProjectFixture.project, None, port = 0, authToken = Some("s3cret"))
      server.start()
      val p = server.boundPort
      try
        assert(send(p, "/api/project", None)           == 401, "missing token → 401")
        assert(send(p, "/api/project", Some("wrong"))  == 401, "wrong token → 401")
        assert(send(p, "/api/project", Some("s3cret")) == 200, "correct token → 200")
        assert(send(p, "/", None)                      == 200, "UI shell stays open")
        assert(send(p, "/logo.svg", None)              == 200, "logo stays open")
      finally server.stop()

    it("without a configured token, no header is required"):
      val server = new HmiServer(TestProjectFixture.project, None, port = 0)
      server.start()
      try assert(send(server.boundPort, "/api/project", None) == 200)
      finally server.stop()

  describe("shell assets"):

    // The `/` context is a catch-all, so a missing `/logo.svg` route would not
    // 404 — it would quietly serve index.html, and the toolbar would show a
    // broken image. Assert the content type, not just the status.
    it("serves the logo as SVG rather than falling through to index.html"):
      val server = new HmiServer(TestProjectFixture.project, None, port = 0)
      server.start()
      try
        val resp = HttpClient.newHttpClient().send(
          HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:${server.boundPort}/logo.svg")).GET().build(),
          HttpResponse.BodyHandlers.ofString()
        )
        assert(resp.statusCode() == 200)
        assert(resp.headers().firstValue("Content-Type").orElse("") == "image/svg+xml")
        assert(resp.body().contains("<svg"), "body should be the SVG, not the HTML shell")
      finally server.stop()
