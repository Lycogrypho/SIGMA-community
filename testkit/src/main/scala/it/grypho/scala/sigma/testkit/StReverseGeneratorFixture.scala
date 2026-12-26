package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

/** The class-bound unit the reverse generator writes back to its class. Shared by
  * `StReverseGeneratorSpec` and the other backends' specs (SIGMA F_0161 step 7b). */
object StReverseGeneratorFixture:

  // ── Class-bound fixtures (adapted from ClassEquivalenceSpec) ──────────────

  val valveClass = EmClass(
    defaultRole    = "Valve",
    controlModules = Vector(CmShape(CmType.DO, "cmd", "valve command")),
    states         = Vector(
      State("open",   Vector.empty),
      State("closed", Vector.empty)
    )
  )

  val tankClass = UnitClass(
    emSlots = Vector(EmSlot("inlet", "Valve")),
    phases  = Phases(PhaseModelKind.StateMachine, Vector(
      Phase("fill",
        execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("inlet"), StateRef("open")))),
        aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("inlet"), StateRef("closed"))))
      )
    ))
  )

  val catalog = ClassCatalog(
    emClasses   = Map("Valve" -> valveClass),
    unitClasses = Map("Tank"  -> tankClass)
  )

  val boundUnit = ProcessUnit(
    id               = "U-01",
    role             = "Tank instance",
    conditions       = ConditionCatalog(Map.empty),
    equipmentModules = Vector.empty,
    phases           = Phases(PhaseModelKind.StateMachine, Vector.empty),
    classRef         = Some("Tank"),
    emBindings       = Vector(EmBinding("inlet", "EM-01", "Inlet valve",
                         Map("cmd" -> "XV-01"), Map.empty))
  )

  val classProject = SigmaProject(
    cells   = Vector(ProcessCell("Plant", "Plant", Vector(boundUnit))),
    classes = catalog
  )
