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

/** Covers the server half of the SSE live-value path: that `GET /api/events` is
  * really an event stream, and that an OPC value change reaches it as a frame.
  *
  * This is the half that had no test. `OpcClientSpec` proves the OPC
  * subscription works and `MonitoringServiceSpec` (frontend) proves a frame
  * reaches the UI Vars, but nothing checked that `HmiApi` bridges the two — that
  * join was only ever verified by running the app by hand.
  *
  * **Driven over a raw socket, deliberately.** `java.net.http.HttpClient` is the
  * obvious choice and the wrong one here: the handler never returns, so the
  * response stream stays open, and closing it from the test thread while a
  * reader thread is blocked in `readLine()` deadlocks — observed, and it hung a
  * full test run. A socket with `SO_TIMEOUT` makes every read bounded and the
  * teardown trivial, which is what a test of a never-ending response needs.
  *
  * ==These tests found SIGMA §1.12 and are its regression guard==
  *
  * Written first, they failed: `GET /api/events` produced **zero bytes in 40 s**
  * against a live OPC-bridged `HmiServer` — not even the 30 s keepalive. The
  * handler was subscribing to *every* variable in the address space (174 nodes
  * on a stock Milo server, of which one was SIGMA's) and wedged partway through
  * creating them, before writing a byte. `HmiApi` now discovers the SIGMA
  * namespace once and filters to it.
  *
  * The measurement test is kept deliberately: it pins the browse cost and the
  * fact that most of the address space is *not* SIGMA's, which is the condition
  * that made the original defect possible.
  */
