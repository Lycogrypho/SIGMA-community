package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import it.grypho.scala.sigma.testkit.ParamVarsFixture.*

/** SIGMA F_0004 step 4 — parameter values in generated code (SIGMA DesignNotes §5.45). One RETAIN
  * variable per parameter, starting at its initial value; the function blocks fed from
  * it every scan; the M37 push writing it; every condition reading it. Before this the
  * code declared inputs nobody wrote and compiled a parameter threshold to `TRUE`. */
class ParamVarsSpec extends AnyFunSpec with Matchers:

  private lazy val st  = StGenerator.generate(project)

  describe("Structured Text"):

    it("declares every parameter RETAIN at its starting value, inner EMs included"):
      val g = file(st, "globals.st")
      g should include("VAR_GLOBAL RETAIN")
      g should include("U_01_EM_01_speed : REAL := 40.0;")
      g should include("U_01_EM_01_pump_head : REAL := 4.0;")
      g should include("U_01_fill_rate : REAL := 30.0;")

    it("feeds the phase its inputs, and each EM — an inner one through its parent"):
      file(st, "phase_sequencer_U_01.st") should include("rate := U_01_fill_rate);")
      file(st, "em_scan_U_01.st")         should include("U_01_EM_01(speed := U_01_EM_01_speed);")
      file(st, "em_U_01_EM_01.st")        should include("pump(head := U_01_EM_01_pump_head);")

    it("pushes a wired phase value into the EM's variable, not its input"):
      file(st, "phase_U_01_fill.st") should include("U_01_EM_01_speed := rate;")

    it("compiles an interlock on param(emPath.x) to the EM's variable"):
      file(st, "cm_do.st") should include("XV_01.Val_Interlock := NOT ((LT_01.Val_Eff > U_01_EM_01_speed));")

    it("compiles a phase guard on a bare name to the phase's input, and a timer as REAL"):
      val ph = file(st, "phase_U_01_fill.st")
      ph should include("IF (LT_01.Val_Eff > rate) THEN")
      ph should include(">= rate) THEN")
      ph should include("DINT_TO_REAL(timer_dwell)")

    // SIGMA F_0138 — a UINT count of seconds wrapped at 65535 (18 h): a 24 h threshold never fired.
    it("counts the phase timer and a named one in a DINT"):
      val ph = file(st, "phase_U_01_fill.st")
      ph should include regex """PhaseTimer\s+: DINT := 0;"""
      ph should include regex """timer_dwell\s*: DINT := 0;"""
      ph should not include "UINT"

  describe("every backend"):

    it("leaves no parameter threshold unresolved"):
      st.filter(_.content.contains("resolve param")).map(_.path) shouldBe empty
      st.filter(_.content.contains("timer threshold param")).map(_.path) shouldBe empty

  describe("identifiers"):

    it("refuses two parameters that would share one, naming both"):
      // `a/b` + `c` and `a` + `b c` both normalise to `a_b_c`.
      val inner  = EquipmentModule("b", "B", parameters = Vector(Parameter("c", "", 0, 1)))
      val outer  = EquipmentModule("a", "A", parameters = Vector(Parameter("b c", "", 0, 1)),
                     equipmentModules = Vector(inner))
      val clash  = SigmaProject(cells = Vector(ProcessCell("C", "C", Vector(
        ProcessUnit("U", "U", ConditionCatalog(Map.empty), Vector(outer),
          Phases(PhaseModelKind.StateMachine, Vector.empty))))))
      val e = intercept[IllegalArgumentException](StGenerator.generate(clash))
      e.getMessage should (include("'a/b.c'") and include("'a.b c'") and include("U_a_b_c"))
