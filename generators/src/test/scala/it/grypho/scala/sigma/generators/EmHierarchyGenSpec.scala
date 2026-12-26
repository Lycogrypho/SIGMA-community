package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import it.grypho.scala.sigma.testkit.EmHierarchyGenFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0074 — generated code commands down the hierarchy (SIGMA DesignNotes §5.60): the phase writes the
  * tank's state, the tank's branch writes its heater's state and setpoint. */
class EmHierarchyGenSpec extends AnyFunSpec with Matchers:

  describe("ST"):
    val em = file(StGenerator.generate(project), "st/A/em_U_01_EM_01.st")

    it("writes the child's state and its wired parameter in the parent's branch"):
      em should include("    1:  (* run *)\n        heater.State := 1;  (* heating *)\n        U_01_EM_01_heater_Temp := U_01_EM_01_Setpoint;")

    it("feeds the parameter a parent wires into the child's input"):
      em should include("heater(Temp := U_01_EM_01_heater_Temp);")
      file(StGenerator.generate(project), "st/A/em_U_01_EM_01_heater.st") should include("VAR_INPUT\n    Temp : REAL;")

  describe("names that differ only in case (SIGMA F_0178)"):
    def em(id: String, params: Seq[String], inner: EquipmentModule*) =
      EquipmentModule(id, id, parameters = params.toVector.map(Parameter(_, "", 0.0, 1.0)), equipmentModules = inner.toVector)
    def unitOf(ems: EquipmentModule*) = project.copy(cells = Vector(ProcessCell("A", "a", Vector(ProcessUnit("U-01", "u",
      ConditionCatalog(Map.empty), ems.toVector, Phases(PhaseModelKind.StateMachine, Vector.empty))))))
    val gens = Seq[SigmaProject => Any](StGenerator.generate(_))

    it("refuse two EM paths one PLC identifier apart only by case"):
      val clash = unitOf(em("A", Nil, em("b_C", Nil)), em("A_B", Nil, em("c", Nil)))
      gens.foreach { gen =>
        val e = intercept[IllegalArgumentException](gen(clash))
        e.getMessage should (include("'U-01/A/b_C' and 'U-01/A_B/c'") and include("U_01_A_b_C") and include("U_01_A_B_c"))
      }

    it("refuse two parameters one PLC identifier apart only by case"):
      val clash = unitOf(em("Tank", Seq("level_SP")), em("Tank_Level", Seq("SP")))
      gens.foreach { gen =>
        val e = intercept[IllegalArgumentException](gen(clash))
        e.getMessage should (include("Parameters") and include("U_01_Tank_level_SP") and include("U_01_Tank_Level_SP"))
      }

  describe("the DSL export"):
    it("writes a state's children and every assignment's wiring"):
      val dsl = ScalaDslGenerator.generate(project).map(_.content).mkString
      dsl should include(""".commanding(device(emRef("heater"), stateRef("heating"), wire("Setpoint" -> "Temp")))""")
