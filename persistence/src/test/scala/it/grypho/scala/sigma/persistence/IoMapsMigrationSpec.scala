package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*

/** SIGMA F_0143 stage 2: format 25 keys the I/O map by controller. A version-24 document's one
  * project-wide map is placed on the controllers of its tags, in both formats, whether it is
  * migrated or read as it is. */
class IoMapsMigrationSpec extends AnyFunSpec with Matchers:

  private def cell(name: String, plc: String, tags: String*) =
    ProcessCell(name, "c", Vector(ProcessUnit(s"U-$name", "u", ConditionCatalog(Map.empty),
      Vector(EquipmentModule("EM", "em", controlModules = tags.toVector.map(t => PrimitiveCM(CmType.AI, Tag(t), t)))),
      Phases(PhaseModelKind.StateMachine, Vector.empty))), controller = Some(plc))

  // TT-01 on PLC1 only, PT-02 on PLC2 only, SC-09 on both.
  private val project =
    SigmaProject(cells = Vector(cell("A", "PLC1", "TT-01", "SC-09"), cell("B", "PLC2", "PT-02", "SC-09")))

  private val placed = IoMaps.from(
    "PLC1" -> IoMap(Map(Tag("TT-01") -> IOAddress("%IW0"), Tag("SC-09") -> IOAddress("%IW4")), Set(Tag("SC-09"))),
    "PLC2" -> IoMap(Map(Tag("PT-02") -> IOAddress("%IW8"), Tag("SC-09") -> IOAddress("%IW4")), Set(Tag("SC-09")))
  )

  /** The document version 24 wrote: one map, tag to address, and the exemption beside it. */
  private def v24Json: String =
    val root = ujson.read(SigmaProject.encode(project))
    root("sigmaFormatVersion") = 24
    root("ioMap") = ujson.Obj(
      "entries"   -> ujson.Obj("TT-01" -> "%IW0", "PT-02" -> "%IW8", "SC-09" -> "%IW4"),
      "unchecked" -> ujson.Arr("SC-09"))
    ujson.write(root)

  private val flatXml =
    "<ioMap><entry tag='PT-02' address='%IW8'/><entry tag='SC-09' address='%IW4' unchecked='true'/>" +
    "<entry tag='TT-01' address='%IW0'/></ioMap>"

  private def v24Xml: String =
    SigmaProject.encodeXml(project)
      .replace(s"sigmaFormatVersion=\"${SigmaProject.CurrentFormatVersion}\"", "sigmaFormatVersion=\"24\"")
      .replace("</SigmaProject>", flatXml + "</SigmaProject>")

  describe("JSON"):

    it("migrates a v24 map onto the controllers of its tags"):
      val migrated = Migration.migrateJson(v24Json, toVersion = 25).getOrElse(fail("migration failed"))
      ujson.read(migrated)("sigmaFormatVersion").num shouldBe 25.0
      SigmaProject.decode(migrated).map(_.ioMap) shouldBe Right(Some(placed))

    it("reads a v24 map as it is, placing it the same way"):
      SigmaProject.decode(v24Json).map(_.ioMap) shouldBe Right(Some(placed))

    it("leaves a v24 document without a map as it was, but for the stamp"):
      val v24 = """{"sigmaFormatVersion":24,"sigmaVersion":"t","cells":[],"platform":null,"ioMap":null}"""
      Migration.migrateJson(v24, toVersion = 25) shouldBe Right(v24.replace(":24,", ":25,"))

  describe("XML"):

    it("migrates a v24 map onto the controllers of its tags"):
      val migrated = Migration.migrateXml(v24Xml).getOrElse(fail("migration failed"))
      migrated should include("<controller name=\"PLC1\">")
      SigmaProject.decodeXml(migrated).map(_.ioMap) shouldBe Right(Some(placed))

    it("reads a v24 map as it is, placing it the same way"):
      SigmaProject.decodeXml(v24Xml).map(_.ioMap) shouldBe Right(Some(placed))
