package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** The ST templates: what ships and what each declares. */
class CmTemplatesSpec extends AnyFunSpec with Matchers:

  describe("CmTemplates.exists"):

    it("returns true for DO (template ships in the JAR)"):
      assert(CmTemplates.exists("DO"))

    it("returns true for DI (template ships in the JAR)"):
      assert(CmTemplates.exists("DI"))

    it("returns true for AO (template ships in the JAR)"):
      assert(CmTemplates.exists("AO"))

    it("returns true for AI (template ships in the JAR)"):
      assert(CmTemplates.exists("AI"))

    it("returns false for an unknown type"):
      assert(!CmTemplates.exists("UNKNOWN"))

  describe("CmTemplates.load"):

    it("loads the CM_DO template without throwing"):
      val content = CmTemplates.load("DO")
      assert(content.nonEmpty)

    it("CM_DO template declares the CM_DO struct"):
      val content = CmTemplates.load("DO")
      assert(content.contains("TYPE CM_DO"))
      assert(content.contains("END_STRUCT"))
      assert(content.contains("END_TYPE"))

    it("CM_DO template declares the FB_CM_DO function block"):
      val content = CmTemplates.load("DO")
      assert(content.contains("FUNCTION_BLOCK FB_CM_DO"))
      assert(content.contains("END_FUNCTION_BLOCK"))

    it("CM_DO template declares the eDiagAlarmState enum"):
      val content = CmTemplates.load("DO")
      assert(content.contains("TYPE eDiagAlarmState"))
      assert(content.contains("Diag_Inactive"))
      assert(content.contains("Diag_Active"))

    it("CM_DO template includes all mandatory UDT fields"):
      val content = CmTemplates.load("DO")
      Seq(
        "Val_Interlock", "Val_Act", "Val_Eff",
        "Config_Invert", "Config_AlmOn", "Config_DiagInterlock",
        "Status_Enabled", "Status_Auto", "Status_SimEnabled",
        "Fault_AlmDiagCond", "Fault_AlmMismatchCond", "Fault_AlmDiag",
        "Fault_AlmNotAckd", "Fault_AlmNotClr", "Fault_AlmDiagLatched",
        "Diag_State"
      ).foreach(field => assert(content.contains(field), s"missing field: $field"))

    it("CM_DO template includes the diagnostic state machine"):
      val content = CmTemplates.load("DO")
      assert(content.contains("CASE rec.Diag_State OF"))
      assert(content.contains("END_CASE"))

    it("throws for a missing template"):
      assertThrows[IllegalArgumentException]:
        CmTemplates.load("NOEXIST")

  // SIGMA F_0160 — the template's structure is read here, beside the templates, and Logix's port
  // builds on it: the cut of the shared code's edge to the Rockwell backend.
  describe("reading an ST template"):

    it("lists an FB's variable sections in order, comments removed"):
      val fb = CmTemplates.fbBody(
        """FUNCTION_BLOCK FB_X
          |VAR_INPUT Tick_1s : BOOL; (* tick *) END_VAR
          |VAR_IN_OUT rec : CM_X; END_VAR
          |VAR n : INT := 2; END_VAR
          |n := n + 1;
          |END_FUNCTION_BLOCK""".stripMargin)
      fb.map(CmTemplates.fbSections) shouldBe Some(Vector(
        "VAR_INPUT"  -> Vector(("Tick_1s", "BOOL", None)),
        "VAR_IN_OUT" -> Vector(("rec", "CM_X", None)),
        "VAR"        -> Vector(("n", "INT", Some("2")))))
