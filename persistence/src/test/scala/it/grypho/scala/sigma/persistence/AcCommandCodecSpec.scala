package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*

/** SIGMA F_0096 step 4: `CommandValue.Ac`, an AO handed to an advanced controller's output, in both
  * formats (format 24): read back as written, and refused when its fallback names a controller. */
class AcCommandCodecSpec extends AnyFunSpec with Matchers:

  private val byLiteral =
    Command(CmRef(Tag("P-01")), "set", Some(CommandValue.Ac(Tag("AC-01"), "P1", CommandValue.Literal(12.5))))
  private val byParam = Command(CmRef(Tag("P-02")), "set",
    Some(CommandValue.Ac(Tag("AC-01"), "P2", CommandValue.Param(ParamRef("fallback")))), Vector(ConditionRef("ok")))
  private val em = EquipmentModule("EM", "em", states = Vector(State("run", Vector(byLiteral, byParam))))
  private val project = SigmaProject(cells = Vector(ProcessCell("C", "c", Vector(ProcessUnit("U", "u",
    ConditionCatalog(Map.empty), Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))))))

  private def commands(p: SigmaProject) = p.cells.head.units.head.equipmentModules.head.states.head.commands

  describe("JSON"):

    it("round-trips a hand-over with a literal or a parameter otherwise"):
      SigmaProject.decode(SigmaProject.encode(project)).map(commands) shouldBe Right(Vector(byLiteral, byParam))

    it("spells the controller, its output and the fallback"):
      val json = ujson.read(SigmaProject.encode(project))
      val v    = json("cells")(0)("units")(0)("equipmentModules")(0)("states")(0)("commands")(0)("value")
      v shouldBe ujson.Obj("$type" -> "Ac", "cm" -> "AC-01", "output" -> "P1",
        "otherwise" -> ujson.Obj("$type" -> "Literal", "v" -> 12.5))

    it("refuses a fallback that is itself a hand-over"):
      val json  = ujson.read(SigmaProject.encode(project))
      val value = json("cells")(0)("units")(0)("equipmentModules")(0)("states")(0)("commands")(0)("value")
      value("otherwise") = ujson.Obj("$type" -> "Ac", "cm" -> "AC-02", "output" -> "Q", "otherwise" -> value("otherwise"))
      SigmaProject.decode(ujson.write(json)).isLeft shouldBe true

  describe("XML"):

    it("round-trips a hand-over with a literal or a parameter otherwise"):
      SigmaProject.decodeXml(SigmaProject.encodeXml(project)).map(commands) shouldBe Right(Vector(byLiteral, byParam))

    it("writes the controller and its output beside the fallback"):
      val xml = SigmaProject.encodeXml(project)
      xml should include("""<value controller="AC-01" output="P1" literal="12.5"/>""")
      xml should include("""<value controller="AC-01" output="P2" name="fallback"/>""")

  describe("Migration"):

    it("stamps a v23 document 24 and changes nothing else"):
      val v23 = """{"sigmaFormatVersion":23,"sigmaVersion":"t","cells":[],"platform":null,"ioMap":null}"""
      Migration.migrateJson(v23, toVersion = 24) shouldBe Right(v23.replace(":23,", ":24,"))
