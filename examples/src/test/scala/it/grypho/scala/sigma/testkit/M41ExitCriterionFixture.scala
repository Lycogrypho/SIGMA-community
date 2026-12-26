package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** M41 exit criterion — the plant whose elements move: two cells, an EM with an inner EM, a
  * scenario. Shared by `M41ExitCriterionSpec` and the other backends' specs (SIGMA F_0161 step 7c). */
object M41ExitCriterionFixture:

  // ── The plant: two cells, an EM with an inner EM, a scenario ───────────────

  val pump = EquipmentModule(
    id             = "P-01",
    role           = "Feed pump",
    controlModules = Vector(PrimitiveCM(CmType.DO, Tag("PMP-01"), "run")),
    states         = Vector(State("running", Vector(Command(CmRef(Tag("PMP-01")), "set"))))
  )

  val skid = EquipmentModule(
    id               = "SKID-01",
    role             = "Dosing skid",
    controlModules   = Vector(PrimitiveCM(CmType.DO, Tag("EN-01"), "enable")),
    // SIGMA F_0074 — the skid commands its pump; the phase commands the skid.
    states           = Vector(
      State("on",  Vector(Command(CmRef(Tag("EN-01")), "set")), Vector(DeviceStatus(EmRef("P-01"), StateRef("running")))),
      State("off", Vector(Command(CmRef(Tag("EN-01")), "reset")))
    ),
    equipmentModules = Vector(pump)
  )

  /** Has a state called `on` but none called `off`, so exactly one of the skid's
    * two commands has a home here — which is what makes the report non-trivial. */
  val tank = EquipmentModule(
    id             = "TANK-01",
    role           = "Tank",
    controlModules = Vector(PrimitiveCM(CmType.DO, Tag("LV-01"), "level valve")),
    states         = Vector(State("on", Vector.empty))
  )

  val dose = Phase(
    "dose",
    execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("SKID-01"), StateRef("on")))),
    aborting = PhaseSlot.Flat(Vector.empty)
  )

  val unit = ProcessUnit("U-01", "Dosing", ConditionCatalog(Map.empty), Vector(skid, tank),
    Phases(PhaseModelKind.StateMachine, Vector(dose)))

  val project = SigmaProject(
    cells = Vector(
      ProcessCell("Plant", "Plant", Vector(unit)),
      ProcessCell("Annex", "Annex", Vector(
        ProcessUnit("U-09", "Spare", ConditionCatalog(Map.empty), Vector.empty,
          Phases(PhaseModelKind.StateMachine, Vector.empty))
      ))
    ),
    scenarios = Vector(Scenario.single("nightly", "Plant", "U-01", "dose", ticks = 4))
  )
