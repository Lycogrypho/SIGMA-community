package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.{Controller, PlcConfig, SigmaProject}
import org.scalatest.EitherValues
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0048 — declaring controllers and running cells and units on them, through the gate. */
class ControllerMutationsSpec extends AnyFunSpec with Matchers with EitherValues:

  private val base: SigmaProject = TestProjectFixture.project
  private def cell(p: SigmaProject) = p.cells.head
  private val with1 = ProjectMutations.addController(base, "PLC-1", Some("Siemens"), Some("10.0.0.1")).value

  it("declares a controller with its PLC, and refuses a blank name, a duplicate and half a PLC"):
    with1.controllers shouldBe Vector(Controller("PLC-1", Some(PlcConfig("Siemens", "10.0.0.1"))))
    ProjectMutations.addController(base, " ", None, None).isLeft shouldBe true
    ProjectMutations.addController(with1, "PLC-1", None, None).left.value should include("already exists")
    ProjectMutations.addController(base, "PLC-2", Some("Rockwell"), None).left.value should include("both")

  it("runs a cell and one of its units on controllers, and clears them"):
    val c  = ProjectMutations.assignController(with1, cell(with1).name, None, Some("PLC-1")).value
    cell(c).controller shouldBe Some("PLC-1")
    val u  = ProjectMutations.assignController(c, cell(c).name, Some(cell(c).units.head.id), Some("PLC-1")).value
    cell(u).units.head.controller shouldBe Some("PLC-1")
    ProjectMutations.assignController(u, cell(u).name, None, None).value.cells.head.controller shouldBe None

  it("refuses a controller nobody declared"):
    ProjectMutations.assignController(base, cell(base).name, None, Some("PLC-9")).left.value should include("unknown controller")

  it("renames a controller and every cell and unit that names it"):
    val c = ProjectMutations.assignController(with1, cell(with1).name, None, Some("PLC-1")).value
    val r = ProjectMutations.renameController(c, "PLC-1", "PLC-A").value
    (r.controllers.map(_.name), cell(r).controller) shouldBe (Vector("PLC-A"), Some("PLC-A"))

  it("refuses to remove a controller something runs on"):
    val c = ProjectMutations.assignController(with1, cell(with1).name, None, Some("PLC-1")).value
    ProjectMutations.removeController(c, "PLC-1").left.value should include("reassign them first")
    ProjectMutations.removeController(with1, "PLC-1").value.controllers shouldBe empty

  // SIGMA F_0174 — each controller's I/O map is keyed by its name: a mutation that moves the name, or
  // moves a unit to another controller, must take the addresses with it.
  describe("the I/O map follows the controller (SIGMA F_0174)"):
    val lt   = TestProjectFixture.lt
    val addr = IOAddress("%IW64")
    // `cell1` runs on no declared controller: it is its own, named after it.
    val addressed = ProjectMutations.setIoAddress(with1, lt.value, addr.value).value
    def at(p: SigmaProject, controller: String) = p.ioMap.flatMap(_.get(controller, lt))

    it("through a rename of the cell that is its own controller"):
      val r = ProjectMutations.renameCell(addressed, "cell1", "cell2").value
      (at(r, "cell2"), at(r, "cell1")) shouldBe (Some(addr), None)

    it("to the controller a cell, then a unit, is assigned to, and back"):
      val c = ProjectMutations.assignController(addressed, "cell1", None, Some("PLC-1")).value
      (at(c, "PLC-1"), at(c, "cell1")) shouldBe (Some(addr), None)
      val back = ProjectMutations.assignController(c, "cell1", None, None).value
      at(back, "cell1") shouldBe Some(addr)
      val u = ProjectMutations.assignController(addressed, "cell1", Some("U-01"), Some("PLC-1")).value
      at(u, "PLC-1") shouldBe Some(addr)

    it("through a rename of a declared controller"):
      val c = ProjectMutations.assignController(addressed, "cell1", None, Some("PLC-1")).value
      val r = ProjectMutations.renameController(c, "PLC-1", "PLC-A").value
      (at(r, "PLC-A"), at(r, "PLC-1")) shouldBe (Some(addr), None)
