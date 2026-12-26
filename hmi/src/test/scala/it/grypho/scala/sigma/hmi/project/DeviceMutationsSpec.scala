package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.{DeviceEndNode, DeviceInterfaceNode, DevicePointNode}
import it.grypho.scala.sigma.persistence.{Connection, Controller, PlcConfig, SigmaProject}
import org.scalatest.EitherValues
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0063 — interfaces to devices outside the project, through the gate; the edits that
  * follow into them, and the hierarchy the frontend reads. */
class DeviceMutationsSpec extends AnyFunSpec with Matchers with EitherValues:

  private val unit = ProcessUnit("U-01", "u", ConditionCatalog(Map.empty),
    Vector(EquipmentModule("EM-01", "pump", controlModules = Vector(ControlModule(CmType.DO, Tag("P-01"), "run")))),
    Phases(PhaseModelKind.StateMachine, Vector.empty), controller = Some("PLC-1"))
  private val base = SigmaProject(cells = Vector(ProcessCell("A", "a", Vector(unit))),
    controllers = Vector(Controller("PLC-1", Some(PlcConfig("Siemens S7-1500", "10.0.0.1")), Some("PL1"), Connection())))
  private val drive = DeviceInterface("Drive", "PLC-1", DeviceEnd("DRV", "10.0.0.9"),
    points = Vector(DevicePoint("Ready", at = Some("4.2")), DevicePoint("Speed", analog = true)))
  private val saved = ProjectMutations.saveDeviceInterface(base, None, drive).value
  /** `saved` with U-01 reading DRV_Ready. */
  private val reading = saved.copy(cells = saved.cells.map(c => c.copy(units = c.units.map(u =>
    u.copy(conditions = ConditionCatalog(Map("ready" -> Condition.Status(Tag("DRV_Ready")))))))))

  describe("saving"):
    it("adds one, and refuses a second of the same name and one the gate rejects"):
      saved.deviceInterfaces shouldBe Vector(drive)
      ProjectMutations.saveDeviceInterface(saved, None, drive).left.value should include("already exists")
      ProjectMutations.saveDeviceInterface(base, None, drive.copy(device = DeviceEnd("PL1", "x"))).left.value should
        include("device ID 'PL1' is a controller's ID already")

    it("replaces one by its previous name, renaming it"):
      ProjectMutations.saveDeviceInterface(saved, Some("Drive"), drive.copy(name = "Vfd")).value.deviceInterfaces
        .map(_.name) shouldBe Vector("Vfd")
      ProjectMutations.saveDeviceInterface(saved, Some("Nope"), drive).left.value should include("unknown device interface")

  describe("removing"):
    it("removes one nothing reads, and refuses while logic reads one of its points"):
      ProjectMutations.removeDeviceInterface(saved, "Drive").value.deviceInterfaces shouldBe empty
      ProjectMutations.removeDeviceInterface(reading, "Drive").left.value should include("'A/U-01' reads 'DRV_Ready'")

  describe("controller edits"):
    it("follow a controller's rename, and refuse its removal"):
      ProjectMutations.renameController(saved, "PLC-1", "PLC-A").value.deviceInterfaces.head.controller shouldBe "PLC-A"
      val spare = saved.copy(cells = saved.cells.map(_.copy(units = Vector.empty)))
      ProjectMutations.removeController(spare, "PLC-1").left.value should include("end of interface 'Drive'")

  describe("the hierarchy"):
    it("lists each device interface with where each point lies, by the server's rule"):
      ProjectDto.toHierarchy(saved).deviceInterfaces.map(_.points) shouldBe Vector(Vector(
        DevicePointNode("Ready", at = "4.2", resolved = "register 4.2"),
        DevicePointNode("Speed", analog = true, resolved = "registers 0-1")))
    it("decodes what it encodes"):
      InterfaceCodec.toModel(InterfaceCodec.device(drive, base.cells)).value shouldBe drive
      InterfaceCodec.toModel(DeviceInterfaceNode("X", "PLC-1", DeviceEndNode("DRV"), direction = "Sideways"))
        .left.value should include("unknown direction")
