package it.grypho.scala.sigma.hmi

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Unit tests for the pure string helpers of the shared [[HttpSupport]] plumbing.
  * The stream-bound helpers (`readBody`, `respondJson`) are covered end-to-end by
  * `ProjectApiSpec` / `SimApiSpec` / `HmiApiLifecycleSpec`.
  */
class HttpSupportSpec extends AnyFunSpec with Matchers:

  describe("HttpSupport.parseQuery"):

    it("parses and URL-decodes key/value pairs"):
      HttpSupport.parseQuery("platform=st&out=%2Ftmp%2Fx") shouldBe
        Map("platform" -> "st", "out" -> "/tmp/x")

    it("returns an empty map for a null or empty query"):
      HttpSupport.parseQuery(null) shouldBe empty
      HttpSupport.parseQuery("") shouldBe empty

    it("skips malformed segments that have no '='"):
      HttpSupport.parseQuery("a=1&broken&b=2") shouldBe Map("a" -> "1", "b" -> "2")

    // SIGMA F_0034: URLDecoder throws on a bad escape, which used to surface as a 500
    // from whichever handler parsed the query.
    it("drops a pair whose percent-escape is malformed instead of throwing"):
      HttpSupport.parseQuery("a=1&b=%zz&c=50%") shouldBe Map("a" -> "1")

    it("decodes both + and %20 as a space, as a browser form may send either"):
      HttpSupport.parseQuery("x=a+b&y=a%20b") shouldBe Map("x" -> "a b", "y" -> "a b")

  describe("HttpSupport.errorJson"):

    it("wraps a message in the standard error envelope"):
      HttpSupport.errorJson("boom") shouldBe """{"error":"boom"}"""

    it("escapes JSON-significant characters in the message"):
      HttpSupport.errorJson("bad \"quote\"") should include("""\"quote\"""")
