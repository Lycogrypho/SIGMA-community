package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

/** SIGMA F_0068 — two units on two controllers, an analog input with its high alarms and a digital
  * output declared on both. Shared by `ModuleAlarmSpec` and the other backends' specs (SIGMA F_0161 step 7b). */
object ModuleAlarmFixture:

  def unit(id: String, ctrl: String, cms: ControlModule*) =
    ProcessUnit(id, id, ConditionCatalog(Map.empty), Vector(EquipmentModule("EM-01", "em", controlModules = cms.toVector)),
      Phases(PhaseModelKind.StateMachine, Vector.empty), controller = Some(ctrl))
  val level = PrimitiveCM(CmType.AI, Tag("LT-01"), "Level", ConditionRef.AlwaysTrue,
    Map("Config_Enable_LL" -> 0.0, "Config_Enable_L" -> 0.0))
  val project = SigmaProject(
    cells = Vector(ProcessCell("A", "a", Vector(unit("U-01", "PLC-1", level, ControlModule(CmType.DO, Tag("XV-01"), "")),
      unit("U-02", "PLC-2", ControlModule(CmType.DO, Tag("XV-01"), ""))))),
    controllers = Vector(Controller("PLC-1"), Controller("PLC-2")))
