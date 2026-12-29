package it.grypho.scala.sigma.hmi

import com.sun.net.httpserver.HttpServer
import it.grypho.scala.sigma.comm.{OpcClient, OpcSecurity}
import it.grypho.scala.sigma.hmi.project.TestProjectFixture
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.io.PrintWriter
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.net.{InetAddress, InetSocketAddress, ServerSocket, Socket, URI}
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}

/** F_0027 - live values that cannot be served say so: without a connection a stream is refused for
  * good and a write is told why, a client that stopped reading is let go, and a port already taken
  * is reported to whoever starts the simulation. */
class LiveStreamFailureSpec extends AnyFunSpec with Matchers:

  private val http = HttpClient.newHttpClient()

  private def send(port: Int, method: String, path: String, body: String = ""): HttpResponse[String] =
    http.send(
      HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port$path"))
        .timeout(java.time.Duration.ofSeconds(30))
        .method(method, HttpRequest.BodyPublishers.ofString(body)).build(),
      HttpResponse.BodyHandlers.ofString())

  private def withServer[A](opcPort: Int)(body: HmiServer => A): A =
    val hmi = new HmiServer(TestProjectFixture.project, None, port = 0,
      simOpcEndpoint = s"opc.tcp://127.0.0.1:$opcPort/sigma")
    hmi.start()
    try body(hmi) finally hmi.stop()

  describe("with nothing connected"):

    it("answers /api/events with 204, which tells an EventSource not to come back"):
      withServer(opcPort = 1) { hmi =>
        send(hmi.boundPort, "GET", "/api/events").statusCode shouldBe 204
      }

    it("answers a write with 409 and the reason"):
      withServer(opcPort = 1) { hmi =>
        val r = send(hmi.boundPort, "POST", "/api/write", "nodeId=ns%3D2%3Bs%3Dcell&value=1")
        r.statusCode shouldBe 409
        ujson.read(r.body)("error").str should include("start a simulation")
      }

    it("still answers a write it cannot read with 400"):
      withServer(opcPort = 1) { hmi =>
        send(hmi.boundPort, "POST", "/api/write", "value=1").statusCode shouldBe 400
      }

  describe("a simulation whose port is taken"):

    it("is refused with the address, and starts once the port is free"):
      val taken = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
      withServer(taken.getLocalPort) { hmi =>
        val start = """{"cell":"cell1","unit":"U-01","phase":"fill"}"""
        val refused =
          try send(hmi.boundPort, "POST", "/api/sim/start", start)
          finally taken.close()
        withClue(refused.body):
          refused.statusCode shouldBe 400
          ujson.read(refused.body)("error").str should include(s"cannot listen on 127.0.0.1:${taken.getLocalPort}")
        hmi.sim.isRunning shouldBe false
        val started = send(hmi.boundPort, "POST", "/api/sim/start", start)
        withClue(started.body)(started.statusCode shouldBe 200)
      }

  describe("SimController.bindFailure"):

    it("finds the reason under what the server wraps it in, and nothing in another failure"):
      val bind = new java.net.BindException("Address already in use")
      SimController.bindFailure(new RuntimeException(new java.util.concurrent.ExecutionException(bind))) shouldBe
        Some("Address already in use")
      SimController.bindFailure(new IllegalStateException("no")) shouldBe None

  describe("HmiApi.EventStream.write"):

    // Over the JDK's own server and a socket nobody reads: what blocks a stream for real.
    it("is let go by end() when the client has stopped reading, and leaves no interrupt behind"):
      val stream      = new HmiApi.EventStream(4)
      val writes      = new AtomicInteger(0)
      val released    = new CountDownLatch(1)
      val interrupted = new AtomicBoolean(true)
      val server      = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
      val pool        = HmiApi.requestPool(2)
      server.setExecutor(pool)
      server.createContext("/", exchange => {
        exchange.sendResponseHeaders(200, 0)
        val out   = exchange.getResponseBody
        val chunk = new Array[Byte](64 * 1024)
        try while !stream.isEnded do stream.write { out.write(chunk); out.flush(); val _ = writes.incrementAndGet() }
        catch case _: java.io.IOException => ()
        finally
          interrupted.set(Thread.currentThread().isInterrupted)
          released.countDown()
      })
      server.start()
      val client = new Socket("127.0.0.1", server.getAddress.getPort)
      try
        val out = new PrintWriter(client.getOutputStream, false)
        out.print("GET / HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
        out.flush()
        // Blocked: at least one write went through, and none has for a second.
        var last     = -1
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (writes.get != last || last < 1) && System.nanoTime() < deadline do
          last = writes.get
          Thread.sleep(1000)
        released.getCount shouldBe 1L
        stream.end()
        withClue("the writer is still blocked: ")(released.await(5, TimeUnit.SECONDS) shouldBe true)
        interrupted.get shouldBe false
      finally
        client.close()
        server.stop(0)
        val _ = pool.shutdownNow()

    it("sends nothing once the stream has ended"):
      val stream = new HmiApi.EventStream(4)
      stream.end()
      var sent = false
      stream.write { sent = true }
      sent shouldBe false
