package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

/** SIGMA F_0056, SIGMA F_0061 — two controllers of one cell: PLC-1 owns a tank's level switch and
  * transmitter and sends them, through interface `Tank`, to PLC-2, whose pump is interlocked
  * on both. Shared by the specs of the interface emission and the alarm exports; the
  * mechanism, who initiates and the consumer's platform vary. */
object InterfaceFixture:

  private def unit(id: String, em: EquipmentModule, ctrl: String, conds: ConditionCatalog = ConditionCatalog(Map.empty)) =
    ProcessUnit(id, id, conds, Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty), controller = Some(ctrl))
  private val tank = EquipmentModule("EM-01", "tank", controlModules = Vector(
    ControlModule(CmType.DI, Tag("LS-01"), "high"), ControlModule(CmType.AI, Tag("LT-01"), "level")))
  private val pump = EquipmentModule("EM-02", "pump", controlModules = Vector(
    ControlModule(CmType.DO, Tag("P-02"), "pump", ConditionRef("full"))))
  private val full = ConditionCatalog(Map("full" -> Condition.And(
    Condition.Status(Tag("LS-01")), Condition.OverThreshold(Tag("LT-01"), Threshold.Literal(50)))))

  val tankIface: Interface = Interface("Tank", "PLC-1", Vector("PLC-2"), Protocol.PutGet, 500, 2,
    Vector(MemberSelection.OfEm("A", "U-01", "EM-01")))

  def project(
      limit:      Option[Int]      = None,
      ids:        Map[String, Int] = Map("PLC-1" -> 3),
      protocol:   Protocol         = Protocol.PutGet,
      initiator:  Initiator        = Initiator.Consumer,
      wordOrder:  WordOrder        = WordOrder.HighFirst,
      consumer:   String           = "Siemens S7-1500",
      consumerConn: Connection     = Connection(),
      producer:   String           = "Siemens S7-1500",
      producerConn: Connection     = Connection()
  ): SigmaProject = SigmaProject(
    cells = Vector(ProcessCell("A", "a", Vector(unit("U-01", tank, "PLC-1"), unit("U-02", pump, "PLC-2", full)))),
    controllers = Vector(
      Controller("PLC-1", Some(PlcConfig(producer, "10.0.0.1")), Some("PL1"),
        producerConn.copy(rack = Some(0), slot = Some(1), connectionIds = Map("PLC-2" -> 4), putGetLimitBytes = limit,
          interfaceDbBase = Some(900), registerBase = Some(100))),
      Controller("PLC-2", Some(PlcConfig(consumer, "10.0.0.2")), Some("PL2"),
        consumerConn.copy(connectionIds = ids, interfaceDbBase = Some(950)))),
    interfaces = Vector(tankIface.copy(protocol = protocol, initiator = initiator, wordOrder = wordOrder)))
