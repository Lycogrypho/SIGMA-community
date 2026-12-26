package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

/** SIGMA F_0191 — a controller cell's controller and its own I/O map, read by every backend. */
class ControllerTargetsSpec extends AnyFunSpec with Matchers:

  private def unit(id: String, controller: Option[String] = None): ProcessUnit =
    ProcessUnit(id, id, ConditionCatalog(Map.empty), Vector.empty,
      Phases(PhaseModelKind.StateMachine, Vector.empty), controller = controller)

  private def map(tag: String, address: String): IoMap = IoMap(Map(Tag(tag) -> IOAddress(address)))

  // Cell "C1" is its own controller; cell "C2" runs its units on "PLC-B"; cell "C3", with no
  // unit, names "PLC-C" and stays a cell of its own name.
  private val cells = Vector(
    ProcessCell("C1", "One", Vector(unit("U-01"))),
    ProcessCell("C2", "Two", Vector(unit("U-02"), unit("U-03")), controller = Some("PLC-B")),
    ProcessCell("C3", "Three", Vector.empty, controller = Some("PLC-C")))

  private val project = SigmaProject(cells = cells, ioMap = Some(IoMaps.from(
    "C1" -> map("TT-01", "%IW0"), "PLC-B" -> map("TT-02", "%IW2"), "PLC-C" -> map("TT-03", "%IW4"))))

  describe("ControllerTargets.controllerOf"):

    it("is the controller each laid-out cell is for"):
      ControllerTargets.all(project).map(ControllerTargets.controllerOf) shouldBe
        Vector("C1", "PLC-B", "PLC-C")

  describe("ControllerTargets.ioMapOf"):

    it("is that controller's own map, never another's"):
      ControllerTargets.all(project).map(c => ControllerTargets.ioMapOf(project, c).map(_.entries.keySet)) shouldBe
        Vector(Some(Set(Tag("TT-01"))), Some(Set(Tag("TT-02"))), Some(Set(Tag("TT-03"))))

    it("is None for a controller the map does not hold"):
      val partial = project.copy(ioMap = Some(IoMaps.from("C1" -> map("TT-01", "%IW0"))))
      ControllerTargets.all(partial).map(c => ControllerTargets.ioMapOf(partial, c).isDefined) shouldBe
        Vector(true, false, false)

    it("is None for a project with no I/O map"):
      ControllerTargets.all(project.copy(ioMap = None)).flatMap(c => ControllerTargets.ioMapOf(project.copy(ioMap = None), c)) shouldBe
        Vector.empty
