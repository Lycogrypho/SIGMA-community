package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.hmi.HmiServer
import it.grypho.scala.sigma.persistence.{LayoutSidecar, OverlayObject, ProjectFolder, SigmaProject}
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funspec.AnyFunSpec

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** M34 exit criterion (SIGMA ToDo.md §3.34): **a project is a folder, always.**
  *
  * Drives the real HMI over HTTP, as the browser does, on
  * [[ReferenceProjectExtended.tank]]. The gate has three parts:
  *
  *   1. **Shape** — creating a project yields `<name>/<name>.json` plus the three
  *      subfolders, and nothing writes a bare `.json` any more.
  *   2. **Legacy** — a single-file `.json` or `.xml` opens as an import, its first
  *      save produces a folder, and the original file is left untouched.
  *   3. **No 409 left** — the whole point of the milestone. Fold state and the
  *      P&ID survive a save/reopen cycle *without* any request answering 409,
  *      which is what the single-file/folder split used to force (SIGMA §5.24).
  *
  * Plus the missing-model flow, which is the one place M34 can lose data: it must
  * report candidates rather than pick one, copy rather than move, and — on an
  * unparseable file — write **nothing at all**.
  */
class M34ExitCriterionSpec extends AnyFunSpec with BeforeAndAfterAll:

  private val reference = SigmaProject(cells = Vector(ReferenceProjectExtended.tank))
  private val server    = new HmiServer(reference, None, port = 0)
  private val http      = HttpClient.newHttpClient()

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

  private def json(fields: (String, String)*): String =
    ujson.Obj.from(fields.map((k, v) => k -> ujson.Str(v))).render()

  private def tmp(prefix: String): Path = Files.createTempDirectory(prefix)

  /** The folder's entries by name. Closes the stream, which `Files.list` alone
    * does not — and this spec calls it twice per test on the same directory. */
  private def entries(dir: Path): Set[String] =
    Using.resource(Files.list(dir))(_.iterator.asScala.map(_.getFileName.toString).toSet)

  /** Save the session into `dir` and assert it worked. */
  private def saveInto(dir: Path): Unit =
    val (status, body) = send("POST", "/api/project/save", json("path" -> dir.toString))
    assert(status == 200, s"save into $dir failed: $body")

  // ── 1. shape ────────────────────────────────────────────────────────────────

  describe("a project is a folder"):

    it("New with a name and a destination produces <name>/<name>.json and the three subfolders"):
      val at  = tmp("m34-new")
      val (status, _) = send("POST", "/api/project/new", json("name" -> "ColdStore", "at" -> at.toString))
      assert(status == 200)
      val dir = at.resolve("ColdStore")
      assert(Files.exists(dir.resolve("ColdStore.json")), "the model is named after the folder")
      assert(Files.isDirectory(dir.resolve(".sigma")))
      assert(Files.isDirectory(dir.resolve("assets")))
      assert(Files.isDirectory(dir.resolve("exports")))
      assert(SigmaProject.decode(Files.readString(dir.resolve("ColdStore.json"))).isRight)

    it("Save As names the model after the destination folder, never after a chosen file"):
      send("POST", "/api/project/load", SigmaProject.encode(reference))
      val dir = tmp("m34-saveas").resolve("Tank")
      saveInto(dir)
      assert(Files.exists(dir.resolve("Tank.json")))
      assert(!Files.exists(dir.resolve("project.json")), "the pre-M34 fixed name is gone")

    it("a file path is refused outright — a project cannot be a bare .json"):
      val file = tmp("m34-file").resolve("looks-like-a-project.json")
      Files.writeString(file, SigmaProject.encode(reference))
      val (status, body) = send("POST", "/api/project/save", json("path" -> file.toString))
      assert(status == 400)
      assert(ujson.read(body)("error").str.contains("folder"))
      // Untouched: a refused save writes nothing.
      assert(SigmaProject.decode(Files.readString(file)).isRight)

    it("generated code lands in the project's own exports/, with no --out"):
      val dir = tmp("m34-gen").resolve("Plant")
      saveInto(dir)
      val (status, body) = send("POST", "/api/project/generate?platform=st")
      assert(status == 200)
      assert(ujson.read(body)("outDir").str == dir.resolve("exports").resolve("st").toString)

    it("XML is an export, not a save target"):
      val dir = tmp("m34-xml").resolve("Exported")
      saveInto(dir)
      val (status, body) = send("POST", "/api/project/export/xml")
      assert(status == 200)
      val xml = Path.of(ujson.read(body)("path").str)
      assert(xml == dir.resolve("exports").resolve("Exported.xml"))
      assert(SigmaProject.decodeXml(Files.readString(xml)).isRight)
      // The model is still JSON, and still the only thing at the root.
      assert(Files.exists(dir.resolve("Exported.json")))
      assert(!Files.exists(dir.resolve("Exported.xml")))

  // ── 2. legacy single files ──────────────────────────────────────────────────

  describe("legacy single-file projects"):

    it("a bare .json opens as an import and its first save produces a folder"):
      val legacy = tmp("m34-legacy").resolve("SimpleTank.json")
      Files.writeString(legacy, SigmaProject.encode(reference))
      val before = Files.readString(legacy)

      val (ls, _) = send("POST", "/api/project/load?name=SimpleTank.json", before)
      assert(ls == 200)
      val origin = ujson.read(send("GET", "/api/project/origin")._2)
      assert(origin("kind").str == "imported")
      // Imported means "nowhere to write yet" — a plain save must ask, not guess.
      assert(send("POST", "/api/project/save")._1 == 400)

      val dir = tmp("m34-legacy-out").resolve("SimpleTank")
      saveInto(dir)
      assert(Files.exists(dir.resolve("SimpleTank.json")))
      assert(Files.readString(legacy) == before, "the imported original is left untouched")

    it("a bare .xml opens and its save produces JSON"):
      val legacy = tmp("m34-legacy-xml").resolve("Old.xml")
      Files.writeString(legacy, SigmaProject.encodeXml(reference))
      val (ls, _) = send("POST", "/api/project/load?name=Old.xml", Files.readString(legacy))
      assert(ls == 200)
      val dir = tmp("m34-legacy-xml-out").resolve("Converted")
      saveInto(dir)
      val model = dir.resolve("Converted.json")
      assert(SigmaProject.decode(Files.readString(model)).isRight, "saved as JSON, whatever it came from")

    // `ExampleProjects/` used to be swept here as "the migration test set". It is
    // not one: a user creates those folders while exercising the HMI, they are
    // git-ignored, and their contents change between sessions. A test that reads
    // them asserts nothing stable — it just fails whenever an experiment is left
    // half-finished, and it failed exactly that way once already.
    //
    // Nothing is lost by dropping it. Every claim it was making is asserted above
    // against fixtures this spec builds itself: a bare `.json` and a bare `.xml`
    // open as imports and save into folders, and `open` binds a folder written by
    // a previous save. Those are the properties; the scratch directory was only
    // ever a convenient place to find examples of them.

  // ── 3. the 409s are gone ────────────────────────────────────────────────────

  describe("view state and P&ID survive a save/reopen cycle with no 409"):

    it("layout written, project reopened, layout read back — every call 200"):
      send("POST", "/api/project/load", SigmaProject.encode(reference))
      val dir = tmp("m34-cycle").resolve("Cycle")
      saveInto(dir)

      val sidecar = LayoutSidecar(
        overlays = Vector(OverlayObject("o1", "tank_cell", "U-01", "EM-01", 0.25, 0.5)),
        folds    = Map("nav:classes" -> true)
      )
      val (ws, wb) = send("PUT", "/api/layout", LayoutSidecar.encode(sidecar))
      assert(ws == 204, s"layout write should not 409 in folder mode: $ws $wb")

      // Reopen from disk — a fresh open, not the in-memory session.
      val reopened = ProjectFolder.open(dir)
      assert(reopened.isRight, s"reopen failed: $reopened")
      val (_, readBack) = reopened.toOption.get
      assert(readBack.folds == Map("nav:classes" -> true), "fold state rode along with the project")
      assert(readBack.overlays.map(_.emId) == Vector("EM-01"))
      assert(Files.exists(dir.resolve(".sigma").resolve("layout.json")), "view state lives in .sigma/")

      // …and over HTTP too, which is the path the browser takes.
      val (rs, rb) = send("GET", "/api/layout")
      assert(rs == 200, s"layout read should not 409 in folder mode: $rb")
      assert(ujson.read(rb)("folds")("nav:classes").bool)

    it("the P&ID has somewhere to live, and it is assets/"):
      val dir = tmp("m34-pid").resolve("Pid")
      saveInto(dir)
      val png = ProjectFolder.pidTargetFile(dir, "png")
      Files.createDirectories(png.getParent)
      Files.write(png, Array[Byte](0x89.toByte, 'P', 'N', 'G'))
      assert(ProjectFolder.pidImageFile(dir).contains(png))
      assert(png.getParent.getFileName.toString == "assets")

  // ── the missing-model flow ──────────────────────────────────────────────────

  describe("a folder with no <folderName>.json"):

    it("reports the candidates rather than picking one"):
      val dir = tmp("m34-missing")
      Files.writeString(dir.resolve("alpha.json"), SigmaProject.encode(reference))
      Files.writeString(dir.resolve("beta.json"),  SigmaProject.encode(reference))
      val (status, body) = send("POST", "/api/project/open", json("dir" -> dir.toString))
      assert(status == 200, "a question, not an error")
      val j = ujson.read(body)
      assert(!j("ok").bool)
      assert(j("missing")("candidates").arr.length == 2)
      // Nothing chosen means nothing written.
      assert(!Files.exists(dir.resolve(s"${dir.getFileName}.json")))

    it("adopting a valid file copies it and leaves the original in place"):
      val dir = tmp("m34-adopt")
      val src = dir.resolve("chosen.json")
      Files.writeString(src, SigmaProject.encode(reference))
      val (status, _) = send("POST", "/api/project/open/adopt",
        json("dir" -> dir.toString, "file" -> src.toString))
      assert(status == 200)
      assert(Files.exists(dir.resolve(s"${dir.getFileName}.json")))
      assert(Files.exists(src), "copy, not move")

    it("adopting an invalid file writes nothing at all"):
      val dir    = tmp("m34-adopt-bad")
      val src    = dir.resolve("broken.json")
      Files.writeString(src, """{"cells": [ """)
      val before = entries(dir)
      val (status, _) = send("POST", "/api/project/open/adopt",
        json("dir" -> dir.toString, "file" -> src.toString))
      assert(status == 400)
      assert(entries(dir) == before, "the folder is exactly as it was")

    it("adopting an .xml leaves a .json behind"):
      val dir = tmp("m34-adopt-xml")
      val src = dir.resolve("legacy.xml")
      Files.writeString(src, SigmaProject.encodeXml(reference))
      val (status, _) = send("POST", "/api/project/open/adopt",
        json("dir" -> dir.toString, "file" -> src.toString))
      assert(status == 200)
      val model = dir.resolve(s"${dir.getFileName}.json")
      assert(SigmaProject.decode(Files.readString(model)).isRight, "converted, not copied")

    it("creating an empty project writes the skeleton in place"):
      val dir = tmp("m34-empty")
      val (status, _) = send("POST", "/api/project/open/empty", json("dir" -> dir.toString))
      assert(status == 200)
      assert(Files.exists(dir.resolve(s"${dir.getFileName}.json")))
      assert(Files.isDirectory(dir.resolve(".sigma")))

    it("cancelling is the default: a failed open never writes"):
      // There is no "cancel" request — cancelling is the *absence* of the follow-up
      // call, so what this pins is that the open attempt itself is read-only.
      val dir = tmp("m34-cancel")
      Files.writeString(dir.resolve("stray.json"), SigmaProject.encode(reference))
      val before = entries(dir)
      send("POST", "/api/project/open", json("dir" -> dir.toString))
      assert(entries(dir) == before)
