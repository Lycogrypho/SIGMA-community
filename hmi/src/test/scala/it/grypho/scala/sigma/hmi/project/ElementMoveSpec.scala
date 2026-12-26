package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M41 — relocating an element instead of deleting and rebuilding it.
  *
  * The fixture is built around the four reference classes a move has to deal
  * with: commands inside the owning EM's states, phase assignments by slash path,
  * a control-module interlock naming a condition of its unit, and a unit condition
  * reading a control module's tag. Each of the tests below turns on one of them.
  */
class ElementMoveSpec extends AnyFunSpec with Matchers:

  // ── Fixture ────────────────────────────────────────────────────────────────

  private val pump = EquipmentModule(
    id             = "P-01",
    role           = "Pump",
    controlModules = Vector(PrimitiveCM(CmType.DO, Tag("PMP-01"), "run")),
    states         = Vector(State("running", Vector(Command(CmRef(Tag("PMP-01")), "set"))))
  )

  /** Carries an inner EM, so every path-shaped rewrite is exercised. */
  private val skid = EquipmentModule(
    id               = "SKID-01",
    role             = "Skid",
    controlModules   = Vector(PrimitiveCM(CmType.DO, Tag("EN-01"), "enable", ConditionRef("hot"))),
    // SIGMA F_0074 — the skid commands its pump; the phase commands the skid.
    states           = Vector(State("on", Vector(Command(CmRef(Tag("EN-01")), "set")),
      Vector(DeviceStatus(EmRef("P-01"), StateRef("running"))))),
    equipmentModules = Vector(pump)
  )

  /** Has a state named "on" — so a command moving here has a home — and one
    * named "open", which the skid does not, so a command moving the other way
    * does not. */
  private val tank = EquipmentModule(
    id             = "TANK-01",
    role           = "Tank",
    controlModules = Vector(PrimitiveCM(CmType.DO, Tag("LV-01"), "level valve")),
    states         = Vector(State("open", Vector(Command(CmRef(Tag("LV-01")), "set"))), State("on", Vector.empty))
  )

  private val fill = Phase(
    "fill",
    execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("SKID-01"), StateRef("on")))),
    aborting = PhaseSlot.Flat(Vector.empty)
  )

  private val conditions = ConditionCatalog(
    byName = Map("hot" -> Condition.Status(Tag("TT-01")), "enabled" -> Condition.Status(Tag("EN-01"))),
    order  = Vector("hot", "enabled")
  )

  private val u1 = ProcessUnit("U-01", "Mixer", conditions, Vector(skid, tank),
    Phases(PhaseModelKind.StateMachine, Vector(fill)))

  private val u2 = ProcessUnit("U-02", "Spare", ConditionCatalog(Map.empty), Vector.empty,
    Phases(PhaseModelKind.StateMachine, Vector.empty))

  private val project = SigmaProject(
    cells = Vector(
      ProcessCell("cellA", "A", Vector(u1, u2)),
      ProcessCell("cellB", "B", Vector.empty)
    ),
    scenarios = Vector(Scenario.single("run", "cellA", "U-01", "fill", ticks = 3))
  )

  private def unitOf(p: SigmaProject, cell: String, id: String): ProcessUnit =
    p.cells.find(_.name == cell).get.units.find(_.id == id).get

  private def emOf(p: SigmaProject, cell: String, unit: String, id: String): EquipmentModule =
    unitOf(p, cell, unit).equipmentModules.find(_.id == id).get

  private def refs(p: SigmaProject, cell: String, unit: String): Vector[String] =
    unitOf(p, cell, unit).phases.phases.flatMap(_.allAssignments).map(_.device.id)

  // ── M41.1: the rewriter, and the defect it fixes ───────────────────────────

  describe("renameEm and inner-EM references (M41.1)"):

    // SIGMA F_0074 — a phase names the top level only, and a state names its child by id, which
    // the parent's rename leaves as it is.
    it("repoints the phase and keeps the parent commanding its child"):
      val p = ProjectMutations.renameEm(project, "cellA", "U-01", "SKID-01", "SKID-99")
        .fold(e => fail(e), identity)
      refs(p, "cellA", "U-01") shouldBe Vector("SKID-99")
      emOf(p, "cellA", "U-01", "SKID-99").states.head.children.map(_.device.id) shouldBe Vector("P-01")

  // ── M41.3: moveCm ──────────────────────────────────────────────────────────

  describe("moveCm (M41.3)"):

    it("moves the control module and carries a command into a state of the same name"):
      val r = ProjectMutations.moveCm(project, "cellA", "U-01", "SKID-01", "cellA", "U-01", "TANK-01", "EN-01")
        .fold(e => fail(e), identity)
      emOf(r.project, "cellA", "U-01", "SKID-01").controlModules shouldBe empty
      val dest = emOf(r.project, "cellA", "U-01", "TANK-01")
      dest.controlModules.map(_.asInstanceOf[PrimitiveCM].tag.value) should contain("EN-01")
      dest.states.find(_.name == "on").get.commands.map(_.target.tag.value) shouldBe Vector("EN-01")
      emOf(r.project, "cellA", "U-01", "SKID-01").states.find(_.name == "on").get.commands shouldBe empty
      r.notes should contain(MoveNote.CommandCarried("on", "EN-01"))

    it("drops a command the destination has no state for, and says so"):
      val r = ProjectMutations.moveCm(project, "cellA", "U-01", "TANK-01", "cellA", "U-01", "SKID-01", "LV-01")
        .fold(e => fail(e), identity)
      r.notes should contain(MoveNote.CommandDropped("open", "LV-01"))
      emOf(r.project, "cellA", "U-01", "SKID-01").states.flatMap(_.commands).map(_.target.tag.value) should not contain "LV-01"

    it("refuses a destination equipment module that does not exist"):
      ProjectMutations.moveCm(project, "cellA", "U-01", "SKID-01", "cellA", "U-02", "EM-NEW", "EN-01")
        .isLeft shouldBe true

    it("carries the module across units, clearing the interlock and naming the orphaned condition"):
      val withEm = ProjectMutations.addEm(project, "cellA", "U-02", "EM-NEW", "New").fold(e => fail(e), identity)
      val r = ProjectMutations.moveCm(withEm, "cellA", "U-01", "SKID-01", "cellA", "U-02", "EM-NEW", "EN-01")
        .fold(e => fail(e), identity)
      val moved = emOf(r.project, "cellA", "U-02", "EM-NEW").controlModules.head.asInstanceOf[PrimitiveCM]
      moved.tag.value shouldBe "EN-01"
      moved.interlock shouldBe ConditionRef.AlwaysTrue
      r.notes should contain(MoveNote.InterlockCleared("EN-01", "hot"))
      r.notes should contain(MoveNote.ConditionLeftBehind("enabled", "EN-01"))

    it("refuses an unknown control module, EM or unit"):
      ProjectMutations.moveCm(project, "cellA", "U-01", "SKID-01", "cellA", "U-01", "TANK-01", "GHOST").isLeft shouldBe true
      ProjectMutations.moveCm(project, "cellA", "U-01", "GHOST", "cellA", "U-01", "TANK-01", "EN-01").isLeft shouldBe true
      ProjectMutations.moveCm(project, "cellA", "U-01", "SKID-01", "cellA", "U-99", "TANK-01", "EN-01").isLeft shouldBe true

    it("refuses a move into a cell that already uses that tag — they share one globals block"):
      val other = ProcessUnit("U-09", "Other", ConditionCatalog(Map.empty),
        Vector(EquipmentModule("EM-9", "Nine", controlModules = Vector(PrimitiveCM(CmType.DO, Tag("EN-01"), "dup")))),
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      val clash = project.copy(cells = project.cells.map(c =>
        if c.name == "cellB" then c.copy(units = Vector(other)) else c))
      ProjectMutations.moveCm(clash, "cellA", "U-01", "SKID-01", "cellB", "U-09", "EM-9", "EN-01")
        .isLeft shouldBe true

  // ── M41.4: moveEm, promote and demote ──────────────────────────────────────

  describe("moveEm (M41.4)"):

    it("promotes an inner EM to top level, dropping and reporting its parent's command of it"):
      val r = ProjectMutations.moveEm(project, "cellA", "U-01", "SKID-01/P-01", "cellA", "U-01", None)
        .fold(e => fail(e), identity)
      unitOf(r.project, "cellA", "U-01").equipmentModules.map(_.id) should contain("P-01")
      emOf(r.project, "cellA", "U-01", "SKID-01").equipmentModules shouldBe empty
      emOf(r.project, "cellA", "U-01", "SKID-01").states.head.children shouldBe empty
      refs(r.project, "cellA", "U-01") shouldBe Vector("SKID-01")
      r.notes shouldBe Vector(MoveNote.ChildAssignmentDropped("SKID-01", "on", "P-01", "running"))

    // SIGMA F_0074 — nested, the tank is its new parent's to command, never the phase's.
    it("drops and reports a phase's assignment to a module it demotes"):
      val commanded = fill.withSlot("execute", PhaseSlot.Flat(Vector(
        DeviceStatus(EmRef("SKID-01"), StateRef("on")), DeviceStatus(EmRef("TANK-01"), StateRef("open")))))
      val tankCommanded = project.copy(cells = project.cells.map(c => c.copy(units = c.units.map(u =>
        if u.id == "U-01" then u.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(commanded))) else u))))
      val d = ProjectMutations.moveEm(tankCommanded, "cellA", "U-01", "TANK-01", "cellA", "U-01", Some("SKID-01"))
        .fold(e => fail(e), identity)
      refs(d.project, "cellA", "U-01") shouldBe Vector("SKID-01")
      d.notes shouldBe Vector(MoveNote.AssignmentDropped("fill", "TANK-01", "open"))

    it("demotes a top-level EM into another one and repoints its assignments"):
      val r = ProjectMutations.moveEm(project, "cellA", "U-01", "TANK-01", "cellA", "U-01", Some("SKID-01"))
        .fold(e => fail(e), identity)
      emOf(r.project, "cellA", "U-01", "SKID-01").equipmentModules.map(_.id) should contain("TANK-01")
      unitOf(r.project, "cellA", "U-01").equipmentModules.map(_.id) should not contain "TANK-01"

    it("refuses a demotion that would exceed the nesting limit"):
      ProjectMutations.moveEm(project, "cellA", "U-01", "SKID-01", "cellA", "U-01", Some("TANK-01"))
        .isLeft shouldBe true

    it("moves an EM to another unit, dropping the assignments that cannot follow"):
      val r = ProjectMutations.moveEm(project, "cellA", "U-01", "SKID-01", "cellA", "U-02", None)
        .fold(e => fail(e), identity)
      unitOf(r.project, "cellA", "U-02").equipmentModules.map(_.id) shouldBe Vector("SKID-01")
      refs(r.project, "cellA", "U-01") shouldBe empty
      r.notes should contain(MoveNote.AssignmentDropped("fill", "SKID-01", "on"))
      // The subtree moved whole: the skid still commands its pump.
      emOf(r.project, "cellA", "U-02", "SKID-01").states.head.children.map(_.device.id) shouldBe Vector("P-01")

    it("refuses a destination that already has a sibling of that id"):
      val withDup = ProjectMutations.addEm(project, "cellA", "U-02", "SKID-01", "Clash").fold(e => fail(e), identity)
      ProjectMutations.moveEm(withDup, "cellA", "U-01", "SKID-01", "cellA", "U-02", None).isLeft shouldBe true

    it("refuses moving an EM into itself"):
      ProjectMutations.moveEm(project, "cellA", "U-01", "SKID-01", "cellA", "U-01", Some("SKID-01"))
        .isLeft shouldBe true

    // SIGMA F_0004: an EM parameter is named by the module's path, which a promotion changes.
    it("carries the conditions' EM-qualified parameter names to the new path"):
      val withParam = project.copy(cells = project.cells.map(c => c.copy(units = c.units.map { u =>
        if u.id != "U-01" then u
        else u.copy(
          equipmentModules = Vector(skid.copy(equipmentModules = Vector(pump.copy(
            parameters = Vector(Parameter("speed", "rpm", 0.0, 3000.0))))), tank),
          conditions = ConditionCatalog(conditions.byName +
            ("fast" -> Condition.OverThreshold(Tag("TT-01"), Threshold.Param(ParamRef("SKID-01/P-01.speed")))),
            conditions.order :+ "fast"))
      })))
      val r = ProjectMutations.moveEm(withParam, "cellA", "U-01", "SKID-01/P-01", "cellA", "U-01", None)
        .fold(e => fail(e), identity)
      unitOf(r.project, "cellA", "U-01").conditions.byName("fast") shouldBe
        Condition.OverThreshold(Tag("TT-01"), Threshold.Param(ParamRef("P-01.speed")))

  // ── M41.5: moveUnit ────────────────────────────────────────────────────────

  describe("moveUnit (M41.5)"):

    it("moves the unit whole and repoints its scenarios at the new cell"):
      val r = ProjectMutations.moveUnit(project, "cellA", "cellB", "U-01").fold(e => fail(e), identity)
      r.project.cells.find(_.name == "cellA").get.units.map(_.id) shouldBe Vector("U-02")
      unitOf(r.project, "cellB", "U-01").equipmentModules.map(_.id) shouldBe Vector("SKID-01", "TANK-01")
      r.project.scenarios.head.cell shouldBe "cellB"
      r.notes should contain(MoveNote.ScenarioRepointed("run", "cellB"))

    it("keeps every EmRef intact — a unit is self-contained"):
      val r = ProjectMutations.moveUnit(project, "cellA", "cellB", "U-01").fold(e => fail(e), identity)
      refs(r.project, "cellB", "U-01") shouldBe Vector("SKID-01")
      emOf(r.project, "cellB", "U-01", "SKID-01").states.head.children.map(_.device.id) shouldBe Vector("P-01")

    it("refuses a destination cell that already has a unit with that id"):
      val clash = project.copy(cells = project.cells.map(c =>
        if c.name == "cellB" then c.copy(units = Vector(u1)) else c))
      ProjectMutations.moveUnit(clash, "cellA", "cellB", "U-01").isLeft shouldBe true

    it("refuses a move that would collide a control-module tag in the destination cell"):
      val other = ProcessUnit("U-09", "Other", ConditionCatalog(Map.empty),
        Vector(EquipmentModule("EM-9", "Nine", controlModules = Vector(PrimitiveCM(CmType.DO, Tag("EN-01"), "dup")))),
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      val clash = project.copy(cells = project.cells.map(c =>
        if c.name == "cellB" then c.copy(units = Vector(other)) else c))
      ProjectMutations.moveUnit(clash, "cellA", "cellB", "U-01").isLeft shouldBe true

    it("refuses an unknown unit or cell"):
      ProjectMutations.moveUnit(project, "cellA", "cellB", "GHOST").isLeft shouldBe true
      ProjectMutations.moveUnit(project, "cellA", "cellZ", "U-01").isLeft shouldBe true

  // ── Class binding interplay (M40) ──────────────────────────────────────────

  describe("moves and class-bound elements (M40 interplay)"):

    it("refuses to move a control module out of, or into, a class-bound EM"):
      val bound = ProjectMutations.promoteEmToClass(project, "cellA", "U-01", "TANK-01", "TankClass")
        .fold(e => fail(e), identity)
      ProjectMutations.moveCm(bound, "cellA", "U-01", "SKID-01", "cellA", "U-01", "TANK-01", "EN-01")
        .isLeft shouldBe true

    it("moves a class-bound EM as-is — it carries its own wiring"):
      val bound = ProjectMutations.promoteEmToClass(project, "cellA", "U-01", "TANK-01", "TankClass")
        .fold(e => fail(e), identity)
      val r = ProjectMutations.moveEm(bound, "cellA", "U-01", "TANK-01", "cellA", "U-02", None)
        .fold(e => fail(e), identity)
      emOf(r.project, "cellA", "U-02", "TANK-01").classRef shouldBe Some("TankClass")