class SseStreamSpec extends AnyFunSpec with Matchers:

  private val heater  = ControlModule(CmType.DO, Tag("HT-01"), "Heater")
  private val em      = EquipmentModule("EM-01", "Test EM", controlModules = Vector(heater))
  private val unit    = ProcessUnit("U-01", "Test Unit", ConditionCatalog(Map.empty),
                          Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))
  private val cell    = ProcessCell("TestCell", "Test", Vector(unit))
  private val project = SigmaProject(cells = Vector(cell))

  /** The bound of a wait for something that must happen (F_0061). The wait ends as soon as it does, so
    * only a failure, or a machine short of processor time, gets this far. Below the 30 s after which a
    * silent stream sends a keepalive, and its headers with it: a stream that set nothing up must not
    * pass on that. */
  private val MustHappenMs = 25000L

  /** Boots an OPC server with the fixture project and an [[HmiServer]] bridged to
    * it, both on OS-assigned ports (SIGMA §1.11), plus a second OPC client for writing. */
  private def withBridge[A](body: (Int, OpcClient, Int) => A): A = withBridgeOf(HmiApi.MaxStreams)(body)

  private def withBridgeOf[A](maxStreams: Int)(body: (Int, OpcClient, Int) => A): A =
    val opc = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-sse-test"))
    opc.start()
    opc.loadProject(project)

    // Before the HMI's client, whose bound is shorter (F_0061; see RequestTimeProbe).
    val writer = OpcTestClient(opc.endpointUrl)
    writer.connect()

    val hmi = new HmiServer(project, None, port = 0, opcEndpointUrl = Some(opc.endpointUrl),
      maxEventStreams = maxStreams)
    hmi.start()
    val ns = writer.namespaceIndex(SigmaNamespace.NAMESPACE_URI)

    try body(hmi.boundPort, writer, ns)
    finally
      try writer.disconnect() catch case _: Exception => ()
      hmi.stop()
      opc.stop()

  private final case class Stream(socket: Socket, reader: BufferedReader, headers: Vector[String]):
    def statusLine: String = headers.headOption.getOrElse("")
    def header(name: String): String =
      headers.tail
        .find(_.toLowerCase.startsWith(s"${name.toLowerCase}:"))
        .map(_.dropWhile(_ != ':').drop(1).trim)
        .getOrElse("")

  /** Opens `GET /api/events`, runs `poke` to make the server produce something,
    * then reads past the response headers.
    *
    * `poke` is not optional in practice. `HttpServer` does not put the response
    * headers on the wire until the body is first flushed, and `eventsHandler`
    * flushes only when it has an event — or after a 30 s keepalive. Without
    * something to report, even the header assertions would block for 30 s, so
    * the write that produces the first frame has to happen before the headers
    * are read, not after.
    */
  private def openStream(port: Int, timeoutMs: Long)(poke: => Unit): Stream =
    val s = new Socket("127.0.0.1", port)
    s.setSoTimeout(500)
    val out = new PrintWriter(s.getOutputStream, false)
    out.print("GET /api/events HTTP/1.1\r\nHost: 127.0.0.1\r\nAccept: text/event-stream\r\n\r\n")
    out.flush()

    // Give the handler time to browse the namespace and create subscriptions
    // before the value changes, or the change predates the subscription.
    Thread.sleep(750)
    poke

    val reader   = new BufferedReader(new InputStreamReader(s.getInputStream, StandardCharsets.UTF_8))
    val headers  = Vector.newBuilder[String]
    val deadline = System.nanoTime() + timeoutMs * 1000000L
    var done     = false
    while !done && System.nanoTime() < deadline do
      try
        val line = reader.readLine()
        if line == null || line.isEmpty then done = true else headers += line
      catch case _: SocketTimeoutException => ()
    Stream(s, reader, headers.result())

  /** Reads lines until one satisfies `p` or `timeoutMs` elapses.
    *
    * `sendResponseHeaders(200, 0)` makes the response chunked, so the stream also
    * carries hex chunk-size lines; they simply never match `p`. */
  private def awaitLine(st: Stream, timeoutMs: Long)(p: String => Boolean): Option[String] =
    val deadline = System.nanoTime() + timeoutMs * 1000000L
    var found: Option[String] = None
    while found.isEmpty && System.nanoTime() < deadline do
      try
        val line = st.reader.readLine()
        if line == null then found = None
        else if p(line) then found = Some(line)
      catch case _: SocketTimeoutException => ()   // no data this second; keep waiting
    found

  describe("GET /api/events"):

    // The SIGMA §1.12 regression, stated as the symptom rather than the cause: the
    // stream must send its status line about as promptly as an ordinary
    // endpoint. Before the fix this produced nothing at all — the handler
    // wedged creating 174 subscriptions before writing a byte, and a client
    // could not tell that from an idle stream.
    it("sends its status line as promptly as an ordinary endpoint"):
      withBridge { (port, _, _) =>
        def probe(path: String): String =
          val s = new Socket("127.0.0.1", port)
          s.setSoTimeout(500)
          val out = new PrintWriter(s.getOutputStream, false)
          out.print(s"GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
          out.flush()
          val r = new BufferedReader(new InputStreamReader(s.getInputStream, StandardCharsets.UTF_8))
          val deadline = System.nanoTime() + MustHappenMs * 1000000L
          val got = Vector.newBuilder[String]
          var n = 0
          var closed = false
          while System.nanoTime() < deadline && n < 3 && !closed do
            try
              val line = r.readLine()
              if line == null then closed = true else { got += line; n += 1 }
            catch case _: SocketTimeoutException => ()
          s.close()
          got.result().mkString(" | ")

        val ordinary = probe("/api/project")
        val stream   = probe("/api/events")
        withClue(s"/api/project -> '$ordinary' ; /api/events -> '$stream' : "):
          ordinary should include("200")
          stream   should include("200")
      }

    // Pins the condition that made SIGMA §1.12 possible: an unfiltered browse returns
    // far more than SIGMA's own nodes, so subscribing to all of them is not a
    // small inefficiency but an order-of-magnitude mistake.
    it("browses far more variables than SIGMA owns, which is why filtering matters"):
      withBridge { (_, writer, ns) =>
        val t0       = System.nanoTime()
        val allNodes = writer.browseVariables()
        val browseMs = (System.nanoTime() - t0) / 1000000L
        withClue(s"browseVariables took ${browseMs} ms for ${allNodes.size} nodes: "):
          browseMs should be < MustHappenMs

        val sigmaNodes = allNodes.filter(_.nodeId.getNamespaceIndex.intValue == ns)
        withClue(s"${allNodes.size} variables browsed, ${sigmaNodes.size} in the SIGMA namespace: "):
          sigmaNodes should not be empty
          sigmaNodes.size should be < allNodes.size
      }

    it("responds as an event stream"):
      withBridge { (port, writer, ns) =>
        val st = openStream(port, 20000) {
          writer.writeValue(new NodeId(ns, "TestCell/TestCell/U-01/EM-01/HT_01"), java.lang.Boolean.TRUE)
        }
        try
          withClue(s"headers received: ${st.headers.mkString(" | ")} "):
            st.statusLine should include("200")
            st.header("Content-Type")  should startWith("text/event-stream")
            st.header("Cache-Control") should include("no-cache")
        finally st.socket.close()
      }

    // The join under test: a value written on the OPC side must surface as an
    // SSE frame on the HTTP side, in the shape MonitoringService parses.
    it("emits a {nodeId, value} frame when a subscribed OPC value changes"):
      withBridge { (port, writer, ns) =>
        val st = openStream(port, 20000) {
          writer.writeValue(new NodeId(ns, "TestCell/TestCell/U-01/EM-01/HT_01"), java.lang.Boolean.TRUE)
        }
        try
          awaitLine(st, 20000)(l => l.contains("\"nodeId\"") && l.contains("HT_01")) match
            case None => fail("no data frame for HT_01 arrived within 20 s")
            case Some(line) =>
              val json = ujson.read(line.stripPrefix("data:").trim)
              json("nodeId").str shouldBe s"ns=$ns;s=TestCell/TestCell/U-01/EM-01/HT_01"
              // MonitoringService.toDouble accepts only booleans and numbers.
              val v = json("value")
              withClue(s"value must be boolean or numeric, got: $v "):
                (v.boolOpt.isDefined || v.numOpt.isDefined) shouldBe true
        finally st.socket.close()
      }

  // SIGMA F_0146 — each stream held a thread and an OPC subscription, with no cap.
  describe("GET /api/events — a cap on open streams (SIGMA F_0146)"):

    it("answers 503 beyond the cap, and opens again once a stream has closed"):
      withBridgeOf(maxStreams = 1) { (port, writer, ns) =>
        val heater = new NodeId(ns, "TestCell/TestCell/U-01/EM-01/HT_01")
        val first  = openStream(port, 20000)(writer.writeValue(heater, java.lang.Boolean.TRUE))
        first.statusLine should include("200")
        val second = openStream(port, MustHappenMs)(())
        try second.statusLine should include("503")
        finally second.socket.close()
        // The server learns the first is gone when it next writes to it: give it frames.
        first.socket.close()
        val deadline = System.nanoTime() + MustHappenMs * 1000000L
        var status   = ""
        var on       = false
        while !status.contains("200") && System.nanoTime() < deadline do
          on = !on
          writer.writeValue(heater, java.lang.Boolean.valueOf(on))
          val again = openStream(port, 3000)(())
          status = again.statusLine
          again.socket.close()
        status should include("200")
      }

  // SIGMA F_0146 — the queue had no bound behind a client that stopped reading.
  describe("an event stream's queue (SIGMA F_0146)"):

    it("sends its frames in order, and a keepalive when none came"):
      val st = new HmiApi.EventStream(4)
      st.push("a"); st.push("b")
      (st.next(10), st.next(10), st.next(10)) shouldBe (Some("a"), Some("b"), Some(HmiApi.Keepalive))

    it("ends itself when a frame does not fit, and sends nothing after"):
      val st = new HmiApi.EventStream(2)
      Seq("a", "b", "c").foreach(st.push)
      st.isEnded shouldBe true
      st.next(10) shouldBe None
      st.push("d")
      st.next(10) shouldBe None

    it("ends at once when full, so a change of run never waits on a stalled client"):
      val st = new HmiApi.EventStream(1)
      st.push("a")
      st.end()
      st.isEnded shouldBe true
      st.next(10) shouldBe None

  // SIGMA F_0113 — the browsed node list was cached for the server's life: after a run was stopped
  // and another started on an edited project, a new stream subscribed to the old node ids.
  describe("GET /api/events — a second simulation (SIGMA F_0113)"):

    /** True once the response's terminating chunk arrives: the server ended the stream. */
    def ended(st: Stream, timeoutMs: Long): Boolean =
      val deadline = System.nanoTime() + timeoutMs * 1000000L
      var done     = false
      while !done && System.nanoTime() < deadline do
        try
          val line = st.reader.readLine()
          if line == null || line == "0" then done = true
        catch case _: SocketTimeoutException => ()
      done

    it("ends the open stream when the run stops, and streams the next run's nodes"):
      val fill   = Phase("fill", Map.empty, Vector.empty, Vector.empty)
      val phased = SigmaProject(cells = Vector(ProcessCell("TestCell", "Test", Vector(
        unit.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(fill)))))))
      val opcPort = OpcServer.freePort()
      val hmi = new HmiServer(phased, None, port = 0, simOpcEndpoint = s"opc.tcp://127.0.0.1:$opcPort/sigma")
      hmi.start()
      try
        hmi.sim.start("TestCell", "U-01", "fill") shouldBe Right(())
        val first = openStream(hmi.boundPort, MustHappenMs)(())
        try
          awaitLine(first, MustHappenMs)(_.contains("U-01/EM-01/HT_01")) shouldBe defined
          hmi.sim.stop() shouldBe Right(())
          withClue("the stream opened on the stopped run is still open: "):
            ended(first, MustHappenMs) shouldBe true
        finally first.socket.close()

        val rename = upickle.default.write(
          _root_.it.grypho.scala.sigma.hmicore.RenameRequest("em", "TestCell", Some("U-01"), Some("EM-01"), "EM-02"))
        val http = java.net.http.HttpClient.newHttpClient()
        val res  = http.send(
          java.net.http.HttpRequest.newBuilder(java.net.URI.create(s"http://127.0.0.1:${hmi.boundPort}/api/project/rename"))
            .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(rename)).build(),
          java.net.http.HttpResponse.BodyHandlers.ofString())
        withClue(res.body())(res.statusCode() shouldBe 200)

        hmi.sim.start("TestCell", "U-01", "fill") shouldBe Right(())
        val second = openStream(hmi.boundPort, MustHappenMs)(())
        try
          withClue("the second run's stream must carry the renamed EM's node: "):
            awaitLine(second, MustHappenMs)(_.contains("U-01/EM-02/HT_01")) shouldBe defined
        finally
          second.socket.close()
          hmi.sim.stop()
      finally hmi.stop()

  // M42.18 — the PackTags nodes are Int32. `toSseEvent` used to serialise any
  // value that was not a Float, Double or Boolean as a JSON *string*, which the
  // browser's frame parser drops: every PackTag read as silence. A simulation
  // backs the server here because only a phased unit gets PackTags.
  describe("GET /api/events — PackTags (M42.18)"):

    it("streams an Int32 PackTags value as a JSON number, not a string"):
      val fill   = Phase("fill", Map.empty, Vector.empty, Vector.empty)
      val phased = SigmaProject(cells = Vector(ProcessCell("TestCell", "Test", Vector(
        unit.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(fill)))))))
      val vs  = new _root_.it.grypho.scala.sigma.runtime.RuntimeValueSource(fill,
        scope = RuntimeTags.unitScope("TestCell", unit.id))   // SIGMA F_0046
      val opc = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-sse-packml"))
      opc.start()
      opc.loadProject(phased, vs, Set("TestCell" -> unit.id))
      val hmi = new HmiServer(phased, None, port = 0, opcEndpointUrl = Some(opc.endpointUrl))
      hmi.start()
      val writer = OpcTestClient(opc.endpointUrl)
      writer.connect()
      val ns = writer.namespaceIndex(SigmaNamespace.NAMESPACE_URI)
      try
        val st = openStream(hmi.boundPort, MustHappenMs) {
          writer.writeValue(new NodeId(ns, "TestCell/TestCell/U-01/packml/Command/CntrlCmd"), java.lang.Integer.valueOf(7))
        }
        try
          // Everything the stream delivers until the frame, so a failure says whether nothing
          // arrived, the stream closed, or frames flowed without this node.
          def wanted(l: String) = l.contains("packml/Command/CntrlCmd") && l.contains("\"value\":7")
          val deadline = System.nanoTime() + MustHappenMs * 1000000L
          val seen     = Vector.newBuilder[String]
          var closed   = false
          var found    = false
          while !closed && !found && System.nanoTime() < deadline do
            try
              val line = st.reader.readLine()
              if line == null then closed = true else { seen += line; found = wanted(line) }
            catch case _: SocketTimeoutException => ()
          val lines = seen.result()
          withClue(s"closed=$closed headers=[${st.headers.mkString(" | ")}] " +
                   s"frames=${lines.count(_.startsWith("data:"))} first=[${lines.take(12).mkString(" || ")}]: "):
            found shouldBe true
        finally st.socket.close()
      finally
        try writer.disconnect() catch case _: Exception => ()
        hmi.stop()
        opc.stop()

  // SIGMA F_0154 — the node id was interpolated raw, so a quote or a backslash in a model name made
  // every frame of that node invalid JSON, which the browser drops: the node read "n/a" for ever.
  describe("an event frame (SIGMA F_0154)"):

    import org.eclipse.milo.opcua.stack.core.types.builtin.{DataValue, Variant}

    def parsed(frame: String): ujson.Value =
      frame should startWith("data: ")
      frame should endWith("\n\n")
      ujson.read(frame.stripPrefix("data: ").trim)

    it("stays valid JSON when a name carries a quote, a backslash or a newline"):
      val id    = "Cell \"A\"/U\\1/EM\n2/HT_01"
      val json  = parsed(HmiApi.toSseEvent(new NodeId(2, id), new DataValue(new Variant(java.lang.Boolean.TRUE))))
      json("nodeId").str shouldBe s"ns=2;s=$id"
      json("value").bool shouldBe true

    it("keeps a number a number and escapes a text value"):
      parsed(HmiApi.toSseEvent(new NodeId(2, "a"), new DataValue(new Variant(java.lang.Integer.valueOf(7)))))("value").num shouldBe 7
      parsed(HmiApi.toSseEvent(new NodeId(2, "a"), new DataValue(new Variant("say \"hi\""))))("value").str shouldBe "say \"hi\""

    // SIGMA F_0187 — `toString` printed NaN and Infinity, which no JSON parser takes: the browser
    // dropped every frame of an external endpoint's NaN node, which then read as silent.
    it("writes a value that is not a finite number as null, as it writes no value"):
      val nonFinite = Vector[AnyRef](java.lang.Float.valueOf(Float.NaN), java.lang.Float.valueOf(Float.PositiveInfinity),
        java.lang.Double.valueOf(Double.NaN), java.lang.Double.valueOf(Double.NegativeInfinity))
      nonFinite.foreach { v =>
        val frame = HmiApi.toSseEvent(new NodeId(2, "a"), new DataValue(new Variant(v)))
        withClue(frame) { frame should include("\"value\":null") }
        parsed(frame)("value").isNull shouldBe true
      }
      parsed(HmiApi.toSseEvent(new NodeId(2, "a"), new DataValue(new Variant(java.lang.Float.valueOf(2.5f)))))("value").num shouldBe 2.5
