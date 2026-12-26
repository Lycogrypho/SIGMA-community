package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.core.behavior.Validate as CoreValidate
import it.grypho.scala.sigma.hmi.HmiServer
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funspec.AnyFunSpec

import java.net.{URI, URLEncoder}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/** M10 exit criterion (SIGMA §3.10.7): drives the Graphical HMI's Project REST API
  * over HTTP exactly as the browser does, for [[ReferenceProjectExtended.tank]].
  *
  * Asserts the overall acceptance gate: navigate the hierarchy, perform each
  * structural mutation (status / rename / add CM / remove CM) with 200 + a
  * still-valid project, reject an invalid one with 400 without corrupting state,
  * persist to disk and read it back, and re-generate artifacts — all without
  * touching Scala source.
  */
class M10ExitCriterionSpec extends AnyFunSpec with BeforeAndAfterAll:

  // port = 0 — OS-assigned, read back after start (SIGMA §1.11).
  private val server = new HmiServer(SigmaProject(cells = Vector(ReferenceProjectExtended.tank)), None, port = 0)
  private val http   = HttpClient.newHttpClient()

  override protected def beforeAll(): Unit = server.start()
  override protected def afterAll(): Unit  = server.stop()

  private def send(method: String, path: String, body: String = ""): (Int, String) =
    val publisher =
      if body.isEmpty then HttpRequest.BodyPublishers.noBody()
      else HttpRequest.BodyPublishers.ofString(body)
    val req = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:${server.boundPort}$path"))
      .method(method, publisher).build()
    val res = http.send(req, HttpResponse.BodyHandlers.ofString())
    (res.statusCode(), res.body())

  /** Reload the pristine reference project so each mutation test is independent. */
  private def resetProject(): Unit =
    val (status, _) = send("POST", "/api/project/load",
      SigmaProject.encode(SigmaProject(cells = Vector(ReferenceProjectExtended.tank))))
    assert(status == 200)

  /** Every cell in the decoded project passes core validation. */
  private def assertValidProject(body: String): Unit =
    val proj = SigmaProject.decode(body).toOption.getOrElse(fail(s"undecodable project: $body"))
    proj.cells.foreach(c => assert(CoreValidate.processCell(c).isRight, s"cell ${c.name} failed validation"))

  describe("hierarchy"):

    it("GET /api/project/hierarchy matches the reference model shape"):
      resetProject()
      val (status, body) = send("GET", "/api/project/hierarchy")
      assert(status == 200)
      val json  = ujson.read(body)
      val cells = json("cells").arr
      assert(cells.length == 1)
      assert(cells(0)("name").str == "tank_cell")
      val units = cells(0)("units").arr
      assert(units.length == 1)
      assert(units(0)("id").str == "TK-01")
      val ems = units(0)("ems").arr
      assert(ems.length == 3)                                   // EM-01-01/02/03
      assert(ems.map(_("cms").arr.length).sum == 8)            // 2 + 2 + 4 control modules
      assert(units(0)("phases").arr.map(_("name").str).toSet == Set("fill", "preparation", "production"))

  describe("structural mutation: device status"):

    it("valid status change returns 200 and a still-valid project"):
      resetProject()
      val body = """{"cell":"tank_cell","unit":"TK-01","phase":"fill","state":"execute","em":"EM-01-03","status":"holding"}"""
      val (status, resp) = send("PUT", "/api/project/status", body)
      assert(status == 200)
      assertValidProject(resp)

    it("invalid status change returns 400 and leaves state intact"):
      resetProject()
      val bad = """{"cell":"tank_cell","unit":"TK-01","phase":"fill","state":"execute","em":"EM-01-03","status":"does-not-exist"}"""
      val (status, _) = send("PUT", "/api/project/status", bad)
      assert(status == 400)
      val (_, after) = send("GET", "/api/project")
      assertValidProject(after)
      assert(ujson.read(after)("cells")(0)("name").str == "tank_cell")

  describe("structural mutation: rename"):

    it("rename cell returns 200 and a still-valid project"):
      resetProject()
      val (status, resp) = send("PUT", "/api/project/rename",
        """{"kind":"cell","cell":"tank_cell","newName":"tank_cell_v2"}""")
      assert(status == 200)
      assertValidProject(resp)
      assert(ujson.read(resp)("cells")(0)("name").str == "tank_cell_v2")

  describe("structural mutation: add / remove CM"):

    it("add CM returns 200 and grows the EM's control-module count"):
      resetProject()
      val (status, resp) = send("POST", "/api/project/cm",
        """{"cell":"tank_cell","unit":"TK-01","em":"EM-01-01","cmType":"AI","tag":"PT-01-01-99","description":"aux pressure"}""")
      assert(status == 200)
      assertValidProject(resp)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      assert(ujson.read(hier)("cells")(0)("units")(0)("ems").arr.map(_("cms").arr.length).sum == 9)

    it("remove CM returns 200 and shrinks the control-module count"):
      resetProject()
      val (status, resp) = send("DELETE", "/api/project/cm",
        """{"cell":"tank_cell","unit":"TK-01","em":"EM-01-01","tag":"TT-01-01-01"}""")
      assert(status == 200)
      assertValidProject(resp)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      assert(ujson.read(hier)("cells")(0)("units")(0)("ems").arr.map(_("cms").arr.length).sum == 7)

  describe("persistence"):

    // The claim — an edit survives a round trip through disk — is unchanged.
    // What changed in M34 is the shape: `path` is the destination *folder*, and
    // the model inside is named after it, so this no longer picks a filename.
    it("save then read back from disk preserves an edit"):
      resetProject()
      val (rc, _) = send("PUT", "/api/project/rename",
        """{"kind":"cell","cell":"tank_cell","newName":"tank_persisted"}""")
      assert(rc == 200)
      val folder  = Files.createTempDirectory("m10-save").resolve("TankProject")
      val (sc, _) = send("POST", "/api/project/save", ujson.Obj("path" -> folder.toString).render())
      assert(sc == 200)
      val model  = folder.resolve("TankProject.json")
      val onDisk = SigmaProject.decode(Files.readString(model)).toOption.getOrElse(fail("saved file undecodable"))
      assert(onDisk.cells.head.name == "tank_persisted")

  describe("generation"):

    it("generate?platform=st returns and writes the expected artifacts"):
      resetProject()
      val outDir = Files.createTempDirectory("m10-gen")
      val enc    = URLEncoder.encode(outDir.toString, StandardCharsets.UTF_8)
      val (status, body) = send("POST", s"/api/project/generate?platform=st&out=$enc")
      assert(status == 200)
      val files = ujson.read(body)("files").arr.map(_.str)
      assert(files.contains("st/tank_cell/globals.st"))
      assert(files.contains("st/tank_cell/phase_TK_01_fill.st"))
      assert(Files.exists(outDir.resolve("st/tank_cell/globals.st")))
