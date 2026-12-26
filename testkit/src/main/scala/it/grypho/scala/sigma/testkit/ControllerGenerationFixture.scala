package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.{Controller, PlcConfig, SigmaProject}

/** SIGMA F_0048 — a cell split across two controllers, and the same with a PLC of its own on the
  * second. Shared by `ControllerGenerationSpec` and the other backends' specs (SIGMA F_0161 step 7b). */
object ControllerGenerationFixture:

  def unit(id: String, controller: String) =
    ProcessUnit(id, id, ConditionCatalog(Map.empty),
      Vector(EquipmentModule(s"EM-$id", "em", controlModules = Vector(ControlModule(CmType.DO, Tag(s"XV-$id"), "valve")))),
      Phases(PhaseModelKind.StateMachine, Vector(Phase("run", PhaseSlot.Flat(), PhaseSlot.Flat()))),
      controller = Some(controller))

  val split = SigmaProject(
    cells       = Vector(ProcessCell("Plant", "p", Vector(unit("U-01", "PLC-1"), unit("U-02", "PLC-2")))),
    controllers = Vector(Controller("PLC-1"), Controller("PLC-2")))

  def paths(g: Generator, p: SigmaProject) = g.generate(p).map(_.path)

  val mixed = split.copy(controllers = Vector(Controller("PLC-1"),
    Controller("PLC-2", Some(PlcConfig("Rockwell Studio 5000", "10.0.0.2")))))
