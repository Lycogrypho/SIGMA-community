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

  describe("a name the generated block declares for itself (F_0073)"):

    def filled(parameter: String) = cell(phases = Vector(phase("fill", Parameter(parameter, "s", 0, 10))))

    it("is refused as a phase's parameter, in any case"):
      Seq("State", "phasetimer", "RequestedPhase", "Tick-1s", "STATE_IDLE").foreach { name =>
        val message = refusal(filled(name))
        message should include(s"'${PlcIdentifiers.ident(name)}'")
        message should include("FB_Phase_U1_fill")
      }

    it("is refused as the timer another parameter is named after"):
      val soak = Phase("fill", Map.empty, Vector(PhaseTimer("soak", TimerKind.PhaseDuration)),
        Vector(Parameter("timer_soak", "s", 0, 10)))
      refusal(cell(phases = Vector(soak))) should include("'timer_soak'")

    it("is refused as an equipment module's input"):
      val em = EquipmentModule("EM1", "em", parameters = Vector(Parameter("state", "%", 0, 100)),
        controlModules = Vector(PrimitiveCM(CmType.AO, Tag("FV1"), "valve")),
        states = Vector(State("run", Vector(Command(CmRef(Tag("FV1")), "set", Some(CommandValue.Param(ParamRef("state"))))))))
      refusal(cell(ems = Vector(em))) should include("FB_U1_EM1")

    it("is accepted as part of a longer name, and where no block declares it"):
      generated(filled("State of charge")) should include("State_of_charge")
      generated(cell(phases = Vector(phase("State")))) should include("FB_Phase_U1_State")

  describe("a tag the block's own variable hides (F_0093)"):

    val go      = Map("go" -> Condition.OverThreshold(Tag("LT1"), Threshold.Literal(5)))
    val waiting = PhaseSlot.Machine(Vector(SubStatus("a"), SubStatus("b")),
      Vector(Transition(ConditionRef("go"), TransitionTarget.ToSubStatus("b"))))
    def reading(tag: String, parameter: String) =
      cell(conditions = Map("go" -> Condition.OverThreshold(Tag(tag), Threshold.Literal(5))),
        phases = Vector(phase("fill", Parameter(parameter, "m", 0, 10)).withSlot("execute", waiting)))

    it("is refused when a condition of the phase reads it, a module's or not, in any case"):
      Seq("LT1" -> "LT1", "LT1" -> "lt1", "FT9" -> "FT9", "PhaseTimer" -> "level").foreach { (tag, parameter) =>
        withClue(s"tag $tag, parameter $parameter: ") {
          val message = refusal(reading(tag, parameter))
          message should include(s"'$tag'")
          message should include("FB_Phase_U1_fill")
        }
      }

    it("is accepted when no condition of the phase reads it"):
      generated(cell(conditions = go, phases = Vector(phase("fill", Parameter("LT1", "m", 0, 10))))) should include("LT1 : REAL;")

    it("is refused when the parameter is called like the equipment module the phase commands"):
      val runs = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM1"), StateRef("run"))))
      val em   = EquipmentModule("EM1", "em", controlModules = Vector(level), states = Vector(State("run", Vector.empty)))
      refusal(cell(ems = Vector(em), phases = Vector(phase("fill", Parameter("U1_EM1", "m", 0, 10)).withSlot("execute", runs))))
        .should(include("'U1_EM1' in FB_Phase_U1_fill"))

    it("leaves no mark in the code it accepts"):
      generated(reading("LT1", "level")) should (include("IF (LT1.Val_Act > 5.0) THEN") and not include "\uFFFF")

    it("is refused as a tag an equipment module commands or guards a command with"):
      def em(output: String, guards: Vector[ConditionRef] = Vector.empty) = EquipmentModule("EM1", "em",
        controlModules = Vector(PrimitiveCM(CmType.DO, Tag(output), "valve"), level),
        states = Vector(State("run", Vector(Command(CmRef(Tag(output)), "open", guards = guards)))))
      refusal(cell(ems = Vector(em("State")))) should include("FB_U1_EM1")
      refusal(cell(ems = Vector(em("XV1", Vector(ConditionRef("go")))),
        conditions = Map("go" -> Condition.Status(Tag("State"))))) should include("FB_U1_EM1")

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
