package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.cli.{ImportPid, Main}
import it.grypho.scala.sigma.core.behavior.{CM_CV, CM_M2S, CM_V2S, CmType, PrimitiveCM, Validate as CoreValidate}
import it.grypho.scala.sigma.generators.PidImporter
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M8 exit criterion — verifies the P&ID DXF import pipeline introduced in
  * milestone 8.
  *
  * A minimal but realistic DXF P&ID is embedded as a string constant: it
  * contains four equipment symbols (inlet valve, control valve, pump, level
  * transmitter) each annotated with TAG and DESC ATTRIB entities.
  *
  *   1. Project structure — cell, unit, EM count, EM ids, roles
  *   2. CM type inference — each symbol maps to the correct [[ControlModule]]
  *   3. Sub-tag derivation — composite CM command/feedback tags are correct
  *   4. Validation — [[CoreValidate.processCell]] returns Right
  *   5. CLI wiring — [[Main.helpText]] documents `import-pid`;
  *      [[ImportPid.importPidHelpText]] is non-empty
  */
class M8ExitCriterionSpec extends AnyFunSpec with Matchers:

  // ── Embedded P&ID DXF fixture ─────────────────────────────────────────────
  // Four symbols: gate valve (CM_V2S), control valve (CM_CV),
  // centrifugal pump (CM_M2S), level transmitter (PrimitiveCM AI).
  // Each INSERT has two ATTRIBs: TAG (instrument tag) and DESC (description).
  private val pidDxf: String =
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
       |PID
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
       |PID
       |  2
       |TAG
       |  1
       |XV-01
       |  0
       |ATTRIB
       |  8
       |PID
       |  2
       |DESC
       |  1
       |Inlet valve
       |  0
       |SEQEND
       |  0
       |INSERT
       |  8
       |PID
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
       |  8
       |PID
       |  2
       |TAG
       |  1
       |CV-01
       |  0
       |ATTRIB
       |  8
       |PID
       |  2
       |DESC
       |  1
       |Feed control valve
       |  0
       |SEQEND
       |  0
       |INSERT
       |  8
       |PID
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
       |  8
       |PID
       |  2
       |TAG
       |  1
       |P-01
       |  0
       |ATTRIB
       |  8
       |PID
       |  2
       |DESC
       |  1
       |Transfer pump
       |  0
       |SEQEND
       |  0
       |INSERT
       |  8
       |PID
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
       |  8
       |PID
       |  2
       |TAG
       |  1
       |LT-01
       |  0
       |ATTRIB
       |  8
       |PID
       |  2
       |DESC
       |  1
       |Tank level
       |  0
       |SEQEND
       |  0
       |ENDSEC
       |  0
       |EOF""".stripMargin

  private lazy val project = PidImporter.importDxf(pidDxf, "tank_cell")
  private lazy val cell    = project.cells.head
  private lazy val unit    = cell.units.head
  private lazy val ems     = unit.equipmentModules

  // ── 1. Project structure ──────────────────────────────────────────────────

  describe("M8 project structure"):

    it("produces exactly one cell"):
      project.cells.size shouldBe 1

    it("cell name is tank_cell"):
      cell.name shouldBe "tank_cell"

    it("produces exactly one unit named U-01"):
      cell.units.size shouldBe 1
      unit.id shouldBe "U-01"

    it("produces 4 EMs — one per INSERT"):
      ems.size shouldBe 4

    it("EM ids match ATTRIB tag labels (no CM-AUTO tags)"):
      ems.map(_.id) should not contain regex("CM-AUTO-.*")
      ems.map(_.id) shouldBe Vector("XV-01", "CV-01", "P-01", "LT-01")

    it("EM roles match DXF block names"):
      ems.map(_.role) shouldBe
        Vector("GATE_VALVE", "CONTROL_VALVE", "CENTRIFUGAL_PUMP", "LT_SENSOR")

    it("each EM has exactly one CM"):
      ems.foreach(_.controlModules.size shouldBe 1)

  // ── 2. CM type inference ──────────────────────────────────────────────────

  describe("M8 CM type inference"):

    it("GATE_VALVE → CM_V2S"):
      ems(0).controlModules.head shouldBe a[CM_V2S]

    it("CONTROL_VALVE → CM_CV"):
      ems(1).controlModules.head shouldBe a[CM_CV]

    it("CENTRIFUGAL_PUMP → CM_M2S"):
      ems(2).controlModules.head shouldBe a[CM_M2S]

    it("LT_SENSOR → PrimitiveCM(AI)"):
      val cm = ems(3).controlModules.head
      cm shouldBe a[PrimitiveCM]
      cm.asInstanceOf[PrimitiveCM].cmType shouldBe CmType.AI

  // ── 3. Sub-tag derivation ─────────────────────────────────────────────────

  describe("M8 sub-tag derivation"):

    it("CM_V2S open-command tag: XV-01_OPEN"):
      ems(0).controlModules.head.asInstanceOf[CM_V2S].openCmd.value shouldBe "XV-01_OPEN"

    it("CM_V2S closed-feedback tag: XV-01_CLOSED_FB"):
      ems(0).controlModules.head.asInstanceOf[CM_V2S].closedFb.value shouldBe "XV-01_CLOSED_FB"

    it("CM_CV position-command tag: CV-01_CMD"):
      ems(1).controlModules.head.asInstanceOf[CM_CV].positionCmd.value shouldBe "CV-01_CMD"

    it("CM_CV position-feedback tag: CV-01_POS"):
      ems(1).controlModules.head.asInstanceOf[CM_CV].positionFb.value shouldBe "CV-01_POS"

    it("CM_M2S run-command tag: P-01_RUN_CMD"):
      ems(2).controlModules.head.asInstanceOf[CM_M2S].runCmd.value shouldBe "P-01_RUN_CMD"

    it("CM_M2S run-feedback tag: P-01_RUN_FB"):
      ems(2).controlModules.head.asInstanceOf[CM_M2S].runFb.value shouldBe "P-01_RUN_FB"

    it("PrimitiveCM tag: LT-01"):
      ems(3).controlModules.head.asInstanceOf[PrimitiveCM].tag.value shouldBe "LT-01"

  // ── 4. Structural validation ──────────────────────────────────────────────

  describe("M8 structural validation"):

    it("imported project passes CoreValidate.processCell"):
      CoreValidate.processCell(cell).isRight shouldBe true

    it("import is deterministic — second call returns the same project"):
      PidImporter.importDxf(pidDxf, "tank_cell") shouldBe project

  // ── 5. CLI wiring ─────────────────────────────────────────────────────────

  describe("M8 CLI wiring"):

    it("Main.helpText includes import-pid"):
      Main.helpText should include("import-pid")

    it("ImportPid.importPidHelpText is non-empty"):
      ImportPid.importPidHelpText should not be empty

    it("ImportPid.importPidHelpText documents --cell option"):
      ImportPid.importPidHelpText should include("--cell")

    it("ImportPid.importPidHelpText documents --out option"):
      ImportPid.importPidHelpText should include("--out")

    it("ImportPid.importPidHelpText mentions DWG conversion"):
      ImportPid.importPidHelpText should include("DWG")
