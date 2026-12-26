package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{CM_CV, CM_M2S, CM_MFD, CM_V2S, CmType, PrimitiveCM, Validate as CoreValidate}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Unit tests for [[PidImporter]] and [[PidSymbolMap]]. */
class PidImporterSpec extends AnyFunSpec with Matchers:

  // ── Minimal P&ID DXF: 4 symbols with ATTRIBs ─────────────────────────────
  // Gate valve (CM_V2S), control valve (CM_CV), centrifugal pump (CM_M2S),
  // level transmitter (PrimitiveCM AI) — all with TAG / DESC attribs.
  private val fourSymbolDxf: String =
    """|  0
       |SECTION
       |  2
       |ENTITIES
       |  0
       |INSERT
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
       |  2
       |TAG
       |  1
       |XV-01
       |  0
       |ATTRIB
       |  2
       |DESC
       |  1
       |Inlet valve
       |  0
       |SEQEND
       |  0
       |INSERT
       |  2
       |CONTROL_VALVE
       | 10
       |200.0
       | 20
       |200.0
       | 66
       |1
       |  0
       |ATTRIB
       |  2
       |TAG
       |  1
       |CV-01
       |  0
       |SEQEND
       |  0
       |INSERT
       |  2
       |CENTRIFUGAL_PUMP
       | 10
       |300.0
       | 20
       |200.0
       | 66
       |1
       |  0
       |ATTRIB
       |  2
       |TAG
       |  1
       |P-01
       |  0
       |SEQEND
       |  0
       |INSERT
       |  2
       |LT_SENSOR
       | 10
       |400.0
       | 20
       |200.0
       | 66
       |1
       |  0
       |ATTRIB
       |  2
       |TAG
       |  1
       |LT-01
       |  0
       |SEQEND
       |  0
       |ENDSEC
       |  0
       |EOF""".stripMargin

  // DXF with no ATTRIBs — should use TEXT fallback then auto-generate
  private val noAttribDxf: String =
    """|  0
       |SECTION
       |  2
       |ENTITIES
       |  0
       |INSERT
       |  2
       |GATE_VALVE
       | 10
       |100.0
       | 20
       |200.0
       |  0
       |TEXT
       |  1
       |XV-NEAR
       | 10
       |105.0
       | 20
       |205.0
       |  0
       |INSERT
       |  2
       |GATE_VALVE
       | 10
       |300.0
       | 20
       |200.0
       |  0
       |ENDSEC
       |  0
       |EOF""".stripMargin

  private lazy val project = PidImporter.importDxf(fourSymbolDxf, "test_cell")
  private lazy val cell    = project.cells.head
  private lazy val unit    = cell.units.head
  private lazy val ems     = unit.equipmentModules

  // ── SIGMA §3.8.3 PidImporter — project structure ────────────────────────────────

  describe("PidImporter.importDxf — project structure"):

    it("produces exactly one cell"):
      project.cells.size shouldBe 1

    it("cell name matches the argument"):
      cell.name shouldBe "test_cell"

    it("produces exactly one unit"):
      cell.units.size shouldBe 1

    it("unit id is U-01"):
      unit.id shouldBe "U-01"

    it("produces 4 EMs — one per INSERT"):
      ems.size shouldBe 4

    it("EM ids match ATTRIB tag labels"):
      ems.map(_.id) shouldBe Vector("XV-01", "CV-01", "P-01", "LT-01")

    it("EM roles match DXF block names"):
      ems.map(_.role) shouldBe
        Vector("GATE_VALVE", "CONTROL_VALVE", "CENTRIFUGAL_PUMP", "LT_SENSOR")

    it("each EM has exactly one CM"):
      ems.foreach(em => em.controlModules.size shouldBe 1)

    it("is deterministic — repeated calls return the same result"):
      PidImporter.importDxf(fourSymbolDxf, "test_cell") shouldBe project

  // ── SIGMA §3.8.3 PidImporter — CM types ────────────────────────────────────────

  describe("PidImporter.importDxf — CM types"):

    it("GATE_VALVE → CM_V2S"):
      ems.head.controlModules.head shouldBe a[CM_V2S]

    it("CONTROL_VALVE → CM_CV"):
      ems(1).controlModules.head shouldBe a[CM_CV]

    it("CENTRIFUGAL_PUMP → CM_M2S"):
      ems(2).controlModules.head shouldBe a[CM_M2S]

    it("LT_SENSOR → PrimitiveCM(AI)"):
      val cm = ems(3).controlModules.head
      cm shouldBe a[PrimitiveCM]
      cm.asInstanceOf[PrimitiveCM].cmType shouldBe CmType.AI

  // ── SIGMA §3.8.3 PidImporter — sub-tag derivation ──────────────────────────────

  describe("PidImporter.importDxf — composite CM sub-tags"):

    it("CM_V2S open-command tag is XV-01_OPEN"):
      ems.head.controlModules.head.asInstanceOf[CM_V2S].openCmd.value shouldBe "XV-01_OPEN"

    it("CM_V2S closed-feedback tag is XV-01_CLOSED_FB"):
      ems.head.controlModules.head.asInstanceOf[CM_V2S].closedFb.value shouldBe "XV-01_CLOSED_FB"

    it("CM_CV command tag is CV-01_CMD"):
      ems(1).controlModules.head.asInstanceOf[CM_CV].positionCmd.value shouldBe "CV-01_CMD"

    it("CM_CV position-feedback tag is CV-01_POS"):
      ems(1).controlModules.head.asInstanceOf[CM_CV].positionFb.value shouldBe "CV-01_POS"

    it("CM_M2S run-command tag is P-01_RUN_CMD"):
      ems(2).controlModules.head.asInstanceOf[CM_M2S].runCmd.value shouldBe "P-01_RUN_CMD"

    it("CM_M2S run-feedback tag is P-01_RUN_FB"):
      ems(2).controlModules.head.asInstanceOf[CM_M2S].runFb.value shouldBe "P-01_RUN_FB"

    it("PrimitiveCM tag is LT-01"):
      ems(3).controlModules.head.asInstanceOf[PrimitiveCM].tag.value shouldBe "LT-01"

  // ── SIGMA §3.8.3 PidImporter — description extraction ──────────────────────────

  describe("PidImporter.importDxf — description"):

    it("description from second ATTRIB is stored in the CM"):
      ems.head.controlModules.head.asInstanceOf[CM_V2S].description shouldBe "Inlet valve"

    it("missing second ATTRIB falls back to block name as description"):
      ems(1).controlModules.head.asInstanceOf[CM_CV].description shouldBe "CONTROL_VALVE"

  // ── SIGMA §3.8.3 PidImporter — tag fallback chain ──────────────────────────────

  describe("PidImporter.importDxf — tag fallback chain"):

    it("nearest TEXT is used when no ATTRIB is present"):
      val p = PidImporter.importDxf(noAttribDxf, "cell")
      // First INSERT at (100,200) → nearest TEXT at (105,205) → "XV-NEAR"
      p.cells.head.units.head.equipmentModules.head.id shouldBe "XV-NEAR"

    it("auto-generated tag is used when no ATTRIB or nearby TEXT exists"):
      val p = PidImporter.importDxf(noAttribDxf, "cell")
      // Second INSERT at (300,200) → no TEXT within 50 units → auto-generated
      p.cells.head.units.head.equipmentModules(1).id should startWith("CM-AUTO-")

    it("imported project passes structural validation"):
      CoreValidate.processCell(cell).isRight shouldBe true

    it("empty DXF produces a project with no EMs"):
      val proj = PidImporter.importDxf(
        "  0\nSECTION\n  2\nENTITIES\n  0\nENDSEC\n  0\nEOF\n", "empty_cell"
      )
      proj.cells.head.units.head.equipmentModules shouldBe Vector.empty

  // ── SIGMA F_0192 — a DXF whose writer right-aligns every line, numbers included ─────

  describe("PidImporter.importDxf — a padded DXF (SIGMA F_0192)"):

    // The far TEXT comes first: were the padded coordinates misread, every entity would sit at
    // (0, 0) and it would be the nearest.
    val padded = Vector(
      "  0", "SECTION", "  2", "ENTITIES",
      "  0", "INSERT", "  2", "  GATE_VALVE", " 10", "     100.0", " 20", "     200.0",
      "  0", "TEXT", "  1", "XV-FAR", " 10", "     900.0", " 20", "     900.0",
      "  0", "TEXT", "  1", "XV-NEAR", " 10", "     105.0", " 20", "     205.0",
      "  0", "INSERT", "  2", "GATE_VALVE", " 10", "     500.0", " 20", "     500.0", " 66", "     1",
      "  0", "ATTRIB", "  2", "TAG", "  1", "  XV-02",
      "  0", "SEQEND",
      "  0", "ENDSEC", "  0", "EOF").mkString("\n")

    it("reads padded coordinates as numbers"):
      DxfReader.read(padded).filter(_.entityType == "INSERT").map(e => (e.x, e.y)) shouldBe
        Vector((100.0, 200.0), (500.0, 500.0))

    it("finds the nearest TEXT, the attributes flag and the symbol through the padding"):
      val ems = PidImporter.importDxf(padded, "cell").cells.head.units.head.equipmentModules
      ems.map(_.id) shouldBe Vector("XV-NEAR", "XV-02")
      ems.map(_.role) shouldBe Vector("GATE_VALVE", "GATE_VALVE")

  // ── SIGMA §3.8.2 PidSymbolMap — pattern matching ───────────────────────────────

  describe("PidSymbolMap.resolve — symbol rules"):

    import PidSymbolMap.resolve

    it("GATE_VALVE → CM_V2S"):
      resolve("GATE_VALVE", "XV-01", "") shouldBe a[CM_V2S]

    it("BUTTERFLY_VALVE → CM_V2S"):
      resolve("BUTTERFLY_VALVE", "XV-02", "") shouldBe a[CM_V2S]

    it("CONTROL_VALVE → CM_CV"):
      resolve("CONTROL_VALVE", "CV-01", "") shouldBe a[CM_CV]

    it("CTRL_VALVE → CM_CV"):
      resolve("CTRL_VALVE", "CV-02", "") shouldBe a[CM_CV]

    it("CENTRIFUGAL_PUMP → CM_M2S"):
      resolve("CENTRIFUGAL_PUMP", "P-01", "") shouldBe a[CM_M2S]

    it("MOTOR_DRIVE → CM_M2S"):
      resolve("MOTOR_DRIVE", "M-01", "") shouldBe a[CM_M2S]

    it("VFD_MOTOR → CM_MFD"):
      resolve("VFD_MOTOR", "M-02", "") shouldBe a[CM_MFD]

    it("TEMPERATURE_SENSOR → PrimitiveCM(AI)"):
      val cm = resolve("TEMPERATURE_SENSOR", "TT-01", "")
      cm.asInstanceOf[PrimitiveCM].cmType shouldBe CmType.AI

    it("LT_SENSOR → PrimitiveCM(AI)"):
      val cm = resolve("LT_SENSOR", "LT-01", "")
      cm.asInstanceOf[PrimitiveCM].cmType shouldBe CmType.AI

    it("PRESSURE_TRANSMITTER → PrimitiveCM(AI)"):
      val cm = resolve("PRESSURE_TRANSMITTER", "PT-01", "")
      cm.asInstanceOf[PrimitiveCM].cmType shouldBe CmType.AI

    it("FLOW_METER → PrimitiveCM(AI)"):
      val cm = resolve("FLOW_METER", "FT-01", "")
      cm.asInstanceOf[PrimitiveCM].cmType shouldBe CmType.AI

    it("unknown symbol → PrimitiveCM(DO) via catch-all"):
      val cm = resolve("UNKNOWN_SYMBOL_XYZ", "IO-01", "")
      cm.asInstanceOf[PrimitiveCM].cmType shouldBe CmType.DO

    it("matching is case-insensitive"):
      resolve("gate_valve", "XV-99", "") shouldBe a[CM_V2S]
