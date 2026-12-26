package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*

/** SIGMA F_0010 step 2 — a module's and a module shape's text configuration in both formats: written
  * only when there is some, so an existing file re-encodes as it was, and read back as written —
  * so the 19 → 20 step is a stamp. */
class ConfigTextCodecSpec extends AnyFunSpec with Matchers:

  private val text  = Map("Config_SourceTag" -> "FT-01", "Config_TriggerState" -> "Running \"fast\" & <hot>")
  private val cm    = PrimitiveCM(CmType.AI, Tag("LT-01"), "level", configParams = Map("Config_H" -> 80.0), configText = text)
  private val shape = CmShape(CmType.AI, "$lt", "level", configText = Map("Config_SourceTag" -> "$flow"))
  private val project = SigmaProject(
    cells = Vector(ProcessCell("C", "c", Vector(ProcessUnit("U", "u", ConditionCatalog(Map.empty),
      Vector(EquipmentModule("EM", "em", controlModules = Vector(cm, PrimitiveCM(CmType.DO, Tag("XV-01"), "valve")))),
      Phases(PhaseModelKind.StateMachine, Vector.empty))))),
    classes = ClassCatalog(emClasses = Map("Tank" -> EmClass("tank", controlModules = Vector(shape)))))

  private def cms(p: SigmaProject)    = p.cells.head.units.head.equipmentModules.head.controlModules
  private def shapes(p: SigmaProject) = p.classes.emClasses("Tank").controlModules

  describe("JSON"):

    it("round-trips a module's and a shape's text configuration"):
      val back = SigmaProject.decode(SigmaProject.encode(project)).fold(e => fail(e.toString), identity)
      cms(back) shouldBe cms(project)
      shapes(back) shouldBe Vector(shape)

    it("writes no configText for a module without one"):
      val json = ujson.read(SigmaProject.encode(project))
      json("cells")(0)("units")(0)("equipmentModules")(0)("controlModules")(1).obj.keySet should not contain "configText"

  describe("XML"):

    it("round-trips a module's and a shape's text configuration, escaping included"):
      val back = SigmaProject.decodeXml(SigmaProject.encodeXml(project)).fold(e => fail(e.toString), identity)
      cms(back) shouldBe cms(project)
      shapes(back) shouldBe Vector(shape)

    it("writes no configText element for a module without one"):
      val plain = project.copy(cells = project.cells.map(c => c.copy(units = c.units.map(u => u.copy(
        equipmentModules = u.equipmentModules.map(_.copy(controlModules = Vector(cm.copy(configText = Map.empty)))))))),
        classes = ClassCatalog())
      SigmaProject.encodeXml(plain) should not include "configText"

  describe("Migration"):

    it("stamps a v19 document 20 and changes nothing else"):
      val v19 = """{"sigmaFormatVersion":19,"sigmaVersion":"t","cells":[],"platform":null,"ioMap":null}"""
      Migration.migrateJson(v19, toVersion = 20) shouldBe Right(v19.replace(":19,", ":20,"))
