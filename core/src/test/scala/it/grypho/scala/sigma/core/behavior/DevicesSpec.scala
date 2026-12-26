package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0063 — interfaces to devices outside the project: the addresses each point resolves to,
  * the names logic reads them by, and every check (SIGMA DesignNotes §5.56). */
class DevicesSpec extends AnyFunSpec with Matchers:

  import DeviceAddress.*

  private val pump = EquipmentModule("EM-01", "pump", controlModules = Vector(
    ControlModule(CmType.DO, Tag("P-01"), "run"), ControlModule(CmType.AO, Tag("SC-01"), "speed")))
  private def unit(id: String, controller: String, conds: ConditionCatalog = ConditionCatalog(Map.empty),
                   ems: Vector[EquipmentModule] = Vector.empty) =
    ProcessUnit(id, id, conds, ems, Phases(PhaseModelKind.StateMachine, Vector.empty), controller = Some(controller))
  private val reads = ConditionCatalog(Map("ready" -> Condition.Status(Tag("DRV_Ready"))))
  private val cells = Vector(ProcessCell("A", "a", Vector(unit("U-01", "PLC-1", reads, Vector(pump)))))
  private val decls = Vector(ControllerDecl("PLC-1", Some("PL1"), Some(PlcBrand.Siemens)),
    ControllerDecl("PLC-2", Some("PL2"), Some(PlcBrand.Rockwell)))

  private val drive = DeviceInterface("Drive", "PLC-1", DeviceEnd("DRV", "10.0.0.9"),
    points = Vector(DevicePoint("Ready"), DevicePoint("Speed", analog = true), DevicePoint("Fault")))
  private def problems(ds: DeviceInterface*): String =
    Devices.validate(cells, decls, ds.toVector, Vector.empty).map(_.message).mkString("; ")

  describe("addresses"):

    it("default to SIGMA's image without its header: REALs first, then BOOLs packed"):
      Devices.resolved(drive, cells).map(p => p.name -> p.address) shouldBe Vector(
        "Ready" -> Register(2, 0), "Speed" -> Register(0, 0), "Fault" -> Register(2, 1))
      Devices.resolved(drive.copy(protocol = Protocol.PutGet), cells).map(_.address) shouldBe
        Vector(Bytes(4, 0), Bytes(0, 0), Bytes(4, 1))
      Devices.resolved(drive.copy(protocol = Protocol.OpcUa), cells).map(_.address) shouldBe
        Vector(Node("Ready"), Node("Speed"), Node("Fault"))

    it("take the point's own where it gives one, leaving the defaults to the rest"):
      val placed = drive.copy(points = Vector(DevicePoint("Ready", at = Some("40.3")),
        DevicePoint("Speed", analog = true, at = Some("100")), DevicePoint("Fault")))
      Devices.resolved(placed, cells).map(_.address) shouldBe Vector(Register(40, 3), Register(100, 0), Register(0, 0))

    it("of a sent point, take its kind from the signal it names"):
      val sent = DeviceInterface("Cmd", "PLC-1", DeviceEnd("DRV", "10.0.0.9"), DeviceDirection.ToDevice,
        points = Vector(DevicePoint("P-01"), DevicePoint("SC-01")))
      Devices.resolved(sent, cells).map(p => (p.name, p.analog, p.address)) shouldBe
        Vector(("P-01", false, Register(2, 0)), ("SC-01", true, Register(0, 0)))

    it("parse per mechanism"):
      Devices.parse(Protocol.ModbusTcp, "12.15") shouldBe Right(Register(12, 15))
      Devices.parse(Protocol.PutGet, "7") shouldBe Right(Bytes(7, 0))
      Devices.parse(Protocol.OpcUa, "\"DB1\".\"x\"") shouldBe Right(Node("\"DB1\".\"x\""))
      Devices.parse(Protocol.ModbusTcp, "x").isLeft shouldBe true

  describe("names"):
    it("read a received point as <device ID>_<point>, and name the block by direction"):
      Devices.receivedName(drive, "Ready") shouldBe "DRV_Ready"
      Devices.blockName(drive, "PL1") shouldBe "DRV_PL1_Drive"
      Devices.blockName(drive.copy(direction = DeviceDirection.ToDevice), "PL1") shouldBe "PL1_DRV_Drive"
    it("give the controller a CommLost and no version check"):
      Devices.statusPoints(Vector(drive), Map("PLC-1" -> "PL1")) shouldBe Vector(("PLC-1", "DRV_PL1_Drive", "CommLost"))
    it("are forced in a run of the cell, as a signal from another cell is"):
      Interfaces.cellExchange(cells, InterfaceWiring(devices = Vector(drive)), "A").forced shouldBe
        Vector("DRV_Ready", "DRV_Speed", "DRV_Fault")

  describe("the checks"):

    it("accept a sound interface, and a controller's logic reading what it receives"):
      problems(drive) shouldBe empty
      Validate.controllers(cells, decls, Vector.empty, Vector(drive)) shouldBe empty

    it("refuse a device ID that breaks the rules or is a controller's"):
      problems(drive.copy(device = DeviceEnd("D", "x"))) should include("device ID 'D' must be 3 to 5")
      problems(drive.copy(device = DeviceEnd("PL2", "x"))) should include("device ID 'PL2' is a controller's ID already")

    it("refuse what the controller's brand does not generate in its role"):
      problems(drive.copy(controller = "PLC-2", plcRole = Role.Server)) should include(
        "'PLC-2' would be the Modbus TCP slave, and a Logix controller has no native Modbus TCP slave")
      problems(drive.copy(controller = "PLC-2", protocol = Protocol.PutGet)) should include(
        "PUT/GET runs between Siemens controllers")

    it("refuse a mechanism that needs SIGMA at both ends (SIGMA F_0064)"):
      problems(drive.copy(protocol = Protocol.TsendTrcv)) should include(
        "TSEND_C/TRCV_C runs between the project's own controllers; a device is reached over Modbus TCP, OPC UA or PUT/GET")

    it("refuse what reaching the device needs and lacks"):
      problems(drive.copy(protocol = Protocol.PutGet)) should include("PUT/GET needs the DB number on device 'DRV'")
      problems(drive.copy(protocol = Protocol.OpcUa)) should include("OPC UA needs the namespace URI")
      problems(drive.copy(device = DeviceEnd("DRV"))) should include("device 'DRV' has no address")

    it("refuse points that collide, do not parse, or do not fit"):
      val msg = problems(drive.copy(points = Vector(
        DevicePoint("Speed", analog = true, at = Some("10")), DevicePoint("Ready", at = Some("11.2")),
        DevicePoint("Fault", at = Some("12.16")), DevicePoint("Odd", at = Some("x")), DevicePoint("Odd"))))
      msg should include("points 'Speed' and 'Ready' share an address on device 'DRV'")
      msg should include("point 'Fault': bit 16 of a 16-bit register")
      msg should include("point 'Odd': 'x' is not a holding register")
      msg should include("lists point 'Odd' twice")
      problems(drive.copy(protocol = Protocol.PutGet, device = DeviceEnd("DRV", "x", dbNumber = Some(5)),
        points = Vector(DevicePoint("Speed", analog = true, at = Some("3"))))) should include(
        "a REAL starts on an even byte of an S7 DB")

    it("refuse an address where the controller serves, and a heartbeat that is no point"):
      problems(drive.copy(plcRole = Role.Server, points = Vector(DevicePoint("Ready", at = Some("4"))))) should include(
        "point 'Ready' has an address, but the controller serves")
      problems(drive.copy(heartbeat = Some("Beat"))) should include("heartbeat 'Beat' is none of its points")

    it("refuse sending what the controller does not own, and a received name its own signal has"):
      problems(DeviceInterface("Cmd", "PLC-1", DeviceEnd("DRV", "x"), DeviceDirection.ToDevice,
        points = Vector(DevicePoint("XV-99")))) should include("sends 'XV-99', which is no signal controller 'PLC-1' owns")
      val clash = Vector(ProcessCell("A", "a", Vector(unit("U-01", "PLC-1", ems = Vector(EquipmentModule("EM-01", "x",
        controlModules = Vector(ControlModule(CmType.DI, Tag("DRV_Ready"), "x"))))))))
      Devices.validate(clash, decls, Vector(drive), Vector.empty).map(_.message).mkString should include(
        "'Ready' arrives as 'DRV_Ready', which signal 'DRV_Ready' of controller 'PLC-1' already names")

    // SIGMA F_0180 — every received name once per controller, across its device interfaces.
    it("refuse two interfaces of one device that receive a point of one name"):
      val fast = drive.copy(name = "Fast", points = Vector(DevicePoint("Ready")))
      val slow = drive.copy(name = "Slow", points = Vector(DevicePoint("Ready"), DevicePoint("Fault")))
      problems(fast, slow) should include(
        "point 'Ready' of device interface 'Fast' and point 'Ready' of device interface 'Slow' would both be received as 'DRV_Ready'")

    it("refuse two devices whose points fold to one received name, in any case"):
      val mine  = drive.copy(points = Vector(DevicePoint("A_B")))
      val other = DeviceInterface("Valve", "PLC-1", DeviceEnd("DRV_A", "10.0.0.8"), points = Vector(DevicePoint("b")))
      problems(mine, other) should include("would both be received as 'DRV_A_B' / 'DRV_A_b'")

    // SIGMA F_0198 — and across its device interfaces and its interfaces with other controllers.
    describe("with what the controller receives from other controllers (SIGMA F_0198)"):

      def owning(cell: String, unitId: String, controller: String, tag: String) =
        ProcessCell(cell, cell, Vector(unit(unitId, controller, ems = Vector(EquipmentModule("EM-01", "x",
          controlModules = Vector(ControlModule(CmType.DI, Tag(tag), "x")))))))
      def link(name: String, from: String, tag: String) =
        Interface(name, from, Vector("PLC-1"), Protocol.ModbusTcp, 500, 2, Vector(MemberSelection.OfSignal(Tag(tag))))
      val decls3 = decls :+ ControllerDecl("PLC-3", Some("PL2_X"), Some(PlcBrand.Siemens))
      def messages(cs: Vector[ProcessCell], ds: Vector[DeviceInterface], is: Vector[Interface]) =
        Devices.validate(cs, decls3, ds, is).map(_.message).mkString("; ")

      it("refuse a device point and another controller's signal received under one name"):
        val device = drive.copy(device = DeviceEnd("PLX", "10.0.0.7"), points = Vector(DevicePoint("Y")))
        val pl2x   = device.copy(device = DeviceEnd("PL2_X", "10.0.0.7"))
        messages(cells :+ owning("B", "U-02", "PLC-2", "X_Y"), Vector(pl2x), Vector(link("Link", "PLC-2", "X_Y"))) should
          include("point 'Y' of device interface 'Drive' and signal 'X_Y' of controller 'PLC-2' would both be received " +
            "as 'PL2_X_Y' on controller 'PLC-1'; rename one")
        messages(cells :+ owning("B", "U-02", "PLC-2", "X_Y"), Vector(device), Vector(link("Link", "PLC-2", "X_Y"))) should
          not include "would both be received"

      it("refuse two other controllers' signals received under one name"):
        val cs = cells :+ owning("B", "U-02", "PLC-2", "X_Y") :+ owning("C", "U-03", "PLC-3", "Y")
        messages(cs, Vector.empty, Vector(link("Two", "PLC-2", "X_Y"), link("Three", "PLC-3", "Y"))) should include(
          "signal 'X_Y' of controller 'PLC-2' and signal 'Y' of controller 'PLC-3' would both be received as " +
            "'PL2_X_Y' on controller 'PLC-1'; rename one")

      it("leave one signal received through two interfaces to the interfaces' own check"):
        val cs = cells :+ owning("B", "U-02", "PLC-2", "X_Y")
        messages(cs, Vector.empty, Vector(link("One", "PLC-2", "X_Y"), link("Again", "PLC-2", "X_Y"))) should
          not include "would both be received"

    it("pass two interfaces of one device whose points differ"):
      val fast = drive.copy(name = "Fast", points = Vector(DevicePoint("Ready")))
      val slow = drive.copy(name = "Slow", points = Vector(DevicePoint("Fault")))
      problems(fast, slow) should not include "would both be received"

    // SIGMA F_0131 — the PLC ignores case.
    it("refuse a received name that one of the controller's signals has but for case"):
      val clash = Vector(ProcessCell("A", "a", Vector(unit("U-01", "PLC-1", ems = Vector(EquipmentModule("EM-01", "x",
        controlModules = Vector(ControlModule(CmType.DI, Tag("drv_ready"), "x"))))))))
      Devices.validate(clash, decls, Vector(drive), Vector.empty).map(_.message).mkString should include(
        "'Ready' arrives as 'DRV_Ready', which signal 'drv_ready' of controller 'PLC-1' already names")

    it("refuse one device at two addresses, and a name an interface between controllers has"):
      Devices.validate(cells, decls, Vector(drive, drive.copy(name = "Other", device = DeviceEnd("DRV", "10.0.0.8"))),
        Vector(Interface("Drive", "PLC-1", Vector("PLC-2")))).map(_.message).mkString("; ") should (
        include("device 'DRV' is at '10.0.0.9' in interface 'Drive', not '10.0.0.8'") and
        include("is also the name of an interface between controllers"))
