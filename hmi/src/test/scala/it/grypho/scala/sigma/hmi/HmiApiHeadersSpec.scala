package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}

/** SIGMA F_0116 — no page of another origin can frame the HMI, and the shell runs only its own
  * scripts. Pinned on a running server, across the open shell, the bundle and the guarded
  * API, so a context mounted later without the filter shows here. */
class HmiApiHeadersSpec extends AnyFunSpec with Matchers:

  private val http = HttpClient.newHttpClient()

  private def get(base: String, path: String): HttpResponse[String] =
    http.send(HttpRequest.newBuilder(URI.create(s"$base$path")).GET().build(), HttpResponse.BodyHandlers.ofString())

  private def withServer[A](body: String => A): A =
    val hmi = new HmiServer(SigmaProject(cells = Vector.empty), None, port = 0)
    hmi.start()
    try body(s"http://127.0.0.1:${hmi.boundPort}") finally hmi.stop()

  private def header(r: HttpResponse[String], name: String): String =
    r.headers().firstValue(name).orElse("")

  describe("every response of the HMI"):

    it("refuses to be framed, on the shell, the bundle, the logo and the API"):
      withServer { base =>
        Seq("/", "/sigma-ui/main.js", "/logo.svg", "/api/write", "/api/project/hierarchy", "/sigma-ui/missing.js")
          .foreach { path =>
            val r = get(base, path)
            withClue(s"$path (${r.statusCode()}): "):
              header(r, "X-Frame-Options") shouldBe "DENY"
              header(r, "Content-Security-Policy") should include("frame-ancestors 'none'")
              header(r, "X-Content-Type-Options") shouldBe "nosniff"
          }
      }

    it("lets the shell run only same-origin scripts and embed no plugin"):
      withServer { base =>
        val csp = header(get(base, "/"), "Content-Security-Policy")
        csp should include("default-src 'self'")
        csp should include("object-src 'none'")
        csp should include("base-uri 'none'")
        csp should not include "script-src"
        csp should not include "unsafe-eval"
      }

    it("answers a refused cross-site request with the headers too"):
      withServer { base =>
        val r = http.send(
          HttpRequest.newBuilder(URI.create(s"$base/api/write"))
            .header("Origin", "https://evil.example")
            .POST(HttpRequest.BodyPublishers.noBody()).build(),
          HttpResponse.BodyHandlers.ofString())
        r.statusCode() shouldBe 403
        header(r, "X-Frame-Options") shouldBe "DENY"
      }
