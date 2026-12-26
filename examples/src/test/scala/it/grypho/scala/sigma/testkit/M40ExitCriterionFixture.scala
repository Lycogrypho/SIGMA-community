package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmi.project.ProjectMutations
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.Assertions.fail

/** M40 exit criterion — the skid with parameters, CMs, states and an inner EM, and its promotion
  * to a class. Shared by `M40ExitCriterionSpec` and the other backends' specs (SIGMA F_0161 step 7c). */
object M40ExitCriterionFixture:

  // ── The module under test: all four kinds of structure at once ─────────────

  val pump = EquipmentModule(
    id             = "P-01",
    role           = "Feed pump",
    parameters     = Vector(Parameter("speed", "rpm", 0.0, 3000.0)),
    controlModules = Vector(PrimitiveCM(CmType.DO, Tag("PMP-01"), "run command")),
    states         = Vector(State("running", Vector(Command(CmRef(Tag("PMP-01")), "set"))))
  )

  val skid = EquipmentModule(
    id               = "SKID-01",
    role             = "Dosing skid",
    parameters       = Vector(Parameter("setpoint", "l", 0.0, 100.0)),
    controlModules   = Vector(PrimitiveCM(CmType.DO, Tag("EN-01"), "skid enable")),
    states           = Vector(State("on", Vector(Command(CmRef(Tag("EN-01")), "set")))),
    equipmentModules = Vector(pump)
  )

  val project = SigmaProject(cells = Vector(
    ProcessCell("Plant", "Plant", Vector(
      ProcessUnit("U-01", "Dosing", ConditionCatalog(Map.empty), Vector(skid),
        Phases(PhaseModelKind.StateMachine, Vector(
          Phase("dose",
            execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("SKID-01"), StateRef("on")))),
            aborting = PhaseSlot.Flat(Vector.empty))
        )))
    ))
  ))

  def promoted: SigmaProject =
    ProjectMutations.promoteEmToClass(project, "Plant", "U-01", "SKID-01", "DosingSkid")
      .fold(e => fail(s"promotion failed: $e"), identity)
