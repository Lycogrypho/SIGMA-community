package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

class CmDoSliceSpec extends AnyFunSpec with Matchers:

  // ── Shared tags ───────────────────────────────────────────────────────────

  private val lsh = Tag("LSH-01-03-01")
  private val lt  = Tag("LT-01-03-01")
  private val ht  = Tag("HT-01-01-01")
  private val xv1 = Tag("XV-01-03-01")
  private val xv2 = Tag("XV-01-03-02")
  private val xv3 = Tag("XV-01-03-03")

  // ── Fixtures: cell with three DOs, three interlock kinds ─────────────────

  private val catalog = ConditionCatalog(Map(
    "lsh high"     -> Condition.Status(lsh),
    "lsh not high" -> Condition.Negate(Condition.Status(lsh)),
    "lt over min"  -> Condition.OverThreshold(lt, Threshold.Literal(10.0)),
    "lt below min" -> Condition.BelowThreshold(lt, Threshold.Literal(5.0))
  ))

  // ht:  AlwaysTrue (no interlock)
  private val heaterCm = PrimitiveCM(CmType.DO, ht,  "Heater")
  // xv1: permit = Status(lsh)             → Val_Interlock := NOT (LSH_01_03_01)
  private val inletCm  = PrimitiveCM(CmType.DO, xv1, "Inlet Valve",  ConditionRef("lsh high"))
  // xv2: permit = OverThreshold(lt, 10.0) → Val_Interlock := NOT ((LT_01_03_01 > 10.0))
  private val outletCm = PrimitiveCM(CmType.DO, xv2, "Outlet Valve", ConditionRef("lt over min"))

  private val tankEM   = EquipmentModule("EM-TK", "Tank", controlModules = Vector(heaterCm, inletCm, outletCm))
  private val tankUnit = ProcessUnit("U-TK", "Tank Unit", catalog, Vector(tankEM),
                           Phases(PhaseModelKind.StateMachine, Vector.empty))
  private val doCell    = ProcessCell("TankCell", "Tank Cell", Vector(tankUnit))
  private val doProject = SigmaProject(cells = Vector(doCell))

  // ── Fixtures: cell with NO DOs ────────────────────────────────────────────

  private val aiCm     = PrimitiveCM(CmType.AI, Tag("TT-01"), "Temp Sensor")
  private val noDoEM   = EquipmentModule("EM-AI", "AI Only", controlModules = Vector(aiCm))
  private val noDoUnit = ProcessUnit("U-AI", "AI Unit", ConditionCatalog(Map.empty), Vector(noDoEM),
                           Phases(PhaseModelKind.StateMachine, Vector.empty))
  private val noDoCell    = ProcessCell("AiCell", "AI Cell", Vector(noDoUnit))
  private val noDoProject = SigmaProject(cells = Vector(noDoCell))

  // ── Helpers ───────────────────────────────────────────────────────────────

  private def filesFor(proj: SigmaProject): Vector[GeneratedFile] = StGenerator.generate(proj)

  private def fileAt(proj: SigmaProject, pathSuffix: String): String =
    filesFor(proj)
      .find(_.path.endsWith(pathSuffix))
      .getOrElse(fail(s"no file ending with '$pathSuffix' in generated output"))
      .content

  // ── File emission ─────────────────────────────────────────────────────────

  describe("CM_DO vertical slice — file emission"):

    it("emits no CM_DO files when the cell has no DOs"):
      filesFor(noDoProject).count(_.path.contains("cm_do")) shouldBe 0

    it("emits exactly 3 CM_DO files when the cell has DOs"):
      val paths = filesFor(doProject).map(_.path)
      paths should contain("st/TankCell/cm_do_library.st")
      paths should contain("st/TankCell/cm_do.st")
      paths should contain("st/TankCell/cm_do_iolist.md")

    it("cm_do_library.st is the verbatim CM_DO template"):
      val lib = fileAt(doProject, "cm_do_library.st")
      lib should include ("FUNCTION_BLOCK FB_CM_DO")
      lib should include ("TYPE CM_DO")
      lib should include ("Val_Interlock")

    it("does not disturb globals.st — DO tags still declared there"):
      val globals = fileAt(doProject, "globals.st")
      globals should include ("HT_01_01_01")
      globals should include ("XV_01_03_01")

  // ── cm_do.st structure ────────────────────────────────────────────────────

  describe("CM_DO vertical slice — cm_do.st VAR_GLOBAL"):

    it("declares one CM_DO record per DO"):
      val content = fileAt(doProject, "cm_do.st")
      content should include ("HT_01_01_01 : CM_DO")
      content should include ("XV_01_03_01 : CM_DO")
      content should include ("XV_01_03_02 : CM_DO")

    it("initialises Config_Tag, Config_Desc, Config_ChannelAddr in each record"):
      val content = fileAt(doProject, "cm_do.st")
      content should include ("Config_Tag := 'HT-01-01-01'")
      content should include ("Config_Desc := 'Heater'")
      content should include ("Config_ChannelAddr := ''")

    it("fills Config_ChannelAddr from binding when a binding is present"):
      val b = IoMap(Map(ht -> IOAddress("%QX0.0.1"), xv1 -> IOAddress("%QX0.0.2"), xv2 -> IOAddress("%QX0.0.3")))
      val content = fileAt(SigmaProject(cells = Vector(doCell), ioMap = Some(IoMaps.from(doCell.name -> b))), "cm_do.st")
      content should include ("Config_ChannelAddr := '%QX0.0.1'")
      content should include ("Config_ChannelAddr := '%QX0.0.2'")
      content should include ("Config_ChannelAddr := '%QX0.0.3'")

  describe("CM_DO vertical slice — cm_do.st PROGRAM"):

    it("declares PROGRAM CM_DO_Scan with one FB_xxx per DO"):
      val content = fileAt(doProject, "cm_do.st")
      content should include ("PROGRAM CM_DO_Scan")
      content should include ("FB_HT_01_01_01 : FB_CM_DO")
      content should include ("FB_XV_01_03_01 : FB_CM_DO")
      content should include ("FB_XV_01_03_02 : FB_CM_DO")

    it("calls each FB with rec := record"):
      val content = fileAt(doProject, "cm_do.st")
      content should include ("FB_HT_01_01_01(rec := HT_01_01_01)")
      content should include ("FB_XV_01_03_01(rec := XV_01_03_01)")
      content should include ("FB_XV_01_03_02(rec := XV_01_03_02)")

    it("emits map_io output assignments writing Val_Act to _Q glue variable"):
      val content = fileAt(doProject, "cm_do.st")
      content should include ("HT_01_01_01_Q := HT_01_01_01.Val_Act;")
      content should include ("XV_01_03_01_Q := XV_01_03_01.Val_Act;")
      content should include ("XV_01_03_02_Q := XV_01_03_02.Val_Act;")

  // ── Interlock compilation ─────────────────────────────────────────────────

  describe("CM_DO vertical slice — interlock compiler"):

    it("AlwaysTrue → Val_Interlock := FALSE"):
      val content = fileAt(doProject, "cm_do.st")
      content should include ("HT_01_01_01.Val_Interlock := FALSE")

    it("Status(tag) → Val_Interlock := NOT (TAG)"):
      val content = fileAt(doProject, "cm_do.st")
      content should include ("XV_01_03_01.Val_Interlock := NOT (LSH_01_03_01)")

    it("OverThreshold(tag, Literal(v)) → Val_Interlock := NOT ((TAG > v))"):
      val content = fileAt(doProject, "cm_do.st")
      content should include ("XV_01_03_02.Val_Interlock := NOT ((LT_01_03_01 > 10.0))")

    it("Negate(Status(tag)) → Val_Interlock := NOT (NOT (TAG))"):
      val negCm   = PrimitiveCM(CmType.DO, xv3, "Drain Valve", ConditionRef("lsh not high"))
      val negEM   = EquipmentModule("EM-N", "Neg", controlModules = Vector(negCm))
      val negUnit = ProcessUnit("U-N", "Neg", catalog, Vector(negEM),
                      Phases(PhaseModelKind.StateMachine, Vector.empty))
      val negCell = ProcessCell("NegCell", "Neg", Vector(negUnit))
      val content = fileAt(SigmaProject(cells = Vector(negCell)), "cm_do.st")
      content should include ("XV_01_03_03.Val_Interlock := NOT (NOT (LSH_01_03_01))")

    it("BelowThreshold(tag, Literal(v)) → Val_Interlock := NOT ((TAG < v))"):
      val blCm   = PrimitiveCM(CmType.DO, xv3, "Low Valve", ConditionRef("lt below min"))
      val blEM   = EquipmentModule("EM-BL", "BL", controlModules = Vector(blCm))
      val blUnit = ProcessUnit("U-BL", "BL", catalog, Vector(blEM),
                     Phases(PhaseModelKind.StateMachine, Vector.empty))
      val blCell = ProcessCell("BlCell", "BL", Vector(blUnit))
      val content = fileAt(SigmaProject(cells = Vector(blCell)), "cm_do.st")
      content should include ("XV_01_03_03.Val_Interlock := NOT ((LT_01_03_01 < 5.0))")

    // F_0071 — this was FALSE, not blocked: an interlock that cannot be read has to block.
    it("unresolved ConditionRef → TRUE, blocked, with SIGMA:TODO comment"):
      val badCm   = PrimitiveCM(CmType.DO, xv3, "Bad Valve", ConditionRef("no-such-cond"))
      val badEM   = EquipmentModule("EM-BD", "Bad", controlModules = Vector(badCm))
      val badUnit = ProcessUnit("U-BD", "Bad", ConditionCatalog(Map.empty), Vector(badEM),
                      Phases(PhaseModelKind.StateMachine, Vector.empty))
      val badCell = ProcessCell("BadCell", "Bad", Vector(badUnit))
      val content = fileAt(SigmaProject(cells = Vector(badCell)), "cm_do.st")
      content should include ("XV_01_03_03.Val_Interlock := TRUE (* SIGMA:TODO unresolved condition ref: no-such-cond *);")

    // SIGMA F_0004 step 4 — this permitted unconditionally (`TRUE (* SIGMA:TODO … *)`) until
    // the variable existed. An interlock reads the EM's RETAIN variable.
    def paramContent(ref: String): String =
      val paramCm   = PrimitiveCM(CmType.DO, xv3, "Param Valve", ConditionRef("param-thresh"))
      val paramCat  = ConditionCatalog(Map("param-thresh" -> Condition.OverThreshold(lt, Threshold.Param(ParamRef(ref)))))
      val paramEM   = EquipmentModule("EM-P", "P", parameters = Vector(Parameter("MinLevel", "%", 0, 100)),
                        controlModules = Vector(paramCm))
      val paramUnit = ProcessUnit("U-P", "P", paramCat, Vector(paramEM),
                        Phases(PhaseModelKind.StateMachine, Vector.empty))
      val paramCell = ProcessCell("PCell", "P", Vector(paramUnit))
      fileAt(SigmaProject(cells = Vector(paramCell)), "cm_do.st")

    it("Param-based threshold → compares against the EM parameter's variable"):
      paramContent("EM-P.MinLevel") should include ("XV_01_03_03.Val_Interlock := NOT ((LT_01_03_01 > U_P_EM_P_MinLevel))")

    it("a parameter that resolves nowhere denies, with SIGMA:TODO comment"):
      paramContent("MinLevel") should include ("XV_01_03_03.Val_Interlock := NOT (FALSE (* SIGMA:TODO unknown parameter 'MinLevel' *))")

    // SIGMA F_0132 — this permitted unconditionally (`TRUE (* SIGMA:TODO … *)`) until the unit had a clock.
    it("temporal condition (Clock) → compares the unit's clock with the period"):
      val clkCm   = PrimitiveCM(CmType.DO, xv3, "Clk Valve", ConditionRef("clock"))
      val clkCat  = ConditionCatalog(Map("clock" -> Condition.Clock(Duration(1000L))))
      val clkEM   = EquipmentModule("EM-C", "C", controlModules = Vector(clkCm))
      val clkUnit = ProcessUnit("U-C", "C", clkCat, Vector(clkEM),
                      Phases(PhaseModelKind.StateMachine, Vector.empty))
      val clkCell = ProcessCell("ClkCell", "C", Vector(clkUnit))
      val content = fileAt(SigmaProject(cells = Vector(clkCell)), "cm_do.st")
      content should include ("XV_01_03_03.Val_Interlock := NOT ((U_C_ElapsedMs >= 1000))")

  // ── cm_do_iolist.md ───────────────────────────────────────────────────────

  describe("CM_DO vertical slice — cm_do_iolist.md"):

    it("has I/O List header and cell name"):
      val content = fileAt(doProject, "cm_do_iolist.md")
      content should include ("# I/O List — Digital Outputs (CM_DO)")
      content should include ("TankCell")

    it("lists each DO tag with its description"):
      val content = fileAt(doProject, "cm_do_iolist.md")
      content should include ("HT-01-01-01")
      content should include ("Heater")
      content should include ("XV-01-03-01")
      content should include ("Inlet Valve")

    it("marks AlwaysTrue interlock as AlwaysTrue in permit column"):
      val content = fileAt(doProject, "cm_do_iolist.md")
      content should include ("AlwaysTrue")

    it("emits compiled permit expression for condition-based interlock"):
      val content = fileAt(doProject, "cm_do_iolist.md")
      content should include ("LSH_01_03_01")

    // F_0072 — each was written as it was, so a "|" added a column and a line break ended the table.
    it("keeps a text with a | or a line break in its own cell"):
      val valve = PrimitiveCM(CmType.DO, Tag("XV-1"), "Fill | drain\nvalve", ConditionRef("a|b"))
      val level = PrimitiveCM(CmType.DI, Tag("LS-1"), "High | low")
      val unit  = ProcessUnit("U-MD", "Md", ConditionCatalog(Map.empty),
        Vector(EquipmentModule("EM-MD", "Md", controlModules = Vector(valve, level))),
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      val b       = IoMap(Map(valve.tag -> IOAddress("Q|1"), level.tag -> IOAddress("I|1")))
      val project = SigmaProject(cells = Vector(ProcessCell("MdCell", "Md", Vector(unit))), ioMap = Some(IoMaps.from("MdCell" -> b)))
      fileAt(project, "cm_do_iolist.md").linesIterator.toVector.last shouldBe
        "| XV-1 | Fill \\| drain valve | Q\\|1 | (unresolved: a\\|b) |"
      fileAt(project, "cm_di_iolist.md").linesIterator.toVector.last shouldBe
        "| LS-1 | High \\| low | I\\|1 |"

    it("shows (unbound) when no binding is provided"):
      val content = fileAt(doProject, "cm_do_iolist.md")
      content should include ("(unbound)")

    it("shows channel address from binding when binding is present"):
      val b = IoMap(Map(ht -> IOAddress("%QX0.0.1"), xv1 -> IOAddress("%QX0.0.2"), xv2 -> IOAddress("%QX0.0.3")))
      val content = fileAt(SigmaProject(cells = Vector(doCell), ioMap = Some(IoMaps.from(doCell.name -> b))), "cm_do_iolist.md")
      content should include ("%QX0.0.1")
