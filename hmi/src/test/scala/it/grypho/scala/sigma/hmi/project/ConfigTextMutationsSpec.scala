package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.{CmTextFieldNode, CmTypeFieldNode}
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0010 — the text configuration's mutations and its DTO: a field a type does not declare is
  * refused, and an accumulator is added, wired and offered as the model says. */
class ConfigTextMutationsSpec extends AnyFunSpec with Matchers:

  import TestProjectFixture.*

  private def lt01(p: SigmaProject): PrimitiveCM =
    p.cells.head.units.head.equipmentModules.head.controlModules
      .collectFirst { case c: PrimitiveCM if c.tag.value == "LT-01" => c }.getOrElse(fail("no LT-01"))

  describe("setCmConfigText"):

    it("refuses a field the module's type does not declare (validation gate)"):
      ProjectMutations.setCmConfigText(project, "cell1", "U-01", "EM-01", "LT-01", "Config_Nope", "x").left.getOrElse("") should
        include("unknown config field 'Config_Nope'")

    it("refuses an unknown module"):
      ProjectMutations.setCmConfigText(project, "cell1", "U-01", "EM-01", "NO-TAG", "Config_Nope", "x").isLeft shouldBe true

  describe("removeCmConfigText"):

    it("clears a field, which repairs a module holding one its type does not declare"):
      val stray = project.copy(cells = project.cells.map(c => c.copy(units = c.units.map(u => u.copy(
        equipmentModules = u.equipmentModules.map(e => e.copy(controlModules = e.controlModules.map {
          case c: PrimitiveCM if c.tag.value == "LT-01" => c.copy(configText = Map("Config_Nope" -> "x"))
          case c => c
        })))))))
      ProjectMutations.validate(stray).isLeft shouldBe true
      val res = ProjectMutations.removeCmConfigText(stray, "cell1", "U-01", "EM-01", "LT-01", "Config_Nope")
      res.map(lt01(_).configText) shouldBe Right(Map.empty)

  describe("an accumulator through the HMI"):

    def withMeter = ProjectMutations.addCm(project, "cell1", "U-01", "EM-01", "RunHour", "RH-01", "hours",
      Map("Config_TriggerState" -> "open")).fold(e => fail(e), identity)
    def meter(p: SigmaProject) = p.cells.head.units.head.equipmentModules.head.controlModules
      .collectFirst { case c: PrimitiveCM if c.tag.value == "RH-01" => c }.getOrElse(fail("no RH-01"))

    it("is added with its trigger, and refused without it"):
      meter(withMeter).configText shouldBe Map("Config_TriggerState" -> "open")
      ProjectMutations.addCm(project, "cell1", "U-01", "EM-01", "RunHour", "RH-01", "hours").left.getOrElse("") should
        include("config field 'Config_TriggerState' must be set")

    it("has its trigger changed to another state, and refused one its EM lacks"):
      ProjectMutations.setCmConfigText(withMeter, "cell1", "U-01", "EM-01", "RH-01", "Config_TriggerState", "closed")
        .map(meter(_).configText) shouldBe Right(Map("Config_TriggerState" -> "closed"))
      ProjectMutations.setCmConfigText(withMeter, "cell1", "U-01", "EM-01", "RH-01", "Config_TriggerState", "ghost").isLeft shouldBe true

    it("is offered with what its trigger may name, and as commandable where an input is not"):
      val h   = ProjectDto.toHierarchy(withMeter)
      val cms = h.cells.head.units.head.ems.head.cms
      cms.find(_.tags.contains("RH-01")).map(_.configText) shouldBe Some(Vector(
        CmTextFieldNode("Config_TriggerState", Vector("open", "closed"), required = true, current = Some("open"))))
      cms.find(_.tags.contains("RH-01")).map(_.commandable) shouldBe Some(true)
      cms.find(_.tags.contains("LT-01")).map(_.commandable) shouldBe Some(false)
      h.cmTypes.find(_.name == "Totalizer").map(_.textFields) shouldBe Some(Vector(
        CmTypeFieldNode("Config_SourceTag", "module", Vector("AI"))))

  describe("the hierarchy DTO"):

    it("gives a module no text field while its type declares none"):
      val cms = ProjectDto.toHierarchy(project).cells.head.units.head.ems.head.cms
      cms.find(_.tags.contains("LT-01")).map(_.configText) shouldBe Some(Vector.empty)
