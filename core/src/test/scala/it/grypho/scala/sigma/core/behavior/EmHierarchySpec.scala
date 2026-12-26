package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0074 — command flows down the EM hierarchy one level at a time (SIGMA DesignNotes §5.60): a
  * phase commands top-level EMs only, an EM's state commands its own direct children. */
class EmHierarchySpec extends AnyFunSpec with Matchers:

  private val heater = EquipmentModule("heater", "heater", parameters = Vector(Parameter("Temp", "C", 0.0, 120.0)),
    states = Vector(State("off", Vector.empty), State("heating", Vector.empty)))
  private val mixer = EquipmentModule("mixer", "mixer", states = Vector(State("off", Vector.empty), State("mixing", Vector.empty)))
  private def tank(run: State) = EquipmentModule("EM-01", "tank",
    parameters = Vector(Parameter("Setpoint", "C", 20.0, 90.0)),
    states = Vector(State("idle", Vector.empty), run), equipmentModules = Vector(heater, mixer))
  private val run = State("run", Vector.empty, Vector(
    DeviceStatus(EmRef("heater"), StateRef("heating"), Map("Setpoint" -> "Temp")),
    DeviceStatus(EmRef("mixer"), StateRef("mixing"))))
  private def unit(em: EquipmentModule, phaseRef: String = "EM-01", phaseState: String = "run") =
    ProcessUnit("U-01", "u", ConditionCatalog(Map.empty), Vector(em), Phases(PhaseModelKind.StateMachine, Vector(
      Phase("cook", execute = PhaseSlot.Flat(Vector(DeviceStatus(EmRef(phaseRef), StateRef(phaseState)))),
        aborting = PhaseSlot.Flat(), parameters = Vector.empty))))
  private def errors(u: ProcessUnit): List[String] =
    Validate.processCell(ProcessCell("A", "a", Vector(u))).left.getOrElse(Nil).map(_.message)

  describe("a phase"):
    it("commands a top-level EM, whose state commands its children"):
      errors(unit(tank(run))) shouldBe empty

    it("is refused naming an inner EM, the message naming the parent to edit"):
      errors(unit(tank(run), "EM-01/heater", "heating")) shouldBe List(
        "phase 'cook': a phase commands top-level equipment modules only — command 'EM-01/heater' from a state of its parent 'EM-01'")

  describe("an EM state's children"):
    it("must be its direct children"):
      val stray = run.copy(children = Vector(DeviceStatus(EmRef("pump"), StateRef("on"))))
      errors(unit(tank(stray))) shouldBe List(
        "EM-01/run: 'pump' is not a direct child of EM 'EM-01'; an EM state commands its own children only")

    it("must name a state the child has"):
      val wrong = run.copy(children = Vector(DeviceStatus(EmRef("mixer"), StateRef("spinning"))))
      errors(unit(tank(wrong))) shouldBe List("EM-01/run: unknown state 'spinning' of 'EM-01/mixer'")

    it("wires a parameter of each end, whose ranges fit"):
      def wired(from: String, to: String) =
        run.copy(children = Vector(DeviceStatus(EmRef("heater"), StateRef("heating"), Map(from -> to))))
      errors(unit(tank(wired("Nope", "Temp")))) shouldBe List("EM-01/run: EM 'EM-01' has no parameter 'Nope'")
      errors(unit(tank(wired("Setpoint", "Nope")))) shouldBe List("EM-01/run: EM 'EM-01/heater' has no parameter 'Nope'")
      val narrow = heater.copy(parameters = Vector(Parameter("Temp", "C", 30.0, 60.0)))
      errors(unit(tank(run).copy(equipmentModules = Vector(narrow, mixer)))) shouldBe List(
        "EM-01/run: parameter 'Setpoint' does not fit child parameter 'Temp' — [20.0, 90.0] is not within [30.0, 60.0]")

  describe("the class catalog"):
    val inner = EmClass("inner", states = Vector(State("on", Vector.empty)))
    def outer(child: DeviceStatus) = EmClass("outer",
      states = Vector(State("run", Vector.empty, Vector(child))), innerEmSlots = Vector(EmSlot("slotA", "Inner")))
    def problems(c: ClassCatalog) = Validate.classCatalog(c).left.getOrElse(Nil).map(_.message)

    it("accepts an EM class state commanding its own inner slot, and refuses anything else"):
      problems(ClassCatalog(emClasses = Map("Inner" -> inner, "Outer" -> outer(DeviceStatus(EmRef("slotA"), StateRef("on")))))) shouldBe empty
      problems(ClassCatalog(emClasses = Map("Inner" -> inner, "Outer" -> outer(DeviceStatus(EmRef("slotB"), StateRef("on")))))) shouldBe
        List("em class 'Outer'/run: 'slotB' is not a direct child of EM 'Outer'; an EM state commands its own children only")
      problems(ClassCatalog(emClasses = Map("Inner" -> inner, "Outer" -> outer(DeviceStatus(EmRef("slotA"), StateRef("off")))))) shouldBe
        List("em class 'Outer'/run: unknown state 'off' of 'slotA'")

    it("refuses a unit class's phase naming an inner slot"):
      val uc = UnitClass(emSlots = Vector(EmSlot("tank", "Outer")), phases = Phases(PhaseModelKind.StateMachine, Vector(
        Phase("p", execute = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("tank/slotA"), StateRef("on")))),
          aborting = PhaseSlot.Flat(), parameters = Vector.empty))))
      problems(ClassCatalog(unitClasses = Map("U" -> uc),
        emClasses = Map("Inner" -> inner, "Outer" -> outer(DeviceStatus(EmRef("slotA"), StateRef("on")))))) shouldBe List(
        "class 'U' / phase 'p': a phase commands top-level equipment modules only — command 'tank/slotA' from a state of its parent 'tank'")

    it("flattens a class state's child from its slot to the instance's id"):
      val catalog = ClassCatalog(emClasses = Map("Inner" -> inner, "Outer" -> outer(DeviceStatus(EmRef("slotA"), StateRef("on")))))
      val bound = EquipmentModule("EM-09", "o", classRef = Some("Outer"),
        innerBindings = Vector(EmBinding("slotA", "IN-09", "i")))
      Flatten.em(bound, catalog).map(_.states.head.children.map(_.device.id)) shouldBe Right(Vector("IN-09"))
