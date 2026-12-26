package it.grypho.scala.sigma.examples

import java.nio.file.{Files, Path}

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.dsl.*
import it.grypho.scala.sigma.persistence.{DecodeError, SigmaProject}

class RoundTripSpec extends AnyFunSpec with Matchers:

  // ── Fixture ────────────────────────────────────────────────────────────────

  private val tank    = ReferenceProjectExtended.tank
  private val project = SigmaProject(cells = Vector(tank))

  // ── Memory round-trip ──────────────────────────────────────────────────────

  describe("SigmaProject round-trip — in memory"):

    it("encode then decode produces an equal SigmaProject"):
      val json   = SigmaProject.encode(project)
      val result = SigmaProject.decode(json)
      result shouldBe Right(project)

    it("decoded project contains the same number of cells"):
      val Right(decoded) = SigmaProject.decode(SigmaProject.encode(project)): @unchecked
      decoded.cells.size shouldBe 1

    it("decoded cell has the same name and role as the original"):
      val Right(decoded) = SigmaProject.decode(SigmaProject.encode(project)): @unchecked
      val cell = decoded.cells.head
      cell.name shouldBe tank.name
      cell.role shouldBe tank.role

    it("decoded cell contains the same equipment modules"):
      val Right(decoded) = SigmaProject.decode(SigmaProject.encode(project)): @unchecked
      decoded.cells.head.units.head.equipmentModules.map(_.id) shouldBe
        tank.units.head.equipmentModules.map(_.id)

    it("decoded cell passes Validate.processCell"):
      val Right(decoded) = SigmaProject.decode(SigmaProject.encode(project)): @unchecked
      Validate.processCell(decoded.cells.head) shouldBe Right(decoded.cells.head)

    it("sigmaFormatVersion is preserved after round-trip"):
      val Right(decoded) = SigmaProject.decode(SigmaProject.encode(project)): @unchecked
      decoded.sigmaFormatVersion shouldBe SigmaProject.CurrentFormatVersion

    it("sigmaVersion is preserved after round-trip"):
      val Right(decoded) = SigmaProject.decode(SigmaProject.encode(project)): @unchecked
      decoded.sigmaVersion shouldBe SigmaProject.BuildVersion

  // ── File round-trip ────────────────────────────────────────────────────────

  describe("SigmaProject round-trip — via temp file"):

    it("write to file then read back produces the original project"):
      val tmp = Files.createTempFile("sigma-round-trip", ".json")
      try
        Files.writeString(tmp, SigmaProject.encode(project))
        val json   = Files.readString(tmp)
        val result = SigmaProject.decode(json)
        result shouldBe Right(project)
      finally
        Files.deleteIfExists(tmp)

    it("pretty-printed JSON (indent=2) also round-trips correctly"):
      val tmp = Files.createTempFile("sigma-round-trip-pretty", ".json")
      try
        Files.writeString(tmp, SigmaProject.encode(project, indent = 2))
        val result = SigmaProject.decode(Files.readString(tmp))
        result shouldBe Right(project)
      finally
        Files.deleteIfExists(tmp)

  // ── Version-mismatch rejection ─────────────────────────────────────────────
  // Use ujson object mutation to inject an arbitrary sigmaFormatVersion rather
  // than string-replacing the encoded JSON (string matching is fragile when the
  // serialisation format changes).

  private def withVersion(fv: Int): String =
    val raw = ujson.read(SigmaProject.encode(project))
    raw("sigmaFormatVersion") = ujson.Num(fv.toDouble)
    ujson.write(raw)

  describe("SigmaProject round-trip — version-mismatch rejection"):

    it("a document with a future sigmaFormatVersion is rejected"):
      SigmaProject.decode(withVersion(99)) shouldBe Left(DecodeError.UnsupportedVersion(99))

    // Derived rather than pinned: a literal here meant "one past current" only
    // until the next bump made it current, and then this failed for a milestone
    // it does not test.
    it("the rejection error message names the found version"):
      val future    = SigmaProject.CurrentFormatVersion + 1
      val Left(err) = SigmaProject.decode(withVersion(future)): @unchecked
      err.message should include(future.toString)

    it("a document with sigmaFormatVersion = 0 is rejected"):
      SigmaProject.decode(withVersion(0)) shouldBe Left(DecodeError.UnsupportedVersion(0))
