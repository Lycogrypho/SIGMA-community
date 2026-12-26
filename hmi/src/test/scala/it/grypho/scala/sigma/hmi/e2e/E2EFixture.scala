package it.grypho.scala.sigma.hmi.e2e

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** The project the end-to-end tests drive (SIGMA §2.15.3).
  *
  * Small on purpose. The 44 jsdom render tests already cover per-view logic
  * against a rich fixture; what these tests add is layout and real event
  * dispatch, and a large project would only make the browser slower without
  * exercising anything jsdom has not already.
  */
object E2EFixture:

  val levelSensor: ControlModule = ControlModule(CmType.AI, Tag("LT-01"), "Level transmitter")
  val inletValve:  ControlModule = ControlModule(CmType.DO, Tag("XV-01"), "Inlet valve")

  val em: EquipmentModule = EquipmentModule(
    "EM-01", "Feed arbiter",
    parameters     = Vector(Parameter("setpoint", "degC", 0.0, 120.0)),
    states         = Vector(State("Idle", Vector.empty), State("Feeding", Vector.empty)),
    controlModules = Vector(levelSensor, inletValve)
  )

  val unit: ProcessUnit = ProcessUnit(
    "U-01", "Mix tank",
    ConditionCatalog(Map.empty),
    Vector(em),
    Phases(PhaseModelKind.StateMachine, Vector(
      Phase("Fill",  execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat()),
      Phase("Drain", execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat())
    ))
  )

  /** A second phased unit, so a run is visibly a whole cell (SIGMA F_0047). */
  val twin: ProcessUnit = ProcessUnit(
    "U-02", "Twin tank",
    ConditionCatalog(Map.empty),
    Vector.empty,
    Phases(PhaseModelKind.StateMachine, Vector(Phase("Mix", execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat())))
  )

  val cell: ProcessCell = ProcessCell("cell1", "Primary cell", Vector(unit, twin))

  val project: SigmaProject = SigmaProject(cells = Vector(cell))
