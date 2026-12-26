package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.{Connection, Controller, OpcUaIdentity, PlcConfig, SigmaProject}
import org.scalatest.EitherValues
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0056 — controller IDs and connections, and interfaces, through the gate; renames that
  * follow into interfaces, and the hierarchy the frontend builds its member tree from. */
class InterfaceMutationsSpec extends AnyFunSpec with Matchers with EitherValues:

  private def unit(id: String, em: EquipmentModule, controller: String, conds: ConditionCatalog) =
    ProcessUnit(id, id, conds, Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty),
      controller = Some(controller))
  private val tank = EquipmentModule("EM-01", "tank",
    controlModules = Vector(ControlModule(CmType.DI, Tag("LS-01"), "high"), ControlModule(CmType.AI, Tag("LT-01"), "level")))
  private val pump = EquipmentModule("EM-02", "pump", controlModules = Vector(ControlModule(CmType.DI, Tag("LS-02"), "dry")))
  private val none = ConditionCatalog(Map.empty)
  private val reads = ConditionCatalog(Map("full" -> Condition.Status(Tag("LS-01"))))
  private def siemens(n: String, id: String) = Controller(n, Some(PlcConfig("Siemens S7-1500", "10.0.0.1")), Some(id))

  private val base = SigmaProject(
    cells = Vector(ProcessCell("A", "a", Vector(unit("U-01", tank, "PLC-1", none), unit("U-02", pump, "PLC-2", none)))),
    controllers = Vector(siemens("PLC-1", "PL1"), siemens("PLC-2", "PL2")))
  private val tankIface = Interface("Tank", "PLC-1", Vector("PLC-2"),
    selections = Vector(MemberSelection.OfEm("A", "U-01", "EM-01")))
  private val linked = ProjectMutations.saveInterface(base, None, tankIface).value
  /** `linked` with U-02 reading LS-01, which only the interface makes legal. */
  private val reading = linked.copy(cells = linked.cells.map(c =>
    c.copy(units = c.units.map(u => if u.id == "U-02" then u.copy(conditions = reads) else u))))

  describe("controller ID and connection"):
    it("sets an ID, clears it, and refuses one that breaks the rules"):
      ProjectMutations.setControllerId(base, "PLC-1", Some("TNK")).value.controllers.head.id shouldBe Some("TNK")
      ProjectMutations.setControllerId(base, "PLC-1", Some(" ")).value.controllers.head.id shouldBe None
      ProjectMutations.setControllerId(base, "PLC-1", Some("X")).left.value should include("must be 3 to 5")
      ProjectMutations.setControllerId(base, "PLC-9", Some("ABC")).left.value should include("unknown controller")

    it("stores the connection data"):
      val conn = Connection(Some(0), Some(1), Map("PLC-2" -> 3), Some(160), Some(900))
      ProjectMutations.setControllerConnection(base, "PLC-1", conn).value.controllers.head.conn shouldBe conn

    // SIGMA F_0109 - the mutation gate checks the OPC UA security as the project gate does.
    it("stores OPC UA security, and refuses what a client would refuse"):
      val user = Connection(opcUaSecurityPolicy = Some("Basic256Sha256"), opcUaIdentity = Some(OpcUaIdentity.User),
        opcUaUser = Some("aca"))
      ProjectMutations.setControllerConnection(base, "PLC-1", user).value.controllers.head.conn shouldBe user
      ProjectMutations.setControllerConnection(base, "PLC-1", user.copy(opcUaSecurityPolicy = Some("None")))
        .left.value should include("controller 'PLC-1': an OPC UA user identity is sent only over a secured policy, not None")

    it("reads the form's connection, refusing an identity the model does not have"):
      val node = InterfaceCodec.connection(Connection(opcUaSecurityPolicy = Some("None"), opcUaIdentity = Some(OpcUaIdentity.Anonymous)))
      node.opcUaIdentity shouldBe Some("anonymous")
      InterfaceCodec.connection(node).value shouldBe
        Connection(opcUaSecurityPolicy = Some("None"), opcUaIdentity = Some(OpcUaIdentity.Anonymous))
      InterfaceCodec.connection(node.copy(opcUaIdentity = Some("root"))).left.value should include("unknown OPC UA identity 'root'")
      InterfaceCodec.opcUaSecurity.identities shouldBe Vector("anonymous", "user", "certificate")

  describe("interfaces"):
    it("adds one, and refuses a second of the same name and one the gate rejects"):
      linked.interfaces shouldBe Vector(tankIface)
      ProjectMutations.saveInterface(linked, None, tankIface).left.value should include("already exists")
      ProjectMutations.saveInterface(base, None, tankIface.copy(protocol = Protocol.Msg)).left.value should
        include("MSG runs between Logix controllers")

    it("replaces one by its previous name, renaming it"):
      val r = ProjectMutations.saveInterface(linked, Some("Tank"), tankIface.copy(name = "Level", heartbeatS = 2)).value
      r.interfaces.map(i => (i.name, i.heartbeatS)) shouldBe Vector(("Level", 2))
      ProjectMutations.saveInterface(linked, Some("Nope"), tankIface).left.value should include("unknown interface")

    it("makes a consumer's read of the producer's signal legal, and its removal illegal again"):
      ProjectMutations.validate(reading).isRight shouldBe true
      ProjectMutations.removeInterface(reading, "Tank").left.value should include("add it to an interface")
      ProjectMutations.removeInterface(linked, "Tank").value.interfaces shouldBe empty

  describe("renames and removals"):
    it("renames a controller into interface ends and partners' connections"):
      val conn = linked.copy(controllers = linked.controllers.map(c =>
        if c.name == "PLC-2" then c.copy(conn = Connection(connectionIds = Map("PLC-1" -> 5))) else c))
      val r = ProjectMutations.renameController(conn, "PLC-1", "PLC-A").value
      (r.interfaces.head.producer, r.controllers(1).conn.connectionIds) shouldBe ("PLC-A", Map("PLC-A" -> 5))

    it("refuses to remove a controller an interface names"):
      val spare = linked.copy(cells = linked.cells.map(c => c.copy(units = c.units.filterNot(_.id == "U-02"))))
      ProjectMutations.removeController(spare, "PLC-2").left.value should include("end of interface 'Tank'")

    it("follows a cell, unit or module rename into the selections"):
      ProjectMutations.renameCell(linked, "A", "B").value.interfaces.head.selections shouldBe
        Vector(MemberSelection.OfEm("B", "U-01", "EM-01"))
      ProjectMutations.renameUnit(linked, "A", "U-01", "U-09").value.interfaces.head.selections shouldBe
        Vector(MemberSelection.OfEm("A", "U-09", "EM-01"))
      ProjectMutations.renameEm(linked, "A", "U-01", "EM-01", "EM-T").value.interfaces.head.selections shouldBe
        Vector(MemberSelection.OfEm("A", "U-01", "EM-T"))

  describe("the hierarchy"):
    val h = ProjectDto.toHierarchy(linked)
    it("lists each controller's own signals, with their module paths"):
      h.controllers.head.signals.map(s => (s.unit, s.emPath, s.tag, s.kind)) shouldBe
        Vector(("U-01", "EM-01", "LS-01", "DI"), ("U-01", "EM-01", "LT-01", "AI"))
    it("lists each interface with the members the server resolved"):
      h.interfaces.map(i => (i.name, i.members)) shouldBe Vector(("Tank", Vector("LS-01", "LT-01")))
    // SIGMA F_0066 — where the SCADA reaches each controller, as the exports and the simulation place it.
    it("lists each controller's SCADA blocks with their node ids, and its namespace"):
      val plc1 = h.controllers.head
      plc1.scadaNamespace shouldBe Some("http://www.siemens.com/simatic-s7-opcua")
      // U-01 has no output, parameter or phase: nothing for the SCADA to write.
      plc1.scada.map(b => (b.name, b.written)) shouldBe Vector(("PL1_SCADA_U_01", false))
      plc1.scada.head.members.find(_.name == "CM_LT_01").map(m => (m.dataType, m.nodeId)) shouldBe
        Some(("Real", "\"PL1_SCADA_U_01\".\"CM_LT_01\""))
      // The consumer's own block, for the interface's statuses.
      h.controllers(1).scada.map(_.name) should contain("PL2_SCADA")
    it("lists the protocols, every one generated since SIGMA F_0064"):
      h.protocols.find(_.name == "PutGet").map(_.pendingIn) shouldBe Some("")
      h.protocols.find(_.name == "OpcUa").map(_.pendingIn) shouldBe Some("")
      h.protocols.find(_.name == "Msg").map(_.pendingIn) shouldBe Some("")
