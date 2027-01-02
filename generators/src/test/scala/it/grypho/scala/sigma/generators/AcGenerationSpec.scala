package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.testkit.AcGenerationFixture.*

/** SIGMA F_0096 step 6 - a `CM_AC` in each backend: its library and record, the configuration's values
  * in its initialiser (the checksum the ACA's file will carry), its inputs, CVs and AO values
  * wired before its FB call, the tick, the one scan order, both ST and TIA layouts.
  *
  * Called on the backends directly; steps 4 and 5 (below) close the chain to the AO and the EM's
  * commands. */
class AcGenerationSpec extends AnyFunSpec with Matchers:

  it("validates"):
    project.validate.isRight shouldBe true

  describe("Structured Text"):

    lazy val files = withChecksum(StGenerator.generate(project))

    it("emits the library and the scan, and no I/O list"):
      files.map(_.path) should contain allOf ("st/Cell/cm_ac_library.st", "st/Cell/cm_ac.st")
      files.map(_.path) should not contain "st/Cell/cm_ac_iolist.md"
      at(files, "cm_ac_library.st") should include("FUNCTION_BLOCK FB_CM_AC")

    it("initialises the record retentively with the configuration's values, the checksum the ACA's file carries"):
      val rec = at(files, "cm_ac.st")
      rec should include("VAR_GLOBAL RETAIN\n    AC_01 : CM_AC := (Config_Tag := 'AC-01'")
      rec should include(s"Config_Checksum := $sum, ")
      rec should include("Config_Ts := 2, ")
      rec should include("Config_Inputs := 2, Config_Cvs := 1, Config_Outputs := 1")
      rec should include("Output1_RangeLo := 10.0, Output1_RangeHi := 90.0, Output1_Rate := 2.5, Output1_LearnLo := 20.0, " +
        "Output1_LearnHi := 80.0, Output1_DeadBand := 0.25")
      rec should include("Cv1_LearnUpperOn := TRUE")
      rec should include("Edit_Cv1_LearnUpper := 4.5")

    it("wires each input, CV and AO value before its FB call, and gives it the tick"):
      val rec = at(files, "cm_ac.st")
      rec should include("AC_01.Input1_Live := PT_01.Val_Act;  (* input 'PT1' reads 'PT-01' *)")
      rec should include("AC_01.Input2_Live := PT_02.Val_Act;  (* input 'PT2' reads 'PT-02' *)")
      rec should include("AC_01.Cv1_Live := 1.0 * AC_01.Input1_Live - 1.0 * AC_01.Input2_Live;  (* CV 'dP' *)")
      rec should include("AC_01.Output1_AoValue := P_01.Val_Eff;  (* output 'P1' drives 'P-01' *)")
      rec should include("FB_AC_01(rec := AC_01, Tick_1s := Tick_1s);")
      rec.indexOf("AC_01.Output1_AoValue") should be < rec.indexOf("FB_AC_01(rec")

    it("scans the inputs, then the controller, then the outputs"):
      val config = at(files, "configuration.st")
      val order  = Vector("CM_AI_Scan", "CM_AC_Scan", "CM_AO_Scan").map(n => config.indexOf(s"WITH Main : $n;"))
      order.forall(_ >= 0) shouldBe true
      order shouldBe order.sorted

    it("keeps the layout's array, the configuration in each element"):
      val rec = at(withChecksum(StGenerator.generate(project, GenerateOptions(CmLayout.Batched))), "cm_ac.st")
      rec should include("CM_AC_Recs : ARRAY[1..1] OF CM_AC := [")
      rec should include(s"Config_Checksum := $sum, ")
      rec should include("CM_AC_Recs[IDX_AC_01].Input1_Live := CM_AI_Recs[IDX_PT_01].Val_Act;")

  // SIGMA F_0098 step 3: a controller laid out under its controller's name keeps its cell's in the
  // checksum, as the simulation and the ACA's file compute it.
  describe("on a declared controller"):

    import OnController.*

    it("validates"):
      onPlc.validate.isRight shouldBe true

    it("in every backend"):
      at(withChecksum(StGenerator.generate(onPlc)), "st/PLC1/cm_ac.st") should include(s"Config_Checksum := $named, ")

  // SIGMA F_0096 step 4 (DECISION A): a state hands the AO to the controller's output, naming what it
  // takes while the controller is inactive; a guard still wins.
  describe("an AO handed to the controller"):

    import HandedAo.*

    it("validates"):
      p.validate.left.map(_.map(_.message)) shouldBe Right(p)

    it("takes the applied value while active, the fallback while not, in Structured Text"):
      val st = withChecksum(StGenerator.generate(p)).map(_.content).mkString
      st should include(
        "IF AC_01.Status_Active THEN P_01.Val_AutoIn := AC_01.Output1_Applied; ELSE P_01.Val_AutoIn := 5.0; END_IF;")
      st should include(") AND AC_01.Status_Active THEN P_01.Val_AutoIn := AC_01.Output1_Applied; ELSIF ")
      st should include("ELSE P_01.Val_AutoIn := 0.0; END_IF;")

    it("in the Markdown and the Scala DSL exports"):
      MarkdownGenerator.generate(p).map(_.content).mkString should include(
        "P-01: set (controller: AC-01 output P1, otherwise literal: 5.0)")
      val dsl = ScalaDslGenerator.generate(p).map(_.content).mkString
      dsl should include("""cmdAc(cm(Tag("AC-01")), "P1", 5.0)""")
      dsl should include("""cmdAc(cm(Tag("AC-01")), "P1", "fallback")""")

  // SIGMA F_0096 step 5 (DECISION B): the states command the controller by the contract's member path.
  describe("the controller commanded by its EM's states"):

    import Commanded.*

    it("validates"):
      p.validate.left.map(_.map(_.message)) shouldBe Right(p)

    it("writes each member in Structured Text, the requests held only in their states"):
      val st = withChecksum(StGenerator.generate(p)).map(_.content).mkString
      val defaults = st.indexOf("AC_01.Commands_Autotune := FALSE;")
      defaults should (be >= 0 and be < st.indexOf("CASE State OF", defaults))
      st should include("AC_01.Commands_Restore := FALSE;")
      st should include("AC_01.Mode := 2;")
      st should include("AC_01.Station := REAL_TO_DINT(")
      st should include("AC_01.Commands_Autotune := TRUE;")
      st should include("AC_01.Restore_Version := 3;")
      st should include("AC_01.Commands_Restore := TRUE;")
      st should include("AC_01.Cv1_Limit := 4.5;")
      st should not include "AC_01.Excitation_Allowed := TRUE;"
      st should include("AC_01.Excitation_Allowed := ")
      st should not include "AC_01.Commands_Reset"
