package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.io.{BufferedReader, InputStreamReader, PrintWriter}
import java.net.Socket
import java.nio.charset.StandardCharsets

/** SIGMA F_0035 — a loopback bind keeps the network out, not a browser on the same
  * machine. These pin the request-origin check that closes DNS rebinding and
  * cross-site requests, and the constant-time token comparison. */
class HmiApiOriginSpec extends AnyFunSpec with Matchers:

  private def admits(method: String, host: String = null, origin: String = null, loopback: Boolean = true) =
    HmiApi.admits(method, Option(host), Option(origin), loopback)

  describe("HmiApi.admits — DNS rebinding"):

    it("admits every loopback spelling of Host on a loopback bind"):
      Seq("127.0.0.1:8080", "localhost:8080", "LOCALHOST", "[::1]:8080", "127.0.0.1")
        .foreach(h => withClue(h)(admits("GET", h) shouldBe Right(())))

    it("refuses a foreign Host on a loopback bind, even for a read"):
      admits("GET", "attacker.example:8080").isLeft shouldBe true

    it("does not restrict Host on a widened bind, where the token is the protection"):
      admits("GET", "plant-hmi.lan:8080", loopback = false) shouldBe Right(())

  describe("HmiApi.admits — cross-site requests"):

    it("admits a same-origin POST, as the bundled UI sends it"):
      admits("POST", "127.0.0.1:8080", "http://127.0.0.1:8080") shouldBe Right(())

    it("refuses a POST from another origin, on any bind"):
      admits("POST", "127.0.0.1:8080", "https://evil.example").isLeft shouldBe true
      admits("POST", "plant-hmi.lan:8080", "https://evil.example", loopback = false).isLeft shouldBe true

    it("refuses a POST from another port on the same host — a different origin"):
      admits("POST", "127.0.0.1:8080", "http://127.0.0.1:3000").isLeft shouldBe true

    it("refuses Origin: null on a mutation — a sandboxed or file: page"):
      admits("DELETE", "127.0.0.1:8080", "null").isLeft shouldBe true

    it("admits a request with no Origin — the CLI, a script, a test"):
      admits("POST", "127.0.0.1:8080") shouldBe Right(())
      admits("POST") shouldBe Right(())

    it("leaves reads to the same-origin policy"):
      admits("GET", "127.0.0.1:8080", "https://evil.example") shouldBe Right(())

  describe("HmiApi.isAuthorized"):

    it("still admits exactly the configured token, now compared in constant time"):
      HmiApi.isAuthorized(Some("s3cret"), Some("s3cret")) shouldBe true
      HmiApi.isAuthorized(Some("s3cre"), Some("s3cret")) shouldBe false
      HmiApi.isAuthorized(None, Some("s3cret")) shouldBe false
      HmiApi.isAuthorized(None, None) shouldBe true

  describe("the filter, on a running server"):

    /** Status code of a bodiless POST /api/write with the given headers. Raw
      * socket because java.net.http refuses to set Host. Admitted, the handler
      * answers 400 ("missing nodeId") without touching OPC; refused, 403. */
    def status(port: Int, host: String, origin: Option[String]): Int =
      val s = new Socket("127.0.0.1", port)
      try
        s.setSoTimeout(5000)
        val out = new PrintWriter(s.getOutputStream, false)
        out.print(s"POST /api/write HTTP/1.1\r\nHost: $host\r\n" +
                  origin.map(o => s"Origin: $o\r\n").getOrElse("") +
                  "Content-Length: 0\r\nConnection: close\r\n\r\n")
        out.flush()
        val line = new BufferedReader(new InputStreamReader(s.getInputStream, StandardCharsets.UTF_8)).readLine()
        line.split(' ')(1).toInt
      finally s.close()

    def withServer[A](body: Int => A): A =
      val hmi = new HmiServer(SigmaProject(cells = Vector.empty), None, port = 0)
      hmi.start()
      try body(hmi.boundPort) finally hmi.stop()

    it("admits the UI's own same-origin request"):
      withServer { port =>
        status(port, s"127.0.0.1:$port", Some(s"http://127.0.0.1:$port")) shouldBe 400
      }

    it("refuses a rebound Host with 403, though no token is configured"):
      withServer { port =>
        status(port, s"attacker.example:$port", None) shouldBe 403
      }

    it("refuses a cross-site POST with 403, though no token is configured"):
      withServer { port =>
        status(port, s"127.0.0.1:$port", Some("https://evil.example")) shouldBe 403
      }
