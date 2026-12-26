package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*

import java.util.UUID

/** SIGMA F_0095 — a `CM_AC`'s configuration, a shape's, and the project's ACAs in both formats: read
  * back as written, absent where there is none, so an existing file re-encodes as it was and
  * the 21 → 22 step is a stamp. */
class AcConfigCodecSpec extends AnyFunSpec with Matchers:

  private val ac = AcConfig(
    identity = AcId(UUID.fromString("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57")),
    kind = "mpc", aca = "edge-1", kindVersion = 2, ts = 0.5,
    inputs = Vector(
      AcInput("PT1", CmRef(Tag("PT-01")), "bar", range = AcRange(0, 10)),
      AcInput("PT2", CmRef(Tag("PT-02")), "bar", AcInputRole.Disturbance)),
    cvs = Vector(
      AcCv("dP", "bar", Map("PT1" -> 1.0, "PT2" -> -1.0), AcCvRole.Upper, AcRange(0, 5), learnUpper = Some(0.5)),
      AcCv("P", "bar", Map("PT1" -> 1.0)),
      AcCv("W", "bar", Map("PT2" -> 1.0), AcCvRole.Within, AcRange(0, 9), Some(1.5), Some(7.5))),
    outputs = Vector(AcOutput("P1", CmRef(Tag("P-01")), "%", AcRange(10, 90), 2.5, AcRange(20, 80), 0.25)),
    parameters = Map("design" -> AcValue.Text("a \"b\" & <c>"), "np" -> AcValue.Num(20), "w" -> AcValue.Num(0.2)))

  private val cm    = PrimitiveCM(CmType.AC, Tag("AC-01"), "dP limit", ac = Some(ac))
  private val shape = CmShape(CmType.AC, "ac", "dP limit", ac = Some(ac.copy(
    inputs = ac.inputs.map(i => i.copy(source = CmRef(Tag("$pt")))))))
  private val project = SigmaProject(
    cells = Vector(ProcessCell("C", "c", Vector(ProcessUnit("U", "u", ConditionCatalog(Map.empty),
      Vector(EquipmentModule("EM", "em", controlModules = Vector(cm, PrimitiveCM(CmType.AI, Tag("PT-01"), "p")))),
      Phases(PhaseModelKind.StateMachine, Vector.empty))))),
    classes = ClassCatalog(emClasses = Map("Skid" -> EmClass("skid", controlModules = Vector(shape)))),
    acas = Vector(AcaInstance("edge-1", "the skid's edge PC"), AcaInstance("edge-2")))

  private def cms(p: SigmaProject)    = p.cells.head.units.head.equipmentModules.head.controlModules
  private def shapes(p: SigmaProject) = p.classes.emClasses("Skid").controlModules

  describe("JSON"):

    it("round-trips a module's and a shape's configuration, and the ACAs"):
      val back = SigmaProject.decode(SigmaProject.encode(project)).fold(e => fail(e.toString), identity)
      cms(back) shouldBe cms(project)
      shapes(back) shouldBe Vector(shape)
      back.acas shouldBe project.acas

    it("spells roles, terms and parameters as the contract does"):
      val json = ujson.read(SigmaProject.encode(project))
      val a    = json("cells")(0)("units")(0)("equipmentModules")(0)("controlModules")(0)("ac")
      a("identity").str shouldBe "7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57"
      a("inputs")(1)("role").str shouldBe "disturbance"
      a("cvs")(0)("terms") shouldBe ujson.Obj("PT1" -> 1.0, "PT2" -> -1.0)
      a("cvs")(1)("learnLower") shouldBe ujson.Null
      (a("cvs")(2)("learnLower"), a("cvs")(2)("learnUpper")) shouldBe (ujson.Num(1.5), ujson.Num(7.5))
      a("parameters")("np") shouldBe ujson.Num(20)

    it("writes no ac for a module without one"):
      val json = ujson.read(SigmaProject.encode(project))
      json("cells")(0)("units")(0)("equipmentModules")(0)("controlModules")(1).obj.keySet should not contain "ac"

    it("reads a file written before ACAs existed as having none"):
      val json = ujson.read(SigmaProject.encode(project))
      json.obj.remove("acas")
      SigmaProject.decode(ujson.write(json)).map(_.acas) shouldBe Right(Vector.empty)

    it("refuses an identity that is not a UUID, naming it"):
      val json = SigmaProject.encode(project).replace("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57", "AC01")
      SigmaProject.decode(json).left.map(_.message).left.getOrElse("") should include("'AC01'")

  describe("XML"):

    it("round-trips a module's and a shape's configuration, escaping included, and the ACAs"):
      val back = SigmaProject.decodeXml(SigmaProject.encodeXml(project)).fold(e => fail(e.toString), identity)
      cms(back) shouldBe cms(project)
      shapes(back) shouldBe Vector(shape)
      back.acas shouldBe project.acas

    it("writes no ac or acas element for a project without them"):
      val plain = project.copy(cells = project.cells.map(c => c.copy(units = c.units.map(u => u.copy(
        equipmentModules = u.equipmentModules.map(_.copy(controlModules = Vector(cm.copy(ac = None)))))))),
        classes = ClassCatalog(), acas = Vector.empty)
      val xml = SigmaProject.encodeXml(plain)
      xml should not include "<ac "
      xml should not include "acas"

  describe("Migration"):

    it("stamps a v21 document 22 and changes nothing else"):
      val v21 = """{"sigmaFormatVersion":21,"sigmaVersion":"t","cells":[],"platform":null,"ioMap":null}"""
      Migration.migrateJson(v21, toVersion = 22) shouldBe Right(v21.replace(":21,", ":22,"))

    it("moves a v22 CV's one learning limit to the side its role names (SIGMA F_0104), in both formats"):
      def v22(cvs: String) =
        s"""{"sigmaFormatVersion":22,"cells":[{"units":[{"equipmentModules":[{"controlModules":[{"ac":
           |{"kindVersion":1,"cvs":[$cvs]}}]}]}]}]}""".stripMargin
      val out = Migration.migrateJson(v22(
        """{"role":"upper","learnLimit":95},{"role":"lower","learnLimit":5},{"role":"within","learnLimit":8},{"role":"setpoint","learnLimit":null}"""),
        toVersion = 23).map(ujson.read(_))
      val cvs = out.map(_("cells")(0)("units")(0)("equipmentModules")(0)("controlModules")(0)("ac")("cvs").arr.toVector)
        .getOrElse(fail(out.toString))
      cvs.map(c => (c.obj.get("learnLower"), c.obj.get("learnUpper"), c.obj.contains("learnLimit"))) shouldBe Vector(
        (Some(ujson.Null), Some(ujson.Num(95)), false), (Some(ujson.Num(5)), Some(ujson.Null), false),
        (Some(ujson.Null), Some(ujson.Num(8)), false), (Some(ujson.Null), Some(ujson.Null), false))
      out.map(_("sigmaFormatVersion").num) shouldBe Right(23)

      val xml = """<sigmaProject sigmaFormatVersion="22"><ac kindVersion="1"><cv role="lower" learnLimit="5.0"/><cv role="upper"/></ac></sigmaProject>"""
      val migrated = Migration.migrateXml(xml, toVersion = 23).getOrElse(fail("no migration"))
      migrated should include("""learnLower="5.0"""")
      migrated should not include "learnLimit"
      migrated should include("""sigmaFormatVersion="23"""")

    it("leaves a v22 document without a learning limit as written, but its stamp"):
      val v22 = """{"sigmaFormatVersion":22,"sigmaVersion":"t","cells":[],"platform":null,"ioMap":null}"""
      Migration.migrateJson(v22, toVersion = 23) shouldBe Right(v22.replace(":22,", ":23,"))

    it("was current until SIGMA F_0143's per-controller I/O map, format 25"):
      SigmaProject.CurrentFormatVersion should be >= 25

    it("stamps a v26 document 27 and changes nothing else (SIGMA F_0158)"):
      val v26 = """{"sigmaFormatVersion":26,"sigmaVersion":"t","cells":[],"platform":null,"ioMap":null}"""
      Migration.migrateJson(v26, toVersion = 27) shouldBe Right(v26.replace(":26,", ":27,"))

  // SIGMA F_0158 - a hypothesis, a fuzzy controller's rule base: written only when named.
  describe("a hypothesis"):

    val module = cm.copy(ac = Some(ac.copy(hypothesis = Some("rules & <more>.json"))))
    val named = project.copy(cells = project.cells.map(c => c.copy(units = c.units.map(u =>
      u.copy(equipmentModules = u.equipmentModules.map(_.copy(controlModules = Vector(module))))))))

    it("round-trips in both formats"):
      SigmaProject.decode(SigmaProject.encode(named)).map(cms) shouldBe Right(cms(named))
      SigmaProject.decodeXml(SigmaProject.encodeXml(named)).map(cms) shouldBe Right(cms(named))

    it("is absent when there is none, so an older file re-encodes as it was"):
      SigmaProject.encode(project) should not include "hypothesis"
      SigmaProject.encodeXml(project) should not include "hypothesis"
