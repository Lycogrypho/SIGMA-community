package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.{BrowsedNode, OpcClient, OpcSecurity}

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.eclipse.milo.opcua.stack.core.types.enumerated.NodeClass
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.opc.{OpcServer, OpcServerConfig, SigmaNamespace}

import java.util.concurrent.{CountDownLatch, TimeUnit}

class OpcClientSpec extends AnyFunSpec with Matchers:

  // ── Shared fixture (same project as AddressSpaceSpec) ─────────────────────

  private val tempSensor = ControlModule(CmType.AI, Tag("TT-01-01-01"), "Temp Sensor")
  private val heater     = ControlModule(CmType.DO, Tag("HT-01-01-01"), "Heater")
  private val motor      = ControlModule(CmType.AO, Tag("M.01.01.01"),  "Motor speed")

  private val em = EquipmentModule("EM-01", "Test EM",
    controlModules = Vector(tempSensor, heater, motor))

  private val unit = ProcessUnit(
    "U-01", "Test Unit",
    ConditionCatalog(Map.empty),
    Vector(em),
    Phases(PhaseModelKind.StateMachine, Vector.empty)
  )

  private val cell    = ProcessCell("TestCell", "Test", Vector(unit))
  private val project = SigmaProject(cells = Vector(cell))

  private val serverPort = 0  // OS-assigned per server instance (SIGMA §1.11)
  private val config     = OpcServerConfig(port = serverPort, serverName = "sigma-hmi-test")

  // ── Test helper ───────────────────────────────────────────────────────────

  private def withClient[A](f: (OpcClient, Int) => A): A =
    val server = new OpcServer(config)
    server.start()
    server.loadProject(project)
    val client = OpcTestClient(server.endpointUrl)
    client.connect()
    val ns = client.namespaceIndex(SigmaNamespace.NAMESPACE_URI)
    try f(client, ns)
    finally
      client.disconnect()
      server.stop()

  private def nodeId(ns: Int, path: String): NodeId = new NodeId(ns, path)

  /** Publishing cycles measured in events, not in a sleep (SIGMA F_0199; `claude/testing.md`). A
    * witness subscription on `client` must see `nid` become TRUE, then FALSE, each written only
    * once the one before has arrived, so each in a cycle of its own. A subscription that should
    * be gone has had those cycles to report the same changes. Each wait is bounded at 30 s and
    * ends when the value arrives. */
  private def publishedTwice(client: OpcClient, nid: NodeId): Unit =
    val seen    = new java.util.concurrent.LinkedBlockingQueue[AnyRef]()
    val witness = client.subscribe(nid, dv => Option(dv.getValue).flatMap(v => Option(v.getValue)).foreach(seen.put))
    def arrives(v: AnyRef): Unit =
      val end = System.nanoTime() + 30_000_000_000L
      var got = false
      while !got && System.nanoTime() < end do got = Option(seen.poll(500, TimeUnit.MILLISECONDS)).contains(v)
      withClue(s"$v was not published within 30 s: ")(got shouldBe true)
    try
      client.writeValue(nid, java.lang.Boolean.TRUE)
      arrives(java.lang.Boolean.TRUE)
      client.writeValue(nid, java.lang.Boolean.FALSE)
      arrives(java.lang.Boolean.FALSE)
    finally witness.cancel()

  // ── Tests ─────────────────────────────────────────────────────────────────

  describe("OpcClient.connect / disconnect"):

    it("connects and disconnects without throwing"):
      val server = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-hmi-cd"))
      server.start()
      val client = OpcTestClient(server.endpointUrl)
      try
        noException should be thrownBy client.connect()
        noException should be thrownBy client.disconnect()
      finally
        server.stop()

    it("closes the first session when connected a second time (SIGMA F_0150)"):
      withClient { (client, ns) =>
        val nid = nodeId(ns, "TestCell/TestCell/U-01/EM-01/HT_01_01_01")
        val firstSession = new java.util.concurrent.atomic.AtomicInteger(0)
        val initial      = new CountDownLatch(1)
        client.subscribe(nid, dv => {
          initial.countDown()
          if dv.getValue.getValue == java.lang.Boolean.TRUE then firstSession.incrementAndGet()
        })
        initial.await(30, TimeUnit.SECONDS) shouldBe true
        client.connect()   // a second session: the first, and its subscription, must go
        publishedTwice(client, nid)
        firstSession.get shouldBe 0
      }

    it("refuses a subscription the server cannot monitor and stays usable (SIGMA F_0150)"):
      val fill   = Phase("fill", Map.empty, Vector.empty, Vector.empty)
      val phased = SigmaProject(cells = Vector(ProcessCell("TestCell", "Test", Vector(
        unit.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(fill)))))))
      val server = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-hmi-badsub"))
      server.start()
      server.loadProject(phased, new _root_.it.grypho.scala.sigma.runtime.RuntimeValueSource(fill,
        scope = RuntimeTags.unitScope("TestCell", unit.id)), Set("TestCell" -> unit.id))
      val client = OpcTestClient(server.endpointUrl)
      client.connect()
      try
        val ns       = client.namespaceIndex(SigmaNamespace.NAMESPACE_URI)
        val nodes    = client.browseVariables().filter(_.nodeId.getNamespaceIndex.intValue == ns).map(_.nodeId)
        val writeOnly = nodes.filterNot(client.readable(nodes).contains)
        writeOnly should not be empty
        an[Exception] should be thrownBy client.subscribeAll(writeOnly)((_, _) => ())
        an[Exception] should be thrownBy client.subscribe(writeOnly.head, _ => ())
        val got = new CountDownLatch(1)
        val sub = client.subscribe(nodeId(ns, "TestCell/TestCell/U-01/EM-01/HT_01_01_01"), _ => got.countDown())
        try got.await(30, TimeUnit.SECONDS) shouldBe true
        finally sub.cancel()
      finally
        client.disconnect()
        server.stop()

    it("disconnect is a no-op when not connected"):
      val client = OpcTestClient("opc.tcp://127.0.0.1:9999/unused")
      noException should be thrownBy client.disconnect()

  describe("OpcClient.namespaceIndex"):

    it("returns a positive index for the sigma namespace URI"):
      withClient { (client, ns) =>
        ns should be > 0
      }

    it("returns -1 for an unknown namespace URI"):
      withClient { (client, _) =>
        client.namespaceIndex("urn:not:registered") shouldBe -1
      }

  describe("OpcClient.browse"):

    it("finds the cell folder under the Objects node"):
      withClient { (client, _) =>
        val names = client.browse().map(_.browseName)
        names should contain("TestCell")
      }

    it("returns BrowsedNode with correct nodeClass for a folder"):
      withClient { (client, _) =>
        val cell = client.browse()
          .find(_.browseName == "TestCell")
        cell.map(_.nodeClass) shouldBe Some(NodeClass.Object)
      }

    it("finds variable nodes under the EM folder"):
      withClient { (client, ns) =>
        val emNodeId = nodeId(ns, "TestCell/TestCell/U-01/EM-01")
        val names    = client.browse(emNodeId).map(_.browseName)
        names should contain allOf ("TT_01_01_01", "HT_01_01_01", "M_01_01_01")
      }

    it("returns Variable nodeClass for CM nodes"):
      withClient { (client, ns) =>
        val emNodeId  = nodeId(ns, "TestCell/TestCell/U-01/EM-01")
        val variables = client.browse(emNodeId).filter(_.nodeClass == NodeClass.Variable)
        variables should have size 3
      }

  describe("OpcClient.browseVariables"):

    it("recursively finds all variable nodes from the Objects folder"):
      withClient { (client, _) =>
        val vars = client.browseVariables()
        vars.map(_.browseName) should contain allOf ("TT_01_01_01", "HT_01_01_01", "M_01_01_01")
      }

    it("returns only Variable nodes (no Object/folder nodes)"):
      withClient { (client, _) =>
        val vars = client.browseVariables()
        vars.map(_.nodeClass).distinct shouldBe Vector(NodeClass.Variable)
      }

  describe("OpcClient.readValue"):

    it("reads the initial Boolean value of a DO node (false)"):
      withClient { (client, ns) =>
        val dv = client.readValue(nodeId(ns, "TestCell/TestCell/U-01/EM-01/HT_01_01_01"))
        dv.getValue.getValue shouldBe java.lang.Boolean.FALSE
      }

    it("reads the initial Float value of an AI node (0.0f)"):
      withClient { (client, ns) =>
        val dv = client.readValue(nodeId(ns, "TestCell/TestCell/U-01/EM-01/TT_01_01_01"))
        dv.getValue.getValue shouldBe java.lang.Float.valueOf(0.0f)
      }

  describe("OpcClient.writeValue"):

    it("writes Boolean TRUE to a DO node and reads it back"):
      withClient { (client, ns) =>
        val nid = nodeId(ns, "TestCell/TestCell/U-01/EM-01/HT_01_01_01")
        client.writeValue(nid, java.lang.Boolean.TRUE)
        client.readValue(nid).getValue.getValue shouldBe java.lang.Boolean.TRUE
      }

    it("writes a Float value to an AO node and reads it back"):
      withClient { (client, ns) =>
        val nid = nodeId(ns, "TestCell/TestCell/U-01/EM-01/M_01_01_01")
        client.writeValue(nid, java.lang.Float.valueOf(42.5f))
        client.readValue(nid).getValue.getValue shouldBe java.lang.Float.valueOf(42.5f)
      }

  describe("OpcClient.subscribe"):

    it("notifies the consumer when the subscribed node value changes"):
      withClient { (client, ns) =>
        val nid   = nodeId(ns, "TestCell/TestCell/U-01/EM-01/HT_01_01_01")
        // Write TRUE before subscribing: the initial-value notification will carry TRUE,
        // removing the race between the write and the first 1-second publish cycle.
        client.writeValue(nid, java.lang.Boolean.TRUE)
        val latch = new CountDownLatch(1)
        var received: AnyRef = null
        val sub = client.subscribe(nid, dv => {
          Option(dv.getValue).flatMap(v => Option(v.getValue)) match
            case Some(b: java.lang.Boolean) if b == java.lang.Boolean.TRUE =>
              received = b
              latch.countDown()
            case _ => ()
        })
        try
          latch.await(30, TimeUnit.SECONDS) shouldBe true
          received shouldBe java.lang.Boolean.TRUE
        finally
          sub.cancel()
      }

    it("stops notifications after cancel"):
      withClient { (client, ns) =>
        val nid   = nodeId(ns, "TestCell/TestCell/U-01/EM-01/HT_01_01_01")
        var count = 0
        val sub   = client.subscribe(nid, _ => count += 1)
        sub.cancel()
        publishedTwice(client, nid)
        count shouldBe 0
      }

  // M42.18 — the SSE bridge subscribes to every SIGMA variable through *one*
  // subscription, and a phased unit's PackTags make that ~175 nodes. Pins that one
  // subscription carries them all and delivers each item's initial value, and
  // measures how long that takes.
  describe("OpcClient.subscribeAll"):

    it("delivers an initial value for every node of a phased unit through one subscription"):
      val fill   = Phase("fill", Map.empty, Vector.empty, Vector.empty)
      val phased = SigmaProject(cells = Vector(ProcessCell("TestCell", "Test", Vector(
        unit.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(fill)))))))
      val server = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-hmi-all"))
      server.start()
      server.loadProject(phased, new _root_.it.grypho.scala.sigma.runtime.RuntimeValueSource(fill,
        scope = RuntimeTags.unitScope("TestCell", unit.id)), Set("TestCell" -> unit.id))   // SIGMA F_0046
      val client = OpcTestClient(server.endpointUrl)
      client.connect()
      try
        val ns    = client.namespaceIndex(SigmaNamespace.NAMESPACE_URI)
        val nodes = client.browseVariables().filter(_.nodeId.getNamespaceIndex.intValue == ns).map(_.nodeId)
        withClue(s"${nodes.size} SIGMA variables: ")(nodes.size should be > 100)
        // Exactly the ten WRITE_ONLY command triggers are not readable; found
        // because they fail the whole subscription when included.
        val readable = client.readable(nodes)
        val excluded = nodes.filterNot(readable.contains).map(_.getIdentifier.toString)
        withClue(s"excluded: ${excluded.mkString(", ")}: "):
          excluded.size shouldBe 10
          excluded.forall(_.contains("/runtime/phase_cmd/")) shouldBe true
        val seen  = java.util.concurrent.ConcurrentHashMap.newKeySet[NodeId]()
        val latch = new CountDownLatch(readable.size)
        val t0    = System.nanoTime()
        val sub   = client.subscribeAll(readable) { (id, _) => if seen.add(id) then latch.countDown() }
        val all   = latch.await(30, TimeUnit.SECONDS)
        val ms    = (System.nanoTime() - t0) / 1000000L
        withClue(s"${seen.size} of ${readable.size} readable nodes reported within $ms ms: ")(all shouldBe true)
        info(s"${readable.size} nodes, one subscription, every initial value within $ms ms")
        sub.cancel()
      finally
        client.disconnect()
        server.stop()
