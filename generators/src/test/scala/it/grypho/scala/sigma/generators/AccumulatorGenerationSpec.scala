package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.testkit.AccumulatorGenerationFixture.*

/** SIGMA F_0010 steps 3-5 — the accumulators in each backend: no channel and so no glue or I/O list,
  * each input wired before its FB call from what its configuration names, the tick where the
  * template takes it, the one scan order, the EM's reset, and the Logix port of the templates. */
class AccumulatorGenerationSpec extends AnyFunSpec with Matchers:

  it("validates"):
    project.validate.isRight shouldBe true

  describe("Structured Text"):

    lazy val files = StGenerator.generate(project)

    it("emits each accumulator's library and scan, and no I/O list or glue variable"):
      files.map(_.path) should contain allOf("st/Cell/cm_runhour_library.st", "st/Cell/cm_runhour.st",
        "st/Cell/cm_totalizer.st", "st/Cell/cm_counter.st")
      files.map(_.path).filter(_.contains("iolist")) should contain noneOf("st/Cell/cm_runhour_iolist.md", "st/Cell/cm_counter_iolist.md")
      at(files, "globals.st") should not include "RH_01_I"

    it("wires each input from what its configuration names, before its FB call"):
      val rh = at(files, "cm_runhour.st")
      rh should include("RH_01.Val_Input := (U_01_EM_01.State = 1);  (* Config_TriggerState 'Running' *)")
      rh should include("FB_RH_01(rec := RH_01, Tick_1s := Tick_1s);")
      rh.indexOf("RH_01.Val_Input") should be < rh.indexOf("FB_RH_01(rec")
      at(files, "cm_totalizer.st") should include("TOT_01.Val_Rate := FT_01.Val_Eff;")
      val cnt = at(files, "cm_counter.st")
      cnt should include("CNT_01.Val_Input := LS_01.Val_Eff;")
      cnt should include("FB_CNT_01(rec := CNT_01);")

    it("keeps the records retentive and the module's configuration in their initialiser"):
      at(files, "cm_runhour.st") should include("VAR_GLOBAL RETAIN\n    RH_01 : CM_RunHour := (Config_Tag := 'RH-01'")
      at(files, "cm_runhour.st") should include("Config_MaintInterval := 500")

    it("holds the meter reset in the state that commands it"):
      at(files, "em_U_01_EM_01.st") should include("RH_01.Commands_Reset := TRUE;")

    it("scans inputs, then the accumulators, then outputs"):
      val config = at(files, "configuration.st")
      val order  = Vector("CM_DI_Scan", "CM_AI_Scan", "CM_RunHour_Scan", "CM_Totalizer_Scan", "CM_Counter_Scan", "CM_DO_Scan")
        .map(n => config.indexOf(s"WITH Main : $n;"))
      order.forall(_ >= 0) shouldBe true
      order shouldBe order.sorted

    it("lets the SCADA reset the meter and read it as a REAL, its alarm included"):
      val scada = at(files, "scada.st")
      scada should include("CM_RH_01 : REAL;")
      scada should include("CM_RH_01_AlmMaint : BOOL;")
      scada should include("RH_01.Commands_Reset := ")
      scada should not include "RH_01.Status_Enabled"

  describe("the OPC tag list"):

    it("lists an accumulator as a read-only REAL"):
      val json = at(OpcTagGenerator.generate(project), "tags.json")
      json should include("\"tag\": \"RH_01\",\n    \"address\": null,\n    \"type\": \"REAL\",\n    \"access\": \"read-only\"")
