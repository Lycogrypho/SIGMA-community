package it.grypho.scala.sigma.core.behavior

import org.scalatest.LoneElement
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M40 — class binding at *equipment-module* granularity.
  *
  * Two things are proven here. First, that a class-bound EM and its inline
  * equivalent flatten to the same [[EquipmentModule]]: promotion is a refactor,
  * so nothing downstream may be able to tell which form a project was authored
  * in. Second, that [[EmClass.innerEmSlots]] is finally *resolved* — it has been
  * authored, validated, persisted and displayed since M26 while
  * [[Flatten.buildEm]] silently ignored it (SIGMA DesignNotes §5.32). */
class EmBindingSpec extends AnyFunSpec with Matchers with LoneElement:

  // ── Fixtures ────────────────────────────────────────────────────────────────

  /** A pump EM class: one DO on slot tag "run", one state, one parameter. */
  val pumpClass: EmClass = EmClass(
    defaultRole    = "Pump",
    parameters     = Vector(Parameter("speed", "rpm", 0.0, 3000.0)),
    controlModules = Vector(CmShape(CmType.DO, "run", "run command")),
    states         = Vector(State("running", Vector(Command(CmRef(Tag("run")), "set"))))
  )

  /** A skid EM class that *contains* a pump — the M26 shape nothing used to resolve. */
  val skidClass: EmClass = EmClass(
    defaultRole    = "Skid",
    controlModules = Vector(CmShape(CmType.DO, "enable", "skid enable")),
    states         = Vector(State("on", Vector(Command(CmRef(Tag("enable")), "set")))),
    innerEmSlots   = Vector(EmSlot("pump", "Pump"))
  )

  val catalog: ClassCatalog =
    ClassCatalog(emClasses = Map("Pump" -> pumpClass, "Skid" -> skidClass))

  /** The inner binding a bound skid needs for its "pump" slot. */
  val pumpBinding: EmBinding = EmBinding(
    slotName       = "pump",
    instanceId     = "P-01",
    instanceRole   = "Feed pump",
    tagBindings    = Map("run" -> "PMP-01"),
    paramOverrides = Map("speed" -> 1500.0)
  )

  /** A class-bound EM: no inline structure, only the wiring its class needs. */
  def boundPump(id: String = "P-01"): EquipmentModule = EquipmentModule(
    id          = id,
    role        = "Feed pump",
    classRef    = Some("Pump"),
    tagBindings = Map("run" -> "PMP-01")
  )

  /** What `boundPump` must flatten to, written out by hand rather than derived. */
  val inlinePump: EquipmentModule = EquipmentModule(
    id             = "P-01",
    role           = "Feed pump",
    parameters     = Vector(Parameter("speed", "rpm", 0.0, 3000.0)),
    controlModules = Vector(PrimitiveCM(CmType.DO, Tag("PMP-01"), "run command")),
    states         = Vector(State("running", Vector(Command(CmRef(Tag("PMP-01")), "set"))))
  )

  /** `inlinePump` as `pumpBinding` builds it: the binding's `speed` override is the
    * parameter's starting value (SIGMA F_0004) — before, it was validated and dropped. */
  val inlinePumpFromBinding: EquipmentModule =
    inlinePump.copy(parameters = Vector(Parameter("speed", "rpm", 0.0, 3000.0, Some(1500.0))))

  def unitWith(ems: Vector[EquipmentModule], phases: Phases = Phases(PhaseModelKind.StateMachine, Vector.empty)): ProcessUnit =
    ProcessUnit("U-01", "Unit", ConditionCatalog(Map.empty), ems, phases)

  // ── Model ───────────────────────────────────────────────────────────────────

  describe("EquipmentModule binding fields (M40.1)"):

    it("defaults to standalone, so every pre-M40 construction is unchanged"):
      val em = EquipmentModule("EM-01", "Role")
      em.classRef shouldBe None
      em.tagBindings shouldBe empty
      em.paramOverrides shouldBe empty
      em.innerBindings shouldBe empty

    it("EmBinding carries inner bindings, so resolution can recurse"):
      EmBinding("s", "i", "r").innerBindings shouldBe empty
      EmBinding("s", "i", "r", innerBindings = Vector(pumpBinding)).innerBindings.loneElement shouldBe pumpBinding

  // ── Flatten: the EM-level path ──────────────────────────────────────────────

  describe("Flatten.em (M40.2)"):

    it("returns a standalone EM unchanged"):
      Flatten.em(inlinePump, catalog) shouldBe Right(inlinePump)

    it("resolves a class-bound EM to exactly its inline equivalent"):
      Flatten.em(boundPump(), catalog) shouldBe Right(inlinePump)

    it("applies the binding's role and id, not the class's defaults"):
      val Right(em) = Flatten.em(boundPump("P-99").copy(role = "Spare"), catalog): @unchecked
      em.id shouldBe "P-99"
      em.role shouldBe "Spare"

    it("reports an unknown class rather than dropping the EM"):
      Flatten.em(boundPump().copy(classRef = Some("Ghost")), catalog) shouldBe
        Left(List(ValidationError.UnknownEmClass("em 'P-01'", "Ghost")))

    it("reports a slot tag the binding does not resolve"):
      Flatten.em(boundPump().copy(tagBindings = Map.empty), catalog) match
        case Left(errs) => errs.loneElement shouldBe ValidationError.UnresolvedSlotTag("em 'P-01'", "run")
        case Right(_)   => fail("expected an unresolved slot tag")

    // SIGMA F_0004 — `paramOverrides` was validated against the class and then dropped.
    it("applies an override as the instance's starting value for that parameter"):
      val Right(em) = Flatten.em(boundPump().copy(paramOverrides = Map("speed" -> 1200.0)), catalog): @unchecked
      em.parameters.loneElement shouldBe Parameter("speed", "rpm", 0.0, 3000.0, Some(1200.0))

    it("reports an override outside the class's range rather than starting the run out of range"):
      Flatten.em(boundPump().copy(paramOverrides = Map("speed" -> 9000.0)), catalog) match
        case Left(errs) => errs.loneElement shouldBe
          ValidationError.ParameterInitialOutOfRange("em 'P-01'", "speed", 9000.0, 0.0, 3000.0)
        case Right(_)   => fail("expected an out-of-range override")

    it("reports an override naming a parameter the class does not declare"):
      Flatten.em(boundPump().copy(paramOverrides = Map("ghost" -> 1.0)), catalog) match
        case Left(errs) => errs.loneElement shouldBe ValidationError.UnknownOverrideParameter("em 'P-01'", "ghost")
        case Right(_)   => fail("expected an unknown override parameter")

  // ── Flatten: inner EM slots, the M26 gap ────────────────────────────────────

  describe("Flatten resolves EmClass.innerEmSlots (M40.2)"):

    it("builds the inner EM a bound skid's class declares"):
      val skid = EquipmentModule(
        id            = "SKID-01",
        role          = "Skid",
        classRef      = Some("Skid"),
        tagBindings   = Map("enable" -> "EN-01"),
        innerBindings = Vector(pumpBinding)
      )
      val Right(em) = Flatten.em(skid, catalog): @unchecked
      em.controlModules.loneElement shouldBe PrimitiveCM(CmType.DO, Tag("EN-01"), "skid enable")
      val inner = em.equipmentModules.loneElement
      inner shouldBe inlinePumpFromBinding

    it("reports an inner slot with no binding instead of silently dropping it"):
      val skid = EquipmentModule("SKID-01", "Skid", classRef = Some("Skid"),
        tagBindings = Map("enable" -> "EN-01"))
      Flatten.em(skid, catalog) match
        case Left(errs) => errs should contain(ValidationError.UnboundEmSlot("em 'SKID-01'", "pump"))
        case Right(_)   => fail("expected an unbound inner slot")

    it("resolves inner slots through the unit-level path too, not only the EM one"):
      val uc = UnitClass(emSlots = Vector(EmSlot("skid", "Skid")))
      val cat = catalog.copy(unitClasses = Map("Line" -> uc))
      val bound = ProcessUnit("U-01", "Unit", ConditionCatalog(Map.empty), Vector.empty,
        Phases(PhaseModelKind.StateMachine, Vector.empty),
        classRef   = Some("Line"),
        emBindings = Vector(EmBinding("skid", "SKID-01", "Skid",
          Map("enable" -> "EN-01"), Map.empty, Vector(pumpBinding)))
      )
      val Right(u) = Flatten.unit(bound, cat): @unchecked
      u.equipmentModules.loneElement.equipmentModules.loneElement shouldBe inlinePumpFromBinding

    it("stops at the nesting limit rather than looping on a cyclic class graph"):
      val selfRef = EmClass("Loop", innerEmSlots = Vector(EmSlot("inner", "Loop")))
      val cat     = ClassCatalog(emClasses = Map("Loop" -> selfRef))
      def binding(depth: Int): EmBinding =
        EmBinding("inner", s"L-$depth", "Loop",
          innerBindings = if depth >= 4 then Vector.empty else Vector(binding(depth + 1)))
      val em = EquipmentModule("L-0", "Loop", classRef = Some("Loop"),
        innerBindings = Vector(binding(1)))
      Flatten.em(em, cat) match
        case Left(errs) => errs.exists(_.isInstanceOf[ValidationError.EmNestingTooDeep]) shouldBe true
        case Right(_)   => fail("expected the nesting limit to stop the recursion")

  // ── Flatten: standalone units carrying bound EMs ────────────────────────────

  describe("Flatten.unit resolves bound EMs inside a standalone unit (M40.2)"):

    it("resolves them, rather than passing the unit straight through"):
      val Right(u) = Flatten.unit(unitWith(Vector(boundPump())), catalog): @unchecked
      u.equipmentModules.loneElement shouldBe inlinePump

    it("leaves a unit of purely inline EMs untouched"):
      val u = unitWith(Vector(inlinePump))
      Flatten.unit(u, catalog) shouldBe Right(u)

    it("resolves a bound EM nested inside an inline one"):
      val outer = EquipmentModule("SKID-01", "Skid", equipmentModules = Vector(boundPump()))
      val Right(u) = Flatten.unit(unitWith(Vector(outer)), catalog): @unchecked
      u.equipmentModules.loneElement.equipmentModules.loneElement shouldBe inlinePump

  // ── Validate ────────────────────────────────────────────────────────────────

  describe("Validate and class-bound EMs (M40.3)"):

    it("accepts a bound EM that carries no inline structure"):
      val cell = ProcessCell("cell", "Cell", Vector(unitWith(Vector(boundPump()))))
      Validate.processCell(cell) shouldBe Right(cell)

    it("rejects a bound EM that also carries inline structure"):
      val bad  = boundPump().copy(states = Vector(State("running", Vector.empty)))
      val cell = ProcessCell("cell", "Cell", Vector(unitWith(Vector(bad))))
      Validate.processCell(cell) match
        case Left(errs) => errs should contain(ValidationError.BoundEmHasInlineData("P-01", "states"))
        case Right(_)   => fail("expected inline data on a bound EM to be rejected")

    it("does not resolve a bound EM's states — that is Flatten's job, as for units"):
      val phases = Phases(PhaseModelKind.StateMachine, Vector(
        Phase("fill", aborting = PhaseSlot.Flat(Vector.empty), execute = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("P-01"), StateRef("running")))))
      ))
      val cell = ProcessCell("cell", "Cell", Vector(unitWith(Vector(boundPump()), phases)))
      Validate.processCell(cell) shouldBe Right(cell)

    // SIGMA F_0074 — a bound EM's inner EM is its class state's to command, never a phase's.
    it("refuses a phase's EmRef into a bound EM's inner EM, naming the parent"):
      val skid = EquipmentModule("SKID-01", "Skid", classRef = Some("Skid"),
        tagBindings = Map("enable" -> "EN-01"), innerBindings = Vector(pumpBinding))
      val phases = Phases(PhaseModelKind.StateMachine, Vector(
        Phase("fill", aborting = PhaseSlot.Flat(Vector.empty), execute = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("SKID-01/P-01"), StateRef("running")))))
      ))
      val cell = ProcessCell("cell", "Cell", Vector(unitWith(Vector(skid), phases)))
      Validate.processCell(cell) shouldBe
        Left(List(ValidationError.PhaseCommandsInnerEm("phase 'fill'", "SKID-01/P-01", "SKID-01")))

    it("still reports an EmRef that resolves to nothing at all"):
      val phases = Phases(PhaseModelKind.StateMachine, Vector(
        Phase("fill", aborting = PhaseSlot.Flat(Vector.empty), execute = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("GHOST"), StateRef("running")))))
      ))
      val cell = ProcessCell("cell", "Cell", Vector(unitWith(Vector(boundPump()), phases)))
      Validate.processCell(cell) match
        case Left(errs) => errs should contain(ValidationError.UnknownEmRef("phase 'fill'", "GHOST"))
        case Right(_)   => fail("expected an unknown EM ref")

    it("gives every new error case a message"):
      ValidationError.BoundEmHasInlineData("P-01", "states").message shouldBe
        "P-01: class-bound equipment module also carries inline states"
