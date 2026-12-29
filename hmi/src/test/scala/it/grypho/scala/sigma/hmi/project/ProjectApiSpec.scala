package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.{Condition, Duration}
import it.grypho.scala.sigma.core.behavior.{ProcessUnit, ProcessCell, ConditionCatalog, Phases, PhaseModelKind, UnitClass, ClassCatalog}
import it.grypho.scala.sigma.core.behavior.{EmClass, EmSlot, EmBinding, CmShape, CmType}
import it.grypho.scala.sigma.hmi.HmiServer
import it.grypho.scala.sigma.persistence.{LibraryKind, LibraryStore, SigmaProject}
import it.grypho.scala.sigma.testkit.ProjectApiFixture
import it.grypho.scala.sigma.testkit.ProjectApiFixture.json
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funspec.AnyFunSpec

import java.net.http.HttpClient
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/** Project REST API integration test: real [[HmiServer]] (edit mode — no OPC
  * connection), real HTTP round-trips via `java.net.http.HttpClient`.
  */
class ProjectApiSpec extends AnyFunSpec with BeforeAndAfterAll:

  // port = 0 — OS-assigned, read back after start (SIGMA §1.11).
  private val server = new HmiServer(TestProjectFixture.project, None, port = 0)
  private val http   = HttpClient.newHttpClient()

  private val libTestPrefix = "_piapitest_"

  override protected def beforeAll(): Unit = server.start()
  override protected def afterAll(): Unit =
    for kind <- LibraryKind.values do
      LibraryStore.list()
        .filter(e => e.kind == kind && e.name.startsWith(libTestPrefix))
        .foreach(e => LibraryStore.delete(kind, e.name))
    server.stop()

  private def send(method: String, path: String, body: String = ""): (Int, String) =
    ProjectApiFixture.send(http, server.boundPort)(method, path, body)

  /** Restore the pristine fixture project via POST /api/project/load. */
  private def resetProject(): Unit =
    val (status, _) = send("POST", "/api/project/load", SigmaProject.encode(TestProjectFixture.project))
    assert(status == 200)

  /** Put an EM class named `name` in the catalog, the only way there is since M40.7:
    * by promoting a module that already works. The route that minted an empty shell
    * is gone, so a fixture that needs a class has to earn one. */
  private def makeEmClass(name: String): Unit =
    val (status, body) = send("POST", "/api/project/promote/em",
      json("cell" -> "cell1", "unit" -> "U-01", "em" -> "EM-01", "className" -> name))
    assert(status == 200, body)

  /** The origin's `field`, asserting the kind matches it (M34.4). */
  private def originOf(kind: String): String =
    val (status, body) = send("GET", "/api/project/origin")
    assert(status == 200)
    val j = ujson.read(body)
    assert(j("kind").str == kind, s"expected origin kind '$kind', got '${j("kind").str}'")
    j(kind).str

  describe("GET /api/project"):

    it("returns the loaded project as decodable JSON"):
      resetProject()
      val (status, body) = send("GET", "/api/project")
      assert(status == 200)
      val decoded = SigmaProject.decode(body)
      assert(decoded.isRight)
      assert(decoded.toOption.get.cells == TestProjectFixture.project.cells)

  describe("GET /api/project/hierarchy"):

    it("returns the hierarchy tree with cells, units, EMs, CMs and phases"):
      resetProject()
      val (status, body) = send("GET", "/api/project/hierarchy")
      assert(status == 200)
      val json = ujson.read(body)
      val cell = json("cells")(0)
      assert(cell("name").str == "cell1")
      val unit = cell("units")(0)
      assert(unit("id").str == "U-01")
      assert(unit("ems").arr.map(_("id").str) == Seq("EM-01", "EM-02"))
      val em1 = unit("ems")(0)
      assert(em1("states").arr.map(_("name").str) == Seq("open", "closed"))
      assert(em1("cms")(0)("tags")(0).str == "LT-01")
      val phase = unit("phases")(0)
      assert(phase("name").str == "fill")
      assert(phase("slots")("execute")("statuses")(0)("em").str == "EM-01")
      assert(phase("slots")("execute")("statuses")(0)("status").str == "open")

  describe("PUT /api/project/status"):

    it("mutates a device status and the change is visible on GET"):
      resetProject()
      val body = """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute","em":"EM-01","status":"closed"}"""
      val (status, _) = send("PUT", "/api/project/status", body)
      assert(status == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val phase = ujson.read(hier)("cells")(0)("units")(0)("phases")(0)
      assert(phase("slots")("execute")("statuses")(0)("status").str == "closed")

    it("returns 400 for an invalid state and leaves the project unchanged"):
      resetProject()
      val body = """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute","em":"EM-01","status":"sideways"}"""
      val (status, resBody) = send("PUT", "/api/project/status", body)
      assert(status == 400)
      assert(ujson.read(resBody)("error").str.nonEmpty)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val phase = ujson.read(hier)("cells")(0)("units")(0)("phases")(0)
      assert(phase("slots")("execute")("statuses")(0)("status").str == "open")

    it("returns 400 for a missing field"):
      val (status, _) = send("PUT", "/api/project/status", """{"cell":"cell1"}""")
      assert(status == 400)

    it("returns 400 for a malformed JSON body"):
      val (status, _) = send("PUT", "/api/project/status", "not json")
      assert(status == 400)

  describe("PUT /api/project/rename"):

    it("renames an EM and rewrites phase references"):
      resetProject()
      val body = """{"kind":"em","cell":"cell1","unit":"U-01","em":"EM-01","newName":"EM-77"}"""
      val (status, _) = send("PUT", "/api/project/rename", body)
      assert(status == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val unit = ujson.read(hier)("cells")(0)("units")(0)
      assert(unit("ems")(0)("id").str == "EM-77")
      assert(unit("phases")(0)("slots")("execute")("statuses")(0)("em").str == "EM-77")

    it("returns 400 for an unknown rename kind"):
      val (status, _) = send("PUT", "/api/project/rename", """{"kind":"phase","cell":"cell1","newName":"x"}""")
      assert(status == 400)

  describe("POST + DELETE /api/project/cm"):

    it("adds and then removes a primitive CM"):
      resetProject()
      val addBody = """{"cell":"cell1","unit":"U-01","em":"EM-01","cmType":"AI","tag":"TT-01","description":"Temp"}"""
      val (addStatus, _) = send("POST", "/api/project/cm", addBody)
      assert(addStatus == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val cms = ujson.read(hier)("cells")(0)("units")(0)("ems")(0)("cms").arr
      assert(cms.exists(_("tags")(0).str == "TT-01"))

      val delBody = """{"cell":"cell1","unit":"U-01","em":"EM-01","tag":"TT-01"}"""
      val (delStatus, _) = send("DELETE", "/api/project/cm", delBody)
      assert(delStatus == 200)
      val (_, hier2) = send("GET", "/api/project/hierarchy")
      val cms2 = ujson.read(hier2)("cells")(0)("units")(0)("ems")(0)("cms").arr
      assert(!cms2.exists(_("tags")(0).str == "TT-01"))

    it("returns 400 when removing a CM still referenced by commands"):
      resetProject()
      val body = """{"cell":"cell1","unit":"U-01","em":"EM-01","tag":"XV-01"}"""
      val (status, _) = send("DELETE", "/api/project/cm", body)
      assert(status == 400)

  describe("PUT /api/project/description"):

    it("sets the description of each element kind"):
      resetProject()
      val cases = Vector(
        """{"kind":"cell","cell":"cell1","text":"c"}""",
        """{"kind":"unit","cell":"cell1","unit":"U-01","text":"u"}""",
        """{"kind":"em","cell":"cell1","unit":"U-01","em":"EM-01","text":"e"}""",
        """{"kind":"cm","cell":"cell1","unit":"U-01","em":"EM-01","tag":"LT-01","text":"t"}"""
      )
      cases.foreach { body =>
        val (status, _) = send("PUT", "/api/project/description", body)
        assert(status == 200)
      }
      val (_, projBody) = send("GET", "/api/project")
      val p = SigmaProject.decode(projBody).toOption.get
      assert(p.cells.head.role == "c")
      assert(p.cells.head.units.head.role == "u")
      assert(p.cells.head.units.head.equipmentModules.head.role == "e")

  describe("POST /api/project/new"):

    it("replaces the project with a validated skeleton (1 cell, 1 unit)"):
      resetProject()
      val (status, body) = send("POST", "/api/project/new")
      assert(status == 200)
      val decoded = SigmaProject.decode(body)
      assert(decoded.isRight)
      val p = decoded.toOption.get
      assert(p.cells.length == 1)
      assert(p.cells.head.units.length == 1)

    it("clears the source path — subsequent save without a target returns 400"):
      send("POST", "/api/project/new")
      val (status, _) = send("POST", "/api/project/save")
      assert(status == 400)

    it("is immediately editable — hierarchy shows the new skeleton"):
      send("POST", "/api/project/new")
      val (status, hier) = send("GET", "/api/project/hierarchy")
      assert(status == 200)
      val cells = ujson.read(hier)("cells").arr
      assert(cells.length == 1)
      val units = cells.head("units").arr
      assert(units.length == 1)

  describe("POST /api/project/load"):

    it("replaces the in-memory project"):
      val renamed = TestProjectFixture.project.copy(
        cells = Vector(TestProjectFixture.cell.copy(name = "loaded-cell")))
      val (status, _) = send("POST", "/api/project/load", SigmaProject.encode(renamed))
      assert(status == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      assert(ujson.read(hier)("cells")(0)("name").str == "loaded-cell")
      resetProject()

    it("returns 400 for invalid JSON"):
      val (status, _) = send("POST", "/api/project/load", "{broken")
      assert(status == 400)

  describe("POST /api/project/save"):

    it("returns 400 when no target path is known"):
      // must run before the explicit-path save below, which sets the source path
      val (status, _) = send("POST", "/api/project/save")
      assert(status == 400)

    // M34.5 — `path` is now the destination *folder*, not a file. The model
    // inside it is named after it, so the caller no longer chooses a filename.
    it("save-as creates a project folder named after the destination"):
      resetProject()
      val dir  = Files.createTempDirectory("sigma-api").resolve("ColdStore")
      val (status, body) = send("POST", "/api/project/save", s"""{"path":"${dir.toString.replace("\\", "\\\\")}"}""")
      assert(status == 200)
      val model = dir.resolve("ColdStore.json")
      assert(Files.exists(model), s"expected ${model} to exist")
      assert(SigmaProject.decode(Files.readString(model)).isRight)
      assert(ujson.read(body)("folder").str == dir.toString)

    it("save-as scaffolds the subfolders"):
      resetProject()
      val dir = Files.createTempDirectory("sigma-api-scaffold").resolve("Plant")
      val (status, _) = send("POST", "/api/project/save", s"""{"path":"${dir.toString.replace("\\", "\\\\")}"}""")
      assert(status == 200)
      assert(Files.isDirectory(dir.resolve(".sigma")))
      assert(Files.isDirectory(dir.resolve("assets")))
      assert(Files.isDirectory(dir.resolve("exports")))

    it("never writes a bare .json again — a file path is refused"):
      resetProject()
      val dir  = Files.createTempDirectory("sigma-api-file")
      val file = dir.resolve("saved.json")
      Files.writeString(file, "{}")
      val (status, body) = send("POST", "/api/project/save", s"""{"path":"${file.toString.replace("\\", "\\\\")}"}""")
      assert(status == 400, "a project is a folder (M34)")
      assert(ujson.read(body)("error").str.contains("folder"))

    it("save-as rebinds the session — a subsequent plain save goes to the same folder"):
      resetProject()
      val dir = Files.createTempDirectory("sigma-api-saveas").resolve("Rebind")
      val pathJson = s"""{"path":"${dir.toString.replace("\\", "\\\\")}"}"""
      val (s1, _) = send("POST", "/api/project/save", pathJson)
      assert(s1 == 200)
      // plain save (no body) should now succeed and write the same folder
      val (s2, _) = send("POST", "/api/project/save")
      assert(s2 == 200)
      assert(Files.exists(dir.resolve("Rebind.json")))

    // M34.8 — artifacts stay with the project that produced them.
    it("generate with no 'out' writes into the project folder's exports/"):
      resetProject()
      val dir = Files.createTempDirectory("sigma-api-gen").resolve("Plant")
      val (sc, _) = send("POST", "/api/project/save", s"""{"path":"${dir.toString.replace("\\", "\\\\")}"}""")
      assert(sc == 200)
      val (status, body) = send("POST", "/api/project/generate?platform=st")
      assert(status == 200)
      val outDir = ujson.read(body)("outDir").str
      assert(outDir == dir.resolve("exports").resolve("st").toString, s"got $outDir")
      assert(Files.isDirectory(dir.resolve("exports").resolve("st")))

    // An imported or unsaved project has no folder, so the old working-directory
    // default stands rather than the request failing.
    it("generate with no 'out' and no folder still works"):
      resetProject()
      send("POST", "/api/project/new")
      val outDir = Files.createTempDirectory("sigma-api-gen2")
      val enc = java.net.URLEncoder.encode(outDir.toString, StandardCharsets.UTF_8)
      val (status, _) = send("POST", s"/api/project/generate?platform=st&out=$enc")
      assert(status == 200)

    // SIGMA F_0011 — the CLI's --cm-layout, as a query parameter, through the same rule.
    it("generate takes cmLayout=batched, and refuses it for rockwell and an unknown layout"):
      resetProject()
      val outDir = Files.createTempDirectory("sigma-api-gen-batched")
      val enc = java.net.URLEncoder.encode(outDir.toString, StandardCharsets.UTF_8)
      assert(send("POST", s"/api/project/generate?platform=st&out=$enc&cmLayout=batched")._1 == 200)
      assert(Files.walk(outDir).anyMatch(_.getFileName.toString == "cm_layout.txt"))
      assert(send("POST", s"/api/project/generate?platform=rockwell&out=$enc&cmLayout=batched")._1 == 400)
      assert(send("POST", s"/api/project/generate?platform=st&out=$enc&cmLayout=arrays")._1 == 400)

    // ── M34.6 — New / Open / adopt ────────────────────────────────────────────

    it("new with a name and destination creates and opens the folder"):
      resetProject()
      val at = Files.createTempDirectory("sigma-api-new")
      val (status, _) = send("POST", "/api/project/new", json("name" -> "ColdStore", "at" -> at.toString))
      assert(status == 200)
      val dir = at.resolve("ColdStore")
      assert(Files.exists(dir.resolve("ColdStore.json")))
      assert(Files.isDirectory(dir.resolve(".sigma")))
      // Opened, not merely created: a plain save must now land in it.
      assert(originOf("folder") == dir.toString)
      assert(send("POST", "/api/project/save")._1 == 200)

    it("new refuses a name that cannot be a folder"):
      val at = Files.createTempDirectory("sigma-api-newbad")
      val (status, body) = send("POST", "/api/project/new", json("name" -> "a/b", "at" -> at.toString))
      assert(status == 400)
      assert(ujson.read(body)("error").str.contains("folder name"))

    // SIGMA F_0122 — `..` resolved to the destination's parent; Windows drops a trailing dot.
    it("new refuses '.', '..' and a trailing dot"):
      val root = Files.createTempDirectory("sigma-api-newdots")
      val at   = Files.createDirectories(root.resolve("at"))
      for name <- Vector(".", "..", " .. ", "Tank.") do
        val (status, body) = send("POST", "/api/project/new", json("name" -> name, "at" -> at.toString))
        assert(status == 400, s"'$name': $body")
        assert(ujson.read(body)("error").str.contains("folder name"), name)
      assert(!Files.exists(root.resolve(".sigma")) && !Files.exists(at.resolve(".sigma")))

    // SIGMA F_0122 — Save reads the folder and the project under the lock an Open takes, so a Save
    // racing an Open never writes one project into the other's folder. A stress, not a proof.
    it("save racing an open never writes one project into the other's folder"):
      val root = Files.createTempDirectory("sigma-api-race")
      val (a, b) = (root.resolve("A"), root.resolve("B"))
      resetProject()
      assert(send("POST", "/api/project/save", json("path" -> a.toString))._1 == 200)
      assert(send("POST", "/api/project/new", json("name" -> "B", "at" -> root.toString))._1 == 200)
      assert(send("POST", "/api/project/save")._1 == 200)
      val (aFile, bFile) = (a.resolve("A.json"), b.resolve("B.json"))
      val (aText, bText) = (Files.readString(aFile), Files.readString(bFile))
      assert(aText != bText)
      val opener = new Thread(() =>
        (1 to 100).foreach(i => send("POST", "/api/project/open", json("dir" -> (if i % 2 == 0 then a else b).toString))))
      opener.start()
      (1 to 100).foreach(_ => send("POST", "/api/project/save"))
      opener.join()
      assert(Files.readString(aFile) == aText)
      assert(Files.readString(bFile) == bText)

    it("new refuses a destination that already holds a project"):
      val at  = Files.createTempDirectory("sigma-api-newdup")
      val dir = Files.createDirectories(at.resolve("Taken"))
      Files.writeString(dir.resolve("Taken.json"), SigmaProject.encode(TestProjectFixture.project))
      val (status, body) = send("POST", "/api/project/new", json("name" -> "Taken", "at" -> at.toString))
      assert(status == 400)
      assert(ujson.read(body)("error").str.contains("already contains"))

    it("new with no body still yields an unsaved skeleton"):
      val (status, _) = send("POST", "/api/project/new")
      assert(status == 200)
      val (os, ob) = send("GET", "/api/project/origin")
      assert(os == 200)
      assert(ujson.read(ob)("kind").str == "new")

    it("open binds the session to an existing folder"):
      resetProject()
      val dir = Files.createTempDirectory("sigma-api-open").resolve("Opened")
      assert(send("POST", "/api/project/save", json("path" -> dir.toString))._1 == 200)
      send("POST", "/api/project/new")           // drift away from the folder
      val (status, body) = send("POST", "/api/project/open", json("dir" -> dir.toString))
      assert(status == 200)
      assert(ujson.read(body)("ok").bool)
      assert(originOf("folder") == dir.toString)

    // The missing model is a *question*, so it is a 200 carrying the candidates,
    // not an error the front end has to parse out of a message.
    it("open answers ok=false with candidates when the model is missing"):
      val dir = Files.createTempDirectory("sigma-api-missing")
      Files.writeString(dir.resolve("other.json"), SigmaProject.encode(TestProjectFixture.project))
      Files.writeString(dir.resolve("legacy.xml"), SigmaProject.encodeXml(TestProjectFixture.project))
      val (status, body) = send("POST", "/api/project/open", json("dir" -> dir.toString))
      assert(status == 200)
      val j = ujson.read(body)
      assert(!j("ok").bool)
      assert(j("missing")("expected").str == s"${dir.getFileName}.json")
      val cands = j("missing")("candidates").arr.map(_.str)
      assert(cands.length == 2)
      assert(cands.head.endsWith("other.json"), s"json before xml, got $cands")

    it("open reports a directory that does not exist as an error"):
      val missing = Files.createTempDirectory("sigma-api-nodir").resolve("nope")
      val (status, body) = send("POST", "/api/project/open", json("dir" -> missing.toString))
      assert(status == 400)
      assert(ujson.read(body)("error").str.contains("Not a directory"))

    it("adopt copies the chosen file under the folder's name and opens it"):
      val dir = Files.createTempDirectory("sigma-api-adopt")
      val src = dir.resolve("other.json")
      Files.writeString(src, SigmaProject.encode(TestProjectFixture.project))
      val (status, body) = send("POST", "/api/project/open/adopt",
        json("dir" -> dir.toString, "file" -> src.toString))
      assert(status == 200)
      assert(ujson.read(body)("ok").bool)
      assert(Files.exists(dir.resolve(s"${dir.getFileName}.json")))
      assert(Files.exists(src), "the original is left alone")
      assert(originOf("folder") == dir.toString)

    it("adopt converts an XML candidate to JSON"):
      val dir = Files.createTempDirectory("sigma-api-adoptxml")
      val src = dir.resolve("legacy.xml")
      Files.writeString(src, SigmaProject.encodeXml(TestProjectFixture.project))
      val (status, _) = send("POST", "/api/project/open/adopt",
        json("dir" -> dir.toString, "file" -> src.toString))
      assert(status == 200)
      val written = dir.resolve(s"${dir.getFileName}.json")
      assert(SigmaProject.decode(Files.readString(written)).isRight, "written as JSON, not copied XML")

    it("adopt writes nothing when the chosen file will not parse"):
      val dir = Files.createTempDirectory("sigma-api-adoptbad")
      val src = dir.resolve("broken.json")
      Files.writeString(src, "{ not json")
      val (status, _) = send("POST", "/api/project/open/adopt",
        json("dir" -> dir.toString, "file" -> src.toString))
      assert(status == 400)
      assert(!Files.exists(dir.resolve(s"${dir.getFileName}.json")))

    it("open/empty creates the model in place"):
      val dir = Files.createTempDirectory("sigma-api-empty")
      val (status, _) = send("POST", "/api/project/open/empty", json("dir" -> dir.toString))
      assert(status == 200)
      assert(Files.exists(dir.resolve(s"${dir.getFileName}.json")))
      assert(originOf("folder") == dir.toString)

    // ── M34.7 — import and export ─────────────────────────────────────────────

    it("load records the project as imported, not as a folder"):
      resetProject()
      val dir = Files.createTempDirectory("sigma-api-import").resolve("Bound")
      assert(send("POST", "/api/project/save", json("path" -> dir.toString))._1 == 200)
      val (status, _) = send("POST", "/api/project/load?name=legacy.json",
        SigmaProject.encode(TestProjectFixture.project))
      assert(status == 200)
      val o = ujson.read(send("GET", "/api/project/origin")._2)
      assert(o("kind").str == "imported", "an import must not stay bound to the previous folder")
      assert(o("describe").str.contains("legacy.json"))
      // …and therefore a plain save has nowhere to go.
      assert(send("POST", "/api/project/save")._1 == 400)

    // F_0020 — the query was decoded twice: '&' ended the name, '+' became a space, and a '%' dropped it.
    it("load keeps a name with '&', '+' and '%'"):
      resetProject()
      val enc = java.net.URLEncoder.encode("R&D +5%.json", StandardCharsets.UTF_8).replace("+", "%20")
      assert(send("POST", s"/api/project/load?name=$enc", SigmaProject.encode(TestProjectFixture.project))._1 == 200)
      val described = ujson.read(send("GET", "/api/project/origin")._2)("describe").str
      assert(described.contains("R&D +5%.json"), s"got $described")

    it("load accepts a legacy XML file as an import"):
      val (status, _) = send("POST", "/api/project/load?name=old.xml",
        SigmaProject.encodeXml(TestProjectFixture.project))
      assert(status == 200)
      assert(SigmaProject.decode(send("GET", "/api/project")._2).isRight)

    it("export/xml writes into the project folder's exports"):
      resetProject()
      val dir = Files.createTempDirectory("sigma-api-xml").resolve("Exported")
      assert(send("POST", "/api/project/save", json("path" -> dir.toString))._1 == 200)
      val (status, body) = send("POST", "/api/project/export/xml")
      assert(status == 200)
      val written = java.nio.file.Path.of(ujson.read(body)("path").str)
      assert(written == dir.resolve("exports").resolve("Exported.xml"), s"got $written")
      assert(SigmaProject.decodeXml(Files.readString(written)).isRight)
      // The export is not a save: the model file is still the only JSON.
      assert(Files.exists(dir.resolve("Exported.json")))

    it("export/xml with no folder says to save first"):
      send("POST", "/api/project/new")
      val (status, body) = send("POST", "/api/project/export/xml")
      assert(status == 400)
      assert(ujson.read(body)("error").str.contains("save the project first"))

    // ── M35 — named references and expression authoring ───────────────────────

    it("a combinator stores the operand's name, not a copy of its value"):
      resetProject()
      val (s1, _) = send("POST", "/api/project/condition",
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "lvl", "kind" -> "Status",
             "tagField" -> "LT-01"))
      assert(s1 == 200, "seed condition")
      val (s2, _) = send("POST", "/api/project/condition",
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "notLvl", "kind" -> "Negate",
             "innerRef" -> "lvl"))
      assert(s2 == 200)
      val stored = ujson.read(send("GET", "/api/project")._2)
      val cond   = stored("cells")(0)("units")(0)("conditions")("byName")("notLvl")
      assert(cond("$type").str == "Negate")
      // The operand is a Ref by name — before M35.5 it was an inlined Status.
      assert(cond("inner")("$type").str == "Ref", s"inlined instead of referenced: $cond")
      assert(cond("inner")("name").str == "lvl")

    // The defect this removes: a nested operand used to come back as `null`,
    // because the name was recovered by structural search and a sub-expression
    // that was not itself a named entry had no name to find.
    it("reports a combinator's operands to the HMI without blanks"):
      resetProject()
      Vector(
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "a", "kind" -> "Status", "tagField" -> "LT-01"),
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "b", "kind" -> "Status", "tagField" -> "XV-01"),
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "ab", "kind" -> "And",
             "leftRef" -> "a", "rightRef" -> "b")
      ).foreach(b => assert(send("POST", "/api/project/condition", b)._1 == 200))
      val conds = ujson.read(send("GET", "/api/project/hierarchy")._2)("cells")(0)("units")(0)("conditions").arr
      val ab    = conds.find(_("name").str == "ab").getOrElse(fail("condition 'ab' missing"))
      assert(ab("leftRef").str == "a")
      assert(ab("rightRef").str == "b")
      assert(ab("expr").str == "a && b", s"expression text: ${ab("expr")}")

    it("accepts a nested expression and stores the tree it describes"):
      resetProject()
      Vector(
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "a", "kind" -> "Status", "tagField" -> "LT-01"),
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "b", "kind" -> "Status", "tagField" -> "XV-01"),
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "c", "kind" -> "Status", "tagField" -> "XV-02")
      ).foreach(b => assert(send("POST", "/api/project/condition", b)._1 == 200))
      val (status, _) = send("POST", "/api/project/condition",
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "deep", "kind" -> "Expr",
             "expr" -> "(a || b) && !c"))
      assert(status == 200)
      val conds = ujson.read(send("GET", "/api/project/hierarchy")._2)("cells")(0)("units")(0)("conditions").arr
      val deep  = conds.find(_("name").str == "deep").getOrElse(fail("condition 'deep' missing"))
      // Rendered back with exactly the brackets the tree needs, no more.
      assert(deep("expr").str == "(a || b) && !c", s"got ${deep("expr")}")

    it("rejects an expression naming an unknown condition, with the position"):
      resetProject()
      val (status, body) = send("POST", "/api/project/condition",
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "bad", "kind" -> "Expr",
             "expr" -> "nosuch && alsonot"))
      assert(status == 400)
      val err = ujson.read(body)("error").str
      assert(err.contains("nosuch"), err)
      assert(err.contains("position"), err)

    // A self-reference is a cycle created in one keystroke, so it is refused at
    // the mutation rather than surfacing later as a whole-catalog validation error.
    it("rejects an expression that refers to the condition being defined"):
      resetProject()
      assert(send("POST", "/api/project/condition",
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "a", "kind" -> "Status", "tagField" -> "LT-01"))._1 == 200)
      val (status, body) = send("POST", "/api/project/condition",
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "loop", "kind" -> "Expr",
             "expr" -> "a && loop"))
      assert(status == 400)
      assert(ujson.read(body)("error").str.contains("loop"))

    it("rejects a mutation that would close a reference cycle"):
      resetProject()
      Vector(
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "a", "kind" -> "Status", "tagField" -> "LT-01"),
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "b", "kind" -> "Negate", "innerRef" -> "a")
      ).foreach(x => assert(send("POST", "/api/project/condition", x)._1 == 200))
      // Redefining `a` to point at `b` closes the loop a → b → a.
      val (status, body) = send("PUT", "/api/project/condition",
        json("cell" -> "cell1", "unit" -> "U-01", "name" -> "a", "kind" -> "Expr", "expr" -> "b"))
      assert(status == 400, s"cycle accepted: $body")

    it("rejects a save path that escapes via '..' with 400"):
      resetProject()
      val (status, body) = send("POST", "/api/project/save", """{"path":"../escaped.json"}""")
      assert(status == 400)
      assert(ujson.read(body)("error").str.contains("traversal"))

  describe("POST /api/project/generate"):

    it("writes ST artifacts and returns the file list"):
      resetProject()
      val out = Files.createTempDirectory("sigma-gen")
      val (status, body) = send("POST", s"/api/project/generate?platform=st&out=${out.toString.replace("\\", "/")}")
      assert(status == 200)
      val files = ujson.read(body)("files").arr.map(_.str)
      assert(files.nonEmpty)
      files.foreach(f => assert(Files.exists(out.resolve(f))))

    // SIGMA §1.25c — the fallback here used to be `flattenAll.getOrElse(current)`, so a
    // class-bound unit with an unfilled binding generated controller code from the
    // *unresolved* project instead of saying it could not be resolved.
    it("returns 422 when a class-bound unit does not resolve"):
      val ec = EmClass("Valve", Vector.empty, Vector(CmShape(CmType.DO, "cmd", "valve cmd")), Vector.empty)
      val uc = UnitClass(Vector(EmSlot("inlet", "Valve")), ConditionCatalog(Map.empty),
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      // A skeleton binding, as `instantiateUnitClass` mints it: no physical tag yet.
      val unit = ProcessUnit("U-01", "", ConditionCatalog(Map.empty), Vector.empty,
        Phases(PhaseModelKind.StateMachine, Vector.empty), classRef = Some("Tank"),
        emBindings = Vector(EmBinding("inlet", "inlet", "")))
      val proj = SigmaProject(cells = Vector(ProcessCell("c1", "Cell", Vector(unit))),
        classes = ClassCatalog(unitClasses = Map("Tank" -> uc), emClasses = Map("Valve" -> ec)))
      assert(send("POST", "/api/project/load", SigmaProject.encode(proj))._1 == 200)
      val out = Files.createTempDirectory("sigma-gen-unresolved")
      val (status, body) = send("POST", s"/api/project/generate?platform=st&out=${out.toString.replace("\\", "/")}")
      assert(status == 422)
      assert(ujson.read(body)("error").str.contains("cmd"))
      resetProject()

    // F_0020 — decoded twice, 'R&D' was generated into a folder 'R'.
    it("writes into the folder 'out' names when it holds '&', '+' or '%'"):
      resetProject()
      val root = Files.createTempDirectory("sigma-gen-query")
      for name <- Vector("R&D", "a+b", "50%25") do
        val out = root.resolve(name)
        val enc = java.net.URLEncoder.encode(out.toString, StandardCharsets.UTF_8)
        val (status, body) = send("POST", s"/api/project/generate?platform=st&out=$enc")
        assert(status == 200, body)
        assert(ujson.read(body)("outDir").str == out.toString)
        assert(Files.isDirectory(out))

    it("returns 400 for an unknown platform"):
      val (status, _) = send("POST", "/api/project/generate?platform=nope")
      assert(status == 400)

    // SIGMA F_0111 — a cell name reaches a path segment of every generated file. Such a project is
    // refused when loaded (F_0030), and again by generate when the server was given it unvalidated.
    it("returns 422 and writes nothing when a cell name would leave the output folder"):
      val unit = ProcessUnit("U-01", "", ConditionCatalog(Map.empty), Vector.empty,
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      val proj = SigmaProject(cells = Vector(ProcessCell("../../escaped", "Cell", Vector(unit))))
      val (loaded, why) = send("POST", "/api/project/load", SigmaProject.encode(proj))
      assert(loaded == 400 && why.contains("../../escaped"), why)

      val root  = Files.createTempDirectory("sigma-gen-escape")
      val out   = root.resolve("a").resolve("b")
      val other = new HmiServer(proj, None, port = 0)
      other.start()
      try
        val (status, body) = ProjectApiFixture.send(http, other.boundPort)(
          "POST", s"/api/project/generate?platform=st&out=${out.toString.replace("\\", "/")}", "")
        assert(status == 422, body)
        assert(ujson.read(body)("error").str.contains("../../escaped"))
        assert(!Files.exists(root.resolve("escaped")))
      finally other.stop()

    // SIGMA F_0111 — a relative 'out' lands in the project, not the server's working directory.
    it("resolves a relative 'out' against the project folder"):
      resetProject()
      val dir = Files.createTempDirectory("sigma-api-gen-rel").resolve("Plant")
      assert(send("POST", "/api/project/save", s"""{"path":"${dir.toString.replace("\\", "\\\\")}"}""")._1 == 200)
      val (status, body) = send("POST", "/api/project/generate?platform=st&out=build/plc")
      assert(status == 200, body)
      assert(ujson.read(body)("outDir").str == dir.resolve("build").resolve("plc").toString)
      assert(Files.isDirectory(dir.resolve("build").resolve("plc")))

  describe("PUT /api/project/phase (SIGMA F_0002)"):

    it("renames a phase"):
      resetProject()
      val (status, body) = send("PUT", "/api/project/phase",
        """{"cell":"cell1","unit":"U-01","oldName":"fill","newName":"charge"}""")
      assert(status == 200)
      assert(body.contains("charge"))
      resetProject()

    it("returns 400 for a name the unit already uses"):
      resetProject()
      assert(send("POST", "/api/project/phase", """{"cell":"cell1","unit":"U-01","name":"drain"}""")._1 == 200)
      val (status, _) = send("PUT", "/api/project/phase",
        """{"cell":"cell1","unit":"U-01","oldName":"fill","newName":"drain"}""")
      assert(status == 400)
      resetProject()

  // ── the class-side editing surface (1.24f) ─────────────────────────────────

  describe("class editing routes (1.24f)"):

    /** The fixture promoted, so there is a unit class and an EM class to edit.
      * EM-02 goes first: it carries the fixture's composite valve, and
      * `promoteToClass` takes only units whose CMs are all primitive. */
    def promoted(): Unit =
      resetProject()
      assert(send("DELETE", "/api/project/em", """{"cell":"cell1","unit":"U-01","em":"EM-02"}""")._1 == 200)
      val (s, _) = send("POST", "/api/project/promote",
        """{"cell":"cell1","unit":"U-01","className":"Tank"}""")
      assert(s == 200)

    it("PUT class/condition updates a class condition in place"):
      promoted()
      assert(send("POST", "/api/project/class/condition",
        """{"className":"Tank","name":"tick","kind":"Clock","periodMs":500}""")._1 == 200)
      val (status, body) = send("PUT", "/api/project/class/condition",
        """{"className":"Tank","name":"tick","kind":"Clock","periodMs":2000}""")
      assert(status == 200)
      assert(body.contains("2000"))

    it("POST class/condition/reorder moves one within the catalog"):
      promoted()
      assert(send("POST", "/api/project/class/condition",
        """{"className":"Tank","name":"tick","kind":"Clock","periodMs":500}""")._1 == 200)
      val (status, _) = send("POST", "/api/project/class/condition/reorder",
        """{"className":"Tank","fromIndex":1,"toIndex":2}""")
      assert(status == 200)

    it("PUT class/em/role sets an EM class's default role"):
      promoted()
      val (status, body) = send("PUT", "/api/project/class/em/role",
        """{"emClass":"Tank_EM-01","role":"Dosing skid"}""")
      assert(status == 200)
      assert(body.contains("Dosing skid"))

    it("POST and DELETE class/em/inner-slot add and remove an inner slot"):
      // Loaded rather than built through the API: there is no route that creates an
      // empty EM class (M40.7), so a second one has to arrive with the project.
      val outer = EmClass("Skid", Vector.empty, Vector.empty, Vector.empty)
      val inner = EmClass("Pump", Vector.empty, Vector(CmShape(CmType.DO, "run", "run cmd")), Vector.empty)
      val proj  = SigmaProject(cells = Vector(ProcessCell("c1", "Cell", Vector.empty)),
        classes = ClassCatalog(emClasses = Map("Skid" -> outer, "Pump" -> inner)))
      assert(send("POST", "/api/project/load", SigmaProject.encode(proj))._1 == 200)
      val (added, body) = send("POST", "/api/project/class/em/inner-slot",
        """{"emClass":"Skid","slotName":"P-01","innerClass":"Pump"}""")
      assert(added == 200)
      assert(body.contains("P-01"))
      val (removed, _) = send("DELETE", "/api/project/class/em/inner-slot",
        """{"emClass":"Skid","slotName":"P-01"}""")
      assert(removed == 200)
      resetProject()

    it("POST em carries an EM class, which a class-bound unit needs"):
      promoted()
      // Without it the unit is bound and there is no slot class to point at.
      assert(send("POST", "/api/project/em", """{"cell":"cell1","unit":"U-01","id":"EM-09","role":"x"}""")._1 == 400)
      val (status, _) = send("POST", "/api/project/em",
        """{"cell":"cell1","unit":"U-01","id":"EM-09","role":"x","emClass":"Tank_EM-01"}""")
      assert(status == 200)
      resetProject()

    it("returns 400 for a missing platform"):
      val (status, _) = send("POST", "/api/project/generate")
      assert(status == 400)

    it("rejects an out directory that escapes via '..' with 400"):
      val (status, body) = send("POST", "/api/project/generate?platform=st&out=../escaped")
      assert(status == 400)
      assert(ujson.read(body)("error").str.contains("traversal"))

  describe("POST + DELETE /api/project/cell"):

    it("adds a cell and the hierarchy reflects it"):
      resetProject()
      val (s, _) = send("POST", "/api/project/cell", """{"name":"cell2","role":"Batch"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val cells = ujson.read(hier)("cells").arr
      assert(cells.length == 2)
      assert(cells.exists(_("name").str == "cell2"))

    it("rejects adding a duplicate cell name with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/cell", """{"name":"cell1","role":"Dup"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("removes a cell when another cell exists"):
      resetProject()
      send("POST", "/api/project/cell", """{"name":"cell2","role":"B"}""")
      val (s, _) = send("DELETE", "/api/project/cell", """{"name":"cell2"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      assert(ujson.read(hier)("cells").arr.length == 1)

    it("rejects removing the last cell with 400"):
      resetProject()
      val (s, body) = send("DELETE", "/api/project/cell", """{"name":"cell1"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

  describe("POST + DELETE /api/project/unit"):

    it("adds a unit and the hierarchy reflects it"):
      resetProject()
      val (s, _) = send("POST", "/api/project/unit", """{"cell":"cell1","id":"U-02","role":"Buffer"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val units = ujson.read(hier)("cells")(0)("units").arr
      assert(units.length == 2)
      assert(units.exists(_("id").str == "U-02"))

    it("rejects adding a duplicate unit id with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/unit", """{"cell":"cell1","id":"U-01","role":"Dup"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("removes a unit when another unit remains"):
      resetProject()
      send("POST", "/api/project/unit", """{"cell":"cell1","id":"U-02","role":"Buffer"}""")
      val (s, _) = send("DELETE", "/api/project/unit", """{"cell":"cell1","unit":"U-02"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      assert(ujson.read(hier)("cells")(0)("units").arr.length == 1)

    it("rejects removing the last unit with 400"):
      resetProject()
      val (s, body) = send("DELETE", "/api/project/unit", """{"cell":"cell1","unit":"U-01"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

  describe("POST + DELETE /api/project/em"):

    it("adds an EM and the hierarchy reflects it"):
      resetProject()
      val (s, _) = send("POST", "/api/project/em", """{"cell":"cell1","unit":"U-01","id":"EM-03","role":"Outlet"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val ems = ujson.read(hier)("cells")(0)("units")(0)("ems").arr
      assert(ems.length == 3)
      assert(ems.exists(_("id").str == "EM-03"))

    it("rejects adding a duplicate EM id with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/em", """{"cell":"cell1","unit":"U-01","id":"EM-01","role":"Dup"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("removes an unreferenced EM"):
      resetProject()
      val (s, _) = send("DELETE", "/api/project/em", """{"cell":"cell1","unit":"U-01","em":"EM-02"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val ems = ujson.read(hier)("cells")(0)("units")(0)("ems").arr
      assert(ems.length == 1)

    it("rejects removing an EM still referenced by a phase with 400"):
      resetProject()
      val (s, body) = send("DELETE", "/api/project/em", """{"cell":"cell1","unit":"U-01","em":"EM-01"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

  describe("instantiate from class (M27.5)"):

    it("instantiates a new class-bound unit from an existing unit class"):
      resetProject()
      send("POST", "/api/project/class/unit", """{"name":"Tank"}""")
      val (s, _) = send("POST", "/api/project/unit/from-class",
        """{"cell":"cell1","newUnitId":"U-99","unitClassName":"Tank"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val units = ujson.read(hier)("cells")(0)("units").arr
      val u = units.find(_("id").str == "U-99").get
      assert(u("classRef").str == "Tank")

    it("rejects instantiating from an unknown unit class with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/unit/from-class",
        """{"cell":"cell1","newUnitId":"U-99","unitClassName":"Ghost"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("rejects assigning a class to a non-empty unit with 400"):
      resetProject()
      send("POST", "/api/project/class/unit", """{"name":"Tank"}""")
      val (s, body) = send("POST", "/api/project/unit/assign-class",
        """{"cell":"cell1","unit":"U-01","unitClassName":"Tank"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("assigns an existing empty unit to a class"):
      val emptyUnit = ProcessUnit(
        id = "U-empty", role = "", conditions = ConditionCatalog(Map.empty),
        equipmentModules = Vector.empty,
        phases = Phases(PhaseModelKind.StateMachine, Vector.empty)
      )
      val uc = UnitClass()
      val proj = SigmaProject(
        cells   = Vector(ProcessCell("cell1", "Cell", Vector(emptyUnit))),
        classes = ClassCatalog(unitClasses = Map("Tank" -> uc))
      )
      send("POST", "/api/project/load", SigmaProject.encode(proj))
      val (s, _) = send("POST", "/api/project/unit/assign-class",
        """{"cell":"cell1","unit":"U-empty","unitClassName":"Tank"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val u = ujson.read(hier)("cells")(0)("units").arr.find(_("id").str == "U-empty").get
      assert(u("classRef").str == "Tank")

    it("instantiates a new cell from a cell class with one unit per slot"):
      resetProject()
      send("POST", "/api/project/class/unit", """{"name":"Tank"}""")
      send("POST", "/api/project/class/cell", """{"name":"Line"}""")
      send("POST", "/api/project/class/cell-slot", """{"cellClassName":"Line","slotName":"mixer","unitClassName":"Tank"}""")
      val (s, _) = send("POST", "/api/project/cell/from-class", """{"cellClassName":"Line","newCellName":"Line-1"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val cell = ujson.read(hier)("cells").arr.find(_("name").str == "Line-1").get
      val units = cell("units").arr
      assert(units.length == 1)
      assert(units.head("id").str == "mixer")
      assert(units.head("classRef").str == "Tank")

    it("rejects instantiating from an unknown cell class with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/cell/from-class", """{"cellClassName":"Ghost","newCellName":"Line-1"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("stamps a new EM from an EM class into a standalone unit"):
      resetProject()
      makeEmClass("Valve")
      val (s, _) = send("POST", "/api/project/em/from-class",
        """{"cell":"cell1","unit":"U-01","newEmId":"EM-99","emClassName":"Valve"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val ems = ujson.read(hier)("cells")(0)("units")(0)("ems").arr
      assert(ems.exists(_("id").str == "EM-99"))

    it("rejects instantiating from an unknown EM class with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/em/from-class",
        """{"cell":"cell1","unit":"U-01","newEmId":"EM-99","emClassName":"Ghost"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

  describe("CellClass catalog CRUD (M27.5)"):

    it("adds a cell class and reflects unit-slots in the hierarchy"):
      resetProject()
      send("POST", "/api/project/class/unit", """{"name":"Tank"}""")
      send("POST", "/api/project/class/cell", """{"name":"Line"}""")
      val (s, _) = send("POST", "/api/project/class/cell-slot",
        """{"cellClassName":"Line","slotName":"mixer","unitClassName":"Tank"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val cellClasses = ujson.read(hier)("classes")("cellClasses").arr
      val line = cellClasses.find(_("name").str == "Line").get
      assert(line("unitSlots")(0)("slotName").str == "mixer")
      assert(line("unitSlots")(0)("unitClassName").str == "Tank")

    it("removes a unit-slot from a cell class"):
      resetProject()
      send("POST", "/api/project/class/unit", """{"name":"Tank"}""")
      send("POST", "/api/project/class/cell", """{"name":"Line"}""")
      send("POST", "/api/project/class/cell-slot", """{"cellClassName":"Line","slotName":"mixer","unitClassName":"Tank"}""")
      val (s, _) = send("DELETE", "/api/project/class/cell-slot", """{"cellClassName":"Line","slotName":"mixer"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val line = ujson.read(hier)("classes")("cellClasses").arr.find(_("name").str == "Line").get
      assert(line("unitSlots").arr.isEmpty)

    it("renames a cell class via kind=cell"):
      resetProject()
      send("POST", "/api/project/class/cell", """{"name":"Line"}""")
      val (s, _) = send("PUT", "/api/project/class", """{"kind":"cell","oldName":"Line","newName":"Line2"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val names = ujson.read(hier)("classes")("cellClasses").arr.map(_("name").str)
      assert(names == Seq("Line2"))

    it("removes a cell class via kind=cell"):
      resetProject()
      send("POST", "/api/project/class/cell", """{"name":"Line"}""")
      val (s, _) = send("DELETE", "/api/project/class", """{"kind":"cell","name":"Line"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      // empty-default fields (at any nesting level) are omitted from the JSON entirely — absence means empty
      val cellClasses = ujson.read(hier).obj.get("classes")
        .flatMap(_.obj.get("cellClasses")).map(_.arr).getOrElse(Nil)
      assert(cellClasses.isEmpty)

  describe("POST + DELETE + PUT /api/project/inner-em (M26.6)"):

    it("adds an inner EM and the hierarchy reflects it"):
      resetProject()
      val (s, _) = send("POST", "/api/project/inner-em",
        """{"cell":"cell1","unit":"U-01","outerEm":"EM-02","id":"pump01","role":"Inlet Pump"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val outerEm = ujson.read(hier)("cells")(0)("units")(0)("ems").arr.find(_("id").str == "EM-02").get
      assert(outerEm("innerEms").arr.length == 1)
      assert(outerEm("innerEms")(0)("id").str == "pump01")

    it("rejects adding an inner EM with blank id with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/inner-em",
        """{"cell":"cell1","unit":"U-01","outerEm":"EM-02","id":"","role":""}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("rejects adding an inner EM with slash in id with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/inner-em",
        """{"cell":"cell1","unit":"U-01","outerEm":"EM-02","id":"a/b","role":""}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("removes an inner EM"):
      resetProject()
      send("POST", "/api/project/inner-em",
        """{"cell":"cell1","unit":"U-01","outerEm":"EM-02","id":"pump01","role":"Pump"}""")
      val (s, _) = send("DELETE", "/api/project/inner-em",
        """{"cell":"cell1","unit":"U-01","outerEm":"EM-02","innerEm":"pump01"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val outerEm = ujson.read(hier)("cells")(0)("units")(0)("ems").arr.find(_("id").str == "EM-02").get
      assert(outerEm.obj.get("innerEms").forall(_.arr.isEmpty))

    it("sets the role of an inner EM"):
      resetProject()
      send("POST", "/api/project/inner-em",
        """{"cell":"cell1","unit":"U-01","outerEm":"EM-02","id":"pump01","role":"old"}""")
      val (s, _) = send("PUT", "/api/project/inner-em",
        """{"cell":"cell1","unit":"U-01","outerEm":"EM-02","innerEm":"pump01","role":"Inlet Pump"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val outerEm = ujson.read(hier)("cells")(0)("units")(0)("ems").arr.find(_("id").str == "EM-02").get
      assert(outerEm("innerEms")(0)("role").str == "Inlet Pump")

  describe("POST + DELETE /api/project/phase"):

    it("adds a phase and the hierarchy reflects it"):
      resetProject()
      val (s, _) = send("POST", "/api/project/phase", """{"cell":"cell1","unit":"U-01","name":"drain"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val phases = ujson.read(hier)("cells")(0)("units")(0)("phases").arr
      assert(phases.length == 2)
      assert(phases.exists(_("name").str == "drain"))

    it("rejects adding a duplicate phase name with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/phase", """{"cell":"cell1","unit":"U-01","name":"fill"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("removes a phase by name"):
      resetProject()
      val (s, _) = send("DELETE", "/api/project/phase", """{"cell":"cell1","unit":"U-01","name":"fill"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val phases = ujson.read(hier)("cells")(0)("units")(0)("phases").arr
      assert(phases.isEmpty)

    it("rejects removing an unknown phase with 400"):
      resetProject()
      val (s, body) = send("DELETE", "/api/project/phase", """{"cell":"cell1","unit":"U-01","name":"nope"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

  describe("POST + PUT + DELETE /api/project/parameter"):

    it("adds a parameter and the hierarchy reflects it"):
      resetProject()
      val (s, _) = send("POST", "/api/project/parameter",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","name":"Setpoint","paramUnit":"°C","min":0.0,"max":200.0}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val params = ujson.read(hier)("cells")(0)("units")(0)("ems")(0)("parameters").arr
      assert(params.length == 2)
      assert(params.exists(_("name").str == "Setpoint"))

    it("rejects adding a duplicate parameter name with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/parameter",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","name":"Max level","paramUnit":"%","min":0.0,"max":50.0}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("updates an existing parameter"):
      resetProject()
      val (s, _) = send("PUT", "/api/project/parameter",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","name":"Max level","paramUnit":"bar","min":0.0,"max":10.0}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val p = ujson.read(hier)("cells")(0)("units")(0)("ems")(0)("parameters")(0)
      assert(p("unit").str == "bar")
      assert(p("max").num == 10.0)

    it("rejects updating an unknown parameter with 400"):
      resetProject()
      val (s, body) = send("PUT", "/api/project/parameter",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","name":"Nope","paramUnit":"%","min":0.0,"max":100.0}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("removes an unreferenced parameter"):
      resetProject()
      send("POST", "/api/project/parameter",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","name":"Setpoint","paramUnit":"°C","min":0.0,"max":200.0}""")
      val (s, _) = send("DELETE", "/api/project/parameter",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","name":"Setpoint"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val params = ujson.read(hier)("cells")(0)("units")(0)("ems")(0)("parameters").arr
      assert(params.length == 1)

    it("rejects removing a parameter referenced by a condition with 400"):
      resetProject()
      val (s, body) = send("DELETE", "/api/project/parameter",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","name":"Max level"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

  describe("POST + PUT + DELETE /api/project/condition + POST /api/project/condition/reorder"):

    it("adds a Clock condition and hierarchy reflects it"):
      resetProject()
      val (s, _) = send("POST", "/api/project/condition",
        """{"cell":"cell1","unit":"U-01","name":"tick","kind":"Clock","periodMs":1000}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val conds = ujson.read(hier)("cells")(0)("units")(0)("conditions").arr
      assert(conds.length == 2)
      assert(conds.exists(_("name").str == "tick"))

    it("rejects adding a duplicate condition name with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/condition",
        """{"cell":"cell1","unit":"U-01","name":"High level","kind":"Clock","periodMs":1000}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("updates an existing condition"):
      resetProject()
      val (s, _) = send("PUT", "/api/project/condition",
        """{"cell":"cell1","unit":"U-01","name":"High level","kind":"Clock","periodMs":500}""")
      assert(s == 200)
      val (_, proj) = send("GET", "/api/project")
      val cat = SigmaProject.decode(proj).toOption.get.cells.head.units.head.conditions
      assert(cat.byName("High level") == Condition.Clock(Duration(500L)))

    it("rejects updating an unknown condition with 400"):
      resetProject()
      val (s, body) = send("PUT", "/api/project/condition",
        """{"cell":"cell1","unit":"U-01","name":"NoSuch","kind":"Clock","periodMs":1000}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("removes an unreferenced condition"):
      resetProject()
      send("POST", "/api/project/condition",
        """{"cell":"cell1","unit":"U-01","name":"spare","kind":"Clock","periodMs":1000}""")
      val (s, _) = send("DELETE", "/api/project/condition",
        """{"cell":"cell1","unit":"U-01","name":"spare"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val conds = ujson.read(hier)("cells")(0)("units")(0)("conditions").arr
      assert(conds.length == 1)

    it("rejects removing a condition referenced by a CM interlock with 400"):
      resetProject()
      val (s, body) = send("DELETE", "/api/project/condition",
        """{"cell":"cell1","unit":"U-01","name":"High level"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("reorders conditions"):
      resetProject()
      send("POST", "/api/project/condition",
        """{"cell":"cell1","unit":"U-01","name":"tick","kind":"Clock","periodMs":1000}""")
      val (s, _) = send("POST", "/api/project/condition/reorder",
        """{"cell":"cell1","unit":"U-01","fromIndex":2,"toIndex":1}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val conds = ujson.read(hier)("cells")(0)("units")(0)("conditions").arr
      assert(conds(0)("name").str == "tick")

  describe("POST + PUT + DELETE /api/project/state"):

    it("adds a state and hierarchy reflects it"):
      resetProject()
      val (s, _) = send("POST", "/api/project/state",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","name":"fault"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val states = ujson.read(hier)("cells")(0)("units")(0)("ems")(0)("states").arr.map(_("name").str)
      assert(states.contains("fault"))

    it("rejects adding a duplicate state name with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/state",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","name":"open"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("renames a state and hierarchy reflects it"):
      resetProject()
      val (s, _) = send("PUT", "/api/project/state",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","oldName":"closed","newName":"shut"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val states = ujson.read(hier)("cells")(0)("units")(0)("ems")(0)("states").arr.map(_("name").str)
      assert(states.contains("shut"))
      assert(!states.contains("closed"))

    it("removes an unreferenced state"):
      resetProject()
      send("POST", "/api/project/state", """{"cell":"cell1","unit":"U-01","em":"EM-01","name":"spare"}""")
      val (s, _) = send("DELETE", "/api/project/state",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","name":"spare"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val states = ujson.read(hier)("cells")(0)("units")(0)("ems")(0)("states").arr.map(_("name").str)
      assert(!states.contains("spare"))

    it("rejects removing a state referenced by a phase with 400"):
      resetProject()
      val (s, body) = send("DELETE", "/api/project/state",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","name":"open"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

  describe("POST + DELETE /api/project/command"):

    it("sets a command in an EM state"):
      resetProject()
      val (s, _) = send("POST", "/api/project/command",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","state":"open","cmTag":"XV-01","action":"open"}""")
      assert(s == 200)

    it("clears a command from an EM state"):
      resetProject()
      val (s, _) = send("DELETE", "/api/project/command",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","state":"open","cmTag":"XV-01"}""")
      assert(s == 200)

    it("rejects setCommand with unknown CM tag with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/command",
        """{"cell":"cell1","unit":"U-01","em":"EM-01","state":"open","cmTag":"NO-TAG","action":"open"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

  describe("POST + DELETE /api/project/status"):

    it("adds a new device-status assignment and hierarchy reflects it"):
      resetProject()
      val (s, _) = send("POST", "/api/project/status",
        """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute","em":"EM-02","status":"idle"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val ex = ujson.read(hier)("cells")(0)("units")(0)("phases")(0)("slots")("execute")("statuses").arr
      assert(ex.length == 2)
      assert(ex.exists(_("em").str == "EM-02"))

    it("rejects adding an EM already assigned in that outer state with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/project/status",
        """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute","em":"EM-01","status":"open"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("removes a device-status assignment"):
      resetProject()
      val (s, _) = send("DELETE", "/api/project/status",
        """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute","em":"EM-01"}""")
      assert(s == 200)
      val (_, hier) = send("GET", "/api/project/hierarchy")
      val ex = ujson.read(hier)("cells")(0)("units")(0)("phases")(0)("slots")("execute")("statuses").arr
      assert(ex.isEmpty)

    it("rejects removing an EM that has no assignment with 400"):
      resetProject()
      val (s, body) = send("DELETE", "/api/project/status",
        """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute","em":"EM-02"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

  describe("phase inner-machine mutations (M17.6)"):

    it("converts a Flat slot to Machine and back"):
      resetProject()
      val toMachine = """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute"}"""
      val (s1, _) = send("POST", "/api/project/slot/convert-machine", toMachine)
      assert(s1 == 200)
      val (_, h1) = send("GET", "/api/project/hierarchy")
      val slot1 = ujson.read(h1)("cells")(0)("units")(0)("phases")(0)("slots")("execute")
      assert(slot1("kind").str == "Machine")
      assert(slot1("subStatuses")(0)("name").str == "default")

      val toFlat = """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute"}"""
      val (s2, _) = send("POST", "/api/project/slot/convert-flat", toFlat)
      assert(s2 == 200)
      val (_, h2) = send("GET", "/api/project/hierarchy")
      val slot2 = ujson.read(h2)("cells")(0)("units")(0)("phases")(0)("slots")("execute")
      assert(slot2("kind").str == "Flat")

    it("adds and removes sub-statuses in a Machine slot"):
      resetProject()
      send("POST", "/api/project/slot/convert-machine",
        """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute"}""")
      val (s1, _) = send("POST", "/api/project/slot/substatus",
        """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute","subStatus":"fast"}""")
      assert(s1 == 200)
      val (_, h1) = send("GET", "/api/project/hierarchy")
      val subs1 = ujson.read(h1)("cells")(0)("units")(0)("phases")(0)("slots")("execute")("subStatuses").arr
      assert(subs1.map(_("name").str).contains("fast"))

      val (s2, _) = send("DELETE", "/api/project/slot/substatus",
        """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute","subStatus":"fast"}""")
      assert(s2 == 200)

    it("sets and removes a device status inside a sub-status"):
      resetProject()
      send("POST", "/api/project/slot/convert-machine",
        """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute"}""")
      val (s1, _) = send("PUT", "/api/project/slot/substatus/status",
        """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute","subStatus":"default","em":"EM-02","emState":"idle"}""")
      assert(s1 == 200)
      val (_, h1) = send("GET", "/api/project/hierarchy")
      val subs = ujson.read(h1)("cells")(0)("units")(0)("phases")(0)("slots")("execute")("subStatuses").arr
      assert(subs.head("statuses").arr.exists(_("em").str == "EM-02"))

      val (s2, _) = send("DELETE", "/api/project/slot/substatus/status",
        """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute","subStatus":"default","em":"EM-02"}""")
      assert(s2 == 200)

    it("adds and removes a transition"):
      resetProject()
      send("POST", "/api/project/slot/convert-machine",
        """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute"}""")
      val (s1, _) = send("POST", "/api/project/slot/transition",
        """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute","condition":"High level","targetKind":"OuterState","targetName":"completing"}""")
      assert(s1 == 200)
      val (_, h1) = send("GET", "/api/project/hierarchy")
      val trans = ujson.read(h1)("cells")(0)("units")(0)("phases")(0)("slots")("execute")("transitions").arr
      assert(trans.exists(_("condition").str == "High level"))

      val (s2, _) = send("DELETE", "/api/project/slot/transition",
        """{"cell":"cell1","unit":"U-01","phase":"fill","state":"execute","condition":"High level"}""")
      assert(s2 == 200)

  describe("unknown routes"):

    it("returns 404 under /api/project"):
      val (status, _) = send("GET", "/api/project/nope")
      assert(status == 404)

  // ── library API (M19) ────────────────────────────────────────────────────────

  describe("GET /api/library"):

    it("returns 200 with a JSON array"):
      val (status, body) = send("GET", "/api/library")
      assert(status == 200)
      assert(ujson.read(body).arr != null)

  describe("POST /api/library/save and GET /api/library"):

    it("saves an EM class from the project catalog and the entry appears in list"):
      resetProject()
      val emName = libTestPrefix + "em_api"
      makeEmClass(emName)
      val (s1, b1) = send("POST", "/api/library/save",
        s"""{"kind":"em","className":"$emName","description":"api test em","version":"1.1"}""")
      assert(s1 == 200)
      assert(ujson.read(b1)("ok").bool)
      val (s2, b2) = send("GET", "/api/library")
      assert(s2 == 200)
      val arr = ujson.read(b2).arr
      assert(arr.exists(e => e("name").str == emName && e("kind").str == "em"))

    it("rejects save for unknown EM class with 400"):
      resetProject()
      val (s, body) = send("POST", "/api/library/save",
        """{"kind":"em","className":"_no_such_class_","description":"","version":"1.0"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

    it("rejects CM kind save with 400"):
      val (s, body) = send("POST", "/api/library/save",
        """{"kind":"cm","className":"any"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

  describe("POST /api/library/instantiate"):

    it("instantiate an EM entry adds it to the project class catalog"):
      resetProject()
      val emName = libTestPrefix + "em_inst"
      makeEmClass(emName)
      send("POST", "/api/library/save", s"""{"kind":"em","className":"$emName"}""")
      // Load a fresh project (no EM classes) then instantiate from library
      send("POST", "/api/project/new", "")
      val (s, body) = send("POST", "/api/library/instantiate",
        s"""{"kind":"em","name":"$emName"}""")
      assert(s == 200)
      // emClasses carries objects since M30.2, not bare names.
      val classes = ujson.read(body)("classes")("emClasses").arr
      assert(classes.exists(_("name").str == emName))

    it("a cell class travels with its unit and EM classes into a fresh project (SIGMA F_0100)"):
      resetProject()
      assert(send("DELETE", "/api/project/em", """{"cell":"cell1","unit":"U-01","em":"EM-02"}""")._1 == 200)
      assert(send("POST", "/api/project/promote", """{"cell":"cell1","unit":"U-01","className":"Tank"}""")._1 == 200)
      val cc = libTestPrefix + "line"
      assert(send("POST", "/api/project/class/cell", json("name" -> cc))._1 == 200)
      val (sSlot, bSlot) = send("POST", "/api/project/class/cell-slot",
        json("cellClassName" -> cc, "slotName" -> "T1", "unitClassName" -> "Tank"))
      assert(sSlot == 200, bSlot)
      val (sSave, bSave) = send("POST", "/api/library/save", json("kind" -> "cell", "className" -> cc))
      assert(sSave == 200, bSave)
      send("POST", "/api/project/new", "")
      val (s, body) = send("POST", "/api/library/instantiate", json("kind" -> "cell", "name" -> cc))
      assert(s == 200, body)
      val classes = ujson.read(body)("classes")
      assert(classes("cellClasses").arr.exists(_("name").str == cc))
      assert(classes("unitClasses").arr.exists(_("name").str == "Tank"))
      assert(classes("emClasses").arr.nonEmpty)
      assert(send("DELETE", s"/api/library/cell/$cc")._1 == 204)

    it("returns 400 for nonexistent library entry"):
      val (s, body) = send("POST", "/api/library/instantiate",
        """{"kind":"em","name":"_no_such_entry_99_"}""")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)

  describe("DELETE /api/library/:kind/:name"):

    it("deletes an existing entry and returns 204"):
      val emName = libTestPrefix + "em_delete"
      resetProject()
      makeEmClass(emName)
      send("POST", "/api/library/save", s"""{"kind":"em","className":"$emName"}""")
      val (s, _) = send("DELETE", s"/api/library/em/$emName")
      assert(s == 204)
      // Should no longer appear in the list
      val (_, listBody) = send("GET", "/api/library")
      val arr = ujson.read(listBody).arr
      assert(!arr.exists(e => e("name").str == emName && e("kind").str == "em"))

    it("returns 404 for an entry that does not exist, naming it (SIGMA F_0152)"):
      val (s, body) = send("DELETE", s"/api/library/em/${libTestPrefix}never_saved")
      assert(s == 404)
      assert(ujson.read(body)("error").str.contains(s"${libTestPrefix}never_saved"))

    it("returns 404 for an entry deleted already"):
      val emName = libTestPrefix + "em_delete_twice"
      resetProject()
      makeEmClass(emName)
      send("POST", "/api/library/save", s"""{"kind":"em","className":"$emName"}""")
      assert(send("DELETE", s"/api/library/em/$emName")._1 == 204)
      assert(send("DELETE", s"/api/library/em/$emName")._1 == 404)

    it("returns 400 for unknown library kind"):
      val (s, body) = send("DELETE", "/api/library/badkind/SomeName")
      assert(s == 400)
      assert(ujson.read(body)("error").str.nonEmpty)
