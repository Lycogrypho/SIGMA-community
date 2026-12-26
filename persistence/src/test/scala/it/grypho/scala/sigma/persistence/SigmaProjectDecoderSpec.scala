package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*

class SigmaProjectDecoderSpec extends AnyFunSpec with Matchers:

  // ── Helpers ───────────────────────────────────────────────────────────────

  private val emptyProject = SigmaProject(cells = Vector.empty)
  private val validJson    = SigmaProject.encode(emptyProject)

  private def jsonWith(fv: Int): String =
    s"""{"sigmaFormatVersion":$fv,"sigmaVersion":"test","cells":[],"binding":null}"""

  // ── Happy path ─────────────────────────────────────────────────────────────

  describe("SigmaProject.decode — happy path"):

    it("decodes a JSON produced by encode to an equal project"):
      SigmaProject.decode(validJson) shouldBe Right(emptyProject)

    it("decode . encode is identity for a project with cells"):
      val proj = SigmaProject(
        cells   = Vector(
          ProcessCell(
            name  = "cell-01",
            role  = "test",
            units = Vector.empty
          )
        )
      )
      SigmaProject.decode(SigmaProject.encode(proj)) shouldBe Right(proj)

    it("decodes ioMap = null as None"):
      val result = SigmaProject.decode(validJson)
      result.map(_.ioMap) shouldBe Right(None)

    it("decodes a Some(IoMaps) correctly"):
      val proj   = emptyProject.copy(ioMap = Some(IoMaps.from("PLC1" -> IoMap(Map(
        Tag("TT-01") -> IOAddress("%IW0.0.1")
      )))))
      val result = SigmaProject.decode(SigmaProject.encode(proj))
      result shouldBe Right(proj)

    // Preserved, not normalised: reading a v1 document must not silently relabel
    // it as v2 — that is Migration's job and it is asked for explicitly. Uses an
    // explicit v1 document rather than `validJson`, which `encode` now stamps 2.
    it("decode preserves the document's own sigmaFormatVersion"):
      SigmaProject.decode(jsonWith(1)).map(_.sigmaFormatVersion) shouldBe Right(1)
      SigmaProject.decode(jsonWith(2)).map(_.sigmaFormatVersion) shouldBe Right(2)

  // ── Version gating ─────────────────────────────────────────────────────────

  describe("SigmaProject.decode — version gating"):

    it("accepts format version 1 (still readable since M35.2)"):
      SigmaProject.decode(jsonWith(1)) shouldBe a[Right[?, ?]]

    it("accepts format version 2 (still readable since M36.1)"):
      SigmaProject.decode(jsonWith(2)) shouldBe a[Right[?, ?]]

    it("accepts format version 3 (still readable since M37.1)"):
      SigmaProject.decode(jsonWith(3)) shouldBe a[Right[?, ?]]

    it("accepts format version 4 (still readable since M38.6)"):
      SigmaProject.decode(jsonWith(4)) shouldBe a[Right[?, ?]]

    it("accepts format version 5 (still readable since M40.1)"):
      SigmaProject.decode(jsonWith(5)) shouldBe a[Right[?, ?]]

    it("accepts the current format version, whatever it is"):
      SigmaProject.decode(jsonWith(SigmaProject.CurrentFormatVersion)) shouldBe a[Right[?, ?]]

    it("rejects the version after the current one"):
      val future = SigmaProject.CurrentFormatVersion + 1
      SigmaProject.decode(jsonWith(future)) shouldBe Left(DecodeError.UnsupportedVersion(future))

    it("rejects format version 99 (far future)"):
      SigmaProject.decode(jsonWith(99)) shouldBe Left(DecodeError.UnsupportedVersion(99))

    it("rejects format version 0 (invalid)"):
      SigmaProject.decode(jsonWith(0)) shouldBe Left(DecodeError.UnsupportedVersion(0))

    it("rejects format version -1 (negative)"):
      SigmaProject.decode(jsonWith(-1)) shouldBe Left(DecodeError.UnsupportedVersion(-1))

    it("UnsupportedVersion.message includes the found version"):
      val Left(err) = SigmaProject.decode(jsonWith(99)): @unchecked
      err.message should include("99")

    it("UnsupportedVersion.message includes the supported version"):
      val Left(err) = SigmaProject.decode(jsonWith(99)): @unchecked
      err.message should include(SigmaProject.CurrentFormatVersion.toString)

  // ── Parse errors ──────────────────────────────────────────────────────────

  describe("SigmaProject.decode — parse errors"):

    it("returns ParseError for completely invalid JSON"):
      SigmaProject.decode("not json at all") shouldBe a[Left[?, ?]]
      SigmaProject.decode("not json at all").left.map(_ shouldBe a[DecodeError.ParseError])

    it("returns ParseError for an empty string"):
      SigmaProject.decode("") shouldBe a[Left[?, ?]]

    it("returns ParseError when cells is a string instead of an array"):
      val bad = """{"sigmaFormatVersion":1,"sigmaVersion":"test","cells":"wrong","binding":null}"""
      SigmaProject.decode(bad) shouldBe a[Left[?, ?]]

    it("returns ParseError when sigmaFormatVersion is a string instead of a number"):
      val bad = """{"sigmaFormatVersion":"one","sigmaVersion":"test","cells":[],"binding":null}"""
      SigmaProject.decode(bad) shouldBe a[Left[?, ?]]

    it("returns ParseError when required field cells is absent"):
      val bad = """{"sigmaFormatVersion":1,"sigmaVersion":"test","binding":null}"""
      SigmaProject.decode(bad) shouldBe a[Left[?, ?]]

    it("ParseError.message is non-empty"):
      val Left(err) = SigmaProject.decode("{"): @unchecked
      err.message should not be empty

  // ── encode ─────────────────────────────────────────────────────────────────

  describe("SigmaProject.encode"):

    it("produces valid JSON that round-trips through decode"):
      val json   = SigmaProject.encode(emptyProject)
      val result = SigmaProject.decode(json)
      result shouldBe Right(emptyProject)

    it("indent = 2 produces multi-line output"):
      val pretty = SigmaProject.encode(emptyProject, indent = 2)
      pretty should include("\n")
