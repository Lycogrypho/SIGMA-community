package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.EitherValues
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0055 — an inner module has its own workspace (M31.2) offering the same edits as a
  * top-level one, and every edit it sent was refused: the mutations looked the module up
  * among the unit's top-level modules only. They take the module's slash path now, the
  * form an `EmRef` and the workspace already use. */
class InnerEmEditSpec extends AnyFunSpec with Matchers with EitherValues:

  private lazy val base: SigmaProject =
    ProjectMutations.addInnerEm(TestProjectFixture.project, "cell1", "U-01", "EM-01", "pump", "Pump").value
  private lazy val withSpeed: SigmaProject =
    ProjectMutations.addParameter(base, "cell1", "U-01", "EM-01/pump", "speed", "rpm", 0.0, 3000.0).value

  private def pump(p: SigmaProject): EquipmentModule =
    p.cells.head.units.head.equipmentModules.find(_.id == "EM-01").get.equipmentModules.find(_.id == "pump").get

  describe("an edit addressed to an inner module by its path"):

    it("adds a parameter to the inner module, not its parent"):
      pump(withSpeed).parameters.map(_.name) shouldBe Vector("speed")
      withSpeed.cells.head.units.head.equipmentModules.find(_.id == "EM-01").get
        .parameters.map(_.name) should not contain "speed"

    it("updates the parameter's range"):
      val p = ProjectMutations.updateParameter(withSpeed, "cell1", "U-01", "EM-01/pump", "speed", "rpm", 0.0, 1500.0).value
      pump(p).parameters.head.max shouldBe 1500.0

    it("sets its starting value"):
      val p = ProjectMutations.setParamStart(withSpeed, "cell1", "U-01", "EM-01/pump", "speed", Some(900.0)).value
      pump(p).parameters.head.initial shouldBe Some(900.0)

    it("sets its description"):
      val p = ProjectMutations.setEmDescription(withSpeed, "cell1", "U-01", "EM-01/pump", "Transfer pump").value
      pump(p).role shouldBe "Transfer pump"

    it("adds a state"):
      val p = ProjectMutations.addState(withSpeed, "cell1", "U-01", "EM-01/pump", "Running").value
      pump(p).states.map(_.name) should contain("Running")

    it("removes it from its parent"):
      val p = ProjectMutations.removeEm(withSpeed, "cell1", "U-01", "EM-01/pump").value
      p.cells.head.units.head.equipmentModules.find(_.id == "EM-01").get.equipmentModules shouldBe empty

  describe("what stays refused"):

    it("a bare inner id, which two parents may share"):
      ProjectMutations.updateParameter(withSpeed, "cell1", "U-01", "pump", "speed", "rpm", 0.0, 1500.0)
        .left.value should include("unknown equipment module 'pump'")

    it("an inner module of a class-bound parent, whose structure is the class's"):
      val bound = ProjectMutations.promoteEmToClass(withSpeed, "cell1", "U-01", "EM-01", "Inlet").value
      ProjectMutations.updateParameter(bound, "cell1", "U-01", "EM-01/pump", "speed", "rpm", 0.0, 1500.0)
        .left.value should include("class")
