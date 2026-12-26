package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class SigmaProjectSpec extends AnyFunSpec with Matchers:

  describe("SigmaProject versioning"):

    // 8 since M42.10 — a project now declares its unit modes. Additive, unlike
    // the 6 → 7 step, which moved the phase slots under a key.
    it("CurrentFormatVersion is 27 (a CM_AC's hypothesis, SIGMA F_0158)"):
      SigmaProject.CurrentFormatVersion shouldBe 27

    // The point of the bump is that the *old* version keeps loading: the change
    // is additive, so a v1 document is already a valid v2 document.
    it("isVersionSupported still accepts version 1"):
      SigmaProject.isVersionSupported(1) shouldBe true

    it("isVersionSupported accepts versions 2 and 3"):
      SigmaProject.isVersionSupported(2) shouldBe true
      SigmaProject.isVersionSupported(3) shouldBe true

    it("isVersionSupported rejects version 0 (invalid)"):
      SigmaProject.isVersionSupported(0) shouldBe false

    it("isVersionSupported rejects future versions"):
      SigmaProject.isVersionSupported(SigmaProject.CurrentFormatVersion + 1) shouldBe false
      SigmaProject.isVersionSupported(99) shouldBe false

    it("versionError message contains the found version and the current format version"):
      val msg = SigmaProject.versionError(7)
      msg should include("7")
      msg should include(SigmaProject.CurrentFormatVersion.toString)

    it("BuildVersion is a non-empty string"):
      SigmaProject.BuildVersion should not be empty

  describe("uPickle library availability"):

    it("upickle.default is importable and can encode/decode a primitive"):
      import upickle.default.*
      val json  = write(42)
      val back  = read[Int](json)
      json shouldBe "42"
      back shouldBe 42

    it("upickle can round-trip a simple case class"):
      import upickle.default.*

      case class Probe(name: String, value: Int) derives ReadWriter

      val p    = Probe("sigma", 1)
      val json = write(p)
      val back = read[Probe](json)
      back shouldBe p
      json should include("sigma")
      json should include("1")
