package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.hmi.project.{MoveNote, ProjectMutations}
import it.grypho.scala.sigma.persistence.{LayoutSidecar, LayoutStore, OverlayObject, SigmaProject}
import it.grypho.scala.sigma.testkit.M41ExitCriterionFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M41 exit criterion — moving an element instead of rebuilding it.
  *
  * Three moves, each carrying what it can and naming what it cannot: a control
  * module whose commands partly travel, an equipment module with an inner one
  * whose slash-path references must survive, and a unit whose scenario has to be
  * repointed at its new cell. Throughout, **the generated code for everything the
  * move did not touch must be byte-identical** — a relocation is a refactor of the
  * model, and a backend that notices means something moved that should not have.
  */
class M41ExitCriterionSpec extends AnyFunSpec with Matchers:

  /** Every backend's output for one unit, keyed by path — the comparison that
    * decides whether a move disturbed anything it should not have. */
  private def emitted(p: SigmaProject): Map[String, String] =
    val flat = p.flattenAll.fold(errs => fail(errs.map(_.message).mkString("; ")), identity)
    StGenerator.generate(flat)
      .map(f => f.path -> f.content).toMap

  private def unitOf(p: SigmaProject, cell: String, id: String): ProcessUnit =
    p.cells.find(_.name == cell).get.units.find(_.id == id).get

  describe("M41 — a control module moves, and says what it left behind"):

    it("carries the command that has a home and reports the one that does not"):
      val r = ProjectMutations.moveCm(project, "Plant", "U-01", "SKID-01", "Plant", "U-01", "TANK-01", "EN-01")
        .fold(e => fail(e), identity)
      val dest = unitOf(r.project, "Plant", "U-01").equipmentModules.find(_.id == "TANK-01").get
      dest.controlModules.map(_.asInstanceOf[PrimitiveCM].tag.value) should contain("EN-01")
      dest.states.find(_.name == "on").get.commands.map(_.target.tag.value) shouldBe Vector("EN-01")
      r.notes should contain(MoveNote.CommandCarried("on", "EN-01"))
      r.notes should contain(MoveNote.CommandDropped("off", "EN-01"))

    it("leaves the project valid"):
      val r = ProjectMutations.moveCm(project, "Plant", "U-01", "SKID-01", "Plant", "U-01", "TANK-01", "EN-01")
        .fold(e => fail(e), identity)
      r.project.validate shouldBe a[Right[?, ?]]

  describe("M41 — an equipment module moves, inner module and all"):

    // SIGMA F_0074 — promoted, the pump is no longer the skid's to command: the skid's assignment
    // goes, and says so; no phase commands it until one is told to.
    it("promotes the inner module, dropping and reporting its parent's command of it"):
      val r = ProjectMutations.moveEm(project, "Plant", "U-01", "SKID-01/P-01", "Plant", "U-01", None)
        .fold(e => fail(e), identity)
      val u = unitOf(r.project, "Plant", "U-01")
      u.equipmentModules.map(_.id) should contain("P-01")
      u.phases.phases.flatMap(_.allAssignments).map(_.device.id) shouldBe Vector("SKID-01")
      r.notes shouldBe Vector(MoveNote.ChildAssignmentDropped("SKID-01", "on", "P-01", "running"))
      r.project.validate shouldBe a[Right[?, ?]]

    it("generates byte-identically for the module that did not move"):
      val r = ProjectMutations.moveEm(project, "Plant", "U-01", "SKID-01/P-01", "Plant", "U-01", None)
        .fold(e => fail(e), identity)
      // The tank was not involved in the move, so nothing about its emitted code
      // may have changed — not its content, and not the file it lands in.
      val before = emitted(project).filter((path, _) => path.contains("TANK"))
      val after  = emitted(r.project).filter((path, _) => path.contains("TANK"))
      before should not be empty
      after shouldBe before

    it("moves it to another cell, dropping the assignments that cannot follow"):
      val r = ProjectMutations.moveEm(project, "Plant", "U-01", "SKID-01", "Annex", "U-09", None)
        .fold(e => fail(e), identity)
      unitOf(r.project, "Annex", "U-09").equipmentModules.map(_.id) shouldBe Vector("SKID-01")
      unitOf(r.project, "Annex", "U-09").equipmentModules.head.equipmentModules.map(_.id) shouldBe Vector("P-01")
      unitOf(r.project, "Plant", "U-01").phases.phases.flatMap(_.allAssignments) shouldBe empty
      r.notes should contain(MoveNote.AssignmentDropped("dose", "SKID-01", "on"))
      // The skid still commands its pump: the subtree moved whole.
      unitOf(r.project, "Annex", "U-09").equipmentModules.head.states.head.children.map(_.device.id) shouldBe Vector("P-01")
      r.project.validate shouldBe a[Right[?, ?]]

  describe("M41 — a unit moves, and its scenario goes with it"):

    it("arrives whole, with every reference intact"):
      val r = ProjectMutations.moveUnit(project, "Plant", "Annex", "U-01").fold(e => fail(e), identity)
      val u = unitOf(r.project, "Annex", "U-01")
      u.equipmentModules.map(_.id) shouldBe Vector("SKID-01", "TANK-01")
      u.phases.phases.flatMap(_.allAssignments).map(_.device.id) shouldBe Vector("SKID-01")
      u.equipmentModules.head.states.head.children.map(_.device.id) shouldBe Vector("P-01")
      r.project.cells.find(_.name == "Plant").get.units shouldBe empty

    it("repoints the scenario, which names its cell by string"):
      val r = ProjectMutations.moveUnit(project, "Plant", "Annex", "U-01").fold(e => fail(e), identity)
      r.project.scenarios.head.cell shouldBe "Annex"
      r.notes should contain(MoveNote.ScenarioRepointed("nightly", "Annex"))
      r.project.validate shouldBe a[Right[?, ?]]

    it("emits the same phase logic — only the cell around the unit changed"):
      val r = ProjectMutations.moveUnit(project, "Plant", "Annex", "U-01").fold(e => fail(e), identity)
      // Not every artifact can be identical: a generated I/O list names the cell it
      // belongs to, and after this move that name is genuinely different. What must
      // not move is the *logic*, so compare the phase programs by file name.
      def phaseLogic(p: SigmaProject): Map[String, String] =
        emitted(p).collect { case (path, body) if path.contains("phase_U_01_dose") => path.split('/').last -> body }
      phaseLogic(project) should not be empty
      phaseLogic(r.project) shouldBe phaseLogic(project)

  describe("M41.7 — the P&ID overlay follows its element"):

    it("follows an equipment module to another unit"):
      val layout = LayoutSidecar(overlays = Vector(
        OverlayObject("o1", "Plant", "U-01", "SKID-01", 0.25, 0.5),
        OverlayObject("o2", "Plant", "U-01", "TANK-01", 0.75, 0.5)
      ))
      val moved = LayoutSidecar.followEm(layout, "Plant", "U-01", "SKID-01", "Annex", "U-09")
      moved.overlays.find(_.id == "o1").get.cellName shouldBe "Annex"
      moved.overlays.find(_.id == "o1").get.unitName shouldBe "U-09"
      // The position is the drawing's, not the model's: the equipment did not move.
      moved.overlays.find(_.id == "o1").get.x shouldBe 0.25
      moved.overlays.find(_.id == "o2").get shouldBe layout.overlays(1)

    it("follows every overlay of a unit that changed cell"):
      val layout = LayoutSidecar(overlays = Vector(
        OverlayObject("o1", "Plant", "U-01", "SKID-01", 0.1, 0.1),
        OverlayObject("o2", "Plant", "U-01", "TANK-01", 0.2, 0.2),
        OverlayObject("o3", "Plant", "U-02", "OTHER", 0.3, 0.3)
      ))
      val moved = LayoutSidecar.followUnit(layout, "Plant", "Annex", "U-01")
      moved.overlays.filter(_.cellName == "Annex").map(_.id) shouldBe Vector("o1", "o2")
      moved.overlays.find(_.id == "o3").get.cellName shouldBe "Plant"
