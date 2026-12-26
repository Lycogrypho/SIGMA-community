package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import it.grypho.scala.sigma.testkit.CmAiSliceFixture.*

class CmAiSliceSpec extends AnyFunSpec with Matchers:

  // ── Fixtures: cell with two AIs ───────────────────────────────────────────

  private val aiCm1 = PrimitiveCM(CmType.AI, pt1, "Feed Pressure")

  private val aiEM   = EquipmentModule("EM-AI", "AI Test", controlModules = Vector(aiCm1, aiCm2))
  private val aiUnit = ProcessUnit("U-AI", "AI Unit", ConditionCatalog(Map.empty), Vector(aiEM),
                         Phases(PhaseModelKind.StateMachine, Vector.empty))
  private val aiCell    = ProcessCell("AiCell", "AI Cell", Vector(aiUnit))
  private val aiProject = SigmaProject(cells = Vector(aiCell))

  // ── Fixtures: cell with NO AIs ────────────────────────────────────────────

  private val doCm   = PrimitiveCM(CmType.DO, Tag("XV-01"), "Isolation Valve")
  private val noAiEM   = EquipmentModule("EM-DO", "DO Only", controlModules = Vector(doCm))
  private val noAiUnit = ProcessUnit("U-DO", "DO Unit", ConditionCatalog(Map.empty), Vector(noAiEM),
                           Phases(PhaseModelKind.StateMachine, Vector.empty))
  private val noAiCell    = ProcessCell("DoCell", "DO Cell", Vector(noAiUnit))
  private val noAiProject = SigmaProject(cells = Vector(noAiCell))

  // ── Helpers ───────────────────────────────────────────────────────────────

  private def filesFor(proj: SigmaProject): Vector[GeneratedFile] = StGenerator.generate(proj)

  private def fileAt(proj: SigmaProject, pathSuffix: String): String =
    filesFor(proj)
      .find(_.path.endsWith(pathSuffix))
      .getOrElse(fail(s"no file ending with '$pathSuffix' in generated output"))
      .content

  // ── File emission ─────────────────────────────────────────────────────────

  describe("CM_AI vertical slice — file emission"):

    it("emits no CM_AI files when the cell has no AIs"):
      filesFor(noAiProject).count(_.path.contains("cm_ai")) shouldBe 0

    it("emits exactly 3 CM_AI files when the cell has AIs"):
      val paths = filesFor(aiProject).map(_.path)
      paths should contain("st/AiCell/cm_ai_library.st")
      paths should contain("st/AiCell/cm_ai.st")
      paths should contain("st/AiCell/cm_ai_iolist.md")

    it("cm_ai_library.st is the verbatim CM_AI template"):
      val lib = fileAt(aiProject, "cm_ai_library.st")
      lib should include ("FUNCTION_BLOCK FB_CM_AI")
      lib should include ("TYPE CM_AI")
      lib should include ("eACMAlarmState")

    it("does not disturb globals.st — AI tags still declared there as REAL"):
      val globals = fileAt(aiProject, "globals.st")
      globals should include ("PT_01_01_01")
      globals should include ("PT_01_01_02")

  // ── cm_ai.st structure ────────────────────────────────────────────────────

  describe("CM_AI vertical slice — cm_ai.st VAR_GLOBAL"):

    it("declares one CM_AI record per AI"):
      val content = fileAt(aiProject, "cm_ai.st")
      content should include ("PT_01_01_01 : CM_AI")
      content should include ("PT_01_01_02 : CM_AI")

    it("initialises Config_Tag, Config_Desc, Config_ChannelAddr"):
      val content = fileAt(aiProject, "cm_ai.st")
      content should include ("Config_Tag := 'PT-01-01-01'")
      content should include ("Config_Desc := 'Feed Pressure'")
      content should include ("Config_ChannelAddr := ''")

    it("fills Config_ChannelAddr from binding when a binding is present"):
      val b = IoMap(Map(pt1 -> IOAddress("%IW0.0.1"), pt2 -> IOAddress("%IW0.0.2")))
      val content = fileAt(SigmaProject(cells = Vector(aiCell), ioMap = Some(IoMaps.from(aiCell.name -> b))), "cm_ai.st")
      content should include ("Config_ChannelAddr := '%IW0.0.1'")
      content should include ("Config_ChannelAddr := '%IW0.0.2'")

  describe("CM_AI vertical slice — cm_ai.st PROGRAM"):

    it("declares PROGRAM CM_AI_Scan with one FB_xxx per AI"):
      val content = fileAt(aiProject, "cm_ai.st")
      content should include ("PROGRAM CM_AI_Scan")
      content should include ("FB_PT_01_01_01 : FB_CM_AI")
      content should include ("FB_PT_01_01_02 : FB_CM_AI")

    it("calls each FB with rec := record and Tick_1s — AI has delay timers"):
      val content = fileAt(aiProject, "cm_ai.st")
      content should include ("FB_PT_01_01_01(rec := PT_01_01_01, Tick_1s := Tick_1s)")
      content should include ("FB_PT_01_01_02(rec := PT_01_01_02, Tick_1s := Tick_1s)")

    it("emits map_io input assignments copying _I glue variable to Val_Raw"):
      val content = fileAt(aiProject, "cm_ai.st")
      content should include ("PT_01_01_01.Val_Raw := PT_01_01_01_I;")
      content should include ("PT_01_01_02.Val_Raw := PT_01_01_02_I;")

    it("does not emit Val_Interlock evaluation — CM_AI spec has no Val_Interlock field"):
      val content = fileAt(aiProject, "cm_ai.st")
      content should not include "Val_Interlock"

    it("does not emit map_io output — AI is a pure input"):
      val content = fileAt(aiProject, "cm_ai.st")
      content should not include "_Q :="

  // ── CM_AI template content ────────────────────────────────────────────────

  describe("CM_AI vertical slice — template content"):

    it("CM_AI.st declares TYPE CM_AI with all mandatory fields"):
      val lib = fileAt(aiProject, "cm_ai_library.st")
      Seq(
        "Val_Raw", "Val_Sim", "Val_Eff", "Val_Act",
        "Config_MinRaw", "Config_MaxRaw", "Config_MinAct", "Config_MaxAct",
        "Config_LinearScale", "Config_AlmOn",
        "Config_LL", "Config_L", "Config_H", "Config_HH",
        "Config_LLDelay", "Config_LDelay", "Config_HDelay", "Config_HHDelay",
        "Config_LLDeadband", "Config_LDeadband", "Config_HDeadband", "Config_HHDeadband",
        "Config_Enable_LL", "Config_Enable_L", "Config_Enable_H", "Config_Enable_HH",
        "Config_LLInterlock", "Config_LInterlock", "Config_HInterlock", "Config_HHInterlock",
        "Status_Enabled", "Status_SimEnabled",
        "Fault_AlmLL", "Fault_AlmL", "Fault_AlmH", "Fault_AlmHH",
        "Fault_Alm", "Fault_AlmNotAckd", "Fault_AlmNotClr",
        "Fault_AlmLLLatched", "Fault_AlmLLatched", "Fault_AlmHLatched", "Fault_AlmHHLatched",
        "LL_State", "L_State", "H_State", "HH_State",
        "LL_Timer", "L_Timer", "H_Timer", "HH_Timer"
      ).foreach(field => lib should include (field))

    it("CM_AI.st declares eACMAlarmState with Al_Inactive, Al_Delay, Al_Active"):
      val lib = fileAt(aiProject, "cm_ai_library.st")
      lib should include ("Al_Inactive")
      lib should include ("Al_Delay")
      lib should include ("Al_Active")

    it("CM_AI.st includes all four alarm state machines"):
      val lib = fileAt(aiProject, "cm_ai_library.st")
      lib should include ("CASE rec.LL_State OF")
      lib should include ("CASE rec.L_State OF")
      lib should include ("CASE rec.H_State OF")
      lib should include ("CASE rec.HH_State OF")

    it("CM_AI.st includes UINT delay timers — not TIME type"):
      val lib = fileAt(aiProject, "cm_ai_library.st")
      lib should include ("LL_Timer")
      lib should not include "T#"

    it("CM_AI.st uses deadband for LL/L clear (above threshold)"):
      val lib = fileAt(aiProject, "cm_ai_library.st")
      lib should include ("rec.Val_Act > (rec.Config_LL + rec.Config_LLDeadband)")
      lib should include ("rec.Val_Act > (rec.Config_L + rec.Config_LDeadband)")

    it("CM_AI.st uses deadband for H/HH clear (below threshold)"):
      val lib = fileAt(aiProject, "cm_ai_library.st")
      lib should include ("rec.Val_Act < (rec.Config_H - rec.Config_HDeadband)")
      lib should include ("rec.Val_Act < (rec.Config_HH - rec.Config_HHDeadband)")

    it("CM_AI.st includes linear scaling formula"):
      val lib = fileAt(aiProject, "cm_ai_library.st")
      lib should include ("Config_LinearScale")
      lib should include ("Config_MinAct")
      lib should include ("Config_MaxAct")

    it("CM_AI.st includes logarithmic scaling path with LN"):
      val lib = fileAt(aiProject, "cm_ai_library.st")
      lib should include ("LN(rec.Val_Eff)")

    it("CM_AI.st includes Tick_1s parameter"):
      val lib = fileAt(aiProject, "cm_ai_library.st")
      lib should include ("Tick_1s")

    it("CM_AI.st computes Fault_AlmNotClr as live OR of four latch flags"):
      val lib = fileAt(aiProject, "cm_ai_library.st")
      lib should include ("Fault_AlmLLLatched OR rec.Fault_AlmLLatched")
      lib should include ("Fault_AlmHLatched   OR rec.Fault_AlmHHLatched")

  // ── cm_ai_iolist.md ───────────────────────────────────────────────────────

  describe("CM_AI vertical slice — cm_ai_iolist.md"):

    it("has I/O List header and cell name"):
      val content = fileAt(aiProject, "cm_ai_iolist.md")
      content should include ("# I/O List — Analog Inputs (CM_AI)")
      content should include ("AiCell")

    it("lists each AI tag with its description"):
      val content = fileAt(aiProject, "cm_ai_iolist.md")
      content should include ("PT-01-01-01")
      content should include ("Feed Pressure")
      content should include ("PT-01-01-02")
      content should include ("Discharge Pressure")

    it("shows (unbound) when no binding is provided"):
      val content = fileAt(aiProject, "cm_ai_iolist.md")
      content should include ("(unbound)")

    it("shows channel address from binding when binding is present"):
      val b = IoMap(Map(pt1 -> IOAddress("%IW0.0.1"), pt2 -> IOAddress("%IW0.0.2")))
      val content = fileAt(SigmaProject(cells = Vector(aiCell), ioMap = Some(IoMaps.from(aiCell.name -> b))), "cm_ai_iolist.md")
      content should include ("%IW0.0.1")
      content should include ("%IW0.0.2")

  // ── Config param initialiser (M25.4) ──────────────────────────────────────

  describe("CM_AI vertical slice — configParams in initialiser"):

    it("does not emit extra config fields when configParams is empty"):
      val content = fileAt(aiProject, "cm_ai.st")
      // must end with the three standard string fields only
      content should include ("Config_ChannelAddr := '')")

    it("appends numeric config fields to the initialiser when configParams is set"):
      val aiWithConfig = PrimitiveCM(CmType.AI, pt1, "Feed Pressure",
        configParams = Map("Config_H" -> 75.0, "Config_HH" -> 90.0))
      val em      = EquipmentModule("EM-AI", "AI Test", controlModules = Vector(aiWithConfig, aiCm2))
      val unit    = ProcessUnit("U-AI", "AI Unit", ConditionCatalog(Map.empty), Vector(em),
                      Phases(PhaseModelKind.StateMachine, Vector.empty))
      val project = SigmaProject(cells = Vector(ProcessCell("AiCell", "AI Cell", Vector(unit))))
      val content = fileAt(project, "cm_ai.st")
      content should include ("Config_H := 75.0")
      content should include ("Config_HH := 90.0")

    it("emits Bool config fields as TRUE/FALSE not as numbers"):
      val aiWithBool = PrimitiveCM(CmType.AI, pt1, "Feed Pressure",
        configParams = Map("Config_AlmOn" -> 0.0, "Config_Enable_H" -> 0.0))
      val em      = EquipmentModule("EM-AI", "AI Test", controlModules = Vector(aiWithBool, aiCm2))
      val unit    = ProcessUnit("U-AI", "AI Unit", ConditionCatalog(Map.empty), Vector(em),
                      Phases(PhaseModelKind.StateMachine, Vector.empty))
      val project = SigmaProject(cells = Vector(ProcessCell("AiCell", "AI Cell", Vector(unit))))
      val content = fileAt(project, "cm_ai.st")
      content should include ("Config_AlmOn := FALSE")
      content should include ("Config_Enable_H := FALSE")
      content should not include "Config_AlmOn := 0"

    it("emits UInt config fields (Config_LLDelay) as integer literals"):
      val aiWithDelay = PrimitiveCM(CmType.AI, pt1, "Feed Pressure",
        configParams = Map("Config_HDelay" -> 5.0))
      val em      = EquipmentModule("EM-AI", "AI Test", controlModules = Vector(aiWithDelay, aiCm2))
      val unit    = ProcessUnit("U-AI", "AI Unit", ConditionCatalog(Map.empty), Vector(em),
                      Phases(PhaseModelKind.StateMachine, Vector.empty))
      val project = SigmaProject(cells = Vector(ProcessCell("AiCell", "AI Cell", Vector(unit))))
      val content = fileAt(project, "cm_ai.st")
      content should include ("Config_HDelay := 5")
      content should not include "Config_HDelay := 5.0"

    it("emits config fields in registry order"):
      val aiWithMulti = PrimitiveCM(CmType.AI, pt1, "Feed Pressure",
        configParams = Map("Config_HH" -> 95.0, "Config_H" -> 80.0))
      val em      = EquipmentModule("EM-AI", "AI Test", controlModules = Vector(aiWithMulti, aiCm2))
      val unit    = ProcessUnit("U-AI", "AI Unit", ConditionCatalog(Map.empty), Vector(em),
                      Phases(PhaseModelKind.StateMachine, Vector.empty))
      val project = SigmaProject(cells = Vector(ProcessCell("AiCell", "AI Cell", Vector(unit))))
      val content = fileAt(project, "cm_ai.st")
      // Config_H appears before Config_HH in registry order
      val hPos  = content.indexOf("Config_H := 80.0")
      val hhPos = content.indexOf("Config_HH := 95.0")
      hPos should be < hhPos

    describe("a REAL configuration value, in any JVM locale (SIGMA F_0176)"):
      val aiWithReals = PrimitiveCM(CmType.AI, pt1, "Feed Pressure",
        configParams = Map("Config_H" -> 1.5, "Config_HH" -> 0.25))
      val em      = EquipmentModule("EM-AI", "AI Test", controlModules = Vector(aiWithReals, aiCm2))
      val unit    = ProcessUnit("U-AI", "AI Unit", ConditionCatalog(Map.empty), Vector(em),
                      Phases(PhaseModelKind.StateMachine, Vector.empty))
      val project = SigmaProject(cells = Vector(ProcessCell("AiCell", "AI Cell", Vector(unit))))
      def underItalian[A](body: => A): A =
        val before = java.util.Locale.getDefault
        java.util.Locale.setDefault(java.util.Locale.ITALY)
        try body finally java.util.Locale.setDefault(before)
      it("is written with a decimal point and unrounded by ST"):
        val st = underItalian(fileAt(project, "cm_ai.st"))
        st should (include("Config_H := 1.5") and include("Config_HH := 0.25"))

    it("CMs without configParams are unaffected when a sibling has configParams"):
      val aiWithConfig = PrimitiveCM(CmType.AI, pt1, "Feed Pressure",
        configParams = Map("Config_H" -> 75.0))
      val em      = EquipmentModule("EM-AI", "AI Test", controlModules = Vector(aiWithConfig, aiCm2))
      val unit    = ProcessUnit("U-AI", "AI Unit", ConditionCatalog(Map.empty), Vector(em),
                      Phases(PhaseModelKind.StateMachine, Vector.empty))
      val project = SigmaProject(cells = Vector(ProcessCell("AiCell", "AI Cell", Vector(unit))))
      val content = fileAt(project, "cm_ai.st")
      // pt2 (aiCm2) has no configParams — its initialiser ends with the ChannelAddr field
      content should include ("Config_ChannelAddr := '')")
