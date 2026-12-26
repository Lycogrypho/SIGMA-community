package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.hmi.HmiServer
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import upickle.default.*

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}

/** SIGMA F_0095 — the `CM_AC` and ACA routes, and what the hierarchy tells the editor, over real HTTP. */
class AdvancedControllerApiSpec extends AnyFunSpec with Matchers with BeforeAndAfterAll:

  import AdvancedControllerMutationsSpec.{config, project}

  private val server = new HmiServer(project(withAc = false), None, port = 0)
  private val http   = HttpClient.newHttpClient()

  override protected def beforeAll(): Unit = server.start()
  override protected def afterAll(): Unit  = server.stop()

  private def send(method: String, path: String, body: String = ""): (Int, String) =
    val publisher =
      if body.isEmpty then HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body)
    val res = http.send(HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:${server.boundPort}$path"))
      .method(method, publisher).build(), HttpResponse.BodyHandlers.ofString())
    (res.statusCode(), res.body())

  private def reset(p: SigmaProject): Unit = assert(send("POST", "/api/project/load", SigmaProject.encode(p))._1 == 200)

  private def hierarchy(): HierarchyResponse = read[HierarchyResponse](send("GET", "/api/project/hierarchy")._2)

  private def acNode(h: HierarchyResponse, tag: String): Option[AcConfigNode] =
    h.cells.flatMap(_.units).flatMap(_.ems).flatMap(_.cms).find(_.tags.contains(tag)).flatMap(_.ac)

  private val wire = AcConfigNode(kind = "mpc", aca = "edge-1",
    inputs = Vector(AcInputNode("PT1", "PT-01", "bar")), cvs = Vector(AcCvNode("P", "bar", Map("PT1" -> 1.0))),
    outputs = Vector(AcOutputNode("P1", "P-01", "%")), parameters = Vector(AcParamNode("rho1", number = Some(20))))

  describe("the hierarchy"):

    // With no contract installed, as in `hmi`'s tests (SIGMA F_0164): the model's roles, no grammar, no
    // kind. The contract's node is tested where it is installed.
    it("tells the editor the contract, and that CM_AC is made with its configuration"):
      reset(project(withAc = false))
      val h = hierarchy()
      h.acContract.copy(notice = None) shouldBe AcContractNode(5, "",
        Vector("measured", "disturbance"), Vector("setpoint", "upper", "lower", "within"))
      h.cmTypes.filter(_.advanced).map(_.name) shouldBe Vector("AC")
      h.acas shouldBe Vector(AcaNode("edge-1"))

    it("shows a controller's configuration, and the controllers each ACA runs"):
      reset(project())
      val h = hierarchy()
      acNode(h, "AC-01") shouldBe Some(AcCodec.node(config))
      h.cells.flatMap(_.units).flatMap(_.ems).flatMap(_.cms).find(_.tags.contains("AC-01")).exists(_.configurable) shouldBe true
      h.acas shouldBe Vector(AcaNode("edge-1", "", Vector("C/U-01/EM-01/AC-01")))

  describe("POST and PUT /api/project/cm/ac"):

    it("adds a controller with an identity the server makes, then edits it keeping that identity"):
      reset(project(withAc = false))
      val add = AddAdvancedControllerRequest("C", "U-01", "EM-01", "AC-01", "limit", wire.copy(identity = config.identity.toString))
      send("POST", "/api/project/cm/ac", write(add))._1 shouldBe 200
      val made = acNode(hierarchy(), "AC-01")
      made.map(_.copy(identity = "")) shouldBe Some(wire)
      made.map(_.identity) should not be Some(config.identity.toString)

      val edit = SetAdvancedControllerRequest("C", "U-01", "EM-01", "AC-01", wire.copy(ts = 2.0))
      send("PUT", "/api/project/cm/ac", write(edit))._1 shouldBe 200
      acNode(hierarchy(), "AC-01") shouldBe made.map(_.copy(ts = 2.0))

    it("refuses an unknown role, naming it, and what the gate refuses"):
      reset(project())
      val badRole = SetAdvancedControllerRequest("C", "U-01", "EM-01", "AC-01",
        wire.copy(cvs = Vector(AcCvNode("P", "bar", Map("PT1" -> 1.0), role = "limit"))))
      val (s1, b1) = send("PUT", "/api/project/cm/ac", write(badRole))
      (s1, ujson.read(b1)("error").str) shouldBe (400, "CV 'P': unknown role 'limit'")
      val (s2, b2) = send("PUT", "/api/project/cm/ac", write(badRole.copy(config = wire.copy(aca = "edge-9"))))
      s2 shouldBe 400
      ujson.read(b2)("error").str should include("names ACA 'edge-9', which the project does not declare")

    it("refuses a parameter that is neither a number nor a text"):
      reset(project())
      val r = SetAdvancedControllerRequest("C", "U-01", "EM-01", "AC-01", wire.copy(parameters = Vector(AcParamNode("np"))))
      val (s, b) = send("PUT", "/api/project/cm/ac", write(r))
      (s, ujson.read(b)("error").str) shouldBe (400, "parameter 'np': a number or a text, exactly one")

  describe("the ACA routes"):

    it("add, describe, rename — repointing the controller — and remove an ACA"):
      reset(project())
      send("POST", "/api/project/aca", write(AcaRequest("edge-2")))._1 shouldBe 200
      send("PUT", "/api/project/aca", write(AcaRequest("edge-2", "spare")))._1 shouldBe 200
      send("POST", "/api/project/aca/rename", write(RenameAcaRequest("edge-1", "edge-A")))._1 shouldBe 200
      val h = hierarchy()
      h.acas shouldBe Vector(AcaNode("edge-A", "", Vector("C/U-01/EM-01/AC-01")), AcaNode("edge-2", "spare"))
      acNode(h, "AC-01").map(_.aca) shouldBe Some("edge-A")
      send("DELETE", "/api/project/aca", write(RemoveAcaRequest("edge-A")))._1 shouldBe 400
      send("DELETE", "/api/project/aca", write(RemoveAcaRequest("edge-2")))._1 shouldBe 200
      hierarchy().acas.map(_.name) shouldBe Vector("edge-A")

  // SIGMA F_0158 - a hypothesis on the wire: a blank one is none; the gate judges the name.
  describe("a hypothesis"):

    it("travels both ways, a blank one as none"):
      val named = config.copy(hypothesis = Some("plant.json"))
      AcCodec.model(AcCodec.node(named)).map(_.hypothesis) shouldBe Right(Some("plant.json"))
      AcCodec.model(AcCodec.node(config).copy(hypothesis = Some("  "))).map(_.hypothesis) shouldBe Right(None)
