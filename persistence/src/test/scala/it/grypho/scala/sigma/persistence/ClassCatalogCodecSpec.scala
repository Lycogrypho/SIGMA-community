package it.grypho.scala.sigma.persistence

import org.scalatest.LoneElement
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import upickle.default.*
import it.grypho.scala.sigma.core.behavior.*
import Codecs.given

/** M18.2 — JSON round-trip for the class/instance model: [[ClassCatalog]],
  * class-bound [[ProcessUnit]]s and the extended [[SigmaProject]] envelope. */
class ClassCatalogCodecSpec extends AnyFunSpec with Matchers with LoneElement:

  val valveClass: EmClass = EmClass(
    defaultRole    = "Valve",
    parameters     = Vector(Parameter("openTime", "s", 0.0, 60.0)),
    controlModules = Vector(CmShape(CmType.DO, "cmd", "open command")),
    states         = Vector(State("open", Vector(Command(CmRef(Tag("cmd")), "set"))))
  )

  val tankClass: UnitClass = UnitClass(
    emSlots    = Vector(EmSlot("inlet", "Valve")),
    conditions = ConditionCatalog(Map("high" -> Condition.Status(Tag("$level"))), Vector("high")),
    phases     = Phases(PhaseModelKind.StateMachine, Vector(
      Phase(
        "fill",
        execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("inlet"), StateRef("open")))),
        aborting = PhaseSlot.Flat(Vector.empty)
      )
    ))
  )

  val catalog: ClassCatalog =
    ClassCatalog(unitClasses = Map("Tank" -> tankClass), emClasses = Map("Valve" -> valveClass))

  val boundUnit: ProcessUnit = ProcessUnit(
    id               = "U-01",
    role             = "Tank #1",
    conditions       = ConditionCatalog(Map.empty),
    equipmentModules = Vector.empty,
    phases           = Phases(PhaseModelKind.StateMachine, Vector.empty),
    classRef         = Some("Tank"),
    emBindings       = Vector(EmBinding(
      "inlet", "EM-01", "Inlet valve",
      tagBindings    = Map("cmd" -> "XV-01", "level" -> "LT-01"),
      paramOverrides = Map("openTime" -> 12.0)
    ))
  )

  describe("ClassCatalog round-trip"):

    it("round-trips a catalog with a unit class and an EM class"):
      read[ClassCatalog](write(catalog)) shouldBe catalog

    it("round-trips a CmShape preserving its defaulted interlock"):
      val shape = CmShape(CmType.AO, "sp", "setpoint")
      read[CmShape](write(shape)) shouldBe shape

  describe("Class-bound ProcessUnit round-trip"):

    it("preserves classRef and emBindings"):
      val back = read[ProcessUnit](write(boundUnit))
      back shouldBe boundUnit
      back.classRef shouldBe Some("Tank")
      back.emBindings.loneElement.tagBindings("cmd") shouldBe "XV-01"

    it("a standalone unit omits classRef/emBindings by default (backward compat)"):
      val standalone = ProcessUnit("U-02", "Tank #2",
        ConditionCatalog(Map.empty), Vector.empty,
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      val json = ujson.read(write(standalone))
      json.obj.contains("classRef")   shouldBe false
      json.obj.contains("emBindings") shouldBe false

  describe("SigmaProject envelope with classes"):

    it("always writes a classes object that reads back as the empty catalog"):
      val proj = SigmaProject(cells = Vector.empty)
      val json = ujson.read(write(proj))
      json.obj.contains("classes") shouldBe true
      // macroRW omits the empty default maps, so the object round-trips to empty.
      read[SigmaProject](write(proj)).classes shouldBe ClassCatalog.empty

    it("round-trips a project carrying a class catalog and a bound unit"):
      val proj = SigmaProject(
        cells   = Vector(ProcessCell("cell", "Tank cell", Vector(boundUnit))),
        classes = catalog
      )
      read[SigmaProject](write(proj)) shouldBe proj

    it("reads a legacy project with no classes field as the empty catalog"):
      val legacy = """{"sigmaFormatVersion":1,"sigmaVersion":"0.0.0","cells":[]}"""
      SigmaProject.decode(legacy) match
        case Right(p) => p.classes shouldBe ClassCatalog.empty
        case Left(e)  => fail(s"expected success, got $e")

  // ── CmShape.configParams (1.24b1) ────────────────────────────────────────

  describe("CmShape.configParams (1.24b1)"):

    val configured = CmShape(CmType.AO, "sp", "setpoint",
      configParams = Map("Config_Min" -> 0.0, "Config_Max" -> 100.0))

    it("round-trips the config params of an EM class's control module"):
      val ec   = valveClass.copy(controlModules = Vector(configured))
      val proj = SigmaProject(cells = Vector.empty,
        classes = ClassCatalog(emClasses = Map("Valve" -> ec)))
      read[SigmaProject](write(proj)) shouldBe proj

    it("omits the key when empty, so a v8 document is already a valid v9 one"):
      // An unconfigured CmShape encodes exactly as it did before the field existed,
      // which is both halves of the compatibility claim: v8 output is unchanged, and
      // reading it back yields the empty map rather than failing on a missing key.
      val v8 = ujson.read(write(CmShape(CmType.DO, "cmd", "open command")))
      v8.obj.contains("configParams")              shouldBe false
      read[CmShape](ujson.write(v8)).configParams  shouldBe empty
