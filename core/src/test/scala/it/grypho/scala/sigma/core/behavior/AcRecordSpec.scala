package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.util.UUID

/** SIGMA F_0096 step 1 — the `CM_AC` record: one list of members, each contract member at one role
  * path, the addresses the ACA configuration's sample names, and the configuration's initial
  * values. */
class AcRecordSpec extends AnyFunSpec with Matchers:

  private def in(alias: String, tag: String) = AcInput(alias, CmRef(Tag(tag)), "bar")
  private def out(alias: String, tag: String) = AcOutput(alias, CmRef(Tag(tag)), "%")

  /** The ACA configuration's sample controller: four inputs, the pilot plant's. */
  private val sample = AcConfig(
    identity = AcId(UUID.fromString("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57")), kind = "mpc", aca = "UF-edge-1",
    inputs = Vector(in("PT1", "PT-01"), in("PT2", "PT-02"), in("FT1", "FT-01"), in("FT2", "FT-02")),
    cvs = Vector(
      AcCv("Permeate", "m3/h", Map("FT2" -> 1.0)),
      AcCv("Feed", "m3/h", Map("FT1" -> 1.0)),
      AcCv("dP", "bar", Map("PT1" -> 1.0, "PT2" -> -1.0), AcCvRole.Upper, learnUpper = Some(1.2))),
    outputs = Vector(out("P1", "P-01"), out("FCV1", "FCV-01"), out("FCV2", "FCV-02")))

  // The addresses against AIACE's own sample file are checked where the contract is installed.

  describe("the members"):

    it("are named once each, every slot member once per slot of the capacity"):
      val names = AcRecord.members.map(_._1)
      names.distinct.size shouldBe names.size
      val perSlot = AcRecord.inputMembers.size + AcRecord.cvMembers.size + AcRecord.outputMembers.size
      names.size shouldBe AcRecord.scalars.size + AcContract.Capacity * perSlot
      names should contain allOf ("Input1_Value", "Input5_Value", "Cv3_LearnUpper", "Output5_DeadBand")
      names should not contain "Input6_Value"
      AcRecord.find("Output2_Target").map(_.section) shouldBe Some(AcSection.AcaWrites)

    it("give each parameter a staged copy, and nothing else one"):
      val params = AcRecord.members.filter(_._2.section == AcSection.Parameters).map(_._1).filterNot(_ == "Param_Revision")
      AcRecord.members.filter(_._2.section == AcSection.Staged).map(_._1) shouldBe params.map(AcRecord.staged)

    it("spell every flag BOOL, every counter and code DINT, every value REAL"):
      AcRecord.find("Excitation_Allowed").map(_.plcType) shouldBe Some(AcPlcType.Bool)
      AcRecord.find("Config_Checksum").map(_.plcType) shouldBe Some(AcPlcType.Dint)
      AcRecord.find("Event_Code").map(_.plcType) shouldBe Some(AcPlcType.Dint)
      AcRecord.find("Model_Fitness").map(_.plcType) shouldBe Some(AcPlcType.Real)

  describe("the addresses"):

    it("hold a range's two ends at two paths, .lo and .hi (contract 2.0)"):
      AcRecord.addresses(sample).filter(_.path.startsWith("output.FCV1.learnBand")) shouldBe Vector(
        AcAddress("output.FCV1.learnBand.lo", "Output2_LearnLo"),
        AcAddress("output.FCV1.learnBand.hi", "Output2_LearnHi"))
      AcRecord.addresses(sample).find(_.path == "cv.dP.learnLimit") shouldBe
        Some(AcAddress("cv.dP.learnLimit", "Cv3_LearnUpper"))

    it("give a within CV its two limits and the learning limits it has, per side (SIGMA F_0104)"):
      val w = sample.copy(cvs = Vector(AcCv("W", "bar", Map("PT1" -> 1.0), AcCvRole.Within, learnLower = Some(1.0))))
      AcRecord.addresses(w).filter(_.path.startsWith("cv.")).map(a => a.path -> a.member) shouldBe Vector(
        "cv.W.lower" -> "Cv1_Lower", "cv.W.upper" -> "Cv1_Upper", "cv.W.range.lo" -> "Cv1_RangeLo",
        "cv.W.range.hi" -> "Cv1_RangeHi", "cv.W.learnLimit.lower" -> "Cv1_LearnLower")

  describe("the configuration's values"):

    it("set the checksum, Ts, the slots in use and each slot's parameters with their staged copies"):
      val a = sample.copy(ts = 3, outputs = Vector(AcOutput("P1", CmRef(Tag("P-01")), "%", AcRange(10, 90), 2.5,
        AcRange(20, 80), 0.25)))
      val v = AcRecord.initial(a, -1454032872)
      v("Config_Checksum") shouldBe -1454032872.0
      (v("Config_Ts"), v("Config_Inputs"), v("Config_Cvs"), v("Config_Outputs")) shouldBe (3.0, 4.0, 3.0, 1.0)
      (v("Output1_RangeLo"), v("Edit_Output1_RangeHi"), v("Output1_Rate"), v("Edit_Output1_LearnLo"),
        v("Output1_DeadBand")) shouldBe (10.0, 90.0, 2.5, 20.0, 0.25)
      (v("Cv3_LearnUpperOn"), v("Cv3_LearnLowerOn"), v("Cv3_LearnUpper"), v("Edit_Cv3_LearnUpper")) shouldBe
        (1.0, 0.0, 1.2, 1.2)
      v.keySet.foreach(k => withClue(k)(AcRecord.find(k) should not be empty))
      v.keySet should not contain "Output2_RangeLo"

    it("combine each CV's terms over its inputs' slots"):
      AcRecord.terms(sample) shouldBe Vector(Vector(1.0 -> 4), Vector(1.0 -> 3), Vector(1.0 -> 1, -1.0 -> 2))
