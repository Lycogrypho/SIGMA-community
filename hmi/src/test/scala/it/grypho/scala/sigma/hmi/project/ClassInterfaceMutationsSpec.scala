package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.{ClassInterfaceNode, ClassMemberNode, ClassOriginNode, InterfaceBindingNode}
import it.grypho.scala.sigma.persistence.{Controller, PlcConfig, SigmaProject}
import org.scalatest.EitherValues
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0062 — a unit class's interfaces and each instance's wiring of them, through the gate;
  * the edits that follow into the wiring, and the hierarchy the frontend reads. */
class ClassInterfaceMutationsSpec extends AnyFunSpec with Matchers with EitherValues:

  import ClassMember.*

  private val tankEm = EmClass("tank", controlModules = Vector(
    CmShape(CmType.DI, "$high", "high"), CmShape(CmType.AI, "$level", "level")))
  private val tankClass = UnitClass(emSlots = Vector(EmSlot("tank", "TankEm")))
  private def instance(id: String, em: String, ls: String, lt: String) =
    ProcessUnit(id, id, ConditionCatalog(Map.empty), Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty),
      classRef = Some("Tank"), emBindings = Vector(EmBinding("tank", em, "tank", Map("$high" -> ls, "$level" -> lt))),
      controller = Some("PLC-1"))
  private def siemens(n: String, id: String) = Controller(n, Some(PlcConfig("Siemens S7-1500", "10.0.0.1")), Some(id))
  private val consumer = ProcessUnit("U-09", "u", ConditionCatalog(Map.empty), Vector.empty,
    Phases(PhaseModelKind.StateMachine, Vector.empty), controller = Some("PLC-2"))

  private val base = SigmaProject(
    cells = Vector(ProcessCell("A", "a", Vector(instance("U-01", "EM-01", "LS-01", "LT-01"),
      instance("U-02", "EM-02", "LS-02", "LT-02"), consumer))),
    classes = ClassCatalog(unitClasses = Map("Tank" -> tankClass), emClasses = Map("TankEm" -> tankEm)),
    controllers = Vector(siemens("PLC-1", "PL1"), siemens("PLC-2", "PL2")))
  private val level = ClassInterface("Level", Vector(OfSlotTag("tank", "$high")))
  private val declared = ProjectMutations.saveClassInterface(base, "Tank", None, level).value
  private val wired = ProjectMutations.setInterfaceBinding(declared, "A", "U-01", InterfaceBinding("Level", Vector("PLC-2"))).value
  /** `wired` with U-09 reading LS-01, which only U-01's instance of `Level` makes legal. */
  private val reading = wired.copy(cells = wired.cells.map(c => c.copy(units = c.units.map(u =>
    if u.id == "U-09" then u.copy(conditions = ConditionCatalog(Map("full" -> Condition.Status(Tag("LS-01"))))) else u))))

  describe("a class's interfaces"):
    it("adds one, and refuses a second of the same name and a member the class lacks"):
      declared.classes.unitClasses("Tank").interfaces shouldBe Vector(level)
      ProjectMutations.saveClassInterface(declared, "Tank", None, level).left.value should include("already declares")
      ProjectMutations.saveClassInterface(base, "Tank", None, ClassInterface("Bad", Vector(OfSlot("pump")))).left.value should
        include("slot 'pump' names no slot")
      ProjectMutations.saveClassInterface(base, "Nope", None, level).left.value should include("unknown unit class")

    it("renames one, and every instance's wiring follows"):
      val r = ProjectMutations.saveClassInterface(wired, "Tank", Some("Level"), level.copy(name = "High")).value
      r.cells.head.units.head.interfaceBindings.map(_.name) shouldBe Vector("High")
      r.allInterfaces.map(_.name) shouldBe Vector("High_U_01")

    it("removes one with every instance's wiring, unless a consumer still reads it"):
      val r = ProjectMutations.removeClassInterface(wired, "Tank", "Level").value
      (r.classes.unitClasses("Tank").interfaces, r.cells.head.units.head.interfaceBindings) shouldBe (Vector.empty, Vector.empty)
      ProjectMutations.removeClassInterface(reading, "Tank", "Level").left.value should include("add it to an interface")

    it("keeps the slot a member names: its removal is refused"):
      ProjectMutations.removeEmSlot(declared, "Tank", "tank").left.value should
        include("slot tag '$high' of slot 'tank' names no control module")

  describe("an instance's wiring"):
    it("offers the instance's own interface to its consumers"):
      wired.allInterfaces.map(i => (i.name, i.producer, i.consumers)) shouldBe Vector(("Level_U_01", "PLC-1", Vector("PLC-2")))
      ProjectMutations.validate(reading).isRight shouldBe true

    it("replaces the wiring it had, and removes it"):
      val r = ProjectMutations.setInterfaceBinding(wired, "A", "U-01", InterfaceBinding("Level", Vector("PLC-2"), heartbeatS = 3)).value
      r.cells.head.units.head.interfaceBindings.map(_.heartbeatS) shouldBe Vector(3)
      ProjectMutations.removeInterfaceBinding(wired, "A", "U-01", "Level").value.allInterfaces shouldBe empty
      ProjectMutations.removeInterfaceBinding(wired, "A", "U-02", "Level").left.value should include("does not wire")

    it("refuses wiring on an unbound unit and wiring of an interface the class does not declare"):
      ProjectMutations.setInterfaceBinding(declared, "A", "U-09", InterfaceBinding("Level")).left.value should
        include("bound to no class")
      ProjectMutations.setInterfaceBinding(declared, "A", "U-01", InterfaceBinding("Flow")).left.value should
        include("declares no such interface")

  describe("controller edits"):
    it("renames a controller into every wiring's consumers"):
      ProjectMutations.renameController(wired, "PLC-2", "PLC-B").value.cells.head.units.head.interfaceBindings.head.consumers shouldBe
        Vector("PLC-B")

    it("refuses to remove a controller a wiring names as a consumer"):
      val spare = wired.copy(cells = wired.cells.map(c => c.copy(units = c.units.filterNot(_.id == "U-09"))))
      ProjectMutations.removeController(spare, "PLC-2").left.value should include("end of interface 'Level_U_01'")

  describe("the hierarchy"):
    val h = ProjectDto.toHierarchy(wired)
    it("lists the class's interfaces and the instance's wiring"):
      h.classes.unitClasses.head.interfaces shouldBe Vector(ClassInterfaceNode("Level", Vector(ClassMemberNode("slotTag", "tank", "$high"))))
      h.cells.head.units.head.interfaceBindings shouldBe Vector(InterfaceBindingNode("Level", Vector("PLC-2"), "PutGet"))
    it("lists the instance's interface with its members and where it is edited"):
      h.interfaces.map(i => (i.name, i.members, i.origin)) shouldBe
        Vector(("Level_U_01", Vector("LS-01"), Some(ClassOriginNode("Tank", "Level", "A", "U-01"))))
    it("decodes what it encodes"):
      InterfaceCodec.toModel(InterfaceCodec.classInterface(level)).value shouldBe level
      val b = InterfaceBinding("Level", Vector("PLC-2"), Protocol.OpcUa, 250, 2, Initiator.Producer, WordOrder.LowFirst)
      InterfaceCodec.toModel(InterfaceCodec.binding(b)).value shouldBe b
      InterfaceCodec.toModel(ClassInterfaceNode("X", Vector(ClassMemberNode("odd")))).left.value should include("unknown member kind")
