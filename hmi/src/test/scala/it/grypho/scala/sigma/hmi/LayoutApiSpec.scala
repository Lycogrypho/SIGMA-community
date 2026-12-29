package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.hmi.project.TestProjectFixture
import it.grypho.scala.sigma.persistence.{LayoutSidecar, LayoutStore, OverlayObject, ProjectFolder}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFileAttributeView

class LayoutApiSpec extends AnyFunSpec with Matchers:

  // ── helpers ─────────────────────────────────────────────────────────────────

  private def tempDir(): Path =
    Files.createTempDirectory("sigma-layout-api-test")

  private def deleteRecursively(dir: Path): Unit =
    if Files.exists(dir) then
      Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists(_))

  private def httpGet(http: HttpClient, url: String): HttpResponse[String] =
    val req = HttpRequest.newBuilder(URI.create(url)).GET().build()
    http.send(req, HttpResponse.BodyHandlers.ofString())

  private def httpPut(http: HttpClient, url: String, body: String): HttpResponse[String] =
    val req = HttpRequest.newBuilder(URI.create(url))
      .PUT(HttpRequest.BodyPublishers.ofString(body))
      .header("Content-Type", "application/json")
      .build()
    http.send(req, HttpResponse.BodyHandlers.ofString())

  private def httpPost(http: HttpClient, url: String, bytes: Array[Byte], ct: String): HttpResponse[String] =
    val req = HttpRequest.newBuilder(URI.create(url))
      .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
      .header("Content-Type", ct)
      .build()
    http.send(req, HttpResponse.BodyHandlers.ofString())

  private def httpGetBytes(http: HttpClient, url: String): HttpResponse[Array[Byte]] =
    val req = HttpRequest.newBuilder(URI.create(url)).GET().build()
    http.send(req, HttpResponse.BodyHandlers.ofByteArray())

  // ── suite: no folder context (single-file mode) ───────────────────────────

  describe("LayoutApi — no folder context (409)"):

    val server = new HmiServer(TestProjectFixture.project, None, port = 0)
    val http   = HttpClient.newHttpClient()
    // `def`, not `val`: with port = 0 the real port exists only after start(),
    // and this block starts and stops the server once per test (SIGMA §1.11).
    def base   = s"http://127.0.0.1:${server.boundPort}"

    it("GET /api/layout returns 409 when no folder context"):
      server.start()
      try httpGet(http, s"$base/api/layout").statusCode() shouldBe 409
      finally server.stop()

    it("PUT /api/layout returns 409 when no folder context"):
      server.start()
      try httpPut(http, s"$base/api/layout", LayoutSidecar.encode(LayoutSidecar.empty)).statusCode() shouldBe 409
      finally server.stop()

    it("GET /api/pid returns 409 when no folder context"):
      server.start()
      try httpGet(http, s"$base/api/pid").statusCode() shouldBe 409
      finally server.stop()

    it("POST /api/pid returns 409 when no folder context"):
      server.start()
      try httpPost(http, s"$base/api/pid?ext=png", Array[Byte](1, 2, 3), "image/png").statusCode() shouldBe 409
      finally server.stop()

  // ── suite: folder mode ────────────────────────────────────────────────────

  describe("LayoutApi — folder mode"):

    val http = HttpClient.newHttpClient()

    /** Runs `body` against a started folder-mode server, handing it that
      * server's base URL — the port is OS-assigned (SIGMA §1.11), so it cannot be a
      * suite-level constant and must be read back after `start()`. */
    def withFolderServer(body: (String, Path) => Unit): Unit =
      val dir = tempDir()
      try
        ProjectFolder.createNew(dir)
        val Right((proj, _)) = ProjectFolder.open(dir): @unchecked
        val server = new HmiServer(proj, Some(ProjectFolder.projectFile(dir)), Some(dir), port = 0)
        server.start()
        try body(s"http://127.0.0.1:${server.boundPort}", dir)
        finally server.stop()
      finally deleteRecursively(dir)

    // M29.5 — fold state rides in the same sidecar as the overlays (SIGMA §5.24), so it
    // has to survive the same round trip. The field is defaulted, which is what
    // makes an older `layout.json` load without migration.
    it("round-trips fold state through the sidecar"):
      val withFolds = LayoutSidecar(folds = Map("sec:cell1/U-01/conditions" -> true,
                                                "em:cell1/U-01/arbiter"     -> false))
      LayoutSidecar.decode(LayoutSidecar.encode(withFolds)) shouldBe Right(withFolds)

    it("reads a layout.json written before fold state existed"):
      // Exactly what M21 wrote: overlays only, no `folds` key.
      val legacy = """{"overlays":[{"id":"o1","cellName":"c","unitName":"u","emId":"e","x":1,"y":2}]}"""
      LayoutSidecar.decode(legacy) match
        case Left(e)  => fail(s"an M21-era sidecar must still load, got: $e")
        case Right(l) =>
          l.overlays.size shouldBe 1
          l.folds shouldBe empty

    it("GET /api/layout returns 200 with empty sidecar when layout.json is absent"):
      withFolderServer { (base, dir) =>
        Files.deleteIfExists(ProjectFolder.layoutFile(dir))
        val resp = httpGet(http, s"$base/api/layout")
        resp.statusCode() shouldBe 200
        LayoutSidecar.decode(resp.body()) shouldBe Right(LayoutSidecar.empty)
      }

    it("GET /api/layout returns the existing sidecar"):
      withFolderServer { (base, dir) =>
        val overlay = OverlayObject("uid-1", "cell1", "U-01", "EM-01", 0.25, 0.75)
        val layout  = LayoutSidecar(Vector(overlay))
        LayoutStore.write(dir, layout)
        val resp = httpGet(http, s"$base/api/layout")
        resp.statusCode() shouldBe 200
        LayoutSidecar.decode(resp.body()) shouldBe Right(layout)
      }

    it("PUT /api/layout persists the sidecar"):
      withFolderServer { (base, dir) =>
        val overlay = OverlayObject("uid-2", "cell1", "U-01", "EM-01", 0.1, 0.9)
        val layout  = LayoutSidecar(Vector(overlay))
        val put     = httpPut(http, s"$base/api/layout", LayoutSidecar.encode(layout))
        put.statusCode() shouldBe 204
        val get = httpGet(http, s"$base/api/layout")
        LayoutSidecar.decode(get.body()) shouldBe Right(layout)
      }

    // F_0021 — a move reads the file, carries its overlays and writes it: a PUT in between was lost.
    it("PUT /api/layout waits for a mutation under way"):
      val dir = tempDir()
      try
        ProjectFolder.createNew(dir)
        val Right((proj, _)) = ProjectFolder.open(dir): @unchecked
        val server = new HmiServer(proj, Some(ProjectFolder.projectFile(dir)), Some(dir), port = 0)
        server.start()
        try
          val layout = LayoutSidecar(Vector(OverlayObject("a", "cell1", "U-01", "EM-01", 0.1, 0.2)))
          val req = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:${server.boundPort}/api/layout"))
            .PUT(HttpRequest.BodyPublishers.ofString(LayoutSidecar.encode(layout))).build()
          val sent = server.projectApi.mutationLock.synchronized {
            val s = http.sendAsync(req, HttpResponse.BodyHandlers.ofString())
            Thread.sleep(500)
            LayoutStore.read(dir) shouldBe LayoutSidecar.empty
            s
          }
          sent.join().statusCode() shouldBe 204
          LayoutStore.read(dir) shouldBe layout
        finally server.stop()
      finally deleteRecursively(dir)

    it("PUT /api/layout then GET round-trips through the server"):
      withFolderServer { (base, _) =>
        val layout = LayoutSidecar(Vector(
          OverlayObject("a", "cell1", "U-01", "EM-01", 0.1, 0.2),
          OverlayObject("b", "cell1", "U-01", "EM-01", 0.8, 0.9)
        ))
        httpPut(http, s"$base/api/layout", LayoutSidecar.encode(layout))
        val resp = httpGet(http, s"$base/api/layout")
        LayoutSidecar.decode(resp.body()) shouldBe Right(layout)
      }

    it("PUT /api/layout with malformed JSON returns 400"):
      withFolderServer { (base, _) =>
        val resp = httpPut(http, s"$base/api/layout", "{ not json !!!")
        resp.statusCode() shouldBe 400
      }

    it("GET /api/pid returns 404 when no image is present"):
      withFolderServer { (base, _) =>
        httpGet(http, s"$base/api/pid").statusCode() shouldBe 404
      }

    it("POST /api/pid?ext=png uploads the image; GET /api/pid serves it"):
      withFolderServer { (base, _) =>
        val fakeBytes = Array[Byte](0x89.toByte, 0x50, 0x4E, 0x47)  // PNG header bytes
        val postResp  = httpPost(http, s"$base/api/pid?ext=png", fakeBytes, "image/png")
        postResp.statusCode() shouldBe 204
        val getResp = httpGetBytes(http, s"$base/api/pid")
        getResp.statusCode() shouldBe 200
        getResp.body() shouldBe fakeBytes
      }

    it("GET /api/pid returns correct Content-Type for png"):
      withFolderServer { (base, _) =>
        httpPost(http, s"$base/api/pid?ext=png", Array[Byte](1), "image/png")
        val resp = httpGetBytes(http, s"$base/api/pid")
        resp.headers().firstValue("Content-Type").orElse("") should startWith("image/png")
      }

    // SIGMA F_0116 — an uploaded SVG is the user's file on the HMI's origin. Opened directly, a
    // script in it would run with the API's access; the sandbox gives it an opaque origin
    // and no script. The HMI shows it through <img>, where the policy changes nothing.
    it("GET /api/pid serves an uploaded SVG sandboxed, so a script in it cannot run"):
      withFolderServer { (base, _) =>
        val svg = """<svg xmlns="http://www.w3.org/2000/svg"><script>fetch('/api/project')</script></svg>"""
        httpPost(http, s"$base/api/pid?ext=svg", svg.getBytes("UTF-8"), "image/svg+xml").statusCode() shouldBe 204
        val resp = httpGetBytes(http, s"$base/api/pid")
        resp.statusCode() shouldBe 200
        val csp = resp.headers().firstValue("Content-Security-Policy").orElse("")
        csp should startWith("sandbox")
        csp should include("script-src 'none'")
        csp should include("frame-ancestors 'none'")
        resp.headers().firstValue("X-Content-Type-Options").orElse("") shouldBe "nosniff"
      }

    it("POST /api/pid replaces a previously uploaded image"):
      withFolderServer { (base, dir) =>
        httpPost(http, s"$base/api/pid?ext=png", Array[Byte](1, 2), "image/png")
        httpPost(http, s"$base/api/pid?ext=png", Array[Byte](3, 4, 5), "image/png")
        val getResp = httpGetBytes(http, s"$base/api/pid")
        getResp.body() shouldBe Array[Byte](3, 4, 5)
      }

    // SIGMA F_0182 — every other pid.* goes once the new image is in place, a pre-M34 one at the
    // folder root included; the handler used to delete only the first one found.
    it("POST /api/pid leaves only the new image, removing every other pid.*"):
      withFolderServer { (base, dir) =>
        httpPost(http, s"$base/api/pid?ext=png", Array[Byte](1, 2), "image/png").statusCode() shouldBe 204
        val legacy = dir.resolve("pid.jpg")
        Files.write(legacy, Array[Byte](9))
        httpPost(http, s"$base/api/pid?ext=svg", Array[Byte](3, 4), "image/svg+xml").statusCode() shouldBe 204
        ProjectFolder.pidImageFiles(dir) shouldBe List(ProjectFolder.pidTargetFile(dir, "svg"))
        Files.exists(legacy) shouldBe false
        httpGetBytes(http, s"$base/api/pid").body() shouldBe Array[Byte](3, 4)
      }

    // F_0049 — the upload made its temporary file with `createTempFile`, 0600 on POSIX, and moved it
    // into place so. A file system with no POSIX view (Windows) has nothing to compare.
    it("POST /api/pid gives the image the permissions of any new file, and leaves nothing beside it"):
      withFolderServer { (base, dir) =>
        httpPost(http, s"$base/api/pid?ext=png", Array[Byte](1, 2), "image/png").statusCode() shouldBe 204
        val image = ProjectFolder.pidTargetFile(dir, "png")
        val beside = Files.list(image.getParent)
        try beside.filter(_.getFileName.toString.matches(".*\\.(tmp|upload)")).count() shouldBe 0L finally beside.close()
        if Files.getFileStore(dir).supportsFileAttributeView(classOf[PosixFileAttributeView]) then
          val plain = Files.createFile(dir.resolve("plain.txt"))
          Files.getPosixFilePermissions(image) shouldBe Files.getPosixFilePermissions(plain)
      }

    it("POST /api/pid with unsupported extension returns 400"):
      withFolderServer { (base, _) =>
        val resp = httpPost(http, s"$base/api/pid?ext=bmp", Array[Byte](1), "image/bmp")
        resp.statusCode() shouldBe 400
      }
