package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.{OpcClient, OpcSecurity}
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.opc.{OpcServer, OpcServerConfig, SigmaNamespace}
import it.grypho.scala.sigma.persistence.SigmaProject
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.scalatest.exceptions.TestFailedException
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

  /** Only a probe that hangs takes this long (F_0061): one takes 16 s alone and 65 s beside twelve
    * busy processes on four cores, nearly all of it spent starting the OPC UA server. */
  private val ProbeSeconds = 600L

  private def probe(props: Seq[String], arguments: Seq[String], limitSeconds: Long = ProbeSeconds): Vector[String] =
    val java = ProcessHandle.current().info().command().orElse("java")
    val log  = Files.createTempFile("request-time-probe", ".log")
    val cmd  = Vector(java) ++ props ++
      Vector("-cp", System.getProperty("java.class.path"), "it.grypho.scala.sigma.hmi.RequestTimeProbe") ++ arguments
    val p = new ProcessBuilder(cmd*).redirectErrorStream(true).redirectOutput(log.toFile).start()
    try
      if !p.waitFor(limitSeconds, TimeUnit.SECONDS) then
        p.destroyForcibly().waitFor()   // it holds the log until it has ended
        fail(s"the probe did not end:\n${Files.readString(log)}")
      Files.readAllLines(log, StandardCharsets.UTF_8).toArray(Array.empty[String]).toVector
    finally Files.deleteIfExists(log)

  it("drops a request whose headers do not arrive in time, and keeps the live stream open"):
    // Five seconds: at one, a server short of processor time drops the stream's own request, whose
    // headers it has not read yet (F_0061).
    val limited = probe(Seq(s"-D${HmiApi.MaxReqTimeProperty}=5"), Seq("stream"))
    withClue(limited.mkString("\n")) {
      limited should contain("slow request closed: true")
      limited should contain("stream survives: true")
    }
    val unlimited = probe(Nil, Nil)
    withClue(unlimited.mkString("\n"))(unlimited should contain("slow request closed: false"))

  // F_0061 — on Windows the log of a child just killed could not be deleted, and that error took the
  // place of this one.
  it("says so when the probe does not end"):
    val e = intercept[TestFailedException](probe(Nil, Nil, limitSeconds = 1))
    e.getMessage should include("the probe did not end")

/** The child JVM of [[RequestTimeLimitSpec]]: with `stream`, an HMI bridged to an OPC UA server, as
  * `SseStreamSpec` boots it, and two clients over raw sockets; without, an HMI alone and the slow
  * client. It prints one line per finding. */
object RequestTimeProbe:

  def main(args: Array[String]): Unit =
    try if args.contains("stream") then bridged() else alone()
    catch case e: Throwable => e.printStackTrace(System.out)
    finally
      // A server left running would keep this JVM, and the spec, waiting.
      System.out.flush()
      Runtime.getRuntime.halt(0)

  /** No limit is set here, so the connection stays open for the whole wait, which is well past the
    * limit the other probe has. */
  private def alone(): Unit =
    val hmi = new HmiServer(SigmaProject(cells = Vector.empty), None, port = 0)
    hmi.start()
    try println(s"slow request closed: ${slowRequestClosed(hmi.boundPort, seconds = 10)}")
    finally hmi.stop()

  private def bridged(): Unit =
    val heater  = ControlModule(CmType.DO, Tag("HT-01"), "Heater")
    val em      = EquipmentModule("EM-01", "Test EM", controlModules = Vector(heater))
    val unit    = ProcessUnit("U-01", "Test Unit", ConditionCatalog(Map.empty), Vector(em),
                    Phases(PhaseModelKind.StateMachine, Vector.empty))
    val project = SigmaProject(cells = Vector(ProcessCell("TestCell", "Test", Vector(unit))))
    val opc = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-request-time"))
    opc.start()
    opc.loadProject(project)
    // Connected first, with its own generous bound: it loads what the HMI's client, which gives a
    // server 10 s to answer, would otherwise load in that time (F_0061).
    val writer = OpcTestClient(opc.endpointUrl)
    writer.connect()
    val hmi = new HmiServer(project, None, port = 0, opcEndpointUrl = Some(opc.endpointUrl))
    hmi.start()
    val heaterNode = new NodeId(writer.namespaceIndex(SigmaNamespace.NAMESPACE_URI), "TestCell/TestCell/U-01/EM-01/HT_01")
    try
      println(s"slow request closed: ${slowRequestClosed(hmi.boundPort, seconds = 30)}")
      println(s"stream survives: ${streamSurvives(hmi.boundPort, () => writer.writeValue(heaterNode, java.lang.Boolean.TRUE))}")
    finally
      try writer.disconnect() catch case _: Exception => ()
      hmi.stop()
      opc.stop()

  /** A request line and a header, and never the blank line that ends them: whether the server
    * closes the connection within `seconds`. */
  private def slowRequestClosed(port: Int, seconds: Long): Boolean =
    val s = new Socket("127.0.0.1", port)
    try
      s.setSoTimeout(500)
      val out = new PrintWriter(s.getOutputStream, false)
      out.print("GET /api/events HTTP/1.1\r\nHost: 127.0.0.1\r\n")
      out.flush()
      val in       = s.getInputStream
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
      var closed   = false
      while !closed && System.nanoTime() < deadline do
        try closed = in.read() < 0
        catch
          case _: SocketTimeoutException => ()
          case _: java.io.IOException    => closed = true
      closed
    finally s.close()

  /** An `/api/events` stream left open for eight seconds, past the limit and a tick of the
    * server's timer, then a value changed: whether its frame still arrives. What arrived before
    * the change is read and dropped, so a frame buffered before a close cannot pass. */
  private def streamSurvives(port: Int, change: () => Unit): String =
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
      if lines(8)(_ => false).contains(None) then "false, it ended before the change"
      else
        change()
        lines(30)(l => l.contains("HT_01") && l.contains("true")) match
          case Some(Some(_)) => "true"
          case Some(None)    => "false, it ended after the change"
          case None          => "false, no frame came"
    catch case e: java.io.IOException => s"false, $e"
    finally s.close()
