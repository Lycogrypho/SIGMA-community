package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** M28 exit criterion — the reference two-phase unit, whose "fill" hands off to "drain". Shared by
  * `M28ExitCriterionSpec` and the other backends' specs (SIGMA F_0161 step 7c). */
object M28ExitCriterionFixture:

  // ── The reference two-phase unit ───────────────────────────────────────────

  val lt   = Tag("LT-01")
  val xv   = Tag("XV-01")
  val emId = "EM-01"

  val valve = EquipmentModule(
    id             = emId,
    role           = "Inlet valve",
    controlModules = Vector(PrimitiveCM(CmType.DO, xv, "inlet valve")),
    states         = Vector(State("open", Vector.empty), State("closed", Vector.empty))
  )

  val catalog = ConditionCatalog(
    Map("levelHigh" -> Condition.Status(lt)), Vector("levelHigh"))

  def slot(ds: DeviceStatus*): PhaseSlot = PhaseSlot.Flat(ds.toVector)

  /** "fill": its Execute machine holds the guarded hand-off to "drain".
    *
    * The arc lives in `execute` rather than `completing` because inner arcs only fire
    * from a *stable* ISA-88 state (pre-existing M17 rule, see `PhaseRunner`).  Of the
    * seven slots that carry assignments only `execute` and `held` are stable — the
    * other five auto-advance, so an arc placed there could never win against the
    * auto-advance. */
  val fill = Phase(
    name     = "fill",
    execute  = PhaseSlot.Machine(
      Vector(SubStatus("filling", Vector(DeviceStatus(EmRef(emId), StateRef("open"))))),
      Vector(Transition(ConditionRef("levelHigh"), TransitionTarget.ToPhase("drain")))
    ),
    aborting = slot(DeviceStatus(EmRef(emId), StateRef("closed")))
  )

  val drain = Phase(
    name     = "drain",
    execute  = slot(DeviceStatus(EmRef(emId), StateRef("open"))),
    aborting = slot(DeviceStatus(EmRef(emId), StateRef("closed")))
  )

  val unit = ProcessUnit(
    id = "U-01", role = "Tank", conditions = catalog,
    equipmentModules = Vector(valve),
    phases = Phases(PhaseModelKind.StateMachine, Vector(fill, drain))
  )

  val cell    = ProcessCell("TankCell", "Tank cell", Vector(unit))
  val project = SigmaProject(cells = Vector(cell))
