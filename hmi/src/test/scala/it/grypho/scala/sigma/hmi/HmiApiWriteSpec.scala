package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.{OpcClient, OpcSecurity}

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.opc.{OpcServer, OpcServerConfig, SigmaNamespace}
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.runtime.{PhaseState, RuntimeValueSource}
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.net.URI
import java.net.URLEncoder
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets

/** SIGMA F_0034 — `POST /api/write`, the live command panel's path to a controller.
  *
  * The frontend half (`MonitoringServiceSpec`) and the OPC half
  * (`OpcClientSpec.writeValue`) were each covered; the HTTP endpoint joining them
  * was not, by anything — the e2e suite only checks that the panel appears.
  *
  * Driven against a real OPC server and a bridged [[HmiServer]], as
  * `SseStreamSpec` is, because the point is the join: a percent-encoded form
  * body in, a value readable on the OPC side out.
  */
class HmiApiWriteSpec extends AnyFunSpec with Matchers:

  private val heater  = ControlModule(CmType.DO, Tag("HT-01"), "Heater")
  private val valve   = ControlModule(CmType.AO, Tag("FV-01"), "Valve")
  private val em      = EquipmentModule("EM-01", "Test EM", controlModules = Vector(heater, valve))
  private val unit    = ProcessUnit("U-01", "Test Unit", ConditionCatalog(Map.empty),
                          Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))
  private val project = SigmaProject(cells = Vector(ProcessCell("TestCell", "Test", Vector(unit))))

  private val http = HttpClient.newHttpClient()

  /** `(hmiPort, a second OPC client for reading back, SIGMA namespace index)`. */
  private def withBridge[A](body: (Int, OpcClient, Int) => A): A =
    val opc = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-write-test"))
    opc.start()
    opc.loadProject(project)
    val hmi = new HmiServer(project, None, port = 0, opcEndpointUrl = Some(opc.endpointUrl))
    hmi.start()
    val reader = OpcTestClient(opc.endpointUrl)
    reader.connect()
    try body(hmi.boundPort, reader, reader.namespaceIndex(SigmaNamespace.NAMESPACE_URI))
    finally
      try reader.disconnect() catch case _: Exception => ()
      hmi.stop()
      opc.stop()

  private def post(port: Int, body: String): HttpResponse[String] =
    http.send(
      HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/write"))
        .header("Content-Type", "application/x-www-form-urlencoded")
        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
      HttpResponse.BodyHandlers.ofString())

  /** What `MonitoringService.writeValue` sends: both fields percent-encoded, so
    * the `=`, `;` and `/` of a node id all arrive escaped. */
  private def form(nodeId: String, value: String): String =
    def enc(s: String) = URLEncoder.encode(s, StandardCharsets.UTF_8)
    s"nodeId=${enc(nodeId)}&value=${enc(value)}"

  private val HeaterPath = "TestCell/TestCell/U-01/EM-01/HT_01"
  private val ValvePath  = "TestCell/TestCell/U-01/EM-01/FV_01"

  // M42.18 — a phased unit backed by a real simulation, so the join is HTTP form
  // body → OPC Int32/Boolean node → runtime command, end to end.
  private val fill         = Phase("fill", Map.empty, Vector.empty, Vector.empty)
  private val phasedUnit   = unit.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(fill)))
  private val phasedProject = SigmaProject(cells = Vector(ProcessCell("TestCell", "Test", Vector(phasedUnit))))

  private def withSim[A](body: (Int, OpcClient, Int, RuntimeValueSource) => A): A =
    // SIGMA F_0046 — scoped to the unit the namespace binds it to, as SimController does.
    val vs  = new RuntimeValueSource(fill, scope = RuntimeTags.unitScope("TestCell", "U-01"))
    val opc = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-write-sim"))
    opc.start()
    opc.loadProject(phasedProject, vs, Set("TestCell" -> "U-01"))
    val hmi = new HmiServer(phasedProject, None, port = 0, opcEndpointUrl = Some(opc.endpointUrl))
    hmi.start()
    val reader = OpcTestClient(opc.endpointUrl)
    reader.connect()
    try body(hmi.boundPort, reader, reader.namespaceIndex(SigmaNamespace.NAMESPACE_URI), vs)
    finally
      try reader.disconnect() catch case _: Exception => ()
      hmi.stop()
      opc.stop()

  private val CntrlCmdPath = "TestCell/TestCell/U-01/packml/Command/CntrlCmd"
  private val CmdReqPath   = "TestCell/TestCell/U-01/packml/Command/CmdChangeRequest"
  private val ModeCurPath  = "TestCell/TestCell/U-01/packml/Status/UnitModeCurrent"

  describe("POST /api/write"):

    it("writes a boolean sent percent-encoded, as the frontend sends it"):
      withBridge { (port, reader, ns) =>
        val r = post(port, form(s"ns=$ns;s=$HeaterPath", "true"))
        withClue(r.body)(r.statusCode shouldBe 204)
        reader.readValue(new NodeId(ns, HeaterPath)).getValue.getValue shouldBe java.lang.Boolean.TRUE
      }

    it("writes a number as a Float"):
      withBridge { (port, reader, ns) =>
        val r = post(port, form(s"ns=$ns;s=$ValvePath", "42.5"))
        withClue(r.body)(r.statusCode shouldBe 204)
        reader.readValue(new NodeId(ns, ValvePath)).getValue.getValue shouldBe java.lang.Float.valueOf(42.5f)
      }

    // M42.18 — what the live command panel now sends: the command number into an
    // Int32 node, then a number into a Boolean one; both arrive as the frontend's
    // decimal strings and must land as the node's type, or Milo refuses them.
    it("drives a simulated unit through its PackTags, coercing to the node's type"):
      withSim { (port, reader, ns, vs) =>
        val r1 = post(port, form(s"ns=$ns;s=$CntrlCmdPath", "1"))        // Reset
        withClue(r1.body)(r1.statusCode shouldBe 204)
        reader.readValue(new NodeId(ns, CntrlCmdPath)).getValue.getValue shouldBe java.lang.Integer.valueOf(1)
        vs.snapshot.phaseState shouldBe PhaseState.Stopped                 // the latch alone does nothing
        val r2 = post(port, form(s"ns=$ns;s=$CmdReqPath", "1"))
        withClue(r2.body)(r2.statusCode shouldBe 204)
        vs.snapshot.phaseState shouldBe PhaseState.Idle                    // Resetting, drained
        reader.readValue(new NodeId(ns, ModeCurPath)).getValue.getValue shouldBe java.lang.Integer.valueOf(1)
      }

    it("answers a node that does not exist with 400, not 500"):
      withBridge { (port, _, ns) =>
        val r = post(port, form(s"ns=$ns;s=TestCell/U-01/no/such/node", "1"))
        r.statusCode shouldBe 400
        ujson.read(r.body)("error").str should include("no such node")
      }

    it("refuses anything but POST"):
      withBridge { (port, _, _) =>
        val r = http.send(HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/write")).GET().build(),
                          HttpResponse.BodyHandlers.ofString())
        r.statusCode shouldBe 405
      }

    it("answers a missing field with 400 and names it"):
      withBridge { (port, _, ns) =>
        val r = post(port, s"nodeId=${URLEncoder.encode(s"ns=$ns;s=$HeaterPath", StandardCharsets.UTF_8)}")
        r.statusCode shouldBe 400
        ujson.read(r.body)("error").str should include("missing value")
      }

    // Each of these was a 500 with a stack trace in the log before SIGMA F_0034.
    it("answers a value that is not a boolean or a number with 400, not 500"):
      withBridge { (port, _, ns) =>
        val r = post(port, form(s"ns=$ns;s=$HeaterPath", "abc"))
        r.statusCode shouldBe 400
        ujson.read(r.body)("error").str should include("value must be")
      }

    it("answers a malformed percent-escape with 400, not 500"):
      withBridge { (port, _, ns) =>
        val r = post(port, s"nodeId=ns%3D$ns%3Bs%3D${HeaterPath}&value=%zz")
        r.statusCode shouldBe 400
      }

    it("answers a node id of the wrong shape with 400"):
      withBridge { (port, _, _) =>
        val r = post(port, form("i=85", "true"))
        r.statusCode shouldBe 400
        ujson.read(r.body)("error").str should include("nodeId must look like")
      }

  describe("HmiApi.coerce"):

    it("rounds a number to an Int32 node, tests it against zero for a Boolean one, and leaves a Float node's alone"):
      HmiApi.coerce(java.lang.Float.valueOf(2.4f), new NodeId(0, 6))  shouldBe java.lang.Integer.valueOf(2)
      HmiApi.coerce(java.lang.Float.valueOf(1.0f), new NodeId(0, 1))  shouldBe java.lang.Boolean.TRUE
      HmiApi.coerce(java.lang.Boolean.TRUE,        new NodeId(0, 6))  shouldBe java.lang.Integer.valueOf(1)
      HmiApi.coerce(java.lang.Float.valueOf(2.4f), new NodeId(0, 10)) shouldBe java.lang.Float.valueOf(2.4f)

  describe("HmiApi.parseValue"):

    it("accepts true/false in any case and finite numbers"):
      HmiApi.parseValue("TRUE") shouldBe Some(java.lang.Boolean.TRUE)
      HmiApi.parseValue(" false ") shouldBe Some(java.lang.Boolean.FALSE)
      HmiApi.parseValue("-3.25") shouldBe Some(java.lang.Float.valueOf(-3.25f))

    it("refuses text, NaN and values that overflow a Float"):
      HmiApi.parseValue("abc") shouldBe None
      HmiApi.parseValue("NaN") shouldBe None
      HmiApi.parseValue("1e40") shouldBe None
