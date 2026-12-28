package it.grypho.scala.sigma.hmi.e2e

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.net.{InetSocketAddress, ServerSocket}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.net.URI

/** Covers the browser-safe port search (SIGMA §1.17).
  *
  * Deliberately **not** named `*E2ESpec`: it needs no browser, so it belongs in
  * `sbt test` alongside the other JVM suites rather than behind `e2eTest`. The
  * failure it guards against is rare by nature — waiting for the OS to hand out
  * a blocked port would test nothing — so the search is driven through its
  * `blocked` seam instead.
  */
class BrowserPortsSpec extends AnyFunSpec with Matchers:

  /** True when nothing listens on `port`. The probe keeps the platform's default
    * `SO_REUSEADDR` (F_0044): switched off, Linux also refuses the bind for a closed
    * connection still in TIME_WAIT, which every server that has answered a request leaves. */
  private def isFree(port: Int): Boolean =
    try
      val probe = new ServerSocket()
      try
        probe.bind(new InetSocketAddress("127.0.0.1", port))
        true
      finally probe.close()
    catch case _: Throwable => false

  private def httpStatus(port: Int, path: String): Int =
    val req = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port$path")).GET().build()
    HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString()).statusCode()

  describe("the blocked-port list"):

    // 1720 is the port actually observed failing, so it is the one case that
    // must never regress; the others sample the list's range.
    it("contains the ports Firefox is known to refuse"):
      for p <- Seq(1720, 25, 6000, 6667, 10080, 1, 2049) do
        withClue(s"port $p: ") { BrowserPorts.isBlocked(p) shouldBe true }

    it("leaves ordinary ports alone, including the whole dynamic range"):
      for p <- Seq(8080, 4840, 49152, 55000, 65535) do
        withClue(s"port $p: ") { BrowserPorts.isBlocked(p) shouldBe false }

  describe("startOnConnectablePort"):

    it("returns a started server on a port no browser blocks"):
      val hmi = BrowserPorts.startOnConnectablePort(E2EFixture.project)
      try
        BrowserPorts.isBlocked(hmi.boundPort) shouldBe false
        httpStatus(hmi.boundPort, "/api/project") shouldBe 200
      finally hmi.stop()

    it("rebinds when the OS hands out a blocked port, and releases the rejects"):
      // Rejects the first two ports the OS assigns, whatever they are — the
      // situation SIGMA §1.17 describes, made deterministic.
      var seen = List.empty[Int]
      val blocked = (p: Int) =>
        seen = seen :+ p
        seen.size <= 2

      val hmi = BrowserPorts.startOnConnectablePort(E2EFixture.project, blocked, maxAttempts = 8, token = None)
      try
        seen should have size 3
        hmi.boundPort shouldBe seen.last
        seen.take(2) should not contain hmi.boundPort
        httpStatus(hmi.boundPort, "/api/project") shouldBe 200
        // The two rejected servers must be stopped, not merely abandoned: a
        // leaked HttpServer holds its port and a thread pool for the whole run.
        for p <- seen.take(2) do
          withClue(s"rejected port $p should have been released: ") { isFree(p) shouldBe true }
      finally hmi.stop()

    it("fails loudly rather than returning a blocked port when every attempt is blocked"):
      var attempts = List.empty[Int]
      val blocked = (p: Int) => { attempts = attempts :+ p; true }

      val thrown = intercept[IllegalStateException] {
        BrowserPorts.startOnConnectablePort(E2EFixture.project, blocked, maxAttempts = 3, token = None)
      }
      thrown.getMessage should include("3 binds")
      attempts should have size 3
      // Every server started during a failed search is still torn down.
      for p <- attempts do
        withClue(s"port $p after a failed search: ") { isFree(p) shouldBe true }

    it("holds each rejected port while searching, so the OS cannot re-offer it"):
      // The retry only helps if the blocked port is kept bound until the search
      // ends; releasing it immediately would let the OS hand back the same
      // number and the loop could spin without making progress.
      var seen = List.empty[Int]
      val blocked = (p: Int) =>
        seen = seen :+ p
        seen.size <= 4

      val hmi = BrowserPorts.startOnConnectablePort(E2EFixture.project, blocked, maxAttempts = 8, token = None)
      try seen.distinct should have size seen.size
      finally hmi.stop()

  describe("the browser fixture"):

    // The regression guard that matters: `withBrowser` needs a browser and so
    // cannot run here, but it binds through `withServer`, which can — so the
    // port choice every e2e spec depends on is asserted by `sbt test`.
    it("binds the e2e server on a port a browser will connect to"):
      var port = 0
      BrowserFixture.withServer(E2EFixture.project) { hmi =>
        port = hmi.boundPort
        BrowserPorts.isBlocked(port) shouldBe false
        httpStatus(port, "/api/project") shouldBe 200
      }
      withClue("withServer must stop the server it started: ") { isFree(port) shouldBe true }

    // The other half of `isFree`: it must still tell a server that was never stopped.
    it("finds the port taken while the server is up"):
      BrowserFixture.withServer(E2EFixture.project) { hmi =>
        httpStatus(hmi.boundPort, "/api/project") shouldBe 200
        isFree(hmi.boundPort) shouldBe false
      }
