package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.persistence.ProjectFolder
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayInputStream
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/** SIGMA F_0092: a request body over its cap is answered 413 naming the cap, before the HMI reads
  * it whole, and the server keeps serving. */
class RequestBodyLimitSpec extends AnyFunSpec with Matchers:

  private val http = HttpClient.newHttpClient()

  private def withFolderServer(body: String => Unit): Unit =
    val dir = Files.createTempDirectory("sigma-body-limit")
    try
      ProjectFolder.createNew(dir)
      val Right((proj, _)) = ProjectFolder.open(dir): @unchecked
      val server = new HmiServer(proj, Some(ProjectFolder.projectFile(dir)), Some(dir), port = 0)
      server.start()
      try body("http://127.0.0.1:" + server.boundPort)
      finally server.stop()
    finally
      Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists(_))

  private def send(req: HttpRequest.Builder): HttpResponse[String] =
    http.send(req.build(), HttpResponse.BodyHandlers.ofString())

  private def post(url: String, bytes: Array[Byte]) =
    send(HttpRequest.newBuilder(URI.create(url)).POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
      .header("Content-Type", "image/png"))

  /** No Content-Length: the publisher's length is unknown, so the client sends it chunked. */
  private def putChunked(url: String, bytes: Array[Byte]) =
    send(HttpRequest.newBuilder(URI.create(url))
      .PUT(HttpRequest.BodyPublishers.ofInputStream(() => new ByteArrayInputStream(bytes)))
      .header("Content-Type", "application/json"))

  /** The status and body of a request that declares `length` bytes and sends none, then half-closes.
    *
    * Over a raw socket, because `HttpClient` sends the whole body it declares, and a server that
    * refuses a body unread closes on it: under load the reset beat the 413 to the client, which saw
    * "header parser received no bytes". A declared length is refused before any byte is read,
    * so no byte needs sending, and the half-close lets the server finish without waiting. */
  private def declareOnly(base: String, method: String, path: String, contentType: String, length: Long): (Int, String) =
    val uri = URI.create(base)
    val s   = new java.net.Socket(uri.getHost, uri.getPort)
    try
      s.setSoTimeout(10000)
      val head = s"$method $path HTTP/1.1\r\nHost: ${uri.getHost}:${uri.getPort}\r\n" +
        s"Content-Type: $contentType\r\nContent-Length: $length\r\nConnection: close\r\n\r\n"
      s.getOutputStream.write(head.getBytes(StandardCharsets.US_ASCII))
      s.getOutputStream.flush()
      s.shutdownOutput()
      val text = new String(s.getInputStream.readAllBytes(), StandardCharsets.UTF_8)
      (text.takeWhile(_ != '\r').split(' ')(1).toInt, text.drop(text.indexOf("\r\n\r\n") + 4))
    finally s.close()

  private def stillServing(base: String) =
    send(HttpRequest.newBuilder(URI.create(base + "/api/layout")).GET()).statusCode() shouldBe 200

  private def spaces(n: Int): Array[Byte] = Array.fill[Byte](n)(32)

  it("refuses a text body one byte over its cap, declared, with 413 naming the cap"):
    withFolderServer { base =>
      val (status, body) = declareOnly(base, "PUT", "/api/layout", "application/json", HttpSupport.MaxTextBody + 1L)
      status shouldBe 413
      body should include(HttpSupport.MaxTextBody.toString)
      stillServing(base)
    }

  it("refuses a text body over its cap that declares no length, having read at most the cap"):
    withFolderServer { base =>
      putChunked(base + "/api/layout", spaces(HttpSupport.MaxTextBody + 1)).statusCode() shouldBe 413
      stillServing(base)
    }

  it("refuses a binary upload one byte over its cap with 413"):
    withFolderServer { base =>
      val (status, body) = declareOnly(base, "POST", "/api/pid?ext=png", "image/png", HttpSupport.MaxBinaryBody + 1L)
      status shouldBe 413
      body should include(HttpSupport.MaxBinaryBody.toString)
      stillServing(base)
    }

  // SIGMA F_0182 — the handler deleted the current image before reading the body, so a refused upload
  // left the project with none.
  it("keeps the current image when a binary upload is refused"):
    withFolderServer { base =>
      post(base + "/api/pid?ext=png", Array[Byte](1, 2, 3)).statusCode() shouldBe 204
      declareOnly(base, "POST", "/api/pid?ext=svg", "image/svg+xml", HttpSupport.MaxBinaryBody + 1L)._1 shouldBe 413
      val get = http.send(HttpRequest.newBuilder(URI.create(base + "/api/pid")).GET().build(),
        HttpResponse.BodyHandlers.ofByteArray())
      get.statusCode() shouldBe 200
      get.body() shouldBe Array[Byte](1, 2, 3)
    }

  it("accepts a binary upload at exactly its cap"):
    withFolderServer { base =>
      post(base + "/api/pid?ext=png", new Array[Byte](HttpSupport.MaxBinaryBody)).statusCode() shouldBe 204
    }
