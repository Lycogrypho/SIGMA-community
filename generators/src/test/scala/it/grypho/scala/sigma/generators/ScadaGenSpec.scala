package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.testkit.ScadaGenFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0066 — the SCADA blocks in each PLC dialect: declared where the SCADA reaches them, filled
  * last and applied first, each member read from or written to the variable the logic uses
  * (SIGMA DesignNotes §5.59). PLC-1 runs the unit and receives interface `Level` from PLC-2. */
class ScadaGenSpec extends AnyFunSpec with Matchers:

  describe("ST"):
    val files = StGenerator.generate(project("CODESYS"))
    val scada = file(files, "st/PLC-1/scada.st")
    val conf  = file(files, "st/PLC-1/configuration.st")

    it("declares the blocks in the SCADA's global variable list, and reads the whole tree"):
      scada should include("TYPE PL1_SCADA_U_01_T :\nSTRUCT\n")
      scada should include("declare these globals in a global variable list named GVL_Scada")
      scada should include("PL1_SCADA_U_01.CM_XV_02 := XV_02.Val_Eff;")
      scada should include("PL1_SCADA_U_01.EM_EM_01_EM_IN_State := U_01_EM_01.EM_IN.State;")
      scada should not include "SIGMA F_0073"

    it("reads the unit's state as its sequencer's output"):
      scada should include("PL1_SCADA_U_01.UnitState := U_01_Seq.UnitState;")
      file(files, "st/PLC-1/phase_sequencer_U_01.st") should include("VAR_OUTPUT\n    UnitState    : INT")

    it("schedules the written block first and the read ones last"):
      conf.indexOf("PROGRAM SCADA_PL1_U_01_In WITH Main : PRG_SCADA_PL1_U_01_In;") should be <
        conf.indexOf("CM_AI_Scan_Inst")
      conf.indexOf("PROGRAM PL1_SCADA_U_01_Out WITH Main") should be > conf.indexOf("U_01_Ems")
