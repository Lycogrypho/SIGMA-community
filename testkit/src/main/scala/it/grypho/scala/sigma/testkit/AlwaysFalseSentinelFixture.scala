package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

/** M32.3 — the project `AlwaysFalseSentinelSpec` and the other backends' specs share: an interlock and a
  * transition guard on each sentinel (SIGMA F_0161 step 7b). */
object AlwaysFalseSentinelFixture:

  val valveCm = PrimitiveCM(CmType.DO, Tag("XV-01"), "Valve",
    interlock = ConditionRef.AlwaysFalse)
  val lampCm  = PrimitiveCM(CmType.DO, Tag("HL-01"), "Lamp",
    interlock = ConditionRef.AlwaysTrue)

  val em = EquipmentModule("EM-01", "Feeder",
    controlModules = Vector(valveCm, lampCm),
    states = Vector(State("Idle", Vector.empty), State("Run", Vector.empty)))

  /** One arc parked with `AlwaysFalse`, one unconditional with `AlwaysTrue`. */
  val phase = Phase(
    name = "Fill",
    execute = PhaseSlot.Machine(
      subStatuses = Vector(SubStatus("A", Vector.empty), SubStatus("B", Vector.empty)),
      transitions = Vector(
        Transition(ConditionRef.AlwaysFalse, TransitionTarget.ToSubStatus("B")),
        Transition(ConditionRef.AlwaysTrue,  TransitionTarget.ToSubStatus("A"))
      )
    ),
    aborting = PhaseSlot.Flat(Vector.empty)
  )

  val unit = ProcessUnit("U-01", "Unit", ConditionCatalog(Map.empty), Vector(em),
    Phases(PhaseModelKind.StateMachine, Vector(phase)))
  val project = SigmaProject(cells = Vector(ProcessCell("cell1", "Cell", Vector(unit))))
