package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** Small, fully valid project shared by the M10 hmi test suites.
  *
  * `hmi` cannot depend on `examples` (which depends on `hmi`), so the fixture
  * is built inline: one cell, one unit, two EMs — EM-01 with a level
  * transmitter + inlet valve driven by open/closed states, EM-02 with an
  * unreferenced composite valve (safe to remove in tests).
  */
object TestProjectFixture:

  val lt: Tag = Tag("LT-01")
  val xv: Tag = Tag("XV-01")

  val em1: EquipmentModule = EquipmentModule(
    id   = "EM-01",
    role = "Inlet",
    parameters = Vector(Parameter("Max level", "%", 0.0, 100.0)),
    controlModules = Vector(
      ControlModule(CmType.AI, lt, "Level transmitter"),
      ControlModule(CmType.DO, xv, "Inlet valve", ConditionRef("High level"))
    ),
    states = Vector(
      State("open",   Vector(Command(CmRef(xv), "open"))),
      State("closed", Vector(Command(CmRef(xv), "close")))
    )
  )

  val em2: EquipmentModule = EquipmentModule(
    id             = "EM-02",
    role           = "Drain",
    controlModules = Vector(CM_V2S(Tag("XV-02_OPEN"), Tag("XV-02_CLOSED"), "Drain valve")),
    states         = Vector(State("idle", Vector.empty))
  )

  val fillPhase: Phase = Phase(
    name     = "fill",
    execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("open")))),
    aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("closed"))))
  )

  val unit: ProcessUnit = ProcessUnit(
    id   = "U-01",
    role = "Tank",
    conditions = ConditionCatalog(
      byName = Map("High level" -> Condition.OverThreshold(lt, Threshold.Param(ParamRef("EM-01.Max level")))),
      order  = Vector("High level")
    ),
    equipmentModules = Vector(em1, em2),
    phases           = Phases(PhaseModelKind.StateMachine, Vector(fillPhase))
  )

  val cell: ProcessCell = ProcessCell("cell1", "Test cell", Vector(unit))

  def project: SigmaProject = SigmaProject(cells = Vector(cell))
