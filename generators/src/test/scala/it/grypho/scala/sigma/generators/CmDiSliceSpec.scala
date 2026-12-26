package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

class CmDiSliceSpec extends AnyFunSpec with Matchers:

  // ── Shared tags ───────────────────────────────────────────────────────────

  private val lsh1 = Tag("LSH-01-03-01")
  private val lsh2 = Tag("LSH-01-03-02")

  // ── Fixtures: cell with two DIs ───────────────────────────────────────────

  private val diCm1 = PrimitiveCM(CmType.DI, lsh1, "High-Level Switch")
  private val diCm2 = PrimitiveCM(CmType.DI, lsh2, "Low-Level Switch")

  private val diEM   = EquipmentModule("EM-DI", "DI Test", controlModules = Vector(diCm1, diCm2))
  private val diUnit = ProcessUnit("U-DI", "DI Unit", ConditionCatalog(Map.empty), Vector(diEM),
                         Phases(PhaseModelKind.StateMachine, Vector.empty))
  private val diCell    = ProcessCell("DiCell", "DI Cell", Vector(diUnit))
  private val diProject = SigmaProject(cells = Vector(diCell))

  // ── Fixtures: cell with NO DIs ────────────────────────────────────────────

  private val doCm   = PrimitiveCM(CmType.DO, Tag("HT-01"), "Heater")
  private val noDisEM   = EquipmentModule("EM-DO", "DO Only", controlModules = Vector(doCm))
  private val noDisUnit = ProcessUnit("U-DO", "DO Unit", ConditionCatalog(Map.empty), Vector(noDisEM),
                            Phases(PhaseModelKind.StateMachine, Vector.empty))
  private val noDisCell    = ProcessCell("DoCell", "DO Cell", Vector(noDisUnit))
  private val noDisProject = SigmaProject(cells = Vector(noDisCell))

  // ── Helpers ───────────────────────────────────────────────────────────────

  private def filesFor(proj: SigmaProject): Vector[GeneratedFile] = StGenerator.generate(proj)

  private def fileAt(proj: SigmaProject, pathSuffix: String): String =
    filesFor(proj)
      .find(_.path.endsWith(pathSuffix))
      .getOrElse(fail(s"no file ending with '$pathSuffix' in generated output"))
      .content

  // ── File emission ─────────────────────────────────────────────────────────

  describe("CM_DI vertical slice — file emission"):

    it("emits no CM_DI files when the cell has no DIs"):
      filesFor(noDisProject).count(_.path.contains("cm_di")) shouldBe 0

    it("emits exactly 3 CM_DI files when the cell has DIs"):
      val paths = filesFor(diProject).map(_.path)
      paths should contain("st/DiCell/cm_di_library.st")
      paths should contain("st/DiCell/cm_di.st")
      paths should contain("st/DiCell/cm_di_iolist.md")

    it("cm_di_library.st is the verbatim CM_DI template"):
      val lib = fileAt(diProject, "cm_di_library.st")
      lib should include ("FUNCTION_BLOCK FB_CM_DI")
      lib should include ("TYPE CM_DI")
      lib should include ("eIOAlarmState")
      lib should include ("Tick_1s")

    it("does not disturb globals.st — DI tags still declared there"):
      val globals = fileAt(diProject, "globals.st")
      globals should include ("LSH_01_03_01")
      globals should include ("LSH_01_03_02")

    it("CM_DI files coexist with CM_DO files in a mixed cell"):
      val mixedEM   = EquipmentModule("EM-MIX", "Mixed", controlModules = Vector(diCm1, doCm))
      val mixedUnit = ProcessUnit("U-MIX", "Mix", ConditionCatalog(Map.empty), Vector(mixedEM),
                        Phases(PhaseModelKind.StateMachine, Vector.empty))
      val mixedCell    = ProcessCell("MixCell", "Mix", Vector(mixedUnit))
      val mixedProject = SigmaProject(cells = Vector(mixedCell))
      val paths = filesFor(mixedProject).map(_.path)
      paths should contain("st/MixCell/cm_do_library.st")
      paths should contain("st/MixCell/cm_do.st")
      paths should contain("st/MixCell/cm_di_library.st")
      paths should contain("st/MixCell/cm_di.st")

  // ── cm_di.st structure ────────────────────────────────────────────────────

  describe("CM_DI vertical slice — cm_di.st VAR_GLOBAL"):

    it("declares one CM_DI record per DI"):
      val content = fileAt(diProject, "cm_di.st")
      content should include ("LSH_01_03_01 : CM_DI")
      content should include ("LSH_01_03_02 : CM_DI")

    it("initialises Config_Tag, Config_Desc, Config_ChannelAddr"):
      val content = fileAt(diProject, "cm_di.st")
      content should include ("Config_Tag := 'LSH-01-03-01'")
      content should include ("Config_Desc := 'High-Level Switch'")
      content should include ("Config_ChannelAddr := ''")

    it("fills Config_ChannelAddr from binding when a binding is present"):
      val b = IoMap(Map(lsh1 -> IOAddress("%IX0.0.1"), lsh2 -> IOAddress("%IX0.0.2")))
      val content = fileAt(SigmaProject(cells = Vector(diCell), ioMap = Some(IoMaps.from(diCell.name -> b))), "cm_di.st")
      content should include ("Config_ChannelAddr := '%IX0.0.1'")
      content should include ("Config_ChannelAddr := '%IX0.0.2'")

  describe("CM_DI vertical slice — cm_di.st PROGRAM"):

    it("declares PROGRAM CM_DI_Scan with one FB_xxx per DI"):
      val content = fileAt(diProject, "cm_di.st")
      content should include ("PROGRAM CM_DI_Scan")
      content should include ("FB_LSH_01_03_01 : FB_CM_DI")
      content should include ("FB_LSH_01_03_02 : FB_CM_DI")

    it("calls each FB with rec and Tick_1s"):
      val content = fileAt(diProject, "cm_di.st")
      content should include ("FB_LSH_01_03_01(rec := LSH_01_03_01, Tick_1s := Tick_1s)")
      content should include ("FB_LSH_01_03_02(rec := LSH_01_03_02, Tick_1s := Tick_1s)")

    it("emits map_io input assignments copying _I glue variable to Val_Raw"):
      val content = fileAt(diProject, "cm_di.st")
      content should include ("LSH_01_03_01.Val_Raw := LSH_01_03_01_I;")
      content should include ("LSH_01_03_02.Val_Raw := LSH_01_03_02_I;")

    it("does not emit Val_Interlock evaluation — DI has no safety interlock output"):
      val content = fileAt(diProject, "cm_di.st")
      content should not include "Val_Interlock"

  // ── CM_DI template content ────────────────────────────────────────────────

  describe("CM_DI vertical slice — template content"):

    it("CM_DI.st declares TYPE CM_DI with all mandatory fields"):
      val lib = fileAt(diProject, "cm_di_library.st")
      Seq(
        "Val_Raw", "Val_Act", "Val_Eff", "Val_Sim",
        "Config_Invert", "Config_AlmTOut", "Config_AlmOn", "Config_AlmPersist",
        "Config_AlmInterlock", "Config_DiagInterlock",
        "Status_Enabled", "Status_SimEnabled", "Status_AlmEnabled",
        "Fault_AlmIO", "Fault_AlmDiag", "Fault_Alm", "Fault_AlmTmr",
        "Fault_AlmNotAckd", "Fault_AlmNotClr", "Fault_AlmDiagLatched",
        "IO_State", "Diag_State"
      ).foreach(field => lib should include (field))

    it("CM_DI.st declares eIOAlarmState with all six states"):
      val lib = fileAt(diProject, "cm_di_library.st")
      Seq("IO_Inactive", "IO_Pending", "IO_ActiveUnacked",
          "IO_ActiveAcked", "IO_Interlocked", "IO_ResetPending")
        .foreach(s => lib should include (s))

    it("CM_DI.st includes the I/O alarm state machine"):
      val lib = fileAt(diProject, "cm_di_library.st")
      lib should include ("CASE rec.IO_State OF")

    it("CM_DI.st includes the diagnostic alarm state machine"):
      val lib = fileAt(diProject, "cm_di_library.st")
      lib should include ("CASE rec.Diag_State OF")

    it("CM_DI.st includes the Tick_1s-driven timer accumulation"):
      val lib = fileAt(diProject, "cm_di_library.st")
      lib should include ("Tick_1s")
      lib should include ("Fault_AlmTmr")

  // ── cm_di_iolist.md ───────────────────────────────────────────────────────

  describe("CM_DI vertical slice — cm_di_iolist.md"):

    it("has I/O List header and cell name"):
      val content = fileAt(diProject, "cm_di_iolist.md")
      content should include ("# I/O List — Digital Inputs (CM_DI)")
      content should include ("DiCell")

    it("lists each DI tag with its description"):
      val content = fileAt(diProject, "cm_di_iolist.md")
      content should include ("LSH-01-03-01")
      content should include ("High-Level Switch")
      content should include ("LSH-01-03-02")
      content should include ("Low-Level Switch")

    it("shows (unbound) when no binding is provided"):
      val content = fileAt(diProject, "cm_di_iolist.md")
      content should include ("(unbound)")

    it("shows channel address from binding when binding is present"):
      val b = IoMap(Map(lsh1 -> IOAddress("%IX0.0.1"), lsh2 -> IOAddress("%IX0.0.2")))
      val content = fileAt(SigmaProject(cells = Vector(diCell), ioMap = Some(IoMaps.from(diCell.name -> b))), "cm_di_iolist.md")
      content should include ("%IX0.0.1")
      content should include ("%IX0.0.2")

    it("does not have a Permit Condition column — DI has no safety interlock output"):
      val content = fileAt(diProject, "cm_di_iolist.md")
      content should not include "Permit Condition"
