package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import it.grypho.scala.sigma.testkit.UnitScopedNamesFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0110 — two units of one controller sharing an EM id and a phase name get one block,
  * file, instance and parameter variable each, in every backend. */
class UnitScopedNamesSpec extends AnyFunSpec with Matchers:

  describe("the ST backend") {
    val fs = files(StGenerator)

    it("names each unit's EM, inner EM and phase files and blocks with its unit") {
      named(fs, "em_TK_01_Agitator.st")       should include("FUNCTION_BLOCK FB_TK_01_Agitator")
      named(fs, "em_TK_02_Agitator.st")       should include("FUNCTION_BLOCK FB_TK_02_Agitator")
      named(fs, "em_TK_01_Agitator_Valve.st") should include("FUNCTION_BLOCK FB_TK_01_Agitator_Valve")
      named(fs, "em_TK_01_Agitator.st")       should include("Valve : FB_TK_01_Agitator_Valve;")
      named(fs, "phase_TK_01_Fill.st")        should include("FUNCTION_BLOCK FB_Phase_TK_01_Fill")
      named(fs, "phase_TK_02_Fill.st")        should include("FUNCTION_BLOCK FB_Phase_TK_02_Fill")
    }

    it("declares one instance and one parameter variable per unit") {
      val g = named(fs, "globals.st")
      g should include("TK_01_Agitator : FB_TK_01_Agitator;")
      g should include("TK_02_Agitator : FB_TK_02_Agitator;")
      g should include("TK_01_Agitator_speed : REAL")
      g should include("TK_02_Agitator_speed : REAL")
    }

    it("has each unit's phase command its own EM, and each sequencer call its own phase") {
      val p2 = named(fs, "phase_TK_02_Fill.st")
      p2 should include("TK_02_Agitator.State :=")
      p2 should include("TK_02_Agitator_speed := rate;")
      p2 should not include "TK_01_"
      named(fs, "phase_sequencer_TK_02.st") should include("fb_Fill : FB_Phase_TK_02_Fill;")
      named(fs, "em_scan_TK_02.st")         should include("TK_02_Agitator(speed := TK_02_Agitator_speed);")
    }
  }

  describe("reverse import") {
    it("reads a unit's phase file back into that unit, not the first with the phase") {
      val st = named(files(StGenerator), "phase_TK_02_Fill.st")
        .replace("TK_02_Agitator.State := 1;  (* run *)", "TK_02_Agitator.State := 0;  (* off *)")
      val (updated, _) = StReverseGenerator(project, "Plant", st, StPhaseDialect).fold(e => fail(e), identity)
      def execute(u: Int) = updated.cells.head.units(u).phases.phases.head.execute.assignments.map(_.status.name)
      execute(1) shouldBe Vector("off")
      execute(0) shouldBe Vector("run")
    }
  }

  describe("the collision check") {
    it("refuses two units whose scoped EM names meet") {
      val clash = SigmaProject(cells = Vector(ProcessCell("Plant", "Plant", Vector(
        unit("T_1", "01").copy(equipmentModules = Vector(EquipmentModule("X", "x"))),
        unit("T", "02").copy(equipmentModules = Vector(EquipmentModule("1_X", "x")),
          phases = Phases(PhaseModelKind.StateMachine, Vector.empty))))))
      val e = intercept[IllegalArgumentException](StGenerator.generate(clash))
      e.getMessage should include("'T/1_X' and 'T_1/X'")
    }
  }
