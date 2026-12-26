package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.EitherValues
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0004 step 6 — starting values in the model editors: where a module parameter's value
  * lands (its own `initial`, or an instance's override — decided 2026-10-13, SIGMA DesignNotes
  * §5.48), phase parameters becoming editable, and what the hierarchy tells the editors. */
class ParamStartSpec extends AnyFunSpec with Matchers with EitherValues:

  private val base = TestProjectFixture.project

  private def unit(p: SigmaProject): ProcessUnit = p.cells.head.units.head
  private def em1(p: SigmaProject): EquipmentModule = unit(p).equipmentModules.find(_.id == "EM-01").get
  private def node(p: SigmaProject) =
    ProjectDto.toHierarchy(p).cells.head.units.head.ems.find(_.id == "EM-01").get
      .parameters.find(_.name == "Max level").get

  describe("setParamStart on an inline module"):

    it("sets the parameter's own starting value, and clears it"):
      val p = ProjectMutations.setParamStart(base, "cell1", "U-01", "EM-01", "Max level", Some(80.0)).value
      em1(p).parameters.head.initial shouldBe Some(80.0)
      node(p).initial shouldBe Some(80.0)
      node(p).instance shouldBe false
      val cleared = ProjectMutations.setParamStart(p, "cell1", "U-01", "EM-01", "Max level", None).value
      em1(cleared).parameters.head.initial shouldBe None

    it("refuses a value outside the range, and a name the module lacks"):
      ProjectMutations.setParamStart(base, "cell1", "U-01", "EM-01", "Max level", Some(150.0)).isLeft shouldBe true
      ProjectMutations.setParamStart(base, "cell1", "U-01", "EM-01", "ghost", Some(1.0)).left.value should include("unknown parameter")

  describe("setParamStart on a class-bound module (the instance's value)"):

    val bound = ProjectMutations.promoteEmToClass(base, "cell1", "U-01", "EM-01", "Inlet").value

    it("sets this module's override and leaves the class default alone"):
      val p = ProjectMutations.setParamStart(bound, "cell1", "U-01", "EM-01", "Max level", Some(60.0)).value
      em1(p).paramOverrides shouldBe Map("Max level" -> 60.0)
      p.classes.emClasses("Inlet").parameters.head.initial shouldBe None

    it("tells the editor the value is the instance's, and what the class default is"):
      val p = ProjectMutations.setParamStart(bound, "cell1", "U-01", "EM-01", "Max level", Some(60.0)).value
      val n = node(p)
      (n.instance, n.overridden, n.initial, n.classInitial) shouldBe (true, true, Some(60.0), None)
      val cleared = ProjectMutations.setParamStart(p, "cell1", "U-01", "EM-01", "Max level", None).value
      em1(cleared).paramOverrides shouldBe empty
      (node(cleared).instance, node(cleared).overridden) shouldBe (true, false)

    it("refuses an override outside the class parameter's range"):
      ProjectMutations.setParamStart(bound, "cell1", "U-01", "EM-01", "Max level", Some(150.0)).isLeft shouldBe true

  describe("setParamStart on a module of a class-bound unit"):

    it("sets the unit's binding override"):
      // Unit promotion takes primitive CMs only, so the fixture's composite EM-02 goes first.
      val primitive = ProjectMutations.removeEm(base, "cell1", "U-01", "EM-02").value
      val bound = ProjectMutations.promoteToClass(primitive, "cell1", "U-01", "Tank").value
      val p     = ProjectMutations.setParamStart(bound, "cell1", "U-01", "EM-01", "Max level", Some(70.0)).value
      unit(p).emBindings.find(_.instanceId == "EM-01").get.paramOverrides shouldBe Map("Max level" -> 70.0)
      val n = node(p)
      (n.instance, n.overridden, n.initial) shouldBe (true, true, Some(70.0))

  // SIGMA F_0053 — the gate never flattens, so before it checked overrides itself a class range
  // could be narrowed past an instance's value and only fail at load or generation.
  describe("the gate checks every override against its class parameter (SIGMA F_0053)"):

    it("refuses a class range that would strand an instance's override"):
      val bound = ProjectMutations.promoteEmToClass(base, "cell1", "U-01", "EM-01", "Inlet").value
      val p     = ProjectMutations.setParamStart(bound, "cell1", "U-01", "EM-01", "Max level", Some(60.0)).value
      ProjectMutations.updateParameter(p, "cell1", "U-01", "EM-01", "Max level", "%", 0.0, 50.0)
        .left.value should include("Max level")

  describe("phase parameters"):

    def withRate(initial: Option[Double]) =
      ProjectMutations.addPhaseParam(base, "cell1", "U-01", "fill", "rate", "%", 0.0, 100.0, initial).value
    def rate(p: SigmaProject) = unit(p).phases.phases.head.parameters.find(_.name == "rate").get

    it("are added with a starting value"):
      rate(withRate(Some(30.0))).initial shouldBe Some(30.0)

    it("can be updated: unit, range and starting value"):
      val p = ProjectMutations.updatePhaseParam(withRate(Some(30.0)), "cell1", "U-01", "fill",
        "rate", "l/s", 10.0, 50.0, Some(20.0)).value
      val r = rate(p)
      (r.unit, r.min, r.max, r.initial) shouldBe ("l/s", 10.0, 50.0, Some(20.0))

    it("refuses a starting value outside the new range, and an unknown name"):
      ProjectMutations.updatePhaseParam(withRate(None), "cell1", "U-01", "fill",
        "rate", "%", 0.0, 50.0, Some(60.0)).isLeft shouldBe true
      ProjectMutations.updatePhaseParam(base, "cell1", "U-01", "fill",
        "ghost", "%", 0.0, 50.0, None).isLeft shouldBe true

  describe("addParameter"):

    it("stores the starting value it is given"):
      val p = ProjectMutations.addParameter(base, "cell1", "U-01", "EM-01", "Dwell", "s", 0.0, 60.0, Some(5.0)).value
      em1(p).parameters.find(_.name == "Dwell").get.initial shouldBe Some(5.0)
