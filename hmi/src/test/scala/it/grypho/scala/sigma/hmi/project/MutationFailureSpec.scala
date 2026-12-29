package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.generators.{PhaseDialect, Platform, Platforms}
import it.grypho.scala.sigma.hmi.{HmiServer, HttpSupport}
import it.grypho.scala.sigma.persistence.{LayoutSidecar, LayoutStore, OverlayObject, ProjectFolder, SigmaProject}
import it.grypho.scala.sigma.testkit.ProjectApiFixture
import it.grypho.scala.sigma.testkit.ProjectApiFixture.json
import org.scalatest.funspec.AnyFunSpec

import java.net.http.HttpClient
import java.nio.file.{Files, Path}

/** F_0022: what a mutation answers when it throws. Every exception was a 400 with its raw message,
  * and a move whose overlays could not be written had been applied all the same. */
class MutationFailureSpec extends AnyFunSpec:

  private val http = HttpClient.newHttpClient()

  private type Send = (String, String, String) => (Int, String)

  private def withServer(server: HmiServer)(f: Send => Unit): Unit =
    server.start()
    try f((method, path, body) => ProjectApiFixture.send(http, server.boundPort)(method, path, body))
    finally server.stop()

  private def errorOf(body: String): String = ujson.read(body)("error").str

  describe("a mutation that throws"):

    it("answers 500 without the exception's message, for a failure that is not the request's"):
      val secret  = "cannot read C:\\Users\\someone\\plant.st"
      val dialect = java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader, Array(classOf[PhaseDialect]),
        (_, _, _) => throw new IllegalStateException(secret)).asInstanceOf[PhaseDialect]
      val broken  = new Platform("broken", "Broken", "", 0, Platforms.installed.all.head.generator, Some(dialect)) {}
      val platforms = Platforms.of(Seq(broken)).fold(e => fail(e), identity)
      withServer(new HmiServer(TestProjectFixture.project, port = 0, platforms = platforms)) { send =>
        val (status, body) = send("POST", "/api/project/reverse/apply",
          json("cell" -> "cell1", "fileName" -> "phase_fill.st", "content" -> ""))
        assert(status == 500, body)
        assert(errorOf(body) == HttpSupport.InternalErrorMessage)
      }

    it("answers 400 with the reason, for a body that cannot be decoded"):
      withServer(new HmiServer(TestProjectFixture.project, port = 0)) { send =>
        for (method, path) <- Seq("PUT" -> "/api/project/status", "POST" -> "/api/project/move/unit") do
          val (status, body) = send(method, path, """{"cell":"cell1"}""")
          assert(status == 400, s"$path: $body")
          assert(errorOf(body).contains("missing keys"), s"$path: $body")
      }

  describe("POST /api/project/move"):

    val overlay = OverlayObject("a", "cell1", "U-01", "EM-02", 0.1, 0.2)
    val project = TestProjectFixture.project
    val second  = SigmaProject(cells = project.cells :+
      TestProjectFixture.cell.copy(name = "cell2", units = Vector(
        TestProjectFixture.unit.copy(id = "U-02", equipmentModules = Vector(TestProjectFixture.em1)))))

    /** A server on a folder of its own holding [[second]] and one overlay. */
    def withFolder(f: (HmiServer, Path, Send) => Unit): Unit =
      val dir = Files.createTempDirectory("sigma-move-test")
      try
        assert(ProjectFolder.save(dir, second, LayoutSidecar(Vector(overlay))).isRight)
        val server = new HmiServer(second, Some(ProjectFolder.projectFile(dir)), Some(dir), port = 0)
        withServer(server)(send => f(server, dir, send))
      finally Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists(_))

    val moveEm2 = json("fromCell" -> "cell1", "fromUnit" -> "U-01", "fromEm" -> "EM-02", "toCell" -> "cell2", "toUnit" -> "U-02")

    it("carries the module and its overlay"):
      withFolder { (server, dir, send) =>
        val (status, body) = send("POST", "/api/project/move/em", moveEm2)
        assert(status == 200, body)
        assert(server.project.cells.map(_.units.head.equipmentModules.map(_.id)) == Vector(Vector("EM-01"), Vector("EM-01", "EM-02")))
        assert(LayoutStore.read(dir).overlays == Vector(overlay.copy(cellName = "cell2", unitName = "U-02")))
      }

    it("moves nothing when the overlays cannot be written, and does not say where"):
      withFolder { (server, dir, send) =>
        // A file where the folder should be refuses the write on every platform.
        Files.delete(LayoutStore.preferredPath(dir))
        Files.walk(dir.resolve(".sigma")).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists(_))
        Files.createFile(dir.resolve(".sigma"))
        val (status, body) = send("POST", "/api/project/move/em", moveEm2)
        assert(status == 500, body)
        assert(errorOf(body) == HttpSupport.InternalErrorMessage)
        assert(server.project == second)
      }

    it("answers 400 to a path of slashes only, which names no module"):
      withServer(new HmiServer(second, port = 0)) { send =>
        val (status, body) = send("POST", "/api/project/move/em",
          json("fromCell" -> "cell1", "fromUnit" -> "U-01", "fromEm" -> "/", "toCell" -> "cell2", "toUnit" -> "U-02"))
        assert(status == 400, body)
        assert(errorOf(body).contains("unknown"), body)
      }
