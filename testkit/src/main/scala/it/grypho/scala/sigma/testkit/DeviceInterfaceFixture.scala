package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

/** SIGMA F_0063 — the controller and the devices outside the project that `DeviceInterfaceSpec` and the other backends'
  * specs interface to (SIGMA F_0161 step 7b). */
object DeviceInterfaceFixture:

  val reads = ConditionCatalog(Map("ready" -> Condition.Status(Tag("DRV_Ready"))))
  val pump = EquipmentModule("EM-01", "pump", controlModules = Vector(
    ControlModule(CmType.DO, Tag("P-01"), "run", ConditionRef("ready")), ControlModule(CmType.AO, Tag("SC-01"), "speed")))
  def project(brand: String, devices: DeviceInterface*): SigmaProject = SigmaProject(
    cells = Vector(ProcessCell("A", "a", Vector(ProcessUnit("U-01", "u", reads, Vector(pump),
      Phases(PhaseModelKind.StateMachine, Vector.empty), controller = Some("PLC-1"))))),
    controllers = Vector(Controller("PLC-1", Some(PlcConfig(brand, "10.0.0.1")), Some("PL1"),
      Connection(interfaceDbBase = Some(900)))),
    deviceInterfaces = devices.toVector)

  val siemens = "Siemens S7-1500"
  /** A drive the controller reads over Modbus: a REAL at 100, two bits of 102, one of 110. */
  val drive = DeviceInterface("Drive", "PLC-1", DeviceEnd("DRV", "10.0.0.9", unitId = Some(3), connectionId = Some(4)),
    timeoutS = 3, heartbeat = Some("Alive"), points = Vector(
      DevicePoint("Speed", analog = true, at = Some("100")), DevicePoint("Ready", at = Some("102")),
      DevicePoint("Alive", at = Some("102.1")), DevicePoint("Fault", at = Some("110"))))
  /** A third-party S7 the controller writes with PUT: a REAL at byte 10, a BOOL at 15.2. */
  val cmd = DeviceInterface("Cmd", "PLC-1", DeviceEnd("S7X", "10.0.0.20", dbNumber = Some(12), rack = Some(0),
    slot = Some(2), connectionId = Some(5)), DeviceDirection.ToDevice, Protocol.PutGet,
    points = Vector(DevicePoint("SC-01", at = Some("10")), DevicePoint("P-01", at = Some("15.2"))))
  /** A panel, Modbus master, writing into registers the controller serves. */
  val panel = DeviceInterface("Panel", "PLC-1", DeviceEnd("HMI", "10.0.0.30", connectionId = Some(6)),
    plcRole = Role.Server, points = Vector(DevicePoint("Start"), DevicePoint("Rate", analog = true)))
