package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** SIGMA F_0126 — a unit whose valve is permitted by a condition cycle that slipped past validation.
  * Shared by `PermitCycleSpec` and the other backends' specs (SIGMA F_0161 step 7b). */
object PermitCycleFixture:

  val cycle = ConditionCatalog(Map("a" -> Condition.Ref("b"), "b" -> Condition.Ref("a")))
  val valve = PrimitiveCM(CmType.DO, Tag("XV-01"), "valve", ConditionRef("a"))
  val project = SigmaProject(cells = Vector(ProcessCell("Cell", "c", Vector(
    ProcessUnit("U-01", "u", cycle, Vector(EquipmentModule("EM-01", "em", controlModules = Vector(valve))),
      Phases(PhaseModelKind.StateMachine, Vector.empty))))))
