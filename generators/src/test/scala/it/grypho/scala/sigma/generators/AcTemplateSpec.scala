package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0096 step 3 - the `CM_AC` templates: the record is `AcRecord`'s, the per-slot logic one copy
  * per slot of the capacity, and the logic's exact lines where safety lives. */
class AcTemplateSpec extends AnyFunSpec with Matchers:

  private lazy val st   = CmTemplates.load("AC", "st")
  private def lines(text: String) = text.linesIterator.map(_.trim).toVector

  describe("the expansion"):

    it("leaves no marker and no slot placeholder in the ST template"):
      Seq(st).foreach { t =>
        t should not include "SIGMA:"
        t should not include "{n}"
      }

    it("declares AcRecord's members, each once, behind the four descriptive texts"):
      lines(st) should contain("Config_Checksum          : DINT  := 0;  (* CRC-32 of the controller's entry (SIGMA F_0098) *)")
      lines(st) should contain("Output5_RangeHi          : REAL  := 100.0;")
      // The installed contract's major: none on the open side alone (SIGMA F_0166).
      lines(st) should contain(s"Config_ContractMajor     : DINT  := ${AcContract.Major};  (* the contract major SIGMA generated against *)")
      st should include("Config_Tag           : STRING  := '';")

    it("repeats a slot block once per slot of the capacity, in order"):
      val copies = lines(st).filter(l => l.startsWith("rec.Input") && l.contains("_Value := rec.Input"))
      copies shouldBe (1 to AcContract.Capacity).map(n => s"rec.Input${n}_Value := rec.Input${n}_Live;")

  describe("the logic"):

    it("publishes every Ts on the one-second tick, advancing plc.cycle"):
      CmTemplates.takesTick(CmType.AC) shouldBe true
      lines(st) should contain inOrder ("IF rec.Pace_Elapsed >= rec.Config_Ts THEN", "rec.Pace_Elapsed := 0;",
        "Publish := TRUE;", "IF Publish THEN", "rec.Input1_Value := rec.Input1_Live;", "rec.Plc_Cycle := rec.Plc_Cycle + 1;")

    it("is active only in a mode, in Auto, with a fresh ACA of SIGMA's major refusing nothing"):
      lines(st) should contain("rec.Status_Active := (rec.Mode <> 0) AND (rec.Station = 0) AND NOT Stale AND NOT ContractBad AND (rec.Status_Refusal = 0);")
      lines(st) should contain("ContractBad := (rec.Aca_Contract < rec.Config_ContractMajor * 100) OR (rec.Aca_Contract >= rec.Config_ContractMajor * 100 + 100);")
      lines(st) should contain("rec.Val_Eff := rec.Status_Active;")

    it("takes the targets in the scan aca.cycle changes"):
      lines(st) should contain inOrder ("IF rec.Aca_Cycle <> rec.Prev_AcaCycle THEN", "rec.Prev_AcaCycle := rec.Aca_Cycle;",
        "rec.Output1_Taken := rec.Output1_Target;", "rec.Output5_Taken := rec.Output5_Target;")

    it("clamps, dead-bands and rate-limits an output while active, and tracks its AO while not"):
      lines(st) should contain inOrder ("IF rec.Status_Phase = 2 THEN", "Lo := rec.Output2_LearnLo;", "Lo := rec.Output2_RangeLo;",
        "IF (Delta > rec.Output2_DeadBand) OR (Delta < -rec.Output2_DeadBand) THEN", "IF rec.Output2_Rate <= 0.0 THEN",
        "rec.Output2_Applied := Want;", "ELSIF Tick_1s THEN", "Delta := rec.Output2_Rate;",
        "rec.Output2_Applied := rec.Output2_Applied + Delta;", "rec.Output2_Applied := rec.Output2_AoValue;")

    it("applies a staged edit whole, or refuses it with an alarm"):
      lines(st) should contain inOrder ("IF rec.Commands_ParamApply AND NOT rec.Prev_ParamApply THEN",
        "IF NOT (rec.Edit_Input4_RangeLo < rec.Edit_Input4_RangeHi) THEN", "IF Valid THEN",
        "rec.Output1_DeadBand := rec.Edit_Output1_DeadBand;", "rec.Param_Revision := rec.Param_Revision + 1;",
        "rec.Fault_ParamRefused := TRUE;")

    it("latches a model change that neither a request, a Learn, the PLC's own edit nor an allowed tuning explains"):
      lines(st) should contain inOrder (
        "IF (rec.Model_Version <> rec.Prev_ModelVersion) AND (rec.Autotune_Answered = rec.Prev_AutotuneAnswered)",
        "AND (rec.Restore_Answered = rec.Prev_RestoreAnswered)",
        "AND (rec.Status_Mode <> 1) AND (rec.Status_Mode <> 3)",
        "AND ((rec.Event_Count = rec.Prev_EventCount)",
        "OR ((rec.Event_Code <> 19) AND ((rec.Event_Code <> 12) OR NOT rec.Adaptation_Allowed))) THEN",
        "rec.Fault_ModelUnasked := TRUE;", "rec.Prev_EventCount := rec.Event_Count;")

    it("advances a request counter once per rising edge of its command"):
      lines(st) should contain inOrder ("IF rec.Commands_Autotune AND NOT rec.Prev_Autotune THEN",
        "rec.Autotune_Request := rec.Autotune_Request + 1;", "rec.Prev_Autotune := rec.Commands_Autotune;",
        "rec.Commands_Autotune := FALSE;")
