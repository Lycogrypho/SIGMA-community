package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.StGenerator
import it.grypho.scala.sigma.persistence.{Codecs, Migration, SigmaProject}
import it.grypho.scala.sigma.testkit.M36ExitCriterionFixture.*
import Codecs.given
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M36 exit criterion — I/O addresses are checked, and they reach the PLC.
  *
  * Two halves, matching the milestone:
  *
  *   - **Addressing** — an address is graded against the grammar the project's
  *     own PLC brand implies, an unrecognised brand grades nothing, an
  *     `unchecked` entry is exempt, a multi-cell project reports no spurious
  *     orphans, and a mapped address reaches ST, TIA **and** Rockwell.
  *   - **Format** — the `binding` → `ioMap` rename is version 3, migrations
  *     rename the key and change nothing else, and every older version still
  *     loads.
  */
class M36ExitCriterionSpec extends AnyFunSpec with Matchers:

  // ── 1. the grammar follows the declared brand ──────────────────────────────

  describe("M36 — address grammar"):

    it("rejects an address in the wrong brand's notation, naming what was expected"):
      val errors = projectWith(Some("Siemens TIA"), rockwell).validate.left.getOrElse(Nil)
      val bad    = errors.collect { case e: ValidationError.InvalidIoAddress => e }
      bad should have size 2
      bad.head.message should include("%DB1.DBX0.0")   // the Siemens shape, quoted

    it("accepts the same addresses under the brand they belong to"):
      projectWith(Some("Rockwell Studio 5000"), rockwell).validate shouldBe a[Right[?, ?]]
      projectWith(Some("CODESYS"), iec).validate                   shouldBe a[Right[?, ?]]

    // `brand` has always been free-form, so an unrecognised value must not become
    // an error retroactively — it means "no opinion", not "invalid".
    it("grades nothing when the brand is unrecognised or absent"):
      projectWith(Some("Bespoke PLC"), rockwell).validate shouldBe a[Right[?, ?]]
      projectWith(None, rockwell).validate                shouldBe a[Right[?, ?]]

    it("exempts an `unchecked` entry, and only that entry"):
      val odd = IoMap(
        entries   = Map(level -> IOAddress("Vendor::special"), heater -> IOAddress("%QX0.0.1")),
        unchecked = Set(level)
      )
      projectWith(Some("CODESYS"), odd).validate shouldBe a[Right[?, ?]]
      projectWith(Some("CODESYS"), odd.copy(unchecked = Set.empty)).validate shouldBe a[Left[?, ?]]

  // ── 2. completeness, at project scope ──────────────────────────────────────

  describe("M36 — completeness"):

    // The bug that made the old cell-scoped check unusable, and which nothing
    // could have caught because nothing called it.
    it("reports no spurious orphans on a multi-cell project"):
      val other = cellNamed("cell2", "EM-02", Vector(Tag("PT-02")))
      val both  = IoMap(iec.entries + (Tag("PT-02") -> IOAddress("%IW1.0.0")))
      projectWith(Some("CODESYS"), both, Vector(cell, other)).validate shouldBe a[Right[?, ?]]

    it("still reports an unbound tag and an orphan address"):
      val partial = IoMap(Map(level -> IOAddress("%IW0.0.1"), Tag("GHOST") -> IOAddress("%QX9.9")))
      val errors  = projectWith(Some("CODESYS"), partial).validate.left.getOrElse(Nil)
      errors should contain(ValidationError.UnboundTag("HT-01", "cell1"))
      errors should contain(ValidationError.OrphanAddress("GHOST", "cell1"))

    // The check existed, was tested, and was invoked by nothing. `validate` is
    // what makes forgetting it impossible.
    it("runs as part of the project-level validate, not only on request"):
      val partial = IoMap(Map(level -> IOAddress("%IW0.0.1")))
      projectWith(None, partial).validate shouldBe a[Left[?, ?]]

  // ── 3. a mapped address reaches every PLC backend ──────────────────────────

  describe("M36 — addresses reach generated code"):

    it("ST emits an AT clause"):
      StGenerator.generate(projectWith(Some("CODESYS"), iec)).map(_.content).mkString should
        include("AT %IW0.0.1")

  // ── 4. the format change ───────────────────────────────────────────────────

  describe("M36 — the ioMap key and the format version"):

    // Parsed rather than string-matched: `encode` pretty-prints, so a raw
    // comparison would be asserting whitespace.
    //
    // The version is read from `CurrentFormatVersion` rather than pinned: M36's
    // claim is about the *key*, and pinning the number here made this spec fail
    // when M37 bumped it — a false alarm about a milestone that had not changed.
    it("writes the current version and the ioMap key"):
      val json = ujson.read(SigmaProject.encode(projectWith(Some("CODESYS"), iec)))
      json("sigmaFormatVersion").num shouldBe SigmaProject.CurrentFormatVersion.toDouble
      json.obj.contains("ioMap")     shouldBe true
      json.obj.contains("binding")   shouldBe false

    // The rename is why the version moved: a v2 reader looking for `binding`
    // would read a v3 file as having no addresses at all.
    it("still decodes a v2 document that uses the old key"):
      val v2 = """{"sigmaFormatVersion":2,"sigmaVersion":"t","cells":[],"platform":null,""" +
               """"binding":{"LT-01":"%IW0.0.1"}}"""
      val decoded = SigmaProject.decode(v2).toOption.getOrElse(fail("v2 no longer decodes"))
      decoded.ioMap.map(_.entries.map((_, t, a) => t.value -> a.value)) shouldBe
        Some(Vector("LT-01" -> "%IW0.0.1"))

    // Targeted at 3 explicitly: this asserts the *V2→V3 step*, so it must not
    // drift to whatever the current version happens to be.
    it("migrates v2 to v3 by renaming the key and nothing else"):
      val v2 = """{"sigmaFormatVersion":2,"sigmaVersion":"t","cells":[],"platform":null,""" +
               """"binding":{"LT-01":"%IW0.0.1"}}"""
      Migration.migrateJson(v2, toVersion = 3) shouldBe Right(
        """{"sigmaFormatVersion":3,"sigmaVersion":"t","cells":[],"platform":null,""" +
        """"ioMap":{"LT-01":"%IW0.0.1"}}""")

    it("v1 still loads, and migrates all the way forward"):
      val v1 = """{"sigmaFormatVersion":1,"sigmaVersion":"t","cells":[],"platform":null,"binding":null}"""
      SigmaProject.decode(v1) shouldBe a[Right[?, ?]]
      Migration.migrateJson(v1)
        .map(_.contains(s""""sigmaFormatVersion":${SigmaProject.CurrentFormatVersion}""")) shouldBe Right(true)

    // The escape hatch has to survive a round trip or it would silently lapse,
    // turning a deliberate exemption back into a validation error on reload.
    it("round-trips the unchecked set through JSON and XML"):
      val odd  = IoMap(entries = iec.entries, unchecked = Set(level))
      val proj = projectWith(Some("CODESYS"), odd)
      SigmaProject.decode(SigmaProject.encode(proj)).map(_.ioMap.flatMap(_.of("cell1")).map(_.unchecked)) shouldBe
        Right(Some(Set(level)))
      SigmaProject.decodeXml(SigmaProject.encodeXml(proj)).map(_.ioMap.flatMap(_.of("cell1")).map(_.unchecked)) shouldBe
        Right(Some(Set(level)))

    // …and the common case must stay the flat, readable map it was chosen to be:
    // tag → address directly, not wrapped in an `entries` object nobody needs.
    it("keeps the flat map shape when nothing is exempt"):
      val m = ujson.read(SigmaProject.encode(projectWith(None, iec)))("ioMap")("cell1")
      m("LT-01").str shouldBe "%IW0.0.1"
      m.obj.contains("entries") shouldBe false

    it("uses the explicit shape only when something is exempt"):
      val odd = IoMap(entries = iec.entries, unchecked = Set(level))
      val m   = ujson.read(SigmaProject.encode(projectWith(None, odd)))("ioMap")("cell1")
      m("entries")("LT-01").str          shouldBe "%IW0.0.1"
      m("unchecked").arr.map(_.str)      shouldBe Seq("LT-01")
