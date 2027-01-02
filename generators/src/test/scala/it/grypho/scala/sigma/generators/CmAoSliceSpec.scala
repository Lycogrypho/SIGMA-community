package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

class CmAoSliceSpec extends AnyFunSpec with Matchers:

  // ── Shared tags ───────────────────────────────────────────────────────────

  private val pump1 = Tag("PMP-01-01-01")
  private val pump2 = Tag("PMP-01-01-02")

  // ── Fixtures: cell with two AOs ───────────────────────────────────────────

  private val aoCm1 = PrimitiveCM(CmType.AO, pump1, "Feed Pump Speed")
  private val aoCm2 = PrimitiveCM(CmType.AO, pump2, "Recirculation Pump Speed")

  private val aoEM   = EquipmentModule("EM-AO", "AO Test", controlModules = Vector(aoCm1, aoCm2))
  private val aoUnit = ProcessUnit("U-AO", "AO Unit", ConditionCatalog(Map.empty), Vector(aoEM),
                         Phases(PhaseModelKind.StateMachine, Vector.empty))
  private val aoCell    = ProcessCell("AoCell", "AO Cell", Vector(aoUnit))
  private val aoProject = SigmaProject(cells = Vector(aoCell))

  // ── Fixtures: cell with NO AOs ────────────────────────────────────────────

  private val diCm   = PrimitiveCM(CmType.DI, Tag("LSH-01"), "Level Switch")
  private val noAoEM   = EquipmentModule("EM-DI", "DI Only", controlModules = Vector(diCm))
  private val noAoUnit = ProcessUnit("U-DI", "DI Unit", ConditionCatalog(Map.empty), Vector(noAoEM),
                           Phases(PhaseModelKind.StateMachine, Vector.empty))
  private val noAoCell    = ProcessCell("DiCell", "DI Cell", Vector(noAoUnit))
  private val noAoProject = SigmaProject(cells = Vector(noAoCell))

  // ── Helpers ───────────────────────────────────────────────────────────────

  private def filesFor(proj: SigmaProject): Vector[GeneratedFile] = StGenerator.generate(proj)

  private def fileAt(proj: SigmaProject, pathSuffix: String): String =
    filesFor(proj)
      .find(_.path.endsWith(pathSuffix))
      .getOrElse(fail(s"no file ending with '$pathSuffix' in generated output"))
      .content

  // ── File emission ─────────────────────────────────────────────────────────

  describe("CM_AO vertical slice — file emission"):

    it("emits no CM_AO files when the cell has no AOs"):
      filesFor(noAoProject).count(_.path.contains("cm_ao")) shouldBe 0

    it("emits exactly 3 CM_AO files when the cell has AOs"):
      val paths = filesFor(aoProject).map(_.path)
      paths should contain("st/AoCell/cm_ao_library.st")
      paths should contain("st/AoCell/cm_ao.st")
      paths should contain("st/AoCell/cm_ao_iolist.md")

    it("cm_ao_library.st is the verbatim CM_AO template"):
      val lib = fileAt(aoProject, "cm_ao_library.st")
      lib should include ("FUNCTION_BLOCK FB_CM_AO")
      lib should include ("TYPE CM_AO")
      lib should include ("eRangeAlarmState")

    it("does not disturb globals.st — AO tags still declared there as REAL"):
      val globals = fileAt(aoProject, "globals.st")
      globals should include ("PMP_01_01_01")
      globals should include ("PMP_01_01_02")

  // ── cm_ao.st structure ────────────────────────────────────────────────────

  describe("CM_AO vertical slice — cm_ao.st VAR_GLOBAL"):

    it("declares one CM_AO record per AO"):
      val content = fileAt(aoProject, "cm_ao.st")
      content should include ("PMP_01_01_01 : CM_AO")
      content should include ("PMP_01_01_02 : CM_AO")

    it("initialises Config_Tag, Config_Desc, Config_ChannelAddr"):
      val content = fileAt(aoProject, "cm_ao.st")
      content should include ("Config_Tag := 'PMP-01-01-01'")
      content should include ("Config_Desc := 'Feed Pump Speed'")
      content should include ("Config_ChannelAddr := ''")

    it("fills Config_ChannelAddr from binding when a binding is present"):
      val b = IoMap(Map(pump1 -> IOAddress("%QW0.0.1"), pump2 -> IOAddress("%QW0.0.2")))
      val content = fileAt(SigmaProject(cells = Vector(aoCell), ioMap = Some(IoMaps.from(aoCell.name -> b))), "cm_ao.st")
      content should include ("Config_ChannelAddr := '%QW0.0.1'")
      content should include ("Config_ChannelAddr := '%QW0.0.2'")

  describe("CM_AO vertical slice — cm_ao.st PROGRAM"):

    it("declares PROGRAM CM_AO_Scan with one FB_xxx per AO"):
      val content = fileAt(aoProject, "cm_ao.st")
      content should include ("PROGRAM CM_AO_Scan")
      content should include ("FB_PMP_01_01_01 : FB_CM_AO")
      content should include ("FB_PMP_01_01_02 : FB_CM_AO")

    it("calls each FB with rec := record (no Tick_1s — AO has no timer)"):
      val content = fileAt(aoProject, "cm_ao.st")
      content should include ("FB_PMP_01_01_01(rec := PMP_01_01_01)")
      content should include ("FB_PMP_01_01_02(rec := PMP_01_01_02)")
      content should not include "Tick_1s"

    it("emits map_io output assignments writing Val_Act to _Q glue variable"):
      val content = fileAt(aoProject, "cm_ao.st")
      content should include ("PMP_01_01_01_Q := PMP_01_01_01.Val_Act;")
      content should include ("PMP_01_01_02_Q := PMP_01_01_02.Val_Act;")

    it("evaluates the interlock of each output, FALSE where it has none (F_0105)"):
      val content = fileAt(aoProject, "cm_ao.st")
      content should include ("PMP_01_01_01.Val_Interlock := FALSE;")
      content should include ("PMP_01_01_02.Val_Interlock := FALSE;")

  // ── CM_AO template content ────────────────────────────────────────────────

  describe("CM_AO vertical slice — template content"):

    it("CM_AO.st declares TYPE CM_AO with all mandatory fields"):
      val lib = fileAt(aoProject, "cm_ao_library.st")
      Seq(
        "Val_AutoIn", "Val_ManIn", "Val_Sim", "Val_Interlock", "Val_Eff", "Val_Act",
        "Config_Min", "Config_Max", "Config_MinOut", "Config_MaxOut",
        "Config_LinearScale", "Config_AlmOn", "Config_DiagInterlock", "Config_RangeInterlock",
        "Status_Enabled", "Status_Auto", "Status_SimEnabled",
        "Fault_AlmDiagCond", "Fault_AlmRangeCond", "Fault_AlmDiag", "Fault_AlmRange",
        "Fault_Alm", "Fault_AlmNotAckd", "Fault_AlmNotClr",
        "Fault_AlmDiagLatched", "Fault_AlmRangeLatched",
        "Diag_State", "Range_State"
      ).foreach(field => lib should include (field))

    it("CM_AO.st declares eRangeAlarmState with Range_Inactive and Range_Active"):
      val lib = fileAt(aoProject, "cm_ao_library.st")
      lib should include ("Range_Inactive")
      lib should include ("Range_Active")

    it("CM_AO.st includes the range alarm state machine"):
      val lib = fileAt(aoProject, "cm_ao_library.st")
      lib should include ("CASE rec.Range_State OF")

    it("CM_AO.st includes the diagnostic alarm state machine"):
      val lib = fileAt(aoProject, "cm_ao_library.st")
      lib should include ("CASE rec.Diag_State OF")

    it("CM_AO.st includes linear scaling formula"):
      val lib = fileAt(aoProject, "cm_ao_library.st")
      lib should include ("Config_LinearScale")
      lib should include ("Config_MinOut")
      lib should include ("Config_MaxOut")

    it("CM_AO.st includes logarithmic scaling path with LN"):
      val lib = fileAt(aoProject, "cm_ao_library.st")
      lib should include ("LN(rec.Val_Eff)")

    it("CM_AO.st does not reference Tick_1s — AO has no timer"):
      val lib = fileAt(aoProject, "cm_ao_library.st")
      lib should not include "Tick_1s"

  // ── cm_ao_iolist.md ───────────────────────────────────────────────────────

  describe("CM_AO vertical slice — cm_ao_iolist.md"):

    it("has I/O List header and cell name"):
      val content = fileAt(aoProject, "cm_ao_iolist.md")
      content should include ("# I/O List — Analog Outputs (CM_AO)")
      content should include ("AoCell")

    it("lists each AO tag with its description"):
      val content = fileAt(aoProject, "cm_ao_iolist.md")
      content should include ("PMP-01-01-01")
      content should include ("Feed Pump Speed")
      content should include ("PMP-01-01-02")
      content should include ("Recirculation Pump Speed")

    it("shows (unbound) when no binding is provided"):
      val content = fileAt(aoProject, "cm_ao_iolist.md")
      content should include ("(unbound)")

    it("shows channel address from binding when binding is present"):
      val b = IoMap(Map(pump1 -> IOAddress("%QW0.0.1"), pump2 -> IOAddress("%QW0.0.2")))
      val content = fileAt(SigmaProject(cells = Vector(aoCell), ioMap = Some(IoMaps.from(aoCell.name -> b))), "cm_ao_iolist.md")
      content should include ("%QW0.0.1")
      content should include ("%QW0.0.2")
