package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M18.3: XML encode/decode coverage for [[ClassCatalog]] and class-bound
  * [[ProcessUnit]] in [[XmlCodecs]].
  */
class ClassCatalogXmlCodecSpec extends AnyFunSpec with Matchers:

  // ── Fixtures ──────────────────────────────────────────────────────────────

  private val valveClass = EmClass(
    defaultRole    = "Valve",
    parameters     = Vector(Parameter("openTime", "s", 0.0, 60.0)),
    controlModules = Vector(CmShape(CmType.DO, "cmd", "open command")),
    states         = Vector(
      State("open",   Vector(Command(CmRef(Tag("cmd")), "set"))),
      State("closed", Vector(Command(CmRef(Tag("cmd")), "reset")))
    )
  )

  private val tankClass = UnitClass(
    emSlots = Vector(EmSlot("inlet", "Valve")),
    conditions = ConditionCatalog(
      byName = Map("timer" -> Condition.Clock(Duration(2000L))),
      order  = Vector("timer")
    ),
    phases = Phases(PhaseModelKind.StateMachine, Vector(
      Phase(
        "fill",
        execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("inlet"), StateRef("open")))),
        aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("inlet"), StateRef("closed"))))
      )
    ))
  )

  private val catalog = ClassCatalog(
    emClasses   = Map("Valve"  -> valveClass),
    unitClasses = Map("Tank"   -> tankClass)
  )

  private val boundUnit = ProcessUnit(
    id               = "U-01",
    role             = "Tank #1",
    conditions       = ConditionCatalog(Map.empty),
    equipmentModules = Vector.empty,
    phases           = Phases(PhaseModelKind.StateMachine, Vector.empty),
    classRef         = Some("Tank"),
    emBindings       = Vector(EmBinding(
      slotName       = "inlet",
      instanceId     = "EM-01",
      instanceRole   = "Inlet valve",
      tagBindings    = Map("cmd" -> "XV-01"),
      paramOverrides = Map("openTime" -> 30.0)
    ))
  )

  private def roundTrip(proj: SigmaProject): SigmaProject =
    SigmaProject.decodeXml(SigmaProject.encodeXml(proj)).toOption.get

  // ── Tests ─────────────────────────────────────────────────────────────────

  describe("ClassCatalog XML round-trip"):

    it("encodes and decodes a full catalog"):
      val proj  = SigmaProject(cells = Vector.empty, classes = catalog)
      val back  = roundTrip(proj)
      back.classes shouldBe catalog

    it("EmClass parameters and states survive the round-trip"):
      val proj  = SigmaProject(cells = Vector.empty, classes = catalog)
      val ec    = roundTrip(proj).classes.emClasses("Valve")
      ec.parameters.map(_.name) shouldBe Vector("openTime")
      ec.states.map(_.name)     shouldBe Vector("open", "closed")

    it("CmShape slotTag and interlock survive the round-trip"):
      val proj  = SigmaProject(cells = Vector.empty, classes = catalog)
      val shape = roundTrip(proj).classes.emClasses("Valve").controlModules.head
      shape.slotTag               shouldBe "cmd"
      shape.interlock             shouldBe ConditionRef.AlwaysTrue

    it("UnitClass emSlots and conditions survive the round-trip"):
      val proj  = SigmaProject(cells = Vector.empty, classes = catalog)
      val uc    = roundTrip(proj).classes.unitClasses("Tank")
      uc.emSlots.map(_.slotName)    shouldBe Vector("inlet")
      uc.conditions.byName.keys     should contain("timer")

    it("EmBinding tagBindings and paramOverrides survive the round-trip"):
      val cell  = ProcessCell("c1", "Cell 1", Vector(boundUnit))
      val proj  = SigmaProject(cells = Vector(cell), classes = catalog)
      val back  = roundTrip(proj)
      val eb    = back.cells.head.units.head.emBindings.head
      eb.tagBindings    shouldBe Map("cmd" -> "XV-01")
      eb.paramOverrides shouldBe Map("openTime" -> 30.0)

  describe("class-bound ProcessUnit in full project"):

    it("decodes classRef attribute and produces an empty-inline unit"):
      val cell  = ProcessCell("c1", "Cell 1", Vector(boundUnit))
      val proj  = SigmaProject(cells = Vector(cell), classes = catalog)
      val back  = roundTrip(proj)
      val u     = back.cells.head.units.head
      u.classRef               shouldBe Some("Tank")
      u.equipmentModules       shouldBe empty
      u.emBindings             should have size 1

    it("full project round-trip equals original"):
      val cell  = ProcessCell("c1", "Cell 1", Vector(boundUnit))
      val proj  = SigmaProject(cells = Vector(cell), classes = catalog)
      roundTrip(proj) shouldBe proj

  describe("backward compatibility"):

    it("omits <classes> element when catalog is empty"):
      val proj = SigmaProject(cells = Vector.empty)
      SigmaProject.encodeXml(proj) should not include "<classes>"

    it("reads legacy XML without <classes> as ClassCatalog.empty"):
      val xml  = SigmaProject.encodeXml(SigmaProject(cells = Vector.empty))
      val back = SigmaProject.decodeXml(xml).toOption.get
      back.classes shouldBe ClassCatalog.empty

  describe("CmShape.configParams (1.24b1)"):

    val configured = CmShape(CmType.AO, "sp", "setpoint",
      configParams = Map("Config_Min" -> 0.0, "Config_Max" -> 100.0))

    it("round-trips the config params of an EM class's control module"):
      val ec   = valveClass.copy(controlModules = Vector(configured))
      val proj = SigmaProject(cells = Vector.empty,
        classes = ClassCatalog(emClasses = Map("Valve" -> ec)))
      roundTrip(proj) shouldBe proj

    it("omits the element when the map is empty, so v8 documents are unchanged"):
      val proj = SigmaProject(cells = Vector.empty,
        classes = ClassCatalog(emClasses = Map("Valve" -> valveClass)))
      SigmaProject.encodeXml(proj) should not include "configParams"
