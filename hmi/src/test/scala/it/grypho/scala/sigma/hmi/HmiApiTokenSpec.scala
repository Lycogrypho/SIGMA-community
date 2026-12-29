package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}

/** SIGMA F_0117 — with `--token`, the browser's own HMI reaches its API. A browser cannot put a header
  * on an `EventSource`, and the bundle sends none on its fetches, so the token travels as a
  * cookie the shell sets when it is opened with `?token=`. */
class HmiApiTokenSpec extends AnyFunSpec with Matchers:

  private val Token = "s3cret &=;"

  // No redirects followed: the 303 and its Set-Cookie are what is under test.
  private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

  private def withServer[A](body: HmiServer => A): A =
    val hmi = new HmiServer(SigmaProject(cells = Vector.empty), None, port = 0, authToken = Some(Token))
    hmi.start()
    try body(hmi) finally hmi.stop()

  private def get(url: String, headers: (String, String)*): HttpResponse[String] =
    val b = HttpRequest.newBuilder(URI.create(url)).GET()
    headers.foreach((k, v) => b.header(k, v))
    http.send(b.build(), HttpResponse.BodyHandlers.ofString())

  private def base(hmi: HmiServer) = s"http://127.0.0.1:${hmi.boundPort}"

  /** The `name=value` pair of the response's cookie, as a browser would send it back. */
  private def cookiePair(r: HttpResponse[String]): String =
    r.headers().firstValue("Set-Cookie").orElse("").takeWhile(_ != ';')

  describe("the shell opened with ?token="):

    it("sets an HttpOnly, SameSite=Strict cookie named by port and redirects to /"):
      withServer { hmi =>
        val r = get(hmi.browserUrl)
        r.statusCode() shouldBe 303
        r.headers().firstValue("Location").orElse("") shouldBe "/"
        val cookie = r.headers().firstValue("Set-Cookie").orElse("")
        cookie should startWith(s"sigma_token_${hmi.boundPort}=")
        cookie should include("HttpOnly")
        cookie should include("SameSite=Strict")
        cookie should include("Path=/")
      }

    it("answers a wrong token with 401 and sets no cookie"):
      withServer { hmi =>
        val r = get(s"${base(hmi)}/?token=guess")
        r.statusCode() shouldBe 401
        r.headers().firstValue("Set-Cookie").isPresent shouldBe false
      }

    it("serves the shell as before without a token"):
      withServer { hmi =>
        get(s"${base(hmi)}/").statusCode() shouldBe 200
      }

  describe("the guarded API with a token configured"):

    it("admits the cookie the shell set"):
      withServer { hmi =>
        val pair = cookiePair(get(hmi.browserUrl))
        get(s"${base(hmi)}/api/project/hierarchy", "Cookie" -> s"other=1; $pair").statusCode() shouldBe 200
      }

    it("still admits the header, and refuses neither"):
      withServer { hmi =>
        get(s"${base(hmi)}/api/project/hierarchy", "X-Sigma-Token" -> Token).statusCode() shouldBe 200
        get(s"${base(hmi)}/api/project/hierarchy").statusCode() shouldBe 401
      }

    it("refuses a cookie of another port or with a wrong value"):
      withServer { hmi =>
        val value = cookiePair(get(hmi.browserUrl)).dropWhile(_ != '=').drop(1)
        get(s"${base(hmi)}/api/project/hierarchy", "Cookie" -> s"sigma_token_1=$value").statusCode() shouldBe 401
        get(s"${base(hmi)}/api/project/hierarchy",
            "Cookie" -> s"sigma_token_${hmi.boundPort}=guess").statusCode() shouldBe 401
      }

  describe("a bind beyond loopback (SIGMA F_0173)"):

    // Required there since F_0054.
    val root = java.nio.file.Files.createTempDirectory("sigma-token-root")

    it("is refused without a token, before anything binds"):
      val e = intercept[IllegalArgumentException](
        new HmiServer(SigmaProject(cells = Vector.empty), None, port = 0, host = "0.0.0.0", root = Some(root)))
      e.getMessage should include("authToken")

    it("is accepted with one"):
      noException should be thrownBy
        new HmiServer(SigmaProject(cells = Vector.empty), None, port = 0, host = "0.0.0.0",
                      authToken = Some(Token), root = Some(root))

  describe("HmiServer.browserUrl"):

    it("is the plain URL when no token is set"):
      val hmi = new HmiServer(SigmaProject(cells = Vector.empty), None, port = 0)
      hmi.browserUrl shouldBe hmi.url
