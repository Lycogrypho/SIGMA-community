package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M26.2 — nested Equipment Module model + Validate rules. */
class NestedEmSpec extends AnyFunSpec with Matchers:

  // ── Shared fixtures ──────────────────────────────────────────────────────────

  private val innerEm1 = EquipmentModule("pump01", "Lead Pump",
    parameters     = Vector(Parameter("RunHours", "h", 0.0, 1e6)),
    controlModules = Vector(PrimitiveCM(CmType.DO, Tag("M-01"), "Pump Motor")),
    states         = Vector(State("Running", Vector.empty), State("Stopped", Vector.empty))
  )
  private val innerEm2 = EquipmentModule("pump02", "Standby Pump",
    states = Vector(State("Running", Vector.empty), State("Stopped", Vector.empty))
  )
  private val outerEm = EquipmentModule("arbiter", "Arbiter",
    states           = Vector(State("Lead1", Vector.empty)),
    equipmentModules = Vector(innerEm1, innerEm2)
  )

  private def makeUnit(ems: Vector[EquipmentModule] = Vector(outerEm),
                       conds: Map[String, Condition] = Map.empty): ProcessUnit =
    ProcessUnit("U-01", "Test Unit", ConditionCatalog(conds), ems,
      Phases(PhaseModelKind.StateMachine, Vector.empty))

  private def makeCell(u: ProcessUnit): ProcessCell = ProcessCell("C-01", "Test Cell", Vector(u))

  // ── Model: EquipmentModule.equipmentModules ───────────────────────────────────

  describe("EquipmentModule.equipmentModules (M26.2)"):

    it("defaults to empty when not provided"):
      val em = EquipmentModule("EM-01", "Test")
      em.equipmentModules shouldBe Vector.empty

    it("stores inner EMs when provided"):
      outerEm.equipmentModules should have length 2
      outerEm.equipmentModules.map(_.id) shouldBe Vector("pump01", "pump02")

    it("inner EM can itself have inner EMs (recursive structure)"):
      val leaf  = EquipmentModule("leaf", "Leaf")
      val mid   = EquipmentModule("mid", "Mid", equipmentModules = Vector(leaf))
      val outer = EquipmentModule("outer", "Outer", equipmentModules = Vector(mid))
      outer.equipmentModules.head.equipmentModules.head.id shouldBe "leaf"

  describe("EquipmentModule.tree (SIGMA F_0191)"):

    it("lists every EM with its slash path, parents first, in declaration order"):
      val leaf = EquipmentModule("leaf", "Leaf")
      val deep = outerEm.copy(equipmentModules = Vector(innerEm1.copy(equipmentModules = Vector(leaf)), innerEm2))
      val other = EquipmentModule("dosing", "Dosing")
      EquipmentModule.tree(Vector(deep, other)).map(_._1) shouldBe
        Vector("arbiter", "arbiter/pump01", "arbiter/pump01/leaf", "arbiter/pump02", "dosing")

    it("pairs each path with its own EM"):
      EquipmentModule.tree(Vector(outerEm)).map((p, em) => p -> em.id) shouldBe
        Vector("arbiter" -> "arbiter", "arbiter/pump01" -> "pump01", "arbiter/pump02" -> "pump02")

    it("puts the paths under a prefix when given one"):
      EquipmentModule.tree(Vector(outerEm), "plant").map(_._1).head shouldBe "plant/arbiter"

    it("is empty for no EMs"):
      EquipmentModule.tree(Vector.empty) shouldBe Vector.empty

  // ── Model: EmRef segments and isTopLevel ──────────────────────────────────────

  describe("EmRef.segments / isTopLevel (M26.2)"):

    it("single-segment EmRef is top-level"):
      EmRef("EM-01").isTopLevel shouldBe true
      EmRef("EM-01").segments shouldBe Vector("EM-01")

    it("two-segment EmRef is not top-level"):
      EmRef("arbiter/pump01").isTopLevel shouldBe false
      EmRef("arbiter/pump01").segments shouldBe Vector("arbiter", "pump01")

    it("three-segment EmRef segments correctly"):
      EmRef("outer/mid/leaf").segments shouldBe Vector("outer", "mid", "leaf")

  // ── Model: EmClass.innerEmSlots ───────────────────────────────────────────────

  describe("EmClass.innerEmSlots (M26.2)"):

    it("defaults to empty"):
      EmClass(defaultRole = "Role").innerEmSlots shouldBe Vector.empty

    it("accepts inner EM slots"):
      val ec = EmClass("Role", innerEmSlots = Vector(EmSlot("pump", "PumpClass")))
      ec.innerEmSlots.head.emClassName shouldBe "PumpClass"

  // ── Validate: EM tree structure ───────────────────────────────────────────────

  describe("Validate.processCell — EM tree structural rules (M26.2)"):

    it("accepts a unit with no inner EMs"):
      val flatEm = EquipmentModule("EM-01", "Plain")
      Validate.processCell(makeCell(makeUnit(Vector(flatEm)))) shouldBe a[Right[?, ?]]

    it("accepts a unit with valid two-level nesting"):
      val result = Validate.processCell(makeCell(makeUnit()))
      result shouldBe a[Right[?, ?]]

    it("rejects an EM id containing '/'"):
      val badEm = EquipmentModule("bad/id", "Bad")
      Validate.processCell(makeCell(makeUnit(Vector(badEm)))) match
        case Left(errs) => errs.exists {
          case ValidationError.InvalidEmId(_, "bad/id") => true; case _ => false
        } shouldBe true
        case Right(_) => fail("expected InvalidEmId error")

    it("rejects a slash in an inner EM id"):
      val inner = EquipmentModule("bad/inner", "Bad Inner", states = Vector(State("S", Vector.empty)))
      val outer = EquipmentModule("arbiter", "Arbiter", equipmentModules = Vector(inner))
      Validate.processCell(makeCell(makeUnit(Vector(outer)))) match
        case Left(errs) => errs.exists {
          case ValidationError.InvalidEmId(_, "bad/inner") => true; case _ => false
        } shouldBe true
        case Right(_) => fail("expected InvalidEmId error")

    // SIGMA F_0142 — a tag is a node name and a runtime name segment, so a `/` in it can stand for an
    // inner EM: CM `FT/01` of `E1` and CM `01` of inner EM `FT` were both node `<unit>/E1/FT/01`.
    def messagesOf(u: ProcessUnit): Vector[String] =
      Validate.processCell(makeCell(u)).left.toOption.toVector.flatten.map(_.message)

    it("rejects a '/' in a control-module tag, at any depth"):
      val inner = EquipmentModule("FT", "Inner", controlModules = Vector(PrimitiveCM(CmType.AI, Tag("01"), "Flow")))
      val em    = EquipmentModule("E1", "Outer",
        controlModules   = Vector(PrimitiveCM(CmType.AI, Tag("FT/01"), "Flow")),
        equipmentModules = Vector(inner.copy(controlModules = inner.controlModules :+
          PrimitiveCM(CmType.DI, Tag("LS/02"), "Level"))))
      val msgs = messagesOf(makeUnit(Vector(em)))
      msgs should contain("E1: control module tag 'FT/01' must not contain '/'")
      msgs should contain("E1/FT: control module tag 'LS/02' must not contain '/'")

    it("rejects a '/' in a composite's channel"):
      val em = EquipmentModule("E1", "Valve", controlModules = Vector(CM_V2S(Tag("XV/01-cmd"), Tag("XV-01-fb"), "Valve")))
      messagesOf(makeUnit(Vector(em))) should contain("E1: control module tag 'XV/01-cmd' must not contain '/'")

    // SIGMA F_0185 — a class-bound EM's or unit's control modules take their tags from its bindings,
    // which the check above never read: unflattened, they are not control modules yet.
    it("rejects a '/' in a class-bound EM's tag bindings, inner bindings included"):
      val em = EquipmentModule("E1", "Flow", classRef = Some("FlowEm"), tagBindings = Map("FT" -> "FT/01"),
        innerBindings = Vector(EmBinding("valve", "XV", "Valve", Map("XV" -> "XV/02"))))
      val msgs = messagesOf(makeUnit(Vector(em)))
      msgs should contain("E1: control module tag 'FT/01' must not contain '/'")
      msgs should contain("E1/XV: control module tag 'XV/02' must not contain '/'")

    it("rejects a '/' in a class-bound unit's tag bindings, inner bindings included"):
      val u = makeUnit(Vector.empty).copy(classRef = Some("FlowUnit"), emBindings = Vector(
        EmBinding("flow", "E1", "Flow", Map("FT" -> "FT/01"),
          innerBindings = Vector(EmBinding("valve", "XV", "Valve", Map("XV" -> "XV/02"))))))
      val msgs = messagesOf(u)
      msgs should contain("E1: control module tag 'FT/01' must not contain '/'")
      msgs should contain("E1/XV: control module tag 'XV/02' must not contain '/'")

    it("rejects duplicate inner EM ids under the same parent"):
      val dup1 = EquipmentModule("pump", "Pump A", states = Vector(State("Run", Vector.empty)))
      val dup2 = EquipmentModule("pump", "Pump B", states = Vector(State("Run", Vector.empty)))
      val outer = EquipmentModule("arbiter", "Arbiter", equipmentModules = Vector(dup1, dup2))
      Validate.processCell(makeCell(makeUnit(Vector(outer)))) match
        case Left(errs) => errs.exists {
          case ValidationError.DuplicateInnerEmId(_, "pump") => true; case _ => false
        } shouldBe true
        case Right(_) => fail("expected DuplicateInnerEmId error")

    it("allows same inner EM id under different outer EMs (not siblings)"):
      val pump1 = EquipmentModule("pump", "Pump", states = Vector(State("Run", Vector.empty)))
      val pump2 = EquipmentModule("pump", "Pump", states = Vector(State("Run", Vector.empty)))
      val outer1 = EquipmentModule("arbiter1", "Arbiter 1", equipmentModules = Vector(pump1))
      val outer2 = EquipmentModule("arbiter2", "Arbiter 2", equipmentModules = Vector(pump2))
      Validate.processCell(makeCell(makeUnit(Vector(outer1, outer2)))) shouldBe a[Right[?, ?]]

    it("rejects EM tree depth > 2"):
      val level3 = EquipmentModule("level3", "L3", states = Vector(State("S", Vector.empty)))
      val level2 = EquipmentModule("level2", "L2", equipmentModules = Vector(level3))
      val level1 = EquipmentModule("level1", "L1", equipmentModules = Vector(level2))
      val outer  = EquipmentModule("outer",  "L0", equipmentModules = Vector(level1))
      Validate.processCell(makeCell(makeUnit(Vector(outer)))) match
        case Left(errs) => errs.exists {
          case ValidationError.EmNestingTooDeep(_, _) => true; case _ => false
        } shouldBe true
        case Right(_) => fail("expected EmNestingTooDeep error")

    it("accepts two levels of nesting (depth == 2 is allowed)"):
      val leaf  = EquipmentModule("leaf", "Leaf", states = Vector(State("S", Vector.empty)))
      val mid   = EquipmentModule("mid", "Mid", equipmentModules = Vector(leaf))
      val outer = EquipmentModule("outer", "Outer", equipmentModules = Vector(mid))
      Validate.processCell(makeCell(makeUnit(Vector(outer)))) shouldBe a[Right[?, ?]]

  // ── Validate: EmRef path resolution in DeviceStatus ──────────────────────────

  // SIGMA F_0074 — a phase commands top-level EMs only; an inner EM's state is set by its parent's
  // state (SIGMA DesignNotes §5.60). The slash path survives as an inner EM's address elsewhere.
  describe("Validate.processCell — a slash-path EmRef in a phase (M26.2, SIGMA F_0074)"):

    def phaseNaming(path: String, state: String = "Running") =
      makeUnit().copy(phases = Phases(PhaseModelKind.StateMachine, Vector(Phase("fill",
        execute = PhaseSlot.Flat(Vector(DeviceStatus(EmRef(path), StateRef(state)))), aborting = PhaseSlot.Flat()))))

    it("is refused, naming the parent whose state commands it"):
      Validate.processCell(makeCell(phaseNaming("arbiter/pump01"))) shouldBe
        Left(List(ValidationError.PhaseCommandsInnerEm("phase 'fill'", "arbiter/pump01", "arbiter")))

    // SIGMA D_0040 — the phase checks enumerated the seven slots that predate M42, so the ten
    // states M42 added were never validated: anything named there reached the backends.
    it("is refused in every PackML state's slot, not only the seven that predate M42"):
      OuterStateRegistry.all.map(_.key).foreach { key =>
        val ds   = DeviceStatus(EmRef("arbiter/pump01"), StateRef("Running"))
        val ph   = Phase("fill", execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat())
          .withSlot(key, PhaseSlot.Flat(Vector(ds)))
        val unit = makeUnit().copy(phases = Phases(PhaseModelKind.StateMachine, Vector(ph)))
        withClue(s"slot '$key': ") {
          Validate.processCell(makeCell(unit)) shouldBe
            Left(List(ValidationError.PhaseCommandsInnerEm("phase 'fill'", "arbiter/pump01", "arbiter")))
        }
      }

    it("is refused whether or not the path resolves"):
      Seq("ghost/pump01" -> "ghost", "arbiter/ghost" -> "arbiter").foreach { (path, parent) =>
        Validate.processCell(makeCell(phaseNaming(path))) shouldBe
          Left(List(ValidationError.PhaseCommandsInnerEm("phase 'fill'", path, parent)))
      }

    it("leaves the inner EM's state to its parent, where an unknown state is reported"):
      val lead = State("Lead1", Vector.empty, Vector(DeviceStatus(EmRef("pump01"), StateRef("NoSuchState"))))
      val u = makeUnit(Vector(outerEm.copy(states = Vector(lead))))
      Validate.processCell(makeCell(u)) shouldBe
        Left(List(ValidationError.UnknownState("arbiter/Lead1", "arbiter/pump01", "NoSuchState")))

    it("single-segment EmRef still resolves top-level EMs as before"):
      val ds = DeviceStatus(EmRef("arbiter"), StateRef("Lead1"))
      val phase = Phase("fill",
        execute  = PhaseSlot.Flat(Vector(ds)),
        aborting = PhaseSlot.Flat()
      )
      val u = makeUnit().copy(phases = Phases(PhaseModelKind.StateMachine, Vector(phase)))
      Validate.processCell(makeCell(u)) shouldBe a[Right[?, ?]]

  // ── Validate: dot-notation inner EM param tags ────────────────────────────────

  describe("Validate.processCell — dot-notation condition tags (M26.2)"):

    it("accepts a dot-notation tag referencing a valid inner EM parameter"):
      val cond = Condition.OverThreshold(Tag("pump01.RunHours"), Threshold.Literal(500.0))
      Validate.processCell(makeCell(makeUnit(conds = Map("pump01Hours" -> cond)))) shouldBe a[Right[?, ?]]

    it("rejects a dot-notation tag when the inner EM id does not exist"):
      val cond = Condition.OverThreshold(Tag("ghost.RunHours"), Threshold.Literal(500.0))
      Validate.processCell(makeCell(makeUnit(conds = Map("ghostHours" -> cond)))) match
        case Left(errs) => errs.exists {
          case ValidationError.UnknownInnerEmParam(_, "ghost", "RunHours") => true; case _ => false
        } shouldBe true
        case Right(_) => fail("expected UnknownInnerEmParam error")

    it("rejects a dot-notation tag when the parameter does not exist in the inner EM"):
      val cond = Condition.OverThreshold(Tag("pump01.NoSuchParam"), Threshold.Literal(0.0))
      Validate.processCell(makeCell(makeUnit(conds = Map("badParam" -> cond)))) match
        case Left(errs) => errs.exists {
          case ValidationError.UnknownInnerEmParam(_, "pump01", "NoSuchParam") => true; case _ => false
        } shouldBe true
        case Right(_) => fail("expected UnknownInnerEmParam error")

    it("non-dot tags are not affected by inner EM param validation"):
      val cond = Condition.Status(Tag("LT-01"))
      val em = EquipmentModule("EM-01", "Test",
        controlModules = Vector(PrimitiveCM(CmType.DI, Tag("LT-01"), "Level")))
      Validate.processCell(makeCell(makeUnit(Vector(em), Map("level" -> cond)))) shouldBe a[Right[?, ?]]

  // ── Validate.classCatalog — EmClass.innerEmSlots ─────────────────────────────

  describe("Validate.classCatalog — EmClass.innerEmSlots (M26.2)"):

    it("accepts an EmClass with inner slots that all resolve"):
      val pumpClass = EmClass("Pump")
      val arbiterClass = EmClass("Arbiter", innerEmSlots = Vector(EmSlot("pump1", "Pump")))
      val catalog = ClassCatalog(emClasses = Map("Pump" -> pumpClass, "Arbiter" -> arbiterClass))
      Validate.classCatalog(catalog) shouldBe a[Right[?, ?]]

    it("rejects an EmClass inner slot referencing an absent EmClass"):
      val arbiterClass = EmClass("Arbiter", innerEmSlots = Vector(EmSlot("pump1", "GhostClass")))
      val catalog = ClassCatalog(emClasses = Map("Arbiter" -> arbiterClass))
      Validate.classCatalog(catalog) match
        case Left(errs) => errs should contain(ValidationError.UnknownEmClass("em class 'Arbiter'", "GhostClass"))
        case Right(_)   => fail("expected UnknownEmClass error")

  // ── Generated-name collisions (1.10) ──────────────────────────────────────

  describe("Validate.normalizedName (1.10)"):

    it("folds every character the generators fold"):
      Validate.normalizedName("EM-1.a b/c") shouldBe "EM_1_a_b_c"

    it("leaves an already-safe name untouched"):
      Validate.normalizedName("EM_01") shouldBe "EM_01"

    // SIGMA F_0131 — the collision key folds case too; the generated spelling keeps it.
    it("keeps the case, which only the collision key folds"):
      Validate.normalizedName("tk-01") shouldBe "tk_01"
      Validate.collisionKey("tk-01") shouldBe Validate.collisionKey("TK_01")

  describe("Validate.processCell — generated-name collisions (1.10)"):

    /** Extracts the NameCollision findings, failing if validation passed. */
    def collisionsOf(cell: ProcessCell): List[ValidationError.NameCollision] =
      Validate.processCell(cell) match
        case Right(_)   => fail("expected a NameCollision error")
        case Left(errs) => errs.collect { case c: ValidationError.NameCollision => c }

    def em(id: String) = EquipmentModule(id, "role", states = Vector(State("idle", Vector.empty)))

    def phase(name: String) = Phase(name, PhaseSlot.Flat(), PhaseSlot.Flat())

    def unitWith(id: String, ems: Vector[EquipmentModule] = Vector.empty,
                 phases: Vector[Phase] = Vector.empty): ProcessUnit =
      ProcessUnit(id, "u", ConditionCatalog(Map.empty), ems,
        Phases(PhaseModelKind.StateMachine, phases))

    it("rejects sibling EM ids that generate the same file name"):
      val cell = makeCell(makeUnit(Vector(em("EM-1"), em("EM.1"))))
      val c    = collisionsOf(cell).head
      c.normalized shouldBe "EM_1"
      c.names      shouldBe List("EM-1", "EM.1")

    it("rejects colliding inner EM ids at their own nesting level"):
      val outer = EquipmentModule("arbiter", "Arbiter",
        states           = Vector(State("Lead", Vector.empty)),
        equipmentModules = Vector(em("pump-1"), em("pump.1")))
      val found = collisionsOf(makeCell(makeUnit(Vector(outer))))
      found.map(_.normalized) should contain("pump_1")
      found.head.location    should include("arbiter")

    it("accepts sibling EM ids that stay distinct once normalized"):
      Validate.processCell(makeCell(makeUnit(Vector(em("EM-1"), em("EM-2"))))) shouldBe a[Right[?, ?]]

    it("rejects colliding unit ids within a cell"):
      val cell = ProcessCell("C-01", "Cell", Vector(unitWith("U-01"), unitWith("U.01")))
      val c    = collisionsOf(cell).head
      c.normalized shouldBe "U_01"
      c.location   should include("unit ids")

    it("rejects colliding phase names within a unit"):
      val cell  = ProcessCell("C-01", "Cell",
        Vector(unitWith("U-01", phases = Vector(phase("fill-1"), phase("fill 1")))))
      val found = collisionsOf(cell)
      found.map(_.normalized) should contain("fill_1")

    it("rejects colliding CM tags across the cell — they share one globals block"):
      val a = EquipmentModule("EM-A", "a",
        controlModules = Vector(PrimitiveCM(CmType.DO, Tag("XV-01"), "a")))
      val b = EquipmentModule("EM-B", "b",
        controlModules = Vector(PrimitiveCM(CmType.DO, Tag("XV.01"), "b")))
      val cell  = ProcessCell("C-01", "Cell", Vector(unitWith("U-01", Vector(a, b))))
      val found = collisionsOf(cell)
      found.map(_.normalized) should contain("XV_01")
      found.exists(_.location.contains("CM tags")) shouldBe true

    // SIGMA F_0131 — IEC 61131-3 identifiers and Rockwell tag names ignore case.
    it("rejects unit ids and CM tags that differ only in case"):
      val a = EquipmentModule("EM-A", "a", controlModules = Vector(PrimitiveCM(CmType.DO, Tag("LS01"), "a")))
      val b = EquipmentModule("EM-B", "b", controlModules = Vector(PrimitiveCM(CmType.DO, Tag("ls01"), "b")))
      val found = collisionsOf(ProcessCell("C-01", "Cell", Vector(unitWith("TK_01", Vector(a, b)), unitWith("tk-01"))))
      found.map(_.names) should contain allOf (List("LS01", "ls01"), List("TK_01", "tk-01"))

    it("does not flag an exact duplicate twice — that is DuplicateInnerEmId's job"):
      // Two identical inner ids: reported as a duplicate, not as a name collision.
      val outer = EquipmentModule("arbiter", "Arbiter",
        states           = Vector(State("Lead", Vector.empty)),
        equipmentModules = Vector(em("pump01"), em("pump01")))
      Validate.processCell(makeCell(makeUnit(Vector(outer)))) match
        case Right(_)   => fail("expected a duplicate-id error")
        case Left(errs) =>
          errs.exists(_.isInstanceOf[ValidationError.DuplicateInnerEmId]) shouldBe true
          errs.collect { case c: ValidationError.NameCollision => c } shouldBe empty
