package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class DxfReaderSpec extends AnyFunSpec with Matchers:

  // ── Minimal DXF fixture ───────────────────────────────────────────────────
  // Contains: HEADER section (ignored), ENTITIES section with one INSERT
  // (with two ATTRIBs + SEQEND), one TEXT, one LINE (ignored), one bare INSERT.
  private val sampleDxf: String =
    """|  0
       |SECTION
       |  2
       |HEADER
       |  9
       |$ACADVER
       |  1
       |AC1015
       |  0
       |ENDSEC
       |  0
       |SECTION
       |  2
       |ENTITIES
       |  0
       |INSERT
       |  8
       |0
       |  2
       |GATE_VALVE
       | 10
       |100.0
       | 20
       |200.0
       | 66
       |1
       |  0
       |ATTRIB
       |  8
       |0
       |  2
       |TAG
       |  1
       |XV-01
       | 10
       |100.0
       | 20
       |195.0
       |  0
       |ATTRIB
       |  8
       |0
       |  2
       |DESC
       |  1
       |Inlet valve
       | 10
       |100.0
       | 20
       |190.0
       |  0
       |SEQEND
       |  0
       |TEXT
       |  8
       |0
       |  1
       |Pipe label
       | 10
       |150.0
       | 20
       |210.0
       |  0
       |LINE
       |  8
       |0
       | 10
       |0.0
       | 20
       |0.0
       | 11
       |100.0
       | 21
       |0.0
       |  0
       |INSERT
       |  8
       |0
       |  2
       |TEMP_SENSOR
       | 10
       |300.0
       | 20
       |200.0
       |  0
       |ENDSEC
       |  0
       |EOF""".stripMargin

  private lazy val entities: Vector[DxfEntity] = DxfReader.read(sampleDxf)

  // ── Group-code / value pairs ──────────────────────────────────────────────

  describe("toPairs"):

    it("produces a pair for each group-code / value line"):
      val pairs = DxfReader.toPairs("  0\nSECTION\n  2\nENTITIES\n")
      pairs should contain((0, "SECTION"))
      pairs should contain((2, "ENTITIES"))

    it("handles CRLF line endings"):
      val pairs = DxfReader.toPairs("  0\r\nINSERT\r\n  2\r\nVALVE\r\n")
      pairs should contain((0, "INSERT"))
      pairs should contain((2, "VALVE"))

    // SIGMA F_0144 — DXF writes an empty value as an empty line; dropping it swapped codes and
    // values from there on.
    it("reads a blank value line as an empty value, keeping the pairs aligned"):
      DxfReader.toPairs("  0\nATTRIB\n  1\n\n  2\nTAG\n") shouldBe
        Vector((0, "ATTRIB"), (1, ""), (2, "TAG"))

    it("keeps a value's own spaces, and trims only the group code"):
      DxfReader.toPairs(" 1 \n  Indented label \r\n  0\nTEXT \n") shouldBe
        Vector((1, "  Indented label "), (0, "TEXT"))

    it("reads every INSERT after an ATTRIB with an empty value"):
      val dxf = Vector(
        "  0", "SECTION", "  2", "ENTITIES",
        "  0", "INSERT", "  2", "TITLE", " 66", "1",
        "  0", "ATTRIB", "  2", "REV", "  1", "", " 10", "0.0",
        "  0", "SEQEND",
        "  0", "INSERT", "  2", "GATE_VALVE", " 10", "10.0",
        "  0", "INSERT", "  2", "TEMP_SENSOR", " 10", "20.0",
        "  0", "ENDSEC", "  0", "EOF").mkString("\n")
      val read = DxfReader.read(dxf)
      read.map(_.entityType) shouldBe Vector("INSERT", "ATTRIB", "SEQEND", "INSERT", "INSERT")
      read(1).group(1) shouldBe Some("")
      read.filter(_.entityType == "INSERT").flatMap(_.group(2)) shouldBe Vector("TITLE", "GATE_VALVE", "TEMP_SENSOR")

    it("returns empty vector for empty content"):
      DxfReader.toPairs("") shouldBe empty

  // ── ENTITIES section isolation ────────────────────────────────────────────

  describe("ENTITIES section"):

    it("returns empty when there is no ENTITIES section"):
      DxfReader.read("  0\nSECTION\n  2\nHEADER\n  0\nENDSEC\n  0\nEOF\n") shouldBe empty

    it("returns empty for completely empty content"):
      DxfReader.read("") shouldBe empty

    it("does not include entities from the HEADER section"):
      val result = DxfReader.read(sampleDxf)
      result.map(_.entityType) should not contain "SECTION"
      result.map(_.entityType) should not contain "HEADER"

  // ── Entity count and ordering ─────────────────────────────────────────────

  describe("entity collection"):

    it("produces 6 entities (INSERT, ATTRIB, ATTRIB, SEQEND, TEXT, INSERT; LINE skipped)"):
      // INSERT + ATTRIB + ATTRIB + SEQEND + TEXT + INSERT = 6 (LINE excluded)
      entities.size shouldBe 6

    it("preserves entity order"):
      entities.map(_.entityType) shouldBe
        Vector("INSERT", "ATTRIB", "ATTRIB", "SEQEND", "TEXT", "INSERT")

    it("skips LINE and other non-P&ID entity types"):
      entities.map(_.entityType) should not contain "LINE"

  // ── INSERT entity ─────────────────────────────────────────────────────────

  describe("INSERT entity"):

    it("first entity is INSERT"):
      entities.head.entityType shouldBe "INSERT"

    it("block name is in group 2"):
      entities.head.group(2) shouldBe Some("GATE_VALVE")

    it("x coordinate is parsed from group 10"):
      entities.head.x shouldBe 100.0

    it("y coordinate is parsed from group 20"):
      entities.head.y shouldBe 200.0

    it("attributes-follow flag is in group 66"):
      entities.head.group(66) shouldBe Some("1")

    it("only first occurrence of each group code is kept"):
      // group 8 (layer) appears once — value "0"
      entities.head.group(8) shouldBe Some("0")

  // ── ATTRIB entities ───────────────────────────────────────────────────────

  describe("ATTRIB entities"):

    it("second entity is ATTRIB"):
      entities(1).entityType shouldBe "ATTRIB"

    it("ATTRIB tag name is in group 2"):
      entities(1).group(2) shouldBe Some("TAG")

    it("ATTRIB value is in group 1"):
      entities(1).group(1) shouldBe Some("XV-01")

    it("second ATTRIB carries description"):
      entities(2).group(1) shouldBe Some("Inlet valve")
      entities(2).group(2) shouldBe Some("DESC")

  // ── SEQEND entity ─────────────────────────────────────────────────────────

  describe("SEQEND entity"):

    it("fourth entity is SEQEND"):
      entities(3).entityType shouldBe "SEQEND"

    it("SEQEND has no meaningful groups"):
      entities(3).groups.filterNot(_._1 == 8) shouldBe empty

  // ── TEXT entity ───────────────────────────────────────────────────────────

  describe("TEXT entity"):

    it("fifth entity is TEXT"):
      entities(4).entityType shouldBe "TEXT"

    it("TEXT content is in group 1"):
      entities(4).group(1) shouldBe Some("Pipe label")

    it("TEXT has x/y coordinates"):
      entities(4).x shouldBe 150.0
      entities(4).y shouldBe 210.0

  // ── Second INSERT (no ATTRIBs) ────────────────────────────────────────────

  describe("INSERT without attributes"):

    it("last entity is second INSERT"):
      entities.last.entityType shouldBe "INSERT"

    it("second INSERT block name is TEMP_SENSOR"):
      entities.last.group(2) shouldBe Some("TEMP_SENSOR")

    it("second INSERT has no group 66"):
      entities.last.group(66) shouldBe None
