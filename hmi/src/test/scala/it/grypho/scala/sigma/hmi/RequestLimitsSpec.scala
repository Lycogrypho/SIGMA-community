package it.grypho.scala.sigma.hmi

import com.sun.net.httpserver.HttpHandler
import it.grypho.scala.sigma.comm.{OpcClient, OpcSecurity}
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayOutputStream, PrintStream}
import java.net.{HttpURLConnection, Socket, SocketTimeoutException, URI}
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** F_0026 - what an HMI reached over a network keeps to itself, and what it admits: the token never
  * reaches the log, and the connections it holds are bounded.
  */
class RequestLimitsSpec extends AnyFunSpec with Matchers:

  /** What the server logs while `path` is asked of an HMI whose project handler is `handler`. */
  private def logged(path: String)(handler: HttpHandler): String =
    val client = new OpcClient("opc.tcp://127.0.0.1:1", OpcSecurity.anonymous)
    val api    = new HmiApi(client, port = 0, projectHandler = Some(handler))
    val buf    = new ByteArrayOutputStream()
    val before = System.err
    api.start()
    System.setErr(new PrintStream(buf, true, StandardCharsets.UTF_8))
    try
      val c = URI.create(s"http://127.0.0.1:${api.boundPort}$path").toURL.openConnection()
        .asInstanceOf[HttpURLConnection]
      c.getResponseCode shouldBe 500
      c.disconnect()
    finally
      System.setErr(before)
      api.stop()
    buf.toString(StandardCharsets.UTF_8)

  describe("the log of a failed request"):

    it("names the path and not the query, for a handler that throws"):
      val log = logged("/api/project/x?token=hunter2")(_ => throw new IllegalStateException("broken"))
      log should include("GET /api/project/x failed: java.lang.IllegalStateException: broken")
      log should not include "hunter2"

    it("names the path and not the query, for a failure the handler answers"):
      val log = logged("/api/project/x?token=hunter2")(ex =>
        HttpSupport.respondThrowable(ex, 500, new IllegalStateException("broken")))
      log should include("GET /api/project/x failed: java.lang.IllegalStateException: broken")
      log should not include "hunter2"

    it("keeps a line break in the path encoded, so a request cannot forge a line"):
      val log = logged("/api/project/x%0Aforged")(_ => throw new IllegalStateException("broken"))
      log should include("/api/project/x%0Aforged failed:")

  describe("HmiApi.requestLimits"):

    it("sets both limits when neither is set"):
      HmiApi.requestLimits(_ => None) shouldBe Vector(
        "sun.net.httpserver.maxReqTime" -> "120", "jdk.httpserver.maxConnections" -> "256")

    it("leaves one the command line set"):
      HmiApi.requestLimits(Map(HmiApi.MaxReqTimeProperty -> "5").get).map(_._1) shouldBe
        Vector(HmiApi.MaxConnectionsProperty)

  // The JDK reads the property once per JVM, so each case has a JVM of its own, as in
  // RequestTimeLimitSpec.
  it("closes a connection beyond the limit, and only then"):
    probe(s"-D${HmiApi.MaxConnectionsProperty}=2") should contain("third connection closed: true")
    probe() should contain("third connection closed: false")

  private def probe(props: String*): Vector[String] =
    val java = ProcessHandle.current().info().command().orElse("java")
    val log  = Files.createTempFile("connection-limit-probe", ".log")
    val cmd  = Vector(java) ++ props ++
      Vector("-cp", System.getProperty("java.class.path"), "it.grypho.scala.sigma.hmi.ConnectionLimitProbe")
    val p = new ProcessBuilder(cmd*).redirectErrorStream(true).redirectOutput(log.toFile).start()
    try
      if !p.waitFor(120, TimeUnit.SECONDS) then
        p.destroyForcibly()
        fail(s"the probe did not end:\n${Files.readString(log)}")
      Files.readAllLines(log, StandardCharsets.UTF_8).toArray(Array.empty[String]).toVector
    finally Files.deleteIfExists(log)

/** The child JVM of [[RequestLimitsSpec]]: an HMI started as an application starts it, and three
  * connections that send nothing. */
object ConnectionLimitProbe:

  def main(args: Array[String]): Unit =
    HmiApi.limitRequests()
    val hmi = new HmiServer(SigmaProject(cells = Vector.empty), None, port = 0)
    hmi.start()
    val held = Vector.fill(2)(new Socket("127.0.0.1", hmi.boundPort))
    Thread.sleep(1000)   // accepted, one after the other, by the server's one dispatcher thread
    val third = new Socket("127.0.0.1", hmi.boundPort)
    println(s"third connection closed: ${closed(third)}")
    (held :+ third).foreach(_.close())
    hmi.stop()
    System.out.flush()
    Runtime.getRuntime.halt(0)

  private def closed(s: Socket): Boolean =
    s.setSoTimeout(3000)
    try s.getInputStream.read() < 0
    catch
      case _: SocketTimeoutException => false
      case _: java.io.IOException    => true
