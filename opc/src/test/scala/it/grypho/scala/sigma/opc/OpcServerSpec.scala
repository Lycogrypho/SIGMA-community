package it.grypho.scala.sigma.opc

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import org.eclipse.milo.opcua.sdk.client.OpcUaClient
import org.eclipse.milo.opcua.sdk.core.AccessLevel
import org.eclipse.milo.opcua.sdk.server.{ManagedNamespaceWithLifecycle, OpcUaServer}
import org.eclipse.milo.opcua.sdk.server.nodes.UaVariableNode
import org.eclipse.milo.opcua.stack.core.types.builtin.{LocalizedText, NodeId}
import org.eclipse.milo.opcua.stack.core.types.enumerated.TimestampsToReturn
import it.grypho.scala.sigma.core.behavior.BoolSignal

/** A namespace of one variable; a `failing` one throws while it starts, once it is registered and
  * its variable is there. */
private class StubNamespace(server: OpcUaServer, uri: String, failing: Boolean = false)
    extends ManagedNamespaceWithLifecycle(server, uri):
  val variable: NodeId = newNodeId("value")
  getLifecycleManager.addStartupTask { () =>
    val node = new UaVariableNode.UaVariableNodeBuilder(getNodeContext())
      .setNodeId(variable)
      .setAccessLevel(AccessLevel.READ_ONLY)
      .setUserAccessLevel(AccessLevel.READ_ONLY)
      .setBrowseName(newQualifiedName("value"))
      .setDisplayName(LocalizedText.english("value"))
      .setDataType(StdNodeIds.Boolean)
      .setTypeDefinition(StdNodeIds.BaseDataVariableType)
      .build()
    node.setValue(OpcValues.toDataValue(BoolSignal(true), StdNodeIds.Boolean))
    getNodeManager().addNode(node)
  }
  if failing then getLifecycleManager.addStartupTask(() => throw new IllegalStateException("namespace refused"))

