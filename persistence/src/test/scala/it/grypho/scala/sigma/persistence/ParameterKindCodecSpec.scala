package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*

/** SIGMA F_0014 — a parameter's kind and starting text in both formats: written only when they say
  * something (a `Real` with no text writes what it always did), read back as written, and
  * absent meaning `Real` — so the 18 → 19 step is a stamp. */
class ParameterKindCodecSpec extends AnyFunSpec with Matchers:

  private val params = Vector(
    Parameter("speed", "rpm", 0, 100, Some(40)),
    dsl.boolParameter("flush", true),
    dsl.textParameter("recipe", "Lager's \"best\""),
    dsl.textParameter("blank", ""))
  private val project = SigmaProject(cells = Vector(ProcessCell("C", "c", Vector(
    ProcessUnit("U", "u", ConditionCatalog(Map.empty), Vector(EquipmentModule("EM", "em", parameters = params)),
      Phases(PhaseModelKind.StateMachine, Vector.empty))))))

  private def readParams(p: SigmaProject) = p.cells.head.units.head.equipmentModules.head.parameters

  describe("JSON"):

    it("round-trips every kind, an empty text distinct from none"):
      readParams(SigmaProject.decode(SigmaProject.encode(project)).toOption.get) shouldBe params

    it("writes no kind for a Real, so an existing file re-encodes as it was"):
      val json = SigmaProject.encode(project.copy(cells = project.cells.map(c => c.copy(units = c.units.map(u =>
        u.copy(equipmentModules = u.equipmentModules.map(_.copy(parameters = Vector(params.head)))))))))
      ujson.read(json)("cells")(0)("units")(0)("equipmentModules")(0)("parameters")(0).obj.keySet shouldBe
        Set("name", "unit", "min", "max", "initial")

  describe("XML"):

    it("round-trips every kind, an empty text distinct from none"):
      readParams(SigmaProject.decodeXml(SigmaProject.encodeXml(project)).toOption.get) shouldBe params

    it("reads a parameter without a kind as a Real"):
      val xml = SigmaProject.encodeXml(project)
      xml should include ("""kind="Bool"""")
      xml.linesIterator.find(_.contains("name=\"speed\"")).get should not include "kind="

  describe("Migration"):

    it("stamps a v18 document 19 and changes nothing else"):
      val v18 = """{"sigmaFormatVersion":18,"sigmaVersion":"t","cells":[],"platform":null,"ioMap":null}"""
      Migration.migrateJson(v18, toVersion = 19) shouldBe Right(v18.replace(":18,", ":19,"))
