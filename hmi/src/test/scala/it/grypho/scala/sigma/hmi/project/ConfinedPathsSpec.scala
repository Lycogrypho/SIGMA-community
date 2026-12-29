package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.hmi.HmiServer
import it.grypho.scala.sigma.persistence.{LayoutSidecar, ProjectFolder, SigmaProject}
import it.grypho.scala.sigma.testkit.{Links, ProjectApiFixture}
import it.grypho.scala.sigma.testkit.ProjectApiFixture.json
import org.scalatest.funspec.AnyFunSpec

import java.net.URLEncoder
import java.net.http.HttpClient
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

/** F_0054 — an HMI given a root opens and writes files only under it. The server here is on loopback, with
  * the root given: a wider bind takes the same way in, and would ask the firewall. */
class ConfinedPathsSpec extends AnyFunSpec:

  private type Send = (String, String, String) => (Int, String)

  /** A folder with `projects/Plant`, a project, and `elsewhere/Other`, another; the server has Plant open and
    * is confined to `projects`. */
  private def confined(test: (Path, Path, Send) => Unit): Unit =
    val base      = Files.createTempDirectory("sigma-confined").toRealPath()
    val projects  = Files.createDirectories(base.resolve("projects"))
    val elsewhere = Files.createDirectories(base.resolve("elsewhere"))
    for d <- Vector(projects.resolve("Plant"), elsewhere.resolve("Other")) do
      Files.createDirectories(d)
      assert(ProjectFolder.save(d, TestProjectFixture.project, LayoutSidecar.empty).isRight)
    val plant  = projects.resolve("Plant")
    val server = new HmiServer(TestProjectFixture.project, Some(ProjectFolder.projectFile(plant)), Some(plant),
                               port = 0, root = Some(projects))
    server.start()
    val http = HttpClient.newHttpClient()
    try test(projects, elsewhere, (m, p, b) => ProjectApiFixture.send(http, server.boundPort)(m, p, b))
    finally server.stop()

  private def url(p: Any): String = URLEncoder.encode(p.toString, StandardCharsets.UTF_8)

  private def names(dir: Path): Set[String] = dir.toFile.list().toSet

  it("refuses every route that names a path outside the root, and writes nothing there"):
    confined { (projects, elsewhere, send) =>
      val out   = elsewhere.resolve("new")
      val other = elsewhere.resolve("Other")
      val plant = projects.resolve("Plant")
      val requests = Vector(
        ("POST", "/api/project/save",            json("path" -> out.toString)),
        ("POST", "/api/project/new",             json("name" -> "new", "at" -> elsewhere.toString)),
        ("POST", "/api/project/open",            json("dir" -> other.toString)),
        ("POST", "/api/project/open/empty",      json("dir" -> out.toString)),
        ("POST", "/api/project/open/adopt",      json("dir" -> plant.toString, "file" -> other.resolve("Other.json").toString)),
        ("POST", "/api/project/export/xml",      json("path" -> out.toString)),
        ("POST", "/api/project/iomap/export",    json("path" -> out.toString)),
        ("POST", s"/api/project/generate?platform=st&out=${url(out)}", ""))
      for (method, path, body) <- requests do
        val (status, answer) = send(method, path, body)
        assert(status == 400, s"$path: $answer")
        assert(answer.contains("confined"), s"$path: $answer")
      assert(names(elsewhere) == Set("Other"))
    }

  it("refuses a path that a link under the root leads out of it"):
    confined { (projects, elsewhere, send) =>
      Links.folder(projects.resolve("link"), elsewhere)
      val (saved, why) = send("POST", "/api/project/save", json("path" -> projects.resolve("link").resolve("new").toString))
      assert(saved == 400 && why.contains("confined"), why)
      // A new project's folder is the destination and the name, and the name can be a link too.
      val (made, whyNot) = send("POST", "/api/project/new", json("name" -> "link", "at" -> projects.toString))
      assert(made == 400 && whyNot.contains("confined"), whyNot)
      // The project's own export folder, which no request names.
      val exports = ProjectFolder.exportsDir(projects.resolve("Plant"))
      Files.delete(exports)
      Links.folder(exports, elsewhere)
      for path <- Vector("/api/project/export/xml", "/api/project/iomap/export", "/api/project/generate?platform=st") do
        val (status, answer) = send("POST", path, "")
        assert(status == 400 && answer.contains("confined"), s"$path: $answer")
      assert(names(elsewhere) == Set("Other"))
    }

  it("works as before under the root, and takes a relative path from it"):
    confined { (projects, _, send) =>
      assert(send("POST", "/api/project/generate?platform=st", "")._1 == 200)
      assert(send("POST", "/api/project/export/xml", "")._1 == 200)
      assert(send("POST", "/api/project/save", "")._1 == 200)
      val (status, answer) = send("POST", "/api/project/save", json("path" -> "Copy"))
      assert(status == 200, answer)
      assert(Files.isRegularFile(projects.resolve("Copy").resolve("Copy.json")))
      assert(send("POST", "/api/project/open", json("dir" -> projects.resolve("Plant").toString))._1 == 200)
    }

  // `out` left out was the project's export folder, resolved again against the project folder.
  it("generates into the export folder of a project opened by a relative path"):
    val plant = Path.of("target", s"sigma-relative-${System.nanoTime}", "Plant")
    Files.createDirectories(plant)
    assert(ProjectFolder.save(plant, TestProjectFixture.project, LayoutSidecar.empty).isRight)
    val server = new HmiServer(TestProjectFixture.project, None, Some(plant), port = 0)
    server.start()
    try
      val (status, answer) = ProjectApiFixture.send(HttpClient.newHttpClient(), server.boundPort)(
        "POST", "/api/project/generate?platform=st", "")
      assert(status == 200, answer)
      assert(names(plant.resolve("exports")) == Set("st"))
    finally server.stop()

  describe("HmiServer.confinement"):

    val base  = Files.createTempDirectory("sigma-root").toRealPath()
    val plant = Files.createDirectories(base.resolve("projects").resolve("Plant"))

    def of(host: String, root: Option[Path] = None, source: Option[Path] = None, folder: Option[Path] = None) =
      HmiServer.confinement(host, root, source, folder)

    it("has no root on loopback, unless one is given"):
      assert(of("127.0.0.1", folder = Some(plant)) == Right(None))
      assert(of("127.0.0.1", root = Some(base)) == Right(Some(base)))

    it("takes the folder holding the project beyond loopback"):
      assert(of("0.0.0.0", folder = Some(plant)) == Right(Some(plant.getParent)))
      assert(of("0.0.0.0", source = Some(plant.resolve("old.json"))) == Right(Some(plant)))

    it("never takes the whole file system"):
      val top = plant.getRoot.resolve("Plant")
      assert(of("0.0.0.0", folder = Some(top)) == Right(Some(top)))
      assert(of("0.0.0.0", source = Some(plant.getRoot.resolve("old.json"))).isLeft)

    it("refuses a root that is no folder or does not hold the project, and none to take it from"):
      assert(of("127.0.0.1", root = Some(base.resolve("nowhere"))).isLeft)
      assert(of("0.0.0.0", root = Some(Files.createDirectories(base.resolve("other"))), folder = Some(plant)).isLeft)
      assert(of("0.0.0.0").isLeft)

    it("stops a server that has none from being made"):
      assertThrows[IllegalArgumentException](
        new HmiServer(SigmaProject(cells = Vector.empty), None, port = 0, host = "0.0.0.0", authToken = Some("s3cret")))
