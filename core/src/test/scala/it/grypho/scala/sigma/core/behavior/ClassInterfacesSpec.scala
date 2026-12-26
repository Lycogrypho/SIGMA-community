package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0062 — an interface declared on a unit class: members in class terms, each bound
  * instance given consumers materialised as its own interface (SIGMA DesignNotes §5.55). */
class ClassInterfacesSpec extends AnyFunSpec with Matchers:

  import ClassMember.*

  private val tankEm = EmClass("tank", controlModules = Vector(
    CmShape(CmType.DI, "$high", "high"), CmShape(CmType.AI, "$level", "level")))
  private val level = ClassInterface("Level", Vector(OfSlotTag("tank", "$high"), OfSlot("tank")))
  private val tankClass = UnitClass(emSlots = Vector(EmSlot("tank", "TankEm")), interfaces = Vector(level))
  private val classes = ClassCatalog(unitClasses = Map("Tank" -> tankClass), emClasses = Map("TankEm" -> tankEm))

  private def instance(id: String, em: String, ls: String, lt: String, consumers: String*) =
    ProcessUnit(id, id, ConditionCatalog(Map.empty), Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty),
      classRef = Some("Tank"),
      emBindings = Vector(EmBinding("tank", em, "tank", Map("$high" -> ls, "$level" -> lt))),
      controller = Some("PLC-1"),
      interfaceBindings = Vector(InterfaceBinding("Level", consumers.toVector, Protocol.ModbusTcp, 500)))
  private val cells = Vector(ProcessCell("A", "a", Vector(
    instance("U-01", "EM-01", "LS-01", "LT-01", "PLC-2"),
    instance("U-02", "EM-02", "LS-02", "LT-02", "PLC-2"),
    instance("U-03", "EM-03", "LS-03", "LT-03"))))

  private val made = Interfaces.fromClasses(cells, classes)

  describe("materialising"):

    it("makes one interface per instance given consumers, named after the unit"):
      made.map(i => (i.name, i.producer, i.consumers)) shouldBe Vector(
        ("Level_U_01", "PLC-1", Vector("PLC-2")), ("Level_U_02", "PLC-1", Vector("PLC-2")))

    it("carries the instance's wiring"):
      made.map(i => (i.protocol, i.updatePeriodMs)).distinct shouldBe Vector((Protocol.ModbusTcp, 500))

    it("resolves slots and slot tags to the instance's own modules and signals"):
      made.head.selections shouldBe Vector(
        MemberSelection.OfSignal(Tag("LS-01")), MemberSelection.OfEm("A", "U-01", "EM-01"))
      val flat = cells.map(c => Flatten.cell(c, classes).fold(e => fail(e.toString), identity))
      made.map(Interfaces.members(_, flat).map(_.tag.value)) shouldBe
        Vector(Vector("LS-01", "LT-01"), Vector("LS-02", "LT-02"))

    it("gives two instances on one pair of controllers two blocks"):
      made.map(i => Interfaces.blockName("PL1", "PL2", i.name)) shouldBe Vector("PL1_PL2_Level_U_01", "PL1_PL2_Level_U_02")

  describe("the class's checks"):
    def problems(ci: ClassInterface*) =
      Interfaces.classProblems(classes.copy(unitClasses = Map("Tank" -> tankClass.copy(interfaces = ci.toVector))))
        .map(_.message).mkString("; ")

    it("accepts members naming the class's slots and slot tags"):
      problems(level, ClassInterface("All", Vector(WholeUnit))) shouldBe empty

    it("refuses a slot or a slot tag the class does not have"):
      problems(ClassInterface("Bad", Vector(OfSlot("pump"), OfSlotTag("tank", "$flow")))) should (
        include("interface 'Bad': of class 'Tank': slot 'pump' names no slot") and
        include("slot tag '$flow' of slot 'tank' names no control module"))

    it("refuses a name unfit for a block, one given twice, and an interface with no member"):
      val msg = problems(ClassInterface("Le vel", Vector(WholeUnit)), level, level.copy(name = "LEVEL"),
        ClassInterface("Empty"))
      msg should include("interface 'Le vel': of class 'Tank': its name must be letters")
      msg should include("interface 'Level': of class 'Tank': declared twice")
      msg should include("interface 'Empty': of class 'Tank': carries no member")

  describe("the instances' checks"):
    it("refuses wiring on an unbound unit, wiring of an undeclared interface, and wiring twice"):
      val loose = ProcessUnit("U-09", "u", ConditionCatalog(Map.empty), Vector.empty,
        Phases(PhaseModelKind.StateMachine, Vector.empty), interfaceBindings = Vector(InterfaceBinding("Level")))
      val odd = cells.head.units.head.copy(interfaceBindings = Vector(InterfaceBinding("Flow"), InterfaceBinding("Level"),
        InterfaceBinding("Level")))
      val msg = Interfaces.bindingProblems(Vector(ProcessCell("A", "a", Vector(loose, odd))), classes)
        .map(_.message).mkString("; ")
      msg should include("interface 'Level': unit 'A/U-09' is bound to no class, so it wires no class interface")
      msg should include("interface 'Flow': unit 'A/U-01' wires it, but class 'Tank' declares no such interface")
      msg should include("interface 'Level': unit 'A/U-01' wires it twice")
