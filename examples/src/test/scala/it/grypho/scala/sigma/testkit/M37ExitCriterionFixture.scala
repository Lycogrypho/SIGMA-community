package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** M37 exit criterion — the unit whose one phase parameter feeds two EMs, and whose `completing`
  * binds another to the same EM parameter. Shared by `M37ExitCriterionSpec` and the other backends' specs
  * (SIGMA F_0161 step 7c). */
object M37ExitCriterionFixture:

  val charge  = Parameter("charge", "kg", 0.0, 100.0)
  val flush   = Parameter("flush", "kg", 0.0, 100.0)
  val setpt   = Parameter("setpoint", "kg", 0.0, 500.0)

  def dosing(id: String) =
    EquipmentModule(id, "doser", parameters = Vector(setpt),
      states = Vector(State("dosing", Vector.empty), State("flushing", Vector.empty)))

  /** Two EMs fed by one phase parameter in `execute`; `completing` binds a
    * *different* phase parameter to the same EM parameter. */
  val phase = Phase(
    "Charge",
    execute = PhaseSlot.Flat(Vector(
      DeviceStatus(EmRef("DOS-01"), StateRef("dosing"), Map("charge" -> "setpoint")),
      DeviceStatus(EmRef("DOS-02"), StateRef("dosing"), Map("charge" -> "setpoint"))
    )),
    aborting   = PhaseSlot.Flat(),
    completing = PhaseSlot.Flat(Vector(
      DeviceStatus(EmRef("DOS-01"), StateRef("flushing"), Map("flush" -> "setpoint"))
    )),
    parameters = Vector(charge, flush)
  )

  val project = SigmaProject(cells = Vector(ProcessCell("cell1", "Primary", Vector(
    ProcessUnit("U-01", "Mixer", ConditionCatalog(Map.empty),
      Vector(dosing("DOS-01"), dosing("DOS-02")),
      Phases(PhaseModelKind.StateMachine, Vector(phase)))
  ))))
