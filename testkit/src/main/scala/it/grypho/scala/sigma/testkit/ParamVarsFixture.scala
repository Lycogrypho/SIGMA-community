package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import it.grypho.scala.sigma.generators.*
import org.scalatest.Assertions.fail

/** SIGMA F_0004 step 4 — the project whose parameters `ParamVarsSpec` and the other backends' specs generate, and
  * the helper finding a generated file (SIGMA F_0161 step 7b). */
object ParamVarsFixture:

  val level = ControlModule(CmType.AI, Tag("LT-01"), "Level")
  val valve = PrimitiveCM(CmType.DO, Tag("XV-01"), "Valve", ConditionRef("speedOk"))
  val motor = ControlModule(CmType.AO, Tag("M-01"), "Motor")
  val pumpM = ControlModule(CmType.AO, Tag("M-02"), "Pump motor")

  val pump = EquipmentModule("pump", "Pump",
    parameters     = Vector(Parameter("head", "m", 0, 10, Some(4.0))),
    controlModules = Vector(pumpM),
    states         = Vector(State("on", Vector(
      Command(CmRef(Tag("M-02")), "start", Some(CommandValue.Param(ParamRef("head"))))))))

  val em = EquipmentModule("EM-01", "Mixer",
    parameters       = Vector(Parameter("speed", "%", 0, 100, Some(40.0))),
    controlModules   = Vector(level, valve, motor),
    states           = Vector(State("run", Vector(
      Command(CmRef(Tag("M-01")), "start", Some(CommandValue.Param(ParamRef("speed"))))))),
    equipmentModules = Vector(pump))

  val catalog = ConditionCatalog(Map(
    "speedOk" -> Condition.OverThreshold(Tag("LT-01"), Threshold.Param(ParamRef("EM-01.speed"))),
    "full"    -> Condition.OverThreshold(Tag("LT-01"), Threshold.Param(ParamRef("rate"))),
    "late"    -> Condition.TimerOver("dwell", Threshold.Param(ParamRef("rate")))))

  val fill = Phase("fill",
    execute = PhaseSlot.Machine(
      Vector(SubStatus("go", Vector(DeviceStatus(EmRef("EM-01"), StateRef("run"), Map("rate" -> "speed"))))),
      Vector(
        Transition(ConditionRef("full"), TransitionTarget.ToOuterState("completing")),
        Transition(ConditionRef("late"), TransitionTarget.ToOuterState("aborting")))),
    aborting   = PhaseSlot.Flat(),
    timers     = Vector(PhaseTimer("dwell", TimerKind.PhaseDuration)),
    parameters = Vector(Parameter("rate", "%", 10, 90, Some(30.0))))

  val unit = ProcessUnit("U-01", "Unit", catalog, Vector(em),
    Phases(PhaseModelKind.StateMachine, Vector(fill)))
  val project = SigmaProject(cells = Vector(ProcessCell("PCell", "Cell", Vector(unit))))

  def file(files: Vector[GeneratedFile], suffix: String): String =
    files.find(_.path.endsWith(suffix)).getOrElse(fail(s"no file ending $suffix")).content
