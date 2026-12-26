package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** M39 exit criterion — the one-valve unit whose `fill` phase the round trip edits, built around
  * any `execute` slot. Shared by `M39ExitCriterionSpec` and the other backends' specs (SIGMA F_0161 step 7c). */
object M39ExitCriterionFixture:

  val open   = State("open",   Vector.empty)
  val closed = State("closed", Vector.empty)

  val valve = EquipmentModule("EM-01", "Inlet valve", states = Vector(open, closed))

  def projectWith(execute: PhaseSlot) = SigmaProject(cells = Vector(
    ProcessCell("Plant", "Plant", Vector(
      ProcessUnit("U-01", "Tank", ConditionCatalog(Map.empty), Vector(valve),
        Phases(PhaseModelKind.StateMachine, Vector(
          Phase("fill", execute = execute,
                aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("closed")))))
        )))
    ))
  ))

  val project = projectWith(
    PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("open")))))
