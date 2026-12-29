package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.hmi.HmiServer
import it.grypho.scala.sigma.testkit.{Links, ProjectApiFixture}
import org.scalatest.funspec.AnyFunSpec

import java.net.URLEncoder
import java.net.http.HttpClient
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/** F_0031 — generate followed a linked folder out of the destination it was given. */
class LinkedOutputSpec extends AnyFunSpec:

  describe("POST /api/project/generate"):

    it("returns 422 and writes nothing when a linked folder leads out of the output folder"):
      val root  = Files.createTempDirectory("sigma-gen-link")
      val out   = Files.createDirectories(root.resolve("out"))
      val other = Files.createDirectories(root.resolve("other"))
      Links.folder(out.resolve("st"), other)
      val server = new HmiServer(TestProjectFixture.project, None, port = 0)
      server.start()
      try
        val (status, body) = ProjectApiFixture.send(HttpClient.newHttpClient(), server.boundPort)(
          "POST", s"/api/project/generate?platform=st&out=${URLEncoder.encode(out.toString, StandardCharsets.UTF_8)}", "")
        assert(status == 422, body)
        assert(ujson.read(body)("error").str.contains("outside"), body)
        val written = Files.list(other)
        try assert(written.count() == 0) finally written.close()
      finally server.stop()
