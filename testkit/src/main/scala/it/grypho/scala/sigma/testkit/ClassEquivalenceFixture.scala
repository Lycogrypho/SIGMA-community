package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import org.scalatest.Assertions.fail

/** M18.6.3 — the projects `ClassEquivalenceSpec` and the other backends' specs share: a class-based project
  * and its manually-flattened standalone equivalent (SIGMA F_0161 step 7b). */
object ClassEquivalenceFixture:

  // ── Class-based project ───────────────────────────────────────────────────

  val valveClass = EmClass(
    defaultRole    = "Valve",
    parameters     = Vector(Parameter("openTime", "s", 0.0, 60.0)),
    controlModules = Vector(CmShape(CmType.DO, "cmd", "valve command")),
    states         = Vector(
      State("open",   Vector(Command(CmRef(Tag("cmd")), "set"))),
      State("closed", Vector(Command(CmRef(Tag("cmd")), "reset")))
    )
  )

  val tankClass = UnitClass(
    emSlots    = Vector(EmSlot("inlet", "Valve")),
    conditions = ConditionCatalog(Map("timer" -> Condition.Clock(Duration(1000L))), Vector("timer")),
    phases     = Phases(PhaseModelKind.StateMachine, Vector(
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
    emBindings       = Vector(EmBinding("inlet", "EM-01", "Inlet valve", Map("cmd" -> "XV-01"), Map.empty))
  )

  val classProject = SigmaProject(
    cells   = Vector(ProcessCell("Plant", "Plant", Vector(boundUnit))),
    classes = catalog
  )

  // ── Manually constructed standalone equivalent ────────────────────────────

  val standaloneUnit = ProcessUnit(
    id   = "U-01",
    role = "Tank instance",
    conditions = ConditionCatalog(
      Map("timer" -> Condition.Clock(Duration(1000L))), Vector("timer")),
    equipmentModules = Vector(
      EquipmentModule(
        "EM-01", "Inlet valve",
        parameters     = Vector(Parameter("openTime", "s", 0.0, 60.0)),
        controlModules = Vector(ControlModule(CmType.DO, Tag("XV-01"), "valve command")),
        states         = Vector(
          State("open",   Vector(Command(CmRef(Tag("XV-01")), "set"))),
          State("closed", Vector(Command(CmRef(Tag("XV-01")), "reset")))
        )
      )
    ),
    phases = Phases(PhaseModelKind.StateMachine, Vector(
      Phase("fill",
        execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("open")))),
        aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("closed"))))
      )
    ))
  )

  val standaloneProject = SigmaProject(
    cells = Vector(ProcessCell("Plant", "Plant", Vector(standaloneUnit)))
  )

  // ── Helpers ───────────────────────────────────────────────────────────────

  def flattened: SigmaProject =
    classProject.flattenAll match
      case Right(p) => p
      case Left(es) => fail(s"flattenAll failed: $es")
