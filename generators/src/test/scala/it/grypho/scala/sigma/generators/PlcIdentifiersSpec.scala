package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0016 — every name the generated code takes from the model is an identifier there, and one
  * written without a prefix is no reserved word. */
class PlcIdentifiersSpec extends AnyFunSpec with Matchers:

  private val level = PrimitiveCM(CmType.AI, Tag("LT1"), "level")

  private def cell(
      name: String = "C", ems: Vector[EquipmentModule] = Vector(EquipmentModule("EM1", "em", controlModules = Vector(level))),
      conditions: Map[String, Condition] = Map.empty, phases: Vector[Phase] = Vector.empty
  ) = ProcessCell(name, "c", Vector(ProcessUnit("U1", "u", ConditionCatalog(conditions), ems,
    Phases(PhaseModelKind.StateMachine, phases))))

  private def phase(name: String, parameters: Parameter*) = Phase(name, Map.empty, Vector.empty, parameters.toVector)

  private def refusal(c: ProcessCell): String =
    intercept[IllegalArgumentException](StGenerator.generate(SigmaProject(cells = Vector(c)))).getMessage

  private def generated(c: ProcessCell): String =
    StGenerator.generate(SigmaProject(cells = Vector(c))).map(_.content).mkString

  describe("a name that is no identifier"):

    it("is refused as the cell's, which names the configuration"):
      refusal(cell(name = "1st line")) should include("cell '1st line'")

    it("is refused as a tag only a condition reads"):
      refusal(cell(conditions = Map("go" -> Condition.Status(Tag("a(b)"))))) should include("tag 'a(b)'")

  describe("a reserved word"):

    it("is refused as a phase's parameter, in any case"):
      refusal(cell(phases = Vector(phase("fill", Parameter("Time", "s", 0, 10))))) should include("parameter 'Time'")

    it("is refused as an equipment module's input"):
      val em = EquipmentModule("EM1", "em", parameters = Vector(Parameter("MOD", "%", 0, 100)),
        controlModules = Vector(PrimitiveCM(CmType.AO, Tag("FV1"), "valve")),
        states = Vector(State("run", Vector(Command(CmRef(Tag("FV1")), "set", Some(CommandValue.Param(ParamRef("MOD"))))))))
      refusal(cell(ems = Vector(em))) should include("parameter 'MOD'")

    it("is refused as a control module's tag, and as one only a condition reads"):
      refusal(cell(ems = Vector(EquipmentModule("EM1", "em", controlModules = Vector(level.copy(tag = Tag("AND")))))))
        .should(include("tag 'AND'"))
      refusal(cell(conditions = Map("go" -> Condition.Status(Tag("exit"))))) should include("tag 'exit'")

    it("is refused as an inner equipment module's id, a member of its parent's block"):
      refusal(cell(ems = Vector(EquipmentModule("EM1", "em", equipmentModules = Vector(EquipmentModule("Repeat", "inner"))))))
        .should(include("equipment module 'Repeat'"))

    it("is accepted where the code gives it a prefix"):
      val em = EquipmentModule("Repeat", "em", parameters = Vector(Parameter("max", "%", 0, 100)),
        controlModules = Vector(level), states = Vector(State("exit", Vector.empty)))
      val code = generated(cell(name = "Type", ems = Vector(em), phases = Vector(phase("while"))))
      Seq("CONFIGURATION Type_Config", "U1_Repeat", "U1_Repeat_max", "FB_Phase_U1_while").foreach(code should include(_))

    it("is accepted as part of a longer name"):
      generated(cell(phases = Vector(phase("fill", Parameter("Time to fill", "s", 0, 10))))) should include("Time_to_fill")
