package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.DeviceStatusNode
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.EitherValues
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0074 — an EM state's child assignments through the gate (SIGMA DesignNotes §5.60): set, wired,
  * cleared, folded into a bound module's class by slot, renamed with the child's state; and a
  * phase refused an inner module. */
class ChildStateMutationsSpec extends AnyFunSpec with Matchers with EitherValues:

  private val heater = EquipmentModule("heater", "h", parameters = Vector(Parameter("Temp", "C", 0.0, 120.0)),
    states = Vector(State("off", Vector.empty), State("heating", Vector.empty)))
  private val tank = EquipmentModule("EM-01", "t", parameters = Vector(Parameter("Setpoint", "C", 20.0, 90.0)),
    states = Vector(State("run", Vector.empty)), equipmentModules = Vector(heater))
  private val base = SigmaProject(cells = Vector(ProcessCell("A", "a", Vector(ProcessUnit("U-01", "u",
    ConditionCatalog(Map.empty), Vector(tank), Phases(PhaseModelKind.StateMachine, Vector(
      Phase("cook", execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat(), parameters = Vector.empty))))))))
  private def runState(p: SigmaProject) = p.cells.head.units.head.equipmentModules.head.states.head

  private val set = ProjectMutations.setChildState(base, "A", "U-01", "EM-01", "run", "heater", "heating",
    Map("Setpoint" -> "Temp")).value

  describe("a child assignment"):
    it("is set with its wiring, replaced, and cleared"):
      runState(set).children shouldBe Vector(DeviceStatus(EmRef("heater"), StateRef("heating"), Map("Setpoint" -> "Temp")))
      runState(ProjectMutations.setChildState(set, "A", "U-01", "EM-01", "run", "heater", "off").value).children shouldBe
        Vector(DeviceStatus(EmRef("heater"), StateRef("off")))
      runState(ProjectMutations.clearChildState(set, "A", "U-01", "EM-01", "run", "heater").value).children shouldBe empty

    it("is refused for anything but a direct child, and for a state the child lacks"):
      ProjectMutations.setChildState(base, "A", "U-01", "EM-01", "run", "pump", "on").left.value should
        include("'pump' is not a direct child of 'EM-01'")
      ProjectMutations.setChildState(base, "A", "U-01", "EM-01", "run", "heater", "boiling").left.value should
        include("unknown state 'boiling' of 'EM-01/heater'")

    it("follows a rename of the child's state"):
      val renamed = ProjectMutations.renameState(set, "A", "U-01", "EM-01/heater", "heating", "warming").value
      runState(renamed).children.map(_.status.name) shouldBe Vector("warming")

    it("reaches the hierarchy the screen reads"):
      ProjectDto.toHierarchy(set).cells.head.units.head.ems.head.states.head.children shouldBe
        Vector(DeviceStatusNode("heater", "heating", Map("Setpoint" -> "Temp")))

  describe("on a class-bound module"):
    it("lands in the class, the child by its inner slot"):
      val inner = EmClass("inner", states = Vector(State("on", Vector.empty)))
      val outer = EmClass("outer", states = Vector(State("run", Vector.empty)), innerEmSlots = Vector(EmSlot("slotA", "Inner")))
      val bound = EquipmentModule("EM-09", "o", classRef = Some("Outer"), innerBindings = Vector(EmBinding("slotA", "IN-09", "i")))
      val p = SigmaProject(cells = Vector(ProcessCell("A", "a", Vector(ProcessUnit("U-01", "u", ConditionCatalog(Map.empty),
          Vector(bound), Phases(PhaseModelKind.StateMachine, Vector.empty))))),
        classes = ClassCatalog(emClasses = Map("Inner" -> inner, "Outer" -> outer)))
      val r = ProjectMutations.setChildState(p, "A", "U-01", "EM-09", "run", "IN-09", "on").value
      r.classes.emClasses("Outer").states.head.children shouldBe Vector(DeviceStatus(EmRef("slotA"), StateRef("on")))

  describe("a phase"):
    it("is refused an inner module, the message naming the parent"):
      ProjectMutations.addDeviceStatus(base, "A", "U-01", "cook", "execute", "EM-01/heater", "heating").left.value should
        include("command 'EM-01/heater' from a state of its parent 'EM-01'")
