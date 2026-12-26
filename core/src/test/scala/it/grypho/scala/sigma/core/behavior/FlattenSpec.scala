package it.grypho.scala.sigma.core.behavior

import org.scalatest.LoneElement
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M18 class/instance model: [[Flatten]] resolves a class-bound [[ProcessUnit]]
  * into a standalone one, and [[Validate.classCatalog]] checks catalog integrity. */
class FlattenSpec extends AnyFunSpec with Matchers with LoneElement:

  // ── Fixtures ────────────────────────────────────────────────────────────────

  /** A valve EM class: one DO on slot tag "cmd", two states, one parameter. */
  val valveClass: EmClass = EmClass(
    defaultRole    = "Valve",
    parameters     = Vector(Parameter("openTime", "s", 0.0, 60.0)),
    controlModules = Vector(CmShape(CmType.DO, "cmd", "open command")),
    states         = Vector(
      State("open",   Vector(Command(CmRef(Tag("cmd")), "set"))),
      State("closed", Vector(Command(CmRef(Tag("cmd")), "reset")))
    )
  )

  /** A tank unit class: one EM slot ("inlet" → Valve), a $-slot condition and a
    * phase that references the EM by slot name. */
  val tankClass: UnitClass = UnitClass(
    emSlots    = Vector(EmSlot("inlet", "Valve")),
    conditions = ConditionCatalog(Map("high" -> Condition.Status(Tag("$level"))), Vector("high")),
    phases     = Phases(PhaseModelKind.StateMachine, Vector(
      Phase(
        "fill",
        execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("inlet"), StateRef("open")))),
        aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("inlet"), StateRef("closed"))))
      )
    ))
  )

  val catalog: ClassCatalog =
    ClassCatalog(unitClasses = Map("Tank" -> tankClass), emClasses = Map("Valve" -> valveClass))

  /** A class-bound instance of the tank. `bindings` lets a test perturb the wiring. */
  def instance(
      classRef: Option[String] = Some("Tank"),
      bindings: Vector[EmBinding] = Vector(EmBinding(
        slotName       = "inlet",
        instanceId     = "EM-01",
        instanceRole   = "Inlet valve",
        tagBindings    = Map("cmd" -> "XV-01", "level" -> "LT-01"),
        paramOverrides = Map("openTime" -> 12.0)
      ))
  ): ProcessUnit =
    ProcessUnit(
      id               = "U-01",
      role             = "Tank #1",
      conditions       = ConditionCatalog(Map.empty),
      equipmentModules = Vector.empty,
      phases           = Phases(PhaseModelKind.StateMachine, Vector.empty),
      classRef         = classRef,
      emBindings       = bindings
    )

  // ── Flatten happy path ──────────────────────────────────────────────────────

  describe("Flatten.unit"):

    it("returns a standalone unit unchanged"):
      val standalone = instance(classRef = None, bindings = Vector.empty)
      Flatten.unit(standalone, catalog) shouldBe Right(standalone)

    it("expands a class-bound unit into a validating standalone unit"):
      Flatten.unit(instance(), catalog) match
        case Left(errs) => fail(s"expected success, got $errs")
        case Right(u) =>
          u.classRef shouldBe None
          u.emBindings shouldBe empty
          // EM built from class + binding
          val em = u.equipmentModules.loneElement
          em.id shouldBe "EM-01"
          em.role shouldBe "Inlet valve"
          em.parameters.map(_.name) shouldBe Vector("openTime")
          // CM slot tag resolved to the physical tag
          em.controlModules.loneElement shouldBe PrimitiveCM(CmType.DO, Tag("XV-01"), "open command")
          // command targets rewritten from slot tag to physical tag
          em.states.flatMap(_.commands.map(_.target.tag.value)).toSet shouldBe Set("XV-01")
          // condition $level resolved via merged tag bindings
          u.conditions.byName("high") shouldBe Condition.Status(Tag("LT-01"))
          // phase EmRef rewritten slot → instance id
          u.phases.phases.loneElement.execute.assignments.loneElement.device shouldBe EmRef("EM-01")

    // SIGMA D_0040 — the DSL's convention writes a shape's slot tag `$level` and binds `$level`;
    // promotion's writes `level` and binds `level`. A condition says `$level` in both, and its
    // lookup stripped the `$`, so a class in the DSL's convention could never be flattened.
    it("resolves a condition's slot tag whether the binding is keyed with its '$' or without"):
      val dollarClass = valveClass.copy(controlModules = Vector(CmShape(CmType.DO, "$cmd", "open command")),
        states = valveClass.states.map(s => s.copy(commands = s.commands.map(_.copy(target = CmRef(Tag("$cmd")))))))
      val dollarCatalog = catalog.copy(emClasses = Map("Valve" -> dollarClass))
      val bound = instance(bindings = Vector(EmBinding("inlet", "EM-01", "Inlet valve",
        Map("$cmd" -> "XV-01", "$level" -> "LT-01"), Map.empty)))
      Flatten.unit(bound, dollarCatalog).map(_.conditions.byName("high")) shouldBe
        Right(Condition.Status(Tag("LT-01")))

    it("produces output accepted by Validate.processCell") :
      val Right(u) = Flatten.unit(instance(), catalog): @unchecked
      val cell     = ProcessCell("cell", "Tank cell", Vector(u))
      Validate.processCell(cell) shouldBe Right(cell)

    it("aggregates a whole cell via Flatten.cell"):
      val cell = ProcessCell("cell", "Tank cell", Vector(instance()))
      Flatten.cell(cell, catalog) match
        case Left(errs)  => fail(s"expected success, got $errs")
        case Right(flat) => flat.units.loneElement.classRef shouldBe None

  // ── Flatten error paths ─────────────────────────────────────────────────────

  describe("Flatten.unit error reporting"):

    it("reports an unknown unit class"):
      Flatten.unit(instance(classRef = Some("Ghost")), catalog) shouldBe
        Left(List(ValidationError.UnknownUnitClass("unit U-01", "Ghost")))

    it("reports an EM slot with no binding"):
      Flatten.unit(instance(bindings = Vector.empty), catalog) match
        case Left(errs) => errs should contain(ValidationError.UnboundEmSlot("unit U-01", "inlet"))
        case Right(_)   => fail("expected an error")

    it("reports an unknown EM class referenced by a slot"):
      val badCatalog = catalog.copy(unitClasses =
        Map("Tank" -> tankClass.copy(emSlots = Vector(EmSlot("inlet", "NoValve")))))
      Flatten.unit(instance(), badCatalog) match
        case Left(errs) => errs should contain(ValidationError.UnknownEmClass("unit U-01", "NoValve"))
        case Right(_)   => fail("expected an error")

    it("reports an unresolved slot tag in a control module"):
      val noCmd = Vector(EmBinding("inlet", "EM-01", "Inlet valve",
        tagBindings = Map("level" -> "LT-01"), paramOverrides = Map.empty))
      Flatten.unit(instance(bindings = noCmd), catalog) match
        case Left(errs) => errs should contain(ValidationError.UnresolvedSlotTag("unit U-01/EM-01", "cmd"))
        case Right(_)   => fail("expected an error")

    it("reports an unresolved slot tag in a condition"):
      val noLevel = Vector(EmBinding("inlet", "EM-01", "Inlet valve",
        tagBindings = Map("cmd" -> "XV-01"), paramOverrides = Map.empty))
      Flatten.unit(instance(bindings = noLevel), catalog) match
        case Left(errs) => errs should contain(ValidationError.UnresolvedSlotTag("unit U-01", "level"))
        case Right(_)   => fail("expected an error")

    it("reports an unknown parameter override"):
      val badOverride = Vector(EmBinding("inlet", "EM-01", "Inlet valve",
        tagBindings = Map("cmd" -> "XV-01", "level" -> "LT-01"),
        paramOverrides = Map("wrongName" -> 1.0)))
      Flatten.unit(instance(bindings = badOverride), catalog) match
        case Left(errs) => errs should contain(ValidationError.UnknownOverrideParameter("unit U-01/EM-01", "wrongName"))
        case Right(_)   => fail("expected an error")

  // ── Catalog validation ──────────────────────────────────────────────────────

  describe("Validate.classCatalog"):

    it("accepts a catalog whose slots all resolve"):
      Validate.classCatalog(catalog) shouldBe Right(catalog)

    it("reports a slot referencing an absent EM class"):
      val bad = catalog.copy(unitClasses =
        Map("Tank" -> tankClass.copy(emSlots = Vector(EmSlot("inlet", "Ghost")))))
      Validate.classCatalog(bad) match
        case Left(errs) => errs should contain(ValidationError.UnknownEmClass("class 'Tank'", "Ghost"))
        case Right(_)   => fail("expected an error")

    // ── CellClass (M27.2) ────────────────────────────────────────────────────

    val standardLine: CellClass = CellClass(unitSlots = Vector(UnitSlot("mixer", "Tank")))

    it("accepts a CellClass whose unit-slots all resolve"):
      val withCellClass = catalog.copy(cellClasses = Map("StandardLine" -> standardLine))
      Validate.classCatalog(withCellClass) shouldBe Right(withCellClass)

    it("reports a CellClass unit-slot referencing an absent unit class"):
      val bad = catalog.copy(cellClasses =
        Map("StandardLine" -> CellClass(unitSlots = Vector(UnitSlot("mixer", "Ghost")))))
      Validate.classCatalog(bad) match
        case Left(errs) => errs should contain(ValidationError.UnknownUnitClass("cell class 'StandardLine'", "Ghost"))
        case Right(_)   => fail("expected an error")

    it("accepts a ProcessCell whose classRef resolves"):
      val withCellClass = catalog.copy(cellClasses = Map("StandardLine" -> standardLine))
      val cell = ProcessCell("Line-1", "Line", Vector.empty, classRef = Some("StandardLine"))
      Validate.classCatalog(withCellClass, Vector(cell)) shouldBe Right(withCellClass)

    it("reports a ProcessCell.classRef referencing an absent cell class"):
      val cell = ProcessCell("Line-1", "Line", Vector.empty, classRef = Some("Ghost"))
      Validate.classCatalog(catalog, Vector(cell)) match
        case Left(errs) => errs should contain(ValidationError.UnknownCellClass("cell 'Line-1'", "Ghost"))
        case Right(_)   => fail("expected an error")

    it("ignores standalone cells (classRef = None)"):
      val cell = ProcessCell("Line-1", "Line", Vector.empty)
      Validate.classCatalog(catalog, Vector(cell)) shouldBe Right(catalog)
