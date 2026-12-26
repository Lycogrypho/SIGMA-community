package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Project-level fields both codecs must carry: the envelope is written by hand in each, so
  * a field added to `SigmaProject` is dropped until it is listed (Codecs.scala says so). */
class ProjectFieldsCodecSpec extends AnyFunSpec with Matchers:

  private val cell = ProcessCell("C", "c", Vector(
    ProcessUnit("U-01", "u", ConditionCatalog(Map.empty), Vector.empty,
      Phases(PhaseModelKind.StateMachine, Vector.empty), controller = Some("PLC-2"))),
    controller = Some("PLC-1"))

  private val cleaning = UnitMode("Cleaning", 4, Set("stopped", "idle", "execute"), Map("Start" -> ConditionRef("clean")))
  private val project  = SigmaProject(cells = Vector(cell),
    modes       = UnitMode.standard :+ cleaning,
    controllers = Vector(Controller("PLC-1", Some(PlcConfig("Siemens", "10.0.0.1"))), Controller("PLC-2")))

  private def json: SigmaProject = SigmaProject.decode(SigmaProject.encode(project)).fold(e => fail(e.toString), identity)
  private def xml: SigmaProject  = SigmaProject.decodeXml(SigmaProject.encodeXml(project)).fold(e => fail(e.toString), identity)

  // SIGMA F_0057 — neither codec wrote `modes`: a project's own PackML modes (M42.10) were lost on
  // every save, though format 8 was bumped so that they would not be.
  describe("unit modes (SIGMA F_0057)"):
    it("round-trip through JSON"):
      json.modes shouldBe project.modes
    it("round-trip through XML"):
      xml.modes shouldBe project.modes
    it("read as the standard modes from a file that has none"):
      SigmaProject.decode("""{"sigmaFormatVersion":13,"sigmaVersion":"t","cells":[]}""")
        .map(_.modes) shouldBe Right(UnitMode.standard)

  describe("controllers (SIGMA F_0048)"):
    it("round-trip through JSON, with each cell's and unit's assignment"):
      (json.controllers, json.cells) shouldBe (project.controllers, project.cells)
    it("round-trip through XML"):
      (xml.controllers, xml.cells) shouldBe (project.controllers, project.cells)

  // SIGMA F_0062 — a unit class's interfaces, and an instance's wiring of them.
  describe("interfaces on unit classes (SIGMA F_0062)"):
    val classes = ClassCatalog(
      unitClasses = Map("Tank" -> UnitClass(emSlots = Vector(EmSlot("tank", "TankEm")), interfaces = Vector(
        ClassInterface("Level", Vector(ClassMember.WholeUnit, ClassMember.OfSlot("tank"),
          ClassMember.OfSlotTag("tank", "$high")))))),
      emClasses = Map("TankEm" -> EmClass("tank", controlModules = Vector(CmShape(CmType.DI, "$high", "high")))))
    val bound = ProcessUnit("U-01", "u", ConditionCatalog(Map.empty), Vector.empty,
      Phases(PhaseModelKind.StateMachine, Vector.empty), classRef = Some("Tank"),
      emBindings = Vector(EmBinding("tank", "EM-01", "tank", Map("$high" -> "LS-01"))), controller = Some("PLC-1"),
      interfaceBindings = Vector(InterfaceBinding("Level", Vector("PLC-2"), Protocol.OpcUa, 250, 2,
        Initiator.Producer, WordOrder.LowFirst)))
    val withClass = SigmaProject(cells = Vector(ProcessCell("C", "c", Vector(bound))), classes = classes,
      controllers = Vector(Controller("PLC-1"), Controller("PLC-2")))

    it("round-trip through JSON and XML"):
      Vector(SigmaProject.decode(SigmaProject.encode(withClass)), SigmaProject.decodeXml(SigmaProject.encodeXml(withClass)))
        .foreach(r => r.map(p => (p.classes, p.cells)) shouldBe Right((withClass.classes, withClass.cells)))

    it("materialise once when the project is flattened, however often"):
      val once  = withClass.flattenAll.fold(e => fail(e.toString), identity)
      val twice = once.flattenAll.fold(e => fail(e.toString), identity)
      (once.interfaces.map(_.name), twice.interfaces.map(_.name)) shouldBe (Vector("Level_U_01"), Vector("Level_U_01"))
      withClass.allInterfaces.head.selections should contain(MemberSelection.OfSignal(Tag("LS-01")))

  // SIGMA F_0063 — interfaces to devices outside the project, every field of the device end.
  describe("interfaces to devices (SIGMA F_0063)"):
    val devices = project.copy(deviceInterfaces = Vector(
      DeviceInterface("Drive", "PLC-1", DeviceEnd("DRV", "10.0.0.9", Some(5020), Some(3), Some("opc.tcp://d:4840"),
        Some("urn:drive"), Some(12), Some(0), Some(2), Some(7)), DeviceDirection.FromDevice, Protocol.ModbusTcp,
        Role.Client, 250, 3, Some("Alive"), WordOrder.LowFirst,
        Vector(DevicePoint("Speed", analog = true, at = Some("100")), DevicePoint("Alive", at = Some("102.3")))),
      DeviceInterface("Setpoint", "PLC-1", DeviceEnd("DRV", "10.0.0.9"), DeviceDirection.ToDevice, Protocol.PutGet,
        Role.Server, points = Vector(DevicePoint("LS-01")))))

    it("round-trip through JSON and XML"):
      Vector(SigmaProject.decode(SigmaProject.encode(devices)), SigmaProject.decodeXml(SigmaProject.encodeXml(devices)))
        .foreach(r => r.map(_.deviceInterfaces) shouldBe Right(devices.deviceInterfaces))
    it("leave a project with none writing the XML it did"):
      SigmaProject.encodeXml(project) should not include "deviceInterfaces"

  describe("interfaces, controller IDs and connections (SIGMA F_0056)"):
    val linked = project.copy(
      controllers = Vector(
        Controller("PLC-1", Some(PlcConfig("Siemens", "10.0.0.1")), Some("PL1"),
          Connection(rack = Some(0), slot = Some(1), connectionIds = Map("PLC-2" -> 3, "PLC-3" -> 4),
            putGetLimitBytes = Some(160), interfaceDbBase = Some(900))),
        Controller("PLC-2", id = Some("PL2"), conn = Connection(modbusPort = Some(5020), modbusUnitId = Some(7),
          registerBase = Some(100), opcUaEndpoint = Some("opc.tcp://10.0.0.2:4840"),
          opcUaNamespaceUri = Some("urn:plc2"), opcUaDevice = Some("Device")))),
      interfaces = Vector(
        Interface("Tank", "PLC-1", Vector("PLC-2", "PLC-3"), Protocol.PutGet, 500, 2,
          Vector(MemberSelection.OfUnit("C", "U-01"), MemberSelection.OfEm("C", "U-01", "EM-01/EM-IN"),
            MemberSelection.OfSignal(Tag("LS-01")))),
        // SIGMA F_0061 — the initiator and the word order travel too.
        Interface("Feed", "PLC-2", Vector("PLC-1"), Protocol.ModbusTcp, 250, 1,
          Vector(MemberSelection.OfSignal(Tag("LS-02"))), Initiator.Producer, WordOrder.LowFirst)))
    def viaJson = SigmaProject.decode(SigmaProject.encode(linked)).fold(e => fail(e.toString), identity)
    def viaXml  = SigmaProject.decodeXml(SigmaProject.encodeXml(linked)).fold(e => fail(e.toString), identity)

    it("round-trip through JSON"):
      (viaJson.controllers, viaJson.interfaces) shouldBe (linked.controllers, linked.interfaces)
    it("round-trip through XML, selections in order"):
      (viaXml.controllers, viaXml.interfaces) shouldBe (linked.controllers, linked.interfaces)
    it("leave a controller with neither writing the XML it did"):
      SigmaProject.encodeXml(project) should include("""<controller name="PLC-2"/>""")
      SigmaProject.encodeXml(project) should not include "interfaces"
