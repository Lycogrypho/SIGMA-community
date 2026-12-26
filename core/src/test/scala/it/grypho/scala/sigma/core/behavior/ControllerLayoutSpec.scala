package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0048 — which controller every unit runs on, decided in one place (SIGMA DesignNotes §5.51). */
class ControllerLayoutSpec extends AnyFunSpec with Matchers:

  private def unit(id: String, controller: Option[String] = None) =
    ProcessUnit(id, id, ConditionCatalog(Map.empty), Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty),
      controller = controller)

  private val cellA = ProcessCell("A", "line A", Vector(unit("U-01"), unit("U-02")))
  private val cellB = ProcessCell("B", "line B", Vector(unit("U-03")))

  describe("a project that declares no controller"):

    it("runs each cell on its own controller, named after it"):
      ControllerLayout.of(cellA, cellA.units.head) shouldBe "A"
      ControllerLayout.assignment(Vector(cellA, cellB)).map((c, us) => c -> us.map(_._2.id)) shouldBe
        Vector("A" -> Vector("U-01", "U-02"), "B" -> Vector("U-03"))

    // What keeps every backend's output byte for byte as before.
    it("lays each cell out as itself, unchanged"):
      ControllerLayout.controllerCells(Vector(cellA, cellB)) shouldBe Vector(cellA, cellB)

  describe("assigning units"):

    it("takes the cell's controller, unless the unit names its own"):
      val cell = cellA.copy(controller = Some("PLC-1"), units = Vector(unit("U-01"), unit("U-02", Some("PLC-2"))))
      cell.units.map(ControllerLayout.of(cell, _)) shouldBe Vector("PLC-1", "PLC-2")

    it("splits a cell across two controllers, and puts two cells' units on one"):
      val split  = cellA.copy(units = Vector(unit("U-01", Some("PLC-1")), unit("U-02", Some("PLC-2"))))
      val joined = cellB.copy(controller = Some("PLC-1"))
      val laid   = ControllerLayout.controllerCells(Vector(split, joined))
      laid.map(c => c.name -> c.units.map(_.id)) shouldBe
        Vector("PLC-1" -> Vector("U-01", "U-03"), "PLC-2" -> Vector("U-02"))
      laid.head.role shouldBe "line A + line B"

    it("keeps an empty cell where it stands"):
      val empty = ProcessCell("E", "spare", Vector.empty)
      ControllerLayout.controllerCells(Vector(cellA, empty, cellB)).map(_.name) shouldBe Vector("A", "E", "B")
