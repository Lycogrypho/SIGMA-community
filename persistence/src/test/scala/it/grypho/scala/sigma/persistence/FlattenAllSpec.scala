package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M18.4: [[SigmaProject.flattenAll]] resolves class-bound units in a project. */
class FlattenAllSpec extends AnyFunSpec with Matchers:

  // ── Fixtures ──────────────────────────────────────────────────────────────

  private val valveClass = EmClass(
    defaultRole    = "Valve",
    parameters     = Vector(Parameter("openTime", "s", 0.0, 60.0)),
    controlModules = Vector(CmShape(CmType.DO, "cmd", "valve command")),
    states         = Vector(
      State("open",   Vector(Command(CmRef(Tag("cmd")), "set"))),
      State("closed", Vector(Command(CmRef(Tag("cmd")), "reset")))
    )
  )

  private val tankClass = UnitClass(
    emSlots    = Vector(EmSlot("inlet", "Valve")),
    conditions = ConditionCatalog(Map("timer" -> Condition.Clock(Duration(1000L))), Vector("timer")),
    phases     = Phases(PhaseModelKind.StateMachine, Vector(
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

  private def boundUnit(id: String) = ProcessUnit(
    id               = id,
    role             = "Tank instance",
    conditions       = ConditionCatalog(Map.empty),
    equipmentModules = Vector.empty,
    phases           = Phases(PhaseModelKind.StateMachine, Vector.empty),
    classRef         = Some("Tank"),
    emBindings       = Vector(EmBinding("inlet", "EM-01", "Inlet valve", Map("cmd" -> "XV-01"), Map.empty))
  )

  private val standaloneUnit = ProcessUnit(
    id               = "U-standalone",
    role             = "Old unit",
    conditions       = ConditionCatalog(Map.empty),
    equipmentModules = Vector(EquipmentModule("EM-s", "Role", states = Vector(State("idle", Vector.empty)))),
    phases           = Phases(PhaseModelKind.StateMachine, Vector.empty)
  )

  // ── Tests ─────────────────────────────────────────────────────────────────

  // SIGMA D_0040 — `validate` read the flattened cells with `getOrElse(cells)`, so a class-bound
  // unit that cannot be resolved passed `sigma validate` and was then refused by `generate`.
  describe("SigmaProject.validate on a class-bound unit"):

    it("reports a tag binding the class needs and the instance does not give"):
      val unbound = boundUnit("T-1").copy(emBindings = Vector(EmBinding("inlet", "EM-01", "Inlet valve", Map.empty, Map.empty)))
      val proj    = SigmaProject(cells = Vector(ProcessCell("c", "r", Vector(unbound))), classes = catalog)
      proj.validate.left.map(_.collect { case e: ValidationError.UnresolvedSlotTag => e.slotTag }) shouldBe
        Left(List("cmd"))

    it("passes a class-bound unit that resolves"):
      SigmaProject(cells = Vector(ProcessCell("c", "r", Vector(boundUnit("T-1")))), classes = catalog)
        .validate.isRight shouldBe true

  describe("SigmaProject.flattenAll"):

    it("fast path: all-standalone project returns Right(this) without copying"):
      val proj = SigmaProject(cells = Vector(ProcessCell("c1", "Cell", Vector(standaloneUnit))))
      val result = proj.flattenAll
      result shouldBe Right(proj)
      result.toOption.get eq proj shouldBe true

    it("resolves a class-bound unit to a standalone unit"):
      val proj = SigmaProject(
        cells   = Vector(ProcessCell("c1", "Cell", Vector(boundUnit("U-01")))),
        classes = catalog
      )
      proj.flattenAll match
        case Left(errs) => fail(s"expected Right, got $errs")
        case Right(resolved) =>
          val u = resolved.cells.head.units.head
          u.classRef shouldBe None
          u.equipmentModules should have size 1
          u.phases.phases should have size 1

    it("resolves multiple class-bound units across multiple cells"):
      val cell1 = ProcessCell("c1", "Cell 1", Vector(boundUnit("U-01"), boundUnit("U-02")))
      val cell2 = ProcessCell("c2", "Cell 2", Vector(boundUnit("U-03")))
      val proj  = SigmaProject(cells = Vector(cell1, cell2), classes = catalog)
      proj.flattenAll match
        case Left(errs) => fail(s"expected Right, got $errs")
        case Right(resolved) =>
          resolved.cells.flatMap(_.units).foreach { u =>
            u.classRef shouldBe None
            u.equipmentModules should not be empty
          }

    it("keeps standalone units unchanged when mixed with class-bound units"):
      val cell  = ProcessCell("c1", "Cell", Vector(standaloneUnit, boundUnit("U-01")))
      val proj  = SigmaProject(cells = Vector(cell), classes = catalog)
      proj.flattenAll match
        case Left(errs) => fail(s"expected Right, got $errs")
        case Right(resolved) =>
          val units = resolved.cells.head.units
          units(0).id shouldBe "U-standalone"
          units(0).equipmentModules should have size 1
          units(1).id shouldBe "U-01"
          units(1).classRef shouldBe None

    it("returns Left with errors for an unknown class reference"):
      val badUnit = boundUnit("U-01").copy(classRef = Some("NoSuchClass"))
      val proj    = SigmaProject(
        cells   = Vector(ProcessCell("c1", "Cell", Vector(badUnit))),
        classes = catalog
      )
      proj.flattenAll shouldBe a [Left[?, ?]]

    it("preserves the catalog, platform, and binding in the resolved project"):
      val proj = SigmaProject(
        cells   = Vector(ProcessCell("c1", "Cell", Vector(boundUnit("U-01")))),
        classes = catalog
      )
      proj.flattenAll match
        case Left(errs) => fail(s"expected Right, got $errs")
        case Right(resolved) =>
          resolved.classes   shouldBe catalog
          resolved.platform  shouldBe proj.platform
          resolved.ioMap   shouldBe proj.ioMap
