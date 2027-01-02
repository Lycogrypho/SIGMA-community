package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.hmi.project.TestProjectFixture
import it.grypho.scala.sigma.opc.OpcServer
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import scala.jdk.CollectionConverters.*

/** SIGMA F_0078 — where the simulation the HMI starts serves OPC UA. It kept
  * `OpcServerConfig`'s default, every interface, anonymously, while the HMI itself is
  * loopback-only. Followed end to end: `HmiServer` → `SimController` → the bound socket,
  * and the HMI's own client connecting where the server listens. */
class SimOpcBindSpec extends AnyFunSpec with Matchers:

  describe("SimController.configFor"):

    it("binds the host it is given, with the endpoint's port and name"):
      val c = SimController.configFor("opc.tcp://127.0.0.1:4841/plant", "0.0.0.0")
      (c.host, c.port, c.serverName) shouldBe ("0.0.0.0", 4841, "plant")

    it("takes the port after an IPv6 address, whose own colons are not the port's (F_0035)"):
      SimController.configFor("opc.tcp://[::1]:4841/plant", "::1").port shouldBe 4841
      SimController.configFor("opc.tcp://[::1]/plant", "::1").port shouldBe 4840

  // F_0035: the run stayed "running" on a server that was gone, and only a restart of the HMI cleared it.
  describe("SimController.ended, when the server does not close"):

    it("ends the run all the same, and says what failed"):
      var ended  = false
      val result = SimController.ended(() => throw new java.util.concurrent.TimeoutException("no answer"), () => ended = true)
      result.left.getOrElse("") should include("no answer")
      ended shouldBe true
      SimController.ended(() => (), () => ()) shouldBe Right(())

  describe("the HMI's simulation"):

    it("listens on loopback by default"):
      val port   = freePort()
      val server = new HmiServer(TestProjectFixture.project, port = 0,
                                 simOpcEndpoint = s"opc.tcp://127.0.0.1:$port/sigma")
      server.liveEndpointUrl shouldBe s"opc.tcp://127.0.0.1:$port/sigma"
      running(server) {
        reachable("127.0.0.1", port) shouldBe true
        siteAddress.foreach(a => reachable(a, port) shouldBe false)
      }

    it("listens on --opc-host, and the HMI connects to it there"):
      val address = siteAddress.getOrElse(cancel("no non-loopback IPv4 address on this machine"))
      val port    = freePort()
      val server  = new HmiServer(TestProjectFixture.project, port = 0,
                                  simOpcEndpoint = s"opc.tcp://127.0.0.1:$port/sigma", simOpcHost = address)
      server.liveEndpointUrl shouldBe s"opc.tcp://$address:$port/sigma"
      running(server) {   // the start connects the HMI's client: it would fail at 127.0.0.1
        reachable(address, port) shouldBe true
        reachable("127.0.0.1", port) shouldBe false
      }

  // SIGMA F_0134 — the HMI has one OPC UA client, built on the external endpoint when it monitors one,
  // so a simulation started there bound its own server and then connected to the plant: the live
  // view showed the plant, and every write from the simulation panel went to it.
  describe("an HMI that monitors an external endpoint"):

    it("refuses to start a simulation, naming the endpoint"):
      val external = s"opc.tcp://127.0.0.1:${freePort()}/plc"
      val server   = new HmiServer(TestProjectFixture.project, port = 0, opcEndpointUrl = Some(external))
      val started  = server.sim.start("cell1", "U-01", "fill")
      try
        started.left.toOption.getOrElse("") should include(external)
        server.sim.isRunning shouldBe false
      finally if server.sim.isRunning then server.sim.stop()

  /** Run `body` while a simulation of the fixture is running on `server`. */
  private def running(server: HmiServer)(body: => Unit): Unit =
    server.start()
    try
      server.sim.start("cell1", "U-01", "fill") shouldBe Right(())
      try body finally server.sim.stop()
    finally server.stop()

  private def freePort(): Int = OpcServer.freePort()

  /** An IPv4 address of this machine other than loopback, if it has one that is up. */
  private def siteAddress: Option[String] =
    java.net.NetworkInterface.networkInterfaces().iterator().asScala
      .filter(i => i.isUp && !i.isLoopback)
      .flatMap(_.getInetAddresses.asScala)
      .collectFirst { case a: java.net.Inet4Address if !a.isLoopbackAddress && !a.isLinkLocalAddress => a.getHostAddress }

  private def reachable(host: String, port: Int): Boolean =
    val socket = new java.net.Socket()
    try
      socket.connect(new java.net.InetSocketAddress(host, port), 2000)
      true
    catch case _: java.io.IOException => false
    finally socket.close()
