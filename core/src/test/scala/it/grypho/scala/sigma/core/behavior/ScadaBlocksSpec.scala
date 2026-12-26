package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0066 — the SCADA blocks: each unit's pair, the controller's own, their names and what
  * each member mirrors (SIGMA DesignNotes §5.59). */
class ScadaBlocksSpec extends AnyFunSpec with Matchers:

  private def cm(t: CmType, tag: String) = PrimitiveCM(t, Tag(tag), "", ConditionRef.AlwaysTrue, Map.empty)

  private val dose  = Parameter("dose", "kg", 0.0, 100.0)
  private val inner = EquipmentModule("EM-IN", "inner", controlModules = Vector(cm(CmType.DO, "XV-02")))
  private val tank  = EquipmentModule("EM-01", "tank", parameters = Vector(Parameter("max", "%", 0.0, 100.0)),
    controlModules = Vector(cm(CmType.AI, "LT-01"), cm(CmType.DO, "XV-01"),
      CM_V2S(Tag("XV-09"), Tag("ZS-09"), "inlet")),
    equipmentModules = Vector(inner))
  private val charge = Phase("Charge", execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat(), parameters = Vector(dose))
  private val u1 = ProcessUnit("U-01", "u", ConditionCatalog(Map.empty), Vector(tank),
    Phases(PhaseModelKind.StateMachine, Vector(charge)), controller = Some("PLC-1"))
  private val u2 = ProcessUnit("U-02", "u", ConditionCatalog(Map.empty),
    Vector(EquipmentModule("EM-02", "pump", controlModules = Vector(cm(CmType.DO, "P-02")))),
    Phases(PhaseModelKind.StateMachine, Vector.empty), controller = Some("PLC-2"))
  private val cells = Vector(ProcessCell("A", "a", Vector(u1, u2)))
  private val ids   = Map("PLC-1" -> "PL1", "PLC-2" -> "PL2")

  describe("names"):
    it("follows the interfaces' rule, the SCADA being the end with ID SCADA"):
      ScadaBlocks.all(cells, ids, Vector.empty, Vector.empty).map(b => (b.name, b.direction)) shouldBe Vector(
        ("PL1_SCADA_U_01", ScadaDirection.ToScada), ("SCADA_PL1_U_01", ScadaDirection.FromScada),
        ("PL2_SCADA_U_02", ScadaDirection.ToScada), ("SCADA_PL2_U_02", ScadaDirection.FromScada))

    it("names a controller without an ID by its normalised name"):
      ScadaBlocks.all(cells, Map.empty, Vector.empty, Vector.empty).head.name shouldBe "PLC_1_SCADA_U_01"

  describe("the block the SCADA reads"):
    val members = ScadaBlocks.toScadaMembers(u1)
    it("mirrors modules, inner ones and composite channels included, EM states, the unit and its parameters"):
      members.map(_.name) shouldBe Vector(
        "CM_LT_01", "CM_LT_01_Enabled", "CM_LT_01_AlmLL", "CM_LT_01_AlmL", "CM_LT_01_AlmH", "CM_LT_01_AlmHH",
        "CM_XV_01", "CM_XV_01_Enabled", "CM_XV_01_Auto", "CM_XV_01_AlmDiag",
        "CM_XV_09", "CM_ZS_09",
        "CM_XV_02", "CM_XV_02_Enabled", "CM_XV_02_Auto", "CM_XV_02_AlmDiag",
        "EM_EM_01_State", "EM_EM_01_EM_IN_State", "UnitState", "UnitModeCurrent",
        "PAR_Charge_dose", "PAR_EM_01_max")

    it("types each member and says what it mirrors"):
      val byName = members.map(m => m.name -> m).toMap
      byName("CM_LT_01") shouldBe ScadaMember("CM_LT_01", ScadaType.Real, ScadaSource.ModuleValue("LT-01"))
      byName("CM_XV_01_Auto").source shouldBe ScadaSource.ModuleMember("XV-01", "Status_Auto")
      byName("EM_EM_01_EM_IN_State").source shouldBe ScadaSource.EmState("EM-01/EM-IN")
      byName("PAR_EM_01_max").source shouldBe ScadaSource.EmParam("EM-01", "max")

    it("has no unit state for a unit without phases"):
      ScadaBlocks.toScadaMembers(u2).map(_.name) should not contain "UnitState"

  describe("a block with no member"):
    it("is none: a unit with no output, parameter or phase has no block the SCADA writes"):
      val sensor = u2.copy(equipmentModules = Vector(EquipmentModule("EM-02", "s", controlModules = Vector(cm(CmType.DI, "LS-02")))))
      ScadaBlocks.all(Vector(ProcessCell("A", "a", Vector(sensor))), ids, Vector.empty, Vector.empty).map(_.name) shouldBe
        Vector("PL2_SCADA_U_02")

  describe("the block the SCADA writes"):
    it("carries parameters, the PackTags requests and each output module's commands, never an output"):
      val members = ScadaBlocks.fromScadaMembers(u1)
      members.map(_.name) shouldBe Vector(
        "PAR_Charge_dose", "PAR_EM_01_max",
        "UnitMode", "UnitModeChangeRequest", "CntrlCmd", "CmdChangeRequest",
        "CM_XV_01_EnableCmd", "CM_XV_01_DisableCmd", "CM_XV_01_AutoCmd", "CM_XV_01_ManCmd", "CM_XV_01_ManIn",
        "CM_XV_01_AlmAck", "CM_XV_01_AlmClr",
        "CM_XV_02_EnableCmd", "CM_XV_02_DisableCmd", "CM_XV_02_AutoCmd", "CM_XV_02_ManCmd", "CM_XV_02_ManIn",
        "CM_XV_02_AlmAck", "CM_XV_02_AlmClr")
      members.map(_.source).collect { case s: ScadaSource.ModuleValue => s } shouldBe empty

  // SIGMA F_0097 — a CM_AC's record at the SCADA's addresses, which the ACA reaches too (SIGMA DesignNotes J.3).
  describe("an advanced controller"):
    val ac = AcConfig(AcId.random(), "mpc", "edge-1", ts = 2,
      inputs = Vector(AcInput("L", CmRef(Tag("LT-01")), "%")),
      cvs = Vector(AcCv("Lv", "%", Map("L" -> 1.0), AcCvRole.Upper, learnUpper = Some(0.5))),
      outputs = Vector(AcOutput("S", CmRef(Tag("SC-01")), "%")))
    val unit = u2.copy(equipmentModules = Vector(EquipmentModule("EM-02", "skid", controlModules = Vector(
      cm(CmType.AI, "LT-01"), cm(CmType.AO, "SC-01"), PrimitiveCM(CmType.AC, Tag("AC-01"), "ctl", ac = Some(ac))))))
    val reads  = ScadaBlocks.toScadaMembers(unit).filter(_.name.startsWith("CM_AC_01"))
    val writes = ScadaBlocks.fromScadaMembers(unit).filter(_.name.startsWith("CM_AC_01"))

    it("gives the SCADA and the ACA to read every addressed member the PLC holds, for the slots in use"):
      reads.map(_.name) should contain allOf ("CM_AC_01_Config_Checksum", "CM_AC_01_Param_Revision",
        "CM_AC_01_Plc_Heartbeat", "CM_AC_01_Plc_Cycle", "CM_AC_01_Mode", "CM_AC_01_Input1_Value",
        "CM_AC_01_Input1_RangeLo", "CM_AC_01_Cv1_Limit", "CM_AC_01_Cv1_LearnUpper", "CM_AC_01_Output1_Applied",
        "CM_AC_01_Output1_Rate", "CM_AC_01_AcaStale")
      Vector("CM_AC_01_Input2_Value", "CM_AC_01_Cv1_Setpoint", "CM_AC_01_Cv1_LearnLower", "CM_AC_01_Output1_Target",
        "CM_AC_01_Pace_Elapsed").foreach(x => reads.map(_.name) should not contain x)

    it("types each as the record does, and mirrors it as the record's member"):
      val byName = reads.map(m => m.name -> m).toMap
      byName("CM_AC_01_Config_Checksum") shouldBe
        ScadaMember("CM_AC_01_Config_Checksum", ScadaType.Int, ScadaSource.ModuleMember("AC-01", "Config_Checksum"))
      byName("CM_AC_01_Output1_Rate").dataType shouldBe ScadaType.Real

    it("lets the ACA write its own members, and the SCADA the staged edit, its apply and the acknowledge"):
      writes.map(_.name) should contain allOf ("CM_AC_01_Aca_Heartbeat", "CM_AC_01_Aca_Cycle",
        "CM_AC_01_Output1_Target", "CM_AC_01_Status_Refusal", "CM_AC_01_Edit_Output1_Rate",
        "CM_AC_01_Edit_Cv1_LearnUpper", "CM_AC_01_ParamApply", "CM_AC_01_AlmAck")
      Vector("CM_AC_01_Reset", "CM_AC_01_Mode", "CM_AC_01_Edit_Cv1_LearnLower", "CM_AC_01_Autotune")
        .foreach(x => writes.map(_.name) should not contain x)
      writes.find(_.name == "CM_AC_01_Aca_Cycle").map(_.source) shouldBe
        Some(ScadaSource.ModuleCommand("AC-01", "Aca_Cycle"))

    it("marks the staged edit and its apply as a signed change, nothing else"):
      writes.filter(_.signed).map(_.name).toSet shouldBe
        writes.map(_.name).filter(n => n.startsWith("CM_AC_01_Edit_") || n == "CM_AC_01_ParamApply").toSet
      (reads ++ writes).count(_.signed) should be > 0
      reads.exists(_.signed) shouldBe false

  describe("the controller's own block"):
    it("holds every interface status of its controller, and exists only where there is one"):
      val level  = Interface("Level", "PLC-1", Vector("PLC-2"))
      val blocks = ScadaBlocks.all(cells, ids, Vector(level), Vector.empty).filter(_.unit.isEmpty)
      blocks.map(b => (b.name, b.controller, b.members.map(_.name))) shouldBe Vector(
        ("PL2_SCADA", "PLC-2", Vector("PL1_PL2_Level_CommLost", "PL1_PL2_Level_VersionMismatch")))

  describe("member names (SIGMA F_0179)"):
    def unitOf(cms: ControlModule*) = Vector(ProcessCell("B", "b", Vector(ProcessUnit("U-03", "u",
      ConditionCatalog(Map.empty), Vector(EquipmentModule("EM-03", "x", controlModules = cms.toVector)),
      Phases(PhaseModelKind.StateMachine, Vector.empty)))))
    def scadaErrors(cs: Vector[ProcessCell]) =
      Validate.controllers(cs, Vector.empty).map(_.message).filter(_.contains("SCADA"))

    it("refuses two members of one block with one name, naming what each mirrors"):
      val errs = scadaErrors(unitOf(cm(CmType.DO, "P1"), cm(CmType.AI, "P1_Auto")))
      errs should have size 1
      errs.head should (include("B/U-03") and include("'CM_P1_Auto'") and include("the block the SCADA reads") and
        include("module 'P1_Auto''s value") and include("module 'P1''s Status_Auto"))

    it("refuses two members apart only by case"):
      val errs = scadaErrors(unitOf(cm(CmType.DO, "P1"), cm(CmType.AI, "p1_auto")))
      errs should have size 1
      errs.head should (include("'CM_P1_Auto' / 'CM_p1_auto'") and include("module 'p1_auto''s value"))

    it("passes blocks whose members are all distinct"):
      scadaErrors(cells) shouldBe empty

    it("leaves one tag declared twice, as an unbound class instance has, to the tag checks"):
      scadaErrors(unitOf(cm(CmType.DO, "P1"), cm(CmType.DO, "P1"))) shouldBe empty

  describe("the reserved ID"):
    it("is refused to a controller"):
      val decls = Vector(ControllerDecl("PLC-1", Some("scada"), Some(PlcBrand.Siemens)))
      Interfaces.validate(cells, decls, Vector.empty).map(_.message).mkString should include("reserved for the SCADA")
