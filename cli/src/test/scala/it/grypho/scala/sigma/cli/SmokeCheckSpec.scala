package it.grypho.scala.sigma.cli

import com.ghgande.j2mod.modbus.procimg.{SimpleProcessImage, SimpleRegister}
import com.ghgande.j2mod.modbus.slave.ModbusSlaveFactory
import it.grypho.scala.sigma.comm.BrowsedNode
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.opc.{OpcServer, OpcServerConfig}
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.eclipse.milo.opcua.stack.core.types.enumerated.NodeClass
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.charset.StandardCharsets

/** SIGMA F_0135 — `sigma smoke-check` leaves the device as it found it, and fails where nothing of
  * the PLC's application is served.
  *
  * The Modbus check wrote 42.0 to holding registers 0–1 of whatever `--host` named and never
  * put them back: on a commissioned PLC, a setpoint or a command word. The OPC UA check counted
  * every variable under Objects, namespace 0's diagnostics included, so it passed against any
  * server at all.
  */
class SmokeCheckSpec extends AnyFunSpec with Matchers:

  private def exit(args: String*): Int = runCaptured(args*)._1

  /** The exit code and what the command printed, which a failing assertion shows. */
  private def runCaptured(args: String*): (Int, String) =
    val buf  = new ByteArrayOutputStream()
    val code = Console.withOut(new PrintStream(buf, true, StandardCharsets.UTF_8))(Main.run(args.toArray))
    (code, buf.toString(StandardCharsets.UTF_8))

  private def freePort(): Int = OpcServer.freePort()

  // 12.5f is 0x41480000: two registers, high word first, as ModbusValueSource reads them.
  private val Original = Vector(0x4148, 0x0000, 0x1111, 0x2222, 0x4148, 0x0000, 0x3333, 0x4444)

  /** A Modbus TCP slave whose holding registers start as [[Original]]; `body` gets its port
    * and a reader of the registers' current values. */
  private def withSlave[A](body: (Int, () => Vector[Int]) => A): A = withSlaveOf(Original)(body)

  /** As [[withSlave]], the holding registers starting as `original`. */
  private def withSlaveOf[A](original: Vector[Int])(body: (Int, () => Vector[Int]) => A): A =
    val image = new SimpleProcessImage(1)
    original.foreach(v => image.addRegister(new SimpleRegister(v)))
    val port  = freePort()
    val slave = ModbusSlaveFactory.createTCPSlave(port, 5)
    slave.addProcessImage(1, image)
    slave.open()
    try body(port, () => original.indices.toVector.map(i => image.getRegister(i).getValue))
    finally ModbusSlaveFactory.close()

  describe("the Modbus check"):

    it("only reads, without --register"):
      withSlave { (port, registers) =>
        exit("smoke-check", "--protocol", "modbus", "--host", "127.0.0.1", "--port", port.toString) shouldBe 0
        registers() shouldBe Original
      }

    it("writes the register it is given, and puts it back"):
      withSlave { (port, registers) =>
        exit("smoke-check", "--protocol", "modbus", "--host", "127.0.0.1", "--port", port.toString,
             "--register", "4") shouldBe 0
        registers() shouldBe Original
      }

    // SIGMA F_0184 — the round trip read the two registers as a REAL and wrote it back through
    // floatToIntBits, which folds every NaN to 0x7FC00000: two INTs of -1 came back 0x7FC0 0x0000,
    // with PASS. Any 32 bits, a NaN's included, are put back as they were.
    it("puts back any 32 bits, a NaN's included, exactly"):
      for words <- Vector(Vector(0xFFFF, 0xFFFF), Vector(0x7F80, 0x0001), Vector(0x0000, 0x002A)) do
        withSlaveOf(Vector(0x1111, 0x2222) ++ words) { (port, registers) =>
          val (code, out) = runCaptured("smoke-check", "--protocol", "modbus", "--host", "127.0.0.1",
            "--port", port.toString, "--register", "2")
          withClue(out) {
            code shouldBe 0
            registers() shouldBe Vector(0x1111, 0x2222) ++ words
          }
        }

    it("refuses a register or a port that is not a number"):
      exit("smoke-check", "--protocol", "modbus", "--register", "x") shouldBe 1
      exit("smoke-check", "--protocol", "modbus", "--register", "-1") shouldBe 1
      exit("smoke-check", "--protocol", "modbus", "--port", "abc") shouldBe 1
      exit("smoke-check", "--protocol", "modbus", "--port", "70000") shouldBe 1

  describe("the OPC UA check"):

    val heater  = ControlModule(CmType.DO, Tag("HT-01"), "Heater")
    val project = SigmaProject(cells = Vector(ProcessCell("Cell", "Cell", Vector(
      ProcessUnit("U-01", "Unit", ConditionCatalog(Map.empty),
        Vector(EquipmentModule("EM-01", "EM", controlModules = Vector(heater))),
        Phases(PhaseModelKind.StateMachine, Vector.empty))))))

    def check(load: OpcServer => Unit)(expected: Int): Unit =
      val server = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma"))
      server.start()
      try
        load(server)
        val port        = java.net.URI.create(server.endpointUrl.replace("opc.tcp://", "http://")).getPort
        val (code, out) = runCaptured("smoke-check", "--protocol", "opc-ua", "--host", "127.0.0.1", "--port", port.toString)
        withClue(s"port $port, output:\n$out\n")(code shouldBe expected)
      finally server.stop()

    it("fails against a server that serves nothing beyond namespace 0"):
      check(_ => ())(1)

    it("passes against a server with an application's variables"):
      check(_.loadProject(project))(0)

  // SIGMA F_0142 (found on the way) — Milo keeps each session's diagnostics in its local namespace,
  // ns=1, under the Server object; a browse that reached them made a bare server pass.
  describe("SmokeCheck.applicationVariables"):
    val objects = new NodeId(0, 85)
    val server  = BrowsedNode(new NodeId(0, 2253), "Server", NodeClass.Object)
    val session = BrowsedNode(new NodeId(1, "s1/SessionDiagnostics"), "SessionDiagnostics", NodeClass.Variable)
    val ns0Var  = BrowsedNode(new NodeId(0, 2256), "ServerStatus", NodeClass.Variable)
    val app     = BrowsedNode(new NodeId(2, "Device"), "Device", NodeClass.Object)
    val appVar  = BrowsedNode(new NodeId(2, "Device/TT_01"), "TT_01", NodeClass.Variable)

    def tree(children: Map[NodeId, Vector[BrowsedNode]]): NodeId => Vector[BrowsedNode] =
      id => children.getOrElse(id, Vector.empty)

    it("finds nothing in the Server object, whatever namespace its variables are in"):
      SmokeCheck.applicationVariables(tree(Map(
        objects       -> Vector(server),
        server.nodeId -> Vector(session, ns0Var)))) shouldBe empty

    it("finds an application's variables outside namespace 0"):
      SmokeCheck.applicationVariables(tree(Map(
        objects       -> Vector(server, app),
        server.nodeId -> Vector(session),
        app.nodeId    -> Vector(appVar)))) shouldBe Vector(appVar)

    it("ends on folders that hold each other, and counts a variable once (F_0034)"):
      val inner = BrowsedNode(new NodeId(2, "Device/Inner"), "Inner", NodeClass.Object)
      SmokeCheck.applicationVariables(tree(Map(
        objects      -> Vector(app),
        app.nodeId   -> Vector(inner, appVar),
        inner.nodeId -> Vector(app, appVar)))) shouldBe Vector(appVar)
