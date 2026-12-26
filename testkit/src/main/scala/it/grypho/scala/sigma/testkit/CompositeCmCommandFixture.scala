package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

/** The feeder `CompositeCmCommandSpec` and the other backends' specs generate: a composite valve and motor
  * beside a primitive lamp (SIGMA F_0161 step 7b). */
object CompositeCmCommandFixture:

  val valve = CM_V2S(Tag("XV-01-cmd"), Tag("XV-01-fb"), "Feed valve")
  val motor = CM_M2S(Tag("M-01-cmd"), Tag("M-01-fb"), "Feed pump")
  val lamp  = ControlModule(CmType.DO, Tag("HL-01"), "Beacon")

  /** Commands on both a composite and a primitive, so a dropped composite command
    * is visible as a *difference* rather than as an empty state machine. */
  val em = EquipmentModule(
    "EM-01", "Feeder",
    controlModules = Vector(valve, motor, lamp),
    states = Vector(
      State("Idle", Vector(
        Command(CmRef(Tag("XV-01-cmd")), "Close"),
        Command(CmRef(Tag("HL-01")), "Off")
      )),
      State("Feeding", Vector(
        Command(CmRef(Tag("XV-01-cmd")), "Open"),
        Command(CmRef(Tag("M-01-cmd")), "Start"),
        Command(CmRef(Tag("HL-01")), "On")
      ))
    )
  )

  val unit = ProcessUnit(
    "U-01", "Feed unit", ConditionCatalog(Map.empty), Vector(em),
    Phases(PhaseModelKind.StateMachine, Vector.empty)
  )
  val project = SigmaProject(cells = Vector(ProcessCell("cell1", "Cell", Vector(unit))))
