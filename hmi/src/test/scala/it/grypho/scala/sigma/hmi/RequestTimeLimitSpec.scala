package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.{OpcClient, OpcSecurity}
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.opc.{OpcServer, OpcServerConfig, SigmaNamespace}
import it.grypho.scala.sigma.persistence.SigmaProject
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.io.{BufferedReader, InputStreamReader, PrintWriter}
import java.net.{Socket, SocketTimeoutException}
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** SIGMA F_0188 — what [[HmiApi.MaxReqTimeProperty]] does to the HMI's server: a request whose
  * headers do not arrive in time is dropped, freeing its thread, and the live `/api/events`
  * stream, a request with no body, is not cut.
  *
  * The JDK reads the property once per JVM, when the first `HttpServer` is made, and this JVM
  * has made many: each case runs [[RequestTimeProbe]] in a JVM of its own, with the property
  * set, or not, on its command line. Without it, the slow request is still open when the probe
  * gives up, which is what shows the limit is what closed it.
  */
class RequestTimeLimitSpec extends AnyFunSpec with Matchers:

  private def probe(props: String*): Vector[String] =
    val java = ProcessHandle.current().info().command().orElse("java")
    val log  = Files.createTempFile("request-time-probe", ".log")
    val cmd  = Vector(java) ++ props ++
      Vector("-cp", System.getProperty("java.class.path"), "it.grypho.scala.sigma.hmi.RequestTimeProbe")
    val p = new ProcessBuilder(cmd*).redirectErrorStream(true).redirectOutput(log.toFile).start()
    try
      if !p.waitFor(120, TimeUnit.SECONDS) then
        p.destroyForcibly()
        fail(s"the probe did not end:\n${Files.readString(log)}")
      Files.readAllLines(log, StandardCharsets.UTF_8).toArray(Array.empty[String]).toVector
    finally Files.deleteIfExists(log)

  it("drops a request whose headers do not arrive in time, and keeps the live stream open"):
    val limited = probe(s"-D${HmiApi.MaxReqTimeProperty}=1")
    withClue(limited.mkString("\n")) {
      limited should contain("slow request closed: true")
      limited should contain("stream survives: true")
    }
    val unlimited = probe()
    withClue(unlimited.mkString("\n"))(unlimited should contain("slow request closed: false"))

/** The child JVM of [[RequestTimeLimitSpec]]: an HMI bridged to an OPC UA server, as
  * `SseStreamSpec` boots it, and two clients over raw sockets. It prints one line per finding. */
object RequestTimeProbe:

  def main(args: Array[String]): Unit =
    val heater  = ControlModule(CmType.DO, Tag("HT-01"), "Heater")
    val em      = EquipmentModule("EM-01", "Test EM", controlModules = Vector(heater))
    val unit    = ProcessUnit("U-01", "Test Unit", ConditionCatalog(Map.empty), Vector(em),
                    Phases(PhaseModelKind.StateMachine, Vector.empty))
    val project = SigmaProject(cells = Vector(ProcessCell("TestCell", "Test", Vector(unit))))
    val opc = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-request-time"))
    opc.start()
    opc.loadProject(project)
    val hmi = new HmiServer(project, None, port = 0, opcEndpointUrl = Some(opc.endpointUrl))
    hmi.start()
    val writer = OpcTestClient(opc.endpointUrl)
    writer.connect()
    val heaterNode = new NodeId(writer.namespaceIndex(SigmaNamespace.NAMESPACE_URI), "TestCell/TestCell/U-01/EM-01/HT_01")
    try
      println(s"slow request closed: ${slowRequestClosed(hmi.boundPort)}")
      println(s"stream survives: ${streamSurvives(hmi.boundPort, () => writer.writeValue(heaterNode, java.lang.Boolean.TRUE))}")
    finally
      try writer.disconnect() catch case _: Exception => ()
      hmi.stop()
      opc.stop()
    System.out.flush()
    Runtime.getRuntime.halt(0)

  /** A request line and a header, and never the blank line that ends them: whether the server
    * closes the connection within six seconds. */
  private def slowRequestClosed(port: Int): Boolean =
    val s = new Socket("127.0.0.1", port)
    try
      s.setSoTimeout(500)
      val out = new PrintWriter(s.getOutputStream, false)
      out.print("GET /api/events HTTP/1.1\r\nHost: 127.0.0.1\r\n")
      out.flush()
      val in       = s.getInputStream
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
      var closed   = false
      while !closed && System.nanoTime() < deadline do
        try closed = in.read() < 0
        catch
          case _: SocketTimeoutException => ()
          case _: java.io.IOException    => closed = true
      closed
    finally s.close()

  /** An `/api/events` stream left open for three seconds, past the limit and a tick of the
    * server's timer, then a value changed: whether its frame still arrives. What arrived before
    * the change is read and dropped, so a frame buffered before a close cannot pass. */
  private def streamSurvives(port: Int, change: () => Unit): Boolean =
    val s = new Socket("127.0.0.1", port)
    try
      s.setSoTimeout(500)
      val out = new PrintWriter(s.getOutputStream, false)
      out.print("GET /api/events HTTP/1.1\r\nHost: 127.0.0.1\r\nAccept: text/event-stream\r\n\r\n")
      out.flush()
      val reader = new BufferedReader(new InputStreamReader(s.getInputStream, StandardCharsets.UTF_8))
      def lines(seconds: Int)(until: String => Boolean): Option[Option[String]] =
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds.toLong)
        var result: Option[Option[String]] = None   // Some(None): the stream ended
        while result.isEmpty && System.nanoTime() < deadline do
          try
            val line = reader.readLine()
            if line == null then result = Some(None)
            else if until(line) then result = Some(Some(line))
          catch case _: SocketTimeoutException => ()
        result
      val ended = lines(3)(_ => false).contains(None)
      if ended then false
      else
        change()
        lines(8)(l => l.contains("HT_01") && l.contains("true")).exists(_.isDefined)
    catch case _: java.io.IOException => false
    finally s.close()