class OpcServerSpec extends AnyFunSpec with Matchers:

  describe("OpcServer"):

    it("starts and stops cleanly"):
      val server = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-test-1"))
      noException should be thrownBy server.start()
      noException should be thrownBy server.stop()

    it("stop is idempotent when the server has not been started"):
      val server = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-test-2"))
      noException should be thrownBy server.stop()
      noException should be thrownBy server.stop()

    it("accepts an OPC UA client connection on the configured endpoint"):
      val server = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-test-3"))
      server.start()
      try
        // Milo 1.0 client: create + connect are synchronous and throw on failure.
        val client = OpcUaClient.create(server.endpointUrl)
        try client.connect()
        finally
          try client.disconnect() catch case _: Exception => ()
      finally
        server.stop()

  // ── SIGMA §1.11 ephemeral ports and stop/start safety ─────────────────────────────
  describe("OpcServer port allocation"):

    it("honours an explicitly configured port"):
      val server = new OpcServer(OpcServerConfig(port = 62599, serverName = "sigma-fixed"))
      server.boundPort shouldBe 62599
      server.endpointUrl shouldBe "opc.tcp://127.0.0.1:62599/sigma-fixed"

    it("resolves port 0 to a real free port before start"):
      // Before `start()` matters: callers read `endpointUrl` to build a client,
      // and some do so ahead of starting the server.
      val server = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-eph"))
      server.boundPort should not be 0
      server.boundPort should (be > 0 and be <= 65535)
      server.endpointUrl should include(server.boundPort.toString)

    it("keeps the resolved port stable across a stop/start cycle"):
      val server = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-eph-stable"))
      val first  = server.boundPort
      server.start()
      server.stop()
      server.boundPort shouldBe first
      server.endpointUrl should include(first.toString)

    // The property the suites depend on: one shared `port = 0` config must not
    // hand two servers the same port, or nothing is actually fixed.
    it("gives every instance built from one shared config a distinct port"):
      val shared  = OpcServerConfig(port = 0, serverName = "sigma-eph-shared")
      val servers = (1 to 5).map(_ => new OpcServer(shared))
      servers.map(_.boundPort).distinct should have size servers.size

    // F_0057 — the system's own choice went to another test before the server bound it.
    it("chooses a port the system does not hand out by itself, and passes over a taken one"):
      val ports = Vector.fill(20)(new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-range")).boundPort)
      all(ports) should (be >= 10000 and be < 32768)
      val next  = ports.last + 1
      val taken = scala.util.Try(new java.net.ServerSocket(next))
      try new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-range")).boundPort should not be next
      finally taken.foreach(_.close())

    // This is the SIGMA §1.11 failure reproduced deliberately: rebinding one port in
    // quick succession is exactly what AddressSpaceSpec did once per test.
    // The port must be fixed for the test to mean anything, but it is obtained
    // from an OS assignment rather than written as a literal — every port is
    // inside Windows' dynamic range, so a literal can be taken at any moment.
    it("can restart on the same fixed port immediately after stop"):
      val reused = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-probe")).boundPort
      val server = new OpcServer(OpcServerConfig(port = reused, serverName = "sigma-restart"))
      (1 to 3).foreach: i =>
        withClue(s"restart cycle $i: "):
          noException should be thrownBy server.start()
          val client = OpcUaClient.create(server.endpointUrl)
          try client.connect()
          finally
            try client.disconnect() catch case _: Exception => ()
          noException should be thrownBy server.stop()

    // F_0044: on Linux the closed connection of a client still attached stays in TIME_WAIT
    // on the server's port; taking that for a listener made `stop` wait out its whole limit.
    it("does not wait out the port-release limit when a client is still connected"):
      val server = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-stop-connected"))
      server.start()
      val client = OpcUaClient.create(server.endpointUrl)
      try
        client.connect()
        val before = System.nanoTime()
        server.stop()
        (System.nanoTime() - before) / 1000000L should be < OpcServer.PortReleaseTimeoutMs
      finally
        try client.disconnect() catch case _: Exception => ()

    // F_0027: Milo logs the system's reason and throws "No endpoints bound".
    it("says why it cannot start when another program holds its port, and starts once it is free"):
      val taken  = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
      val server = new OpcServer(OpcServerConfig(port = taken.getLocalPort, serverName = "sigma-taken"))
      try a[java.net.BindException] should be thrownBy server.start()
      finally taken.close()
      try noException should be thrownBy server.start()
      finally server.stop()

    it("releases the port by the time stop returns"):
      val server = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-release"))
      server.start()
      server.stop()
      // If stop only issued the close, this bind would intermittently fail —
      // which is the whole defect SIGMA §1.11 describes.
      val probe = new java.net.ServerSocket()
      try
        noException should be thrownBy
          probe.bind(new java.net.InetSocketAddress("0.0.0.0", server.boundPort))
      finally probe.close()

  // F_0023: the namespaces started before the failing one stayed registered, and nothing held
  // them any more, so no later load or stop shut them down.
  describe("OpcServer, when a load fails partway"):

    /** A started server, and the Milo server behind it. */
    def withServer(f: (OpcServer, OpcUaServer) => Unit): Unit =
      var milo   = Option.empty[OpcUaServer]
      val server = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-partial"), (c, t) =>
        val s = new OpcUaServer(c, t)
        milo = Some(s)
        s)
      server.start()
      try f(server, milo.getOrElse(fail("no server was built")))
      finally server.stop()

    /** For each namespace, whether a client reads its variable. */
    def served(server: OpcServer, namespaces: StubNamespace*): Seq[Boolean] =
      val client = OpcUaClient.create(server.endpointUrl)
      try
        client.connect()
        namespaces.map(ns => client.readValue(0.0, TimestampsToReturn.Neither, ns.variable).getStatusCode.isGood)
      finally
        try client.disconnect() catch case _: Exception => ()

    it("serves none of its namespaces, the failing one included"):
      withServer { (server, milo) =>
        val first  = new StubNamespace(milo, "urn:test:first")
        val second = new StubNamespace(milo, "urn:test:second", failing = true)
        val third  = new StubNamespace(milo, "urn:test:third")
        val thrown = the[Exception] thrownBy server.publish(Vector(first, second, third))
        thrown.getMessage should include("refused")
        served(server, first, second, third) shouldBe Seq(false, false, false)
      }

    it("serves the next load, and not what the failed one had started"):
      withServer { (server, milo) =>
        val dead = new StubNamespace(milo, "urn:test:first")
        an[Exception] should be thrownBy server.publish(Vector(dead, new StubNamespace(milo, "urn:test:second", failing = true)))
        val next = new StubNamespace(milo, "urn:test:next")
        server.publish(Vector(next))
        served(server, dead, next) shouldBe Seq(false, true)
      }

  // SIGMA F_0078: it bound every interface by default and advertised 127.0.0.1 whatever it bound,
  // so a running simulation took anonymous writes from the network, and a client elsewhere
  // was handed an endpoint pointing back at itself.
  describe("OpcServer binding (SIGMA F_0078)"):

    it("listens on loopback unless told otherwise"):
      OpcServerConfig().host shouldBe "127.0.0.1"
      new OpcServer(OpcServerConfig(port = 0)).endpointUrl should startWith("opc.tcp://127.0.0.1:")

    it("refuses a connection on this machine's network address by default"):
      val address = siteAddress.getOrElse(cancel("no non-loopback IPv4 address on this machine"))
      val server  = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-bind-default"))
      server.start()
      try
        reachable("127.0.0.1", server.boundPort) shouldBe true
        reachable(address, server.boundPort) shouldBe false
      finally server.stop()

    it("bound to one address, is reached and advertised there, and not on loopback"):
      val address = siteAddress.getOrElse(cancel("no non-loopback IPv4 address on this machine"))
      val server  = new OpcServer(OpcServerConfig(host = address, port = 0, serverName = "sigma-bind-one"))
      server.config.advertisedHosts shouldBe Vector(address)
      server.endpointUrl should startWith(s"opc.tcp://$address:")
      server.start()
      try
        reachable("127.0.0.1", server.boundPort) shouldBe false
        connects(server.endpointUrl) shouldBe true
      finally server.stop()

    it("bound to every interface, is reached on loopback and on the network"):
      val config = OpcServerConfig(host = "0.0.0.0", port = 0, serverName = "sigma-bind-all")
      config.advertisedHosts.head shouldBe "127.0.0.1"
      val server = new OpcServer(config)
      server.endpointUrl should startWith("opc.tcp://127.0.0.1:")
      server.start()
      try
        connects(server.endpointUrl) shouldBe true
        siteAddress.foreach(a => reachable(a, server.boundPort) shouldBe true)
      finally server.stop()

    it("writes an IPv6 bind in brackets"):
      OpcServerConfig(host = "::1", port = 4840).endpointUrl(4840) shouldBe "opc.tcp://[::1]:4840/sigma"
      OpcServerConfig(host = "::").connectHost shouldBe "127.0.0.1"

    it("knows loopback by every name, in any case"):
      Seq("127.0.0.1", "localhost", "LOCALHOST", "::1", "[::1]").foreach(h => OpcServerConfig.isLoopback(h) shouldBe true)
      Seq("0.0.0.0", "192.168.1.5", "::").foreach(h => OpcServerConfig.isLoopback(h) shouldBe false)

  /** An IPv4 address of this machine other than loopback, if it has one that is up. */
  private def siteAddress: Option[String] =
    import scala.jdk.CollectionConverters.*
    java.net.NetworkInterface.networkInterfaces().iterator().asScala
      .filter(i => i.isUp && !i.isLoopback)
      .flatMap(_.getInetAddresses.asScala)
      .collectFirst { case a: java.net.Inet4Address if !a.isLoopbackAddress && !a.isLinkLocalAddress => a.getHostAddress }

  /** Whether a TCP connection to `host:port` is accepted. */
  private def reachable(host: String, port: Int): Boolean =
    val socket = new java.net.Socket()
    try
      socket.connect(new java.net.InetSocketAddress(host, port), 2000)
      true
    catch case _: java.io.IOException => false
    finally socket.close()

  /** Whether an OPC UA session opens at `url`, following the endpoint the server hands back. */
  private def connects(url: String): Boolean =
    val client = OpcUaClient.create(url)
    try
      client.connect()
      true
    finally
      try client.disconnect() catch case _: Exception => ()
