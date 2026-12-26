package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** SIGMA F_0137 — a unit with a mode "Clean In Place", whose constant every backend must fold.
  * Shared by `ModeConstantSpec` and the other backends' specs (SIGMA F_0161 step 7b). */
object ModeConstantFixture:

  val heater = ControlModule(CmType.DO, Tag("HT-01"), "Heater")
  val em = EquipmentModule("EM-01", "Heater", controlModules = Vector(heater), states = Vector(
    State("on", Vector(Command(CmRef(Tag("HT-01")), "start"))),
    State("off", Vector(Command(CmRef(Tag("HT-01")), "stop")))))
  val fill = Phase(
    name     = "fill",
    execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("on")))),
    aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("off")))))
  val unit = ProcessUnit("U-01", "Unit", ConditionCatalog(Map.empty), Vector(em),
    Phases(PhaseModelKind.StateMachine, Vector(fill)))

  // Every state: with Producing it keeps the Suspend family Maintenance and Manual drop, so the
  // Suspend arcs test the mode and name this one.
  val cip     = UnitMode("Clean In Place", 4, UnitMode.allStates)
  val project = SigmaProject(cells = Vector(ProcessCell("Cell", "Cell", Vector(unit))),
    modes = UnitMode.standard :+ cip)
