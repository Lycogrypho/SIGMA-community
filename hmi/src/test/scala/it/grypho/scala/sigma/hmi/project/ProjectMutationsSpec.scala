package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.{ClassConditionMutationRequest, ConditionMutationRequest}
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec

import java.nio.file.Files

/** Direct (no-HTTP) coverage of every [[ProjectMutations]] function:
  * success path, precise error for unknown targets, validation gate on
  * results, and input immutability.
  */
class ProjectMutationsSpec extends AnyFunSpec:

  import TestProjectFixture.*

  private def proj: SigmaProject = project

  private def firstUnit(p: SigmaProject): ProcessUnit = p.cells.head.units.head

  describe("fixture"):

    it("is a valid project"):
      assert(ProjectMutations.validate(proj).isRight)

  // ── validation gate also covers the class catalog (1.8) ─────────────────────

  describe("validate — class catalog findings (1.8)"):

    it("rejects an EM slot naming an EM class absent from the catalog"):
      val uc = UnitClass(Vector(EmSlot("inlet", "GhostEmClass")), ConditionCatalog(Map.empty),
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      val p  = proj.copy(classes = ClassCatalog(unitClasses = Map("Tank" -> uc)))
      val res = ProjectMutations.validate(p)
      assert(res.isLeft)
      assert(res.left.exists(_.contains("GhostEmClass")))

    it("rejects a cell-class unit slot naming an unknown unit class"):
      val cc = CellClass(Vector(UnitSlot("mixer", "GhostUnitClass")))
      val p  = proj.copy(classes = ClassCatalog(cellClasses = Map("Line" -> cc)))
      val res = ProjectMutations.validate(p)
      assert(res.isLeft)
      assert(res.left.exists(_.contains("GhostUnitClass")))

    it("rejects a cell whose classRef names an unknown cell class"):
      val p = proj.copy(cells = proj.cells.map(_.copy(classRef = Some("GhostCellClass"))))
      val res = ProjectMutations.validate(p)
      assert(res.isLeft)
      assert(res.left.exists(_.contains("GhostCellClass")))

    // F_0014 — the edit gate, over the same check.
    it("rejects a number that is not finite"):
      val high = Condition.OverThreshold(Tag("LT-NAN"), Threshold.Literal(Double.NaN))
      val p = proj.copy(cells = proj.cells.map(c => c.copy(units = c.units.map(u =>
        u.copy(conditions = ConditionCatalog(u.conditions.byName + ("notANumber" -> high)))))))
      val res = ProjectMutations.validate(p)
      assert(res.left.exists(m => m.contains("'notANumber'") && m.contains("finite")), res)

    it("accepts a project whose class references all resolve"):
      val ec = EmClass("Valve", Vector.empty, Vector(CmShape(CmType.DO, "cmd", "v")),
        Vector(State("open", Vector.empty)))
      val uc = UnitClass(Vector(EmSlot("inlet", "Valve")), ConditionCatalog(Map.empty),
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      val cc = CellClass(Vector(UnitSlot("mixer", "Tank")))
      val p  = proj.copy(classes = ClassCatalog(
        unitClasses = Map("Tank" -> uc), emClasses = Map("Valve" -> ec),
        cellClasses = Map("Line" -> cc)))
      assert(ProjectMutations.validate(p).isRight)

  // ── newProject ──────────────────────────────────────────────────────────────

  describe("newProject"):

    it("produces a valid project that passes validation"):
      assert(ProjectMutations.validate(ProjectMutations.newProject()).isRight)

    it("has exactly one cell with exactly one unit"):
      val p = ProjectMutations.newProject()
      assert(p.cells.length == 1)
      assert(p.cells.head.units.length == 1)

    it("has no equipment modules or phases"):
      val u = ProjectMutations.newProject().cells.head.units.head
      assert(u.equipmentModules.isEmpty)
      assert(u.phases.phases.isEmpty)

  // ── setDeviceStatus ─────────────────────────────────────────────────────────

  describe("setDeviceStatus"):

    it("replaces the existing assignment of an EM in a state"):
      val res = ProjectMutations.setDeviceStatus(proj, "cell1", "U-01", "fill", "execute", "EM-01", "closed")
      assert(res.isRight)
      val ph = firstUnit(res.toOption.get).phases.phases.head
      assert(ph.execute.assignments == Vector(DeviceStatus(EmRef("EM-01"), StateRef("closed"))))

    it("appends a new assignment to an empty state vector"):
      val res = ProjectMutations.setDeviceStatus(proj, "cell1", "U-01", "fill", "starting", "EM-01", "open")
      assert(res.isRight)
      val ph = firstUnit(res.toOption.get).phases.phases.head
      assert(ph.starting.assignments == Vector(DeviceStatus(EmRef("EM-01"), StateRef("open"))))
      assert(ph.execute == fillPhase.execute)

    it("rejects an unknown cell"):
      assert(ProjectMutations.setDeviceStatus(proj, "nope", "U-01", "fill", "execute", "EM-01", "open").isLeft)

    it("rejects an unknown unit"):
      assert(ProjectMutations.setDeviceStatus(proj, "cell1", "nope", "fill", "execute", "EM-01", "open").isLeft)

    it("rejects an unknown phase"):
      assert(ProjectMutations.setDeviceStatus(proj, "cell1", "U-01", "nope", "execute", "EM-01", "open").isLeft)

    it("rejects an unknown ISA-88 outer state"):
      val res = ProjectMutations.setDeviceStatus(proj, "cell1", "U-01", "fill", "running", "EM-01", "open")
      assert(res.isLeft)
      assert(res.swap.toOption.get.contains("running"))

    it("rejects an unknown EM via validation"):
      assert(ProjectMutations.setDeviceStatus(proj, "cell1", "U-01", "fill", "execute", "EM-99", "open").isLeft)

    it("rejects an unknown EM state via validation"):
      assert(ProjectMutations.setDeviceStatus(proj, "cell1", "U-01", "fill", "execute", "EM-01", "sideways").isLeft)

    it("does not mutate the input project"):
      val p = proj
      val _ = ProjectMutations.setDeviceStatus(p, "cell1", "U-01", "fill", "execute", "EM-01", "closed")
      assert(firstUnit(p).phases.phases.head.execute == fillPhase.execute)

  // ── renames ────────────────────────────────────────────────────────────────

  describe("renameCell"):

    it("renames a cell"):
      val res = ProjectMutations.renameCell(proj, "cell1", "cell2")
      assert(res.isRight)
      assert(res.toOption.get.cells.head.name == "cell2")

    it("rejects a blank new name"):
      assert(ProjectMutations.renameCell(proj, "cell1", "  ").isLeft)

    it("rejects an unknown cell"):
      assert(ProjectMutations.renameCell(proj, "nope", "cell2").isLeft)

    it("rejects a duplicate name"):
      val two = SigmaProject(cells = Vector(cell, cell.copy(name = "cell2")))
      assert(ProjectMutations.renameCell(two, "cell1", "cell2").isLeft)

  describe("renameUnit"):

    it("renames a unit"):
      val res = ProjectMutations.renameUnit(proj, "cell1", "U-01", "U-99")
      assert(res.isRight)
      assert(res.toOption.get.cells.head.units.head.id == "U-99")

    it("rejects an unknown unit"):
      assert(ProjectMutations.renameUnit(proj, "cell1", "nope", "U-99").isLeft)

  describe("renameEm"):

    it("renames an EM and rewrites its phase references"):
      val res = ProjectMutations.renameEm(proj, "cell1", "U-01", "EM-01", "EM-77")
      assert(res.isRight)
      val u = firstUnit(res.toOption.get)
      assert(u.equipmentModules.map(_.id) == Vector("EM-77", "EM-02"))
      val ph = u.phases.phases.head
      assert(ph.execute.assignments == Vector(DeviceStatus(EmRef("EM-77"), StateRef("open"))))
      assert(ph.aborting.assignments == Vector(DeviceStatus(EmRef("EM-77"), StateRef("closed"))))

    it("rejects a duplicate EM id"):
      assert(ProjectMutations.renameEm(proj, "cell1", "U-01", "EM-02", "EM-01").isLeft)

    it("rejects an unknown EM"):
      assert(ProjectMutations.renameEm(proj, "cell1", "U-01", "EM-99", "EM-77").isLeft)

    // M41.1 rewrote a phase's slash path to an inner EM on a rename. Since SIGMA F_0074 only the
    // parent's state commands its child, by the child's own id, which the rename leaves be.
    it("keeps the renamed module commanding its inner EMs"):
      val nested = ProjectMutations.addInnerEm(proj, "cell1", "U-01", "EM-01", "P-01", "Pump")
        .fold(e => fail(e), identity)
      val wired = ProjectMutations.setChildState(nested, "cell1", "U-01", "EM-01", "open", "P-01", "Stopped")
        .fold(e => fail(e), identity)
      val renamed = ProjectMutations.renameEm(wired, "cell1", "U-01", "EM-01", "EM-77")
        .fold(e => fail(e), identity)
      val em77 = firstUnit(renamed).equipmentModules.head
      assert(em77.states.find(_.name == "open").exists(_.children.map(_.device.id) == Vector("P-01")))
      assert(ProjectMutations.setDeviceStatus(nested, "cell1", "U-01", "fill", "execute", "EM-01/P-01", "Stopped").isLeft)

    // SIGMA F_0004: `EM-01.Max level` names the module by id, so the rename must carry it,
    // or the gate refuses the rename for a condition the user never touched.
    it("rewrites the conditions' EM-qualified parameter names"):
      val renamed = ProjectMutations.renameEm(proj, "cell1", "U-01", "EM-01", "EM-77").fold(e => fail(e), identity)
      assert(firstUnit(renamed).conditions.byName("High level") ==
        Condition.OverThreshold(Tag("LT-01"), Threshold.Param(ParamRef("EM-77.Max level"))))

  // ── control modules ────────────────────────────────────────────────────────

  describe("addCm"):

    it("adds a primitive CM"):
      val res = ProjectMutations.addCm(proj, "cell1", "U-01", "EM-01", "AI", "TT-01", "Temperature")
      assert(res.isRight)
      val cms = firstUnit(res.toOption.get).equipmentModules.head.controlModules
      assert(cms.exists {
        case c: PrimitiveCM => c.tag.value == "TT-01" && c.cmType == CmType.AI
        case _              => false
      })

    it("accepts a lowercase CM type"):
      assert(ProjectMutations.addCm(proj, "cell1", "U-01", "EM-01", "do", "YV-09", "").isRight)

    it("rejects a duplicate tag anywhere in the unit"):
      assert(ProjectMutations.addCm(proj, "cell1", "U-01", "EM-02", "AI", "LT-01", "dup").isLeft)

    it("rejects an unknown CM type"):
      assert(ProjectMutations.addCm(proj, "cell1", "U-01", "EM-01", "XX", "TT-01", "").isLeft)

    it("rejects a blank tag"):
      assert(ProjectMutations.addCm(proj, "cell1", "U-01", "EM-01", "AI", " ", "").isLeft)

    it("rejects an unknown EM"):
      assert(ProjectMutations.addCm(proj, "cell1", "U-01", "EM-99", "AI", "TT-01", "").isLeft)

  describe("removeCm"):

    it("removes an unreferenced CM (composite, by role tag)"):
      val res = ProjectMutations.removeCm(proj, "cell1", "U-01", "EM-02", "XV-02_OPEN")
      assert(res.isRight)
      assert(firstUnit(res.toOption.get).equipmentModules(1).controlModules.isEmpty)

    it("rejects removing a CM still referenced by state commands"):
      assert(ProjectMutations.removeCm(proj, "cell1", "U-01", "EM-01", "XV-01").isLeft)

    it("rejects an unknown tag"):
      assert(ProjectMutations.removeCm(proj, "cell1", "U-01", "EM-01", "nope").isLeft)

  // ── descriptions ───────────────────────────────────────────────────────────

  describe("descriptions"):

    it("sets the cell description (role)"):
      val res = ProjectMutations.setCellDescription(proj, "cell1", "New cell role")
      assert(res.toOption.get.cells.head.role == "New cell role")

    it("sets the unit description (role)"):
      val res = ProjectMutations.setUnitDescription(proj, "cell1", "U-01", "New unit role")
      assert(res.toOption.get.cells.head.units.head.role == "New unit role")

    it("sets the EM description (role)"):
      val res = ProjectMutations.setEmDescription(proj, "cell1", "U-01", "EM-01", "New EM role")
      assert(firstUnit(res.toOption.get).equipmentModules.head.role == "New EM role")

    it("sets a primitive CM description"):
      val res = ProjectMutations.setCmDescription(proj, "cell1", "U-01", "EM-01", "LT-01", "New CM text")
      val cms = firstUnit(res.toOption.get).equipmentModules.head.controlModules
      assert(cms.exists(_.description == "New CM text"))

    it("sets a composite CM description via a role tag"):
      val res = ProjectMutations.setCmDescription(proj, "cell1", "U-01", "EM-02", "XV-02_CLOSED", "Drain v2")
      val cms = firstUnit(res.toOption.get).equipmentModules(1).controlModules
      assert(cms.head.description == "Drain v2")

    it("rejects an unknown CM tag"):
      assert(ProjectMutations.setCmDescription(proj, "cell1", "U-01", "EM-01", "nope", "x").isLeft)

  // ── structural mutations ───────────────────────────────────────────────────

  describe("addCell"):

    it("appends a new cell with one auto-seeded unit"):
      val res = ProjectMutations.addCell(proj, "cell2", "Batch cell")
      assert(res.isRight)
      val p = res.toOption.get
      assert(p.cells.length == 2)
      assert(p.cells.last.name == "cell2")
      assert(p.cells.last.units.length == 1)

    it("rejects a blank name"):
      assert(ProjectMutations.addCell(proj, "  ", "role").isLeft)

    it("rejects a duplicate cell name"):
      assert(ProjectMutations.addCell(proj, "cell1", "role").isLeft)

  describe("removeCell"):

    it("removes a cell when another cell exists"):
      val two = ProjectMutations.addCell(proj, "cell2", "Other").toOption.get
      val res = ProjectMutations.removeCell(two, "cell2")
      assert(res.isRight)
      assert(res.toOption.get.cells.map(_.name) == Vector("cell1"))

    it("rejects removing the last cell"):
      assert(ProjectMutations.removeCell(proj, "cell1").isLeft)

    it("rejects an unknown cell"):
      val two = ProjectMutations.addCell(proj, "cell2", "Other").toOption.get
      assert(ProjectMutations.removeCell(two, "nope").isLeft)

  describe("addUnit"):

    it("appends a unit with a default 'Run phase' to the cell"):
      val res = ProjectMutations.addUnit(proj, "cell1", "U-02", "Buffer")
      assert(res.isRight)
      val units = res.toOption.get.cells.head.units
      assert(units.length == 2)
      assert(units.last.id == "U-02")
      assert(units.last.phases.phases.length == 1)
      assert(units.last.phases.phases.head.name == "Run phase")

    it("rejects a blank id"):
      assert(ProjectMutations.addUnit(proj, "cell1", " ", "role").isLeft)

    it("rejects a duplicate unit id"):
      assert(ProjectMutations.addUnit(proj, "cell1", "U-01", "dup").isLeft)

    it("rejects an unknown cell"):
      assert(ProjectMutations.addUnit(proj, "nope", "U-02", "role").isLeft)

  describe("removeUnit"):

    it("removes a unit when another unit remains"):
      val two = ProjectMutations.addUnit(proj, "cell1", "U-02", "Buffer").toOption.get
      val res = ProjectMutations.removeUnit(two, "cell1", "U-02")
      assert(res.isRight)
      assert(res.toOption.get.cells.head.units.length == 1)

    it("rejects removing the last unit in a cell"):
      assert(ProjectMutations.removeUnit(proj, "cell1", "U-01").isLeft)

    it("rejects an unknown unit id"):
      val two = ProjectMutations.addUnit(proj, "cell1", "U-02", "Buffer").toOption.get
      assert(ProjectMutations.removeUnit(two, "cell1", "nope").isLeft)

  describe("addEm"):

    it("appends an EM with a default 'Stopped' state to the unit"):
      val res = ProjectMutations.addEm(proj, "cell1", "U-01", "EM-03", "Outlet")
      assert(res.isRight)
      val ems = firstUnit(res.toOption.get).equipmentModules
      assert(ems.length == 3)
      assert(ems.last.id == "EM-03")
      assert(ems.last.states.length == 1)
      assert(ems.last.states.head.name == "Stopped")

    it("rejects a blank EM id"):
      assert(ProjectMutations.addEm(proj, "cell1", "U-01", " ", "role").isLeft)

    it("rejects a duplicate EM id"):
      assert(ProjectMutations.addEm(proj, "cell1", "U-01", "EM-01", "dup").isLeft)

    it("rejects an unknown unit"):
      assert(ProjectMutations.addEm(proj, "cell1", "nope", "EM-03", "role").isLeft)

  describe("removeEm"):

    it("removes an EM not referenced by any phase"):
      val res = ProjectMutations.removeEm(proj, "cell1", "U-01", "EM-02")
      assert(res.isRight)
      assert(firstUnit(res.toOption.get).equipmentModules.length == 1)

    it("rejects removing an EM still referenced by a phase (validation gate)"):
      val err = ProjectMutations.removeEm(proj, "cell1", "U-01", "EM-01")
      assert(err.isLeft)
      assert(err.swap.toOption.get.contains("EM-01"))

    it("rejects an unknown EM id"):
      assert(ProjectMutations.removeEm(proj, "cell1", "U-01", "EM-99").isLeft)

  // ── inner EM mutations (M26.6) ─────────────────────────────────────────────

  describe("addInnerEm"):

    it("adds an inner EM with a default Stopped state"):
      val res = ProjectMutations.addInnerEm(proj, "cell1", "U-01", "EM-01", "pump01", "Inlet Pump")
      assert(res.isRight)
      val outer = firstUnit(res.toOption.get).equipmentModules.find(_.id == "EM-01").get
      assert(outer.equipmentModules.length == 1)
      assert(outer.equipmentModules.head.id == "pump01")
      assert(outer.equipmentModules.head.role == "Inlet Pump")
      assert(outer.equipmentModules.head.states.map(_.name) == Vector("Stopped"))

    it("rejects a blank inner EM id"):
      assert(ProjectMutations.addInnerEm(proj, "cell1", "U-01", "EM-01", " ", "").isLeft)

    it("rejects an inner EM id containing a slash"):
      assert(ProjectMutations.addInnerEm(proj, "cell1", "U-01", "EM-01", "a/b", "").isLeft)

    it("rejects a duplicate inner EM id"):
      val p2 = ProjectMutations.addInnerEm(proj, "cell1", "U-01", "EM-01", "pump01", "role").toOption.get
      assert(ProjectMutations.addInnerEm(p2, "cell1", "U-01", "EM-01", "pump01", "dup").isLeft)

    it("rejects an unknown outer EM id"):
      assert(ProjectMutations.addInnerEm(proj, "cell1", "U-01", "EM-99", "pump01", "").isLeft)

  describe("removeInnerEm"):

    it("removes an inner EM"):
      val p2 = ProjectMutations.addInnerEm(proj, "cell1", "U-01", "EM-01", "pump01", "role").toOption.get
      val res = ProjectMutations.removeInnerEm(p2, "cell1", "U-01", "EM-01", "pump01")
      assert(res.isRight)
      val outer = firstUnit(res.toOption.get).equipmentModules.find(_.id == "EM-01").get
      assert(outer.equipmentModules.isEmpty)

    it("rejects removing an unknown inner EM"):
      assert(ProjectMutations.removeInnerEm(proj, "cell1", "U-01", "EM-01", "nope").isLeft)

    it("rejects removing from an unknown outer EM"):
      assert(ProjectMutations.removeInnerEm(proj, "cell1", "U-01", "EM-99", "pump01").isLeft)

  describe("setInnerEmRole"):

    it("updates the role of an inner EM"):
      val p2 = ProjectMutations.addInnerEm(proj, "cell1", "U-01", "EM-01", "pump01", "old").toOption.get
      val res = ProjectMutations.setInnerEmRole(p2, "cell1", "U-01", "EM-01", "pump01", "Inlet Pump")
      assert(res.isRight)
      val outer = firstUnit(res.toOption.get).equipmentModules.find(_.id == "EM-01").get
      assert(outer.equipmentModules.head.role == "Inlet Pump")

    it("rejects an unknown inner EM"):
      assert(ProjectMutations.setInnerEmRole(proj, "cell1", "U-01", "EM-01", "nope", "role").isLeft)

    it("rejects an unknown outer EM"):
      assert(ProjectMutations.setInnerEmRole(proj, "cell1", "U-01", "EM-99", "pump01", "role").isLeft)

  describe("addPhase"):

    it("appends an empty phase"):
      val res = ProjectMutations.addPhase(proj, "cell1", "U-01", "drain")
      assert(res.isRight)
      val phases = firstUnit(res.toOption.get).phases.phases
      assert(phases.length == 2)
      assert(phases.last.name == "drain")
      assert(phases.last.execute.assignments.isEmpty)
      assert(phases.last.aborting.assignments.isEmpty)

    it("rejects a blank phase name"):
      assert(ProjectMutations.addPhase(proj, "cell1", "U-01", " ").isLeft)

    it("rejects a duplicate phase name"):
      assert(ProjectMutations.addPhase(proj, "cell1", "U-01", "fill").isLeft)

    it("rejects an unknown unit"):
      assert(ProjectMutations.addPhase(proj, "cell1", "nope", "drain").isLeft)

  describe("removePhase"):

    it("removes a phase by name"):
      val res = ProjectMutations.removePhase(proj, "cell1", "U-01", "fill")
      assert(res.isRight)
      assert(firstUnit(res.toOption.get).phases.phases.isEmpty)

    it("rejects an unknown phase name"):
      assert(ProjectMutations.removePhase(proj, "cell1", "U-01", "nope").isLeft)

    it("rejects an unknown unit"):
      assert(ProjectMutations.removePhase(proj, "cell1", "nope", "fill").isLeft)

  // ── parameters ─────────────────────────────────────────────────────────────

  describe("addParameter"):

    it("appends a parameter to the EM"):
      val res = ProjectMutations.addParameter(proj, "cell1", "U-01", "EM-01", "Temp setpoint", "°C", 0.0, 150.0)
      assert(res.isRight)
      val params = firstUnit(res.toOption.get).equipmentModules.head.parameters
      assert(params.length == 2)
      assert(params.last == Parameter("Temp setpoint", "°C", 0.0, 150.0))

    it("rejects a blank parameter name"):
      assert(ProjectMutations.addParameter(proj, "cell1", "U-01", "EM-01", "  ", "%", 0, 100).isLeft)

    it("rejects a duplicate parameter name"):
      assert(ProjectMutations.addParameter(proj, "cell1", "U-01", "EM-01", "Max level", "%", 0, 50).isLeft)

    it("rejects an unknown EM"):
      assert(ProjectMutations.addParameter(proj, "cell1", "U-01", "EM-99", "P", "%", 0, 100).isLeft)

  describe("updateParameter"):

    it("updates the unit, min and max of an existing parameter"):
      val res = ProjectMutations.updateParameter(proj, "cell1", "U-01", "EM-01", "Max level", "bar", 0.0, 10.0)
      assert(res.isRight)
      val p = firstUnit(res.toOption.get).equipmentModules.head.parameters.head
      assert(p == Parameter("Max level", "bar", 0.0, 10.0))

    it("rejects an unknown parameter name"):
      assert(ProjectMutations.updateParameter(proj, "cell1", "U-01", "EM-01", "Nope", "%", 0, 100).isLeft)

    // SIGMA F_0004: the parameter used to be rebuilt from the four edited fields, which
    // would have erased an authored starting value on every range edit.
    def seeded(v: Double) = proj.copy(cells = proj.cells.map(c => c.copy(units = c.units.map(u =>
      u.copy(equipmentModules = u.equipmentModules.map(em =>
        if em.id == "EM-01" then em.copy(parameters = em.parameters.map(_.copy(initial = Some(v)))) else em))))))

    it("keeps an authored starting value"):
      val res = ProjectMutations.updateParameter(seeded(40.0), "cell1", "U-01", "EM-01", "Max level", "%", 0.0, 50.0)
      assert(res.map(firstUnit(_).equipmentModules.head.parameters.head.initial) == Right(Some(40.0)))

    it("refuses a range that leaves the starting value outside it"):
      assert(ProjectMutations.updateParameter(seeded(40.0), "cell1", "U-01", "EM-01", "Max level", "%", 0.0, 10.0).isLeft)

    it("rejects an unknown EM"):
      assert(ProjectMutations.updateParameter(proj, "cell1", "U-01", "EM-99", "Max level", "%", 0, 100).isLeft)

  describe("removeParameter"):

    it("removes an unreferenced parameter"):
      val withExtra = ProjectMutations.addParameter(proj, "cell1", "U-01", "EM-01", "Spare", "%", 0, 100).toOption.get
      val res = ProjectMutations.removeParameter(withExtra, "cell1", "U-01", "EM-01", "Spare")
      assert(res.isRight)
      assert(firstUnit(res.toOption.get).equipmentModules.head.parameters.length == 1)

    it("rejects removing a parameter still referenced by a condition (validation gate)"):
      val err = ProjectMutations.removeParameter(proj, "cell1", "U-01", "EM-01", "Max level")
      assert(err.isLeft)
      assert(err.swap.toOption.get.contains("Max level"))

    it("rejects an unknown parameter name"):
      assert(ProjectMutations.removeParameter(proj, "cell1", "U-01", "EM-01", "Nope").isLeft)

    it("rejects an unknown EM"):
      assert(ProjectMutations.removeParameter(proj, "cell1", "U-01", "EM-99", "Max level").isLeft)

  // ── load / save ────────────────────────────────────────────────────────────

  describe("load / save"):

    it("round-trips through a JSON file"):
      val dir  = Files.createTempDirectory("sigma-mut")
      val file = dir.resolve("p.json")
      assert(ProjectMutations.save(proj, file).isRight)
      val back = ProjectMutations.load(file)
      assert(back.isRight)
      assert(back.toOption.get.cells == proj.cells)

    // M34.7 — XML is an export now, so the round trip is exportXml → load. The
    // *import* half is what has to keep working: existing .xml projects, and the
    // migration path behind them, depend on it.
    it("round-trips through an XML export"):
      val dir  = Files.createTempDirectory("sigma-mut")
      val file = dir.resolve("p.xml")
      assert(ProjectMutations.exportXml(proj, file).isRight)
      val back = ProjectMutations.load(file)
      assert(back.isRight)
      assert(back.toOption.get.cells == proj.cells)

    // The behaviour change itself: `save` no longer produces XML, whatever the
    // filename says. A `.xml` name is not a format choice any more.
    it("save writes JSON even to a path ending in .xml"):
      val dir  = Files.createTempDirectory("sigma-mut-json")
      val file = dir.resolve("misleading.xml")
      assert(ProjectMutations.save(proj, file).isRight)
      assert(Files.readString(file).trim.startsWith("{"))

    it("reports a missing file as Left"):
      assert(ProjectMutations.load(java.nio.file.Path.of("does", "not", "exist.json")).isLeft)

    // SIGMA D_0040 — it decoded without migrating, so an older file came back at its own version
    // with every content-rewriting step skipped.
    it("migrates an older file to the current format version"):
      val file = Files.createTempDirectory("sigma-mut-old").resolve("old.json")
      Files.writeString(file, """{"sigmaFormatVersion":1,"sigmaVersion":"t","cells":[]}""")
      assert(ProjectMutations.load(file).map(_.sigmaFormatVersion) == Right(SigmaProject.CurrentFormatVersion))

  // ── conditions (M15) ───────────────────────────────────────────────────────

  private def condReq(name: String, kind: String = "Clock", periodMs: Long = 1000L) =
    ConditionMutationRequest("cell1", "U-01", name, kind, periodMs = Some(periodMs))

  private def catalog(p: SigmaProject) = firstUnit(p).conditions

  describe("addCondition"):

    it("appends a Clock condition"):
      val res = ProjectMutations.addCondition(proj, condReq("tick"))
      assert(res.isRight)
      val cat = catalog(res.toOption.get)
      assert(cat.byName.contains("tick"))
      assert(cat.order.last == "tick")

    it("appends an OverThreshold condition with a literal"):
      val req = ConditionMutationRequest("cell1", "U-01", "highLevel", "OverThreshold",
        tagField = Some("LT-01"), thresholdLiteral = Some(90.0))
      assert(ProjectMutations.addCondition(proj, req).isRight)

    it("appends an OverThreshold condition with a param reference"):
      val req = ConditionMutationRequest("cell1", "U-01", "highLevel2", "OverThreshold",
        tagField = Some("LT-01"), thresholdParam = Some("EM-01.Max level"))
      assert(ProjectMutations.addCondition(proj, req).isRight)

    it("rejects a blank condition name"):
      assert(ProjectMutations.addCondition(proj, condReq("  ")).isLeft)

    it("rejects a duplicate condition name"):
      assert(ProjectMutations.addCondition(proj, condReq("High level")).isLeft)

    it("rejects an unknown condition kind"):
      val req = ConditionMutationRequest("cell1", "U-01", "bad", "Unknown")
      assert(ProjectMutations.addCondition(proj, req).isLeft)

  describe("updateCondition"):

    it("updates the Condition value of an existing entry"):
      val req = ConditionMutationRequest("cell1", "U-01", "High level", "Clock", periodMs = Some(500L))
      val res = ProjectMutations.updateCondition(proj, req)
      assert(res.isRight)
      assert(catalog(res.toOption.get).byName("High level") == Condition.Clock(Duration(500L)))

    it("rejects an unknown condition name"):
      val req = ConditionMutationRequest("cell1", "U-01", "NoSuch", "Clock", periodMs = Some(500L))
      assert(ProjectMutations.updateCondition(proj, req).isLeft)

  describe("removeCondition"):

    it("removes an unreferenced condition"):
      val withExtra = ProjectMutations.addCondition(proj, condReq("spare")).toOption.get
      val res = ProjectMutations.removeCondition(withExtra, "cell1", "U-01", "spare")
      assert(res.isRight)
      assert(!catalog(res.toOption.get).byName.contains("spare"))

    it("rejects removing a condition still referenced by a CM interlock (validation gate)"):
      val res = ProjectMutations.removeCondition(proj, "cell1", "U-01", "High level")
      assert(res.isLeft)

    it("rejects an unknown condition name"):
      assert(ProjectMutations.removeCondition(proj, "cell1", "U-01", "NoSuch").isLeft)

  describe("reorderCondition"):

    it("moves a condition to a different position"):
      val withTwo = ProjectMutations.addCondition(proj, condReq("tick")).toOption.get
      val res = ProjectMutations.reorderCondition(withTwo, "cell1", "U-01", 2, 1)
      assert(res.isRight)
      val entries = catalog(res.toOption.get).orderedEntries
      assert(entries(0)._1 == "tick")
      assert(entries(1)._1 == "High level")

    it("rejects out-of-range fromIndex"):
      assert(ProjectMutations.reorderCondition(proj, "cell1", "U-01", 0, 1).isLeft)

    it("rejects out-of-range toIndex"):
      assert(ProjectMutations.reorderCondition(proj, "cell1", "U-01", 1, 5).isLeft)

  describe("condition round-trip"):

    it("persists the ordered catalog through JSON save/load"):
      val withTwo = ProjectMutations.addCondition(proj, condReq("tick")).toOption.get
      val reordered = ProjectMutations.reorderCondition(withTwo, "cell1", "U-01", 2, 1).toOption.get
      val dir  = java.nio.file.Files.createTempDirectory("sigma-cond")
      val file = dir.resolve("p.json")
      assert(ProjectMutations.save(reordered, file).isRight)
      val back = ProjectMutations.load(file).toOption.get
      val entries = back.cells.head.units.head.conditions.orderedEntries
      assert(entries(0)._1 == "tick")
      assert(entries(1)._1 == "High level")

  // ── EM states (M16.2) ──────────────────────────────────────────────────────

  private def em1States(p: SigmaProject) = firstUnit(p).equipmentModules.head.states.map(_.name)
  private def em2States(p: SigmaProject) = firstUnit(p).equipmentModules(1).states.map(_.name)

  describe("addState"):

    it("appends an empty state to the EM"):
      val res = ProjectMutations.addState(proj, "cell1", "U-01", "EM-01", "fault")
      assert(res.isRight)
      assert(em1States(res.toOption.get) == Vector("open", "closed", "fault"))

    it("rejects a duplicate state name"):
      assert(ProjectMutations.addState(proj, "cell1", "U-01", "EM-01", "open").isLeft)

    it("rejects a blank state name"):
      assert(ProjectMutations.addState(proj, "cell1", "U-01", "EM-01", "  ").isLeft)

    it("rejects an unknown EM"):
      assert(ProjectMutations.addState(proj, "cell1", "U-01", "EM-99", "fault").isLeft)

  describe("renameState"):

    it("renames the state in the EM"):
      val res = ProjectMutations.renameState(proj, "cell1", "U-01", "EM-01", "closed", "shut")
      assert(res.isRight)
      assert(em1States(res.toOption.get).contains("shut"))
      assert(!em1States(res.toOption.get).contains("closed"))

    it("cascades the rename into phase DeviceStatus references"):
      val res = ProjectMutations.renameState(proj, "cell1", "U-01", "EM-01", "open", "opened")
      assert(res.isRight)
      val ph = firstUnit(res.toOption.get).phases.phases.head
      assert(ph.execute.assignments.exists(ds => ds.device.id == "EM-01" && ds.status.name == "opened"))
      assert(!ph.execute.assignments.exists(_.status.name == "open"))

    it("rejects renaming to an existing state name"):
      assert(ProjectMutations.renameState(proj, "cell1", "U-01", "EM-01", "open", "closed").isLeft)

    it("rejects renaming an unknown state"):
      assert(ProjectMutations.renameState(proj, "cell1", "U-01", "EM-01", "NoSuch", "x").isLeft)

    it("rejects a blank new name"):
      assert(ProjectMutations.renameState(proj, "cell1", "U-01", "EM-01", "open", "  ").isLeft)

  describe("removeState"):

    it("removes a state not referenced by any phase"):
      val res = ProjectMutations.removeState(proj, "cell1", "U-01", "EM-02", "idle")
      assert(res.isRight)
      assert(em2States(res.toOption.get).isEmpty)

    it("rejects removing a state still referenced by a phase (validation gate)"):
      val res = ProjectMutations.removeState(proj, "cell1", "U-01", "EM-01", "open")
      assert(res.isLeft)

    it("rejects an unknown state name"):
      assert(ProjectMutations.removeState(proj, "cell1", "U-01", "EM-01", "NoSuch").isLeft)

    it("rejects an unknown EM"):
      assert(ProjectMutations.removeState(proj, "cell1", "U-01", "EM-99", "open").isLeft)

  // ── commands (M16.2) ──────────────────────────────────────────────────────

  private def idleCommands(p: SigmaProject) = firstUnit(p).equipmentModules(1).states.head.commands

  describe("setCommand"):

    it("upserts a command with no value in an EM state"):
      val res = ProjectMutations.setCommand(proj, "cell1", "U-01", "EM-01", "open", "XV-01", "close")
      assert(res.isRight)
      val cmds = firstUnit(res.toOption.get).equipmentModules.head.states.head.commands
      assert(cmds.exists(c => c.target.tag.value == "XV-01" && c.action == "close"))

    // SIGMA F_0014 — a command's value is what its target takes: these two once set a literal and a
    // Real parameter on XV-01, a digital output, which every backend then ignored.
    lazy val withAo = ProjectMutations.addCm(proj, "cell1", "U-01", "EM-01", "AO", "SP-01", "speed").toOption.get

    it("upserts a command with a literal value on an analog output, and refuses one on a digital output"):
      val res = ProjectMutations.setCommand(withAo, "cell1", "U-01", "EM-01", "open", "SP-01", "set",
        valueKind = Some("literal"), valueLiteral = Some(42.0))
      assert(res.isRight)
      val cmd = firstUnit(res.toOption.get).equipmentModules.head.states.head.commands
        .find(_.target.tag.value == "SP-01").get
      assert(cmd.value == Some(CommandValue.Literal(42.0)))
      val onDo = ProjectMutations.setCommand(proj, "cell1", "U-01", "EM-01", "open", "XV-01", "set",
        valueKind = Some("literal"), valueLiteral = Some(42.0))
      assert(onDo.left.toOption.exists(_.contains("a digital output takes no literal")))

    it("upserts a command with a param value, a Real on an analog output and a Bool on a digital one"):
      val res = ProjectMutations.setCommand(withAo, "cell1", "U-01", "EM-01", "open", "SP-01", "set",
        valueKind = Some("param"), valueParam = Some("Max level"))
      assert(res.isRight)
      val cmd = firstUnit(res.toOption.get).equipmentModules.head.states.head.commands
        .find(_.target.tag.value == "SP-01").get
      assert(cmd.value == Some(CommandValue.Param(ParamRef("Max level"))))
      val withBool = ProjectMutations.addParameter(proj, "cell1", "U-01", "EM-01", "flush", "", 0, 0, kind = "Bool")
        .toOption.get
      assert(ProjectMutations.setCommand(withBool, "cell1", "U-01", "EM-01", "open", "XV-01", "open",
        valueKind = Some("param"), valueParam = Some("flush")).isRight)
      assert(ProjectMutations.setCommand(proj, "cell1", "U-01", "EM-01", "open", "XV-01", "set",
        valueKind = Some("param"), valueParam = Some("Max level")).isLeft)

    it("upserts a command with condition guards"):
      val res = ProjectMutations.setCommand(proj, "cell1", "U-01", "EM-01", "open", "XV-01", "open",
        guards = Vector("High level"))
      assert(res.isRight)
      val cmd = firstUnit(res.toOption.get).equipmentModules.head.states.head.commands
        .find(_.target.tag.value == "XV-01").get
      assert(cmd.guards == Vector(ConditionRef("High level")))

    it("rejects an unknown guard condition (validation gate)"):
      val res = ProjectMutations.setCommand(proj, "cell1", "U-01", "EM-01", "open", "XV-01", "open",
        guards = Vector("NoSuchCond"))
      assert(res.isLeft)

    it("rejects an unknown param reference (validation gate)"):
      val res = ProjectMutations.setCommand(proj, "cell1", "U-01", "EM-01", "open", "XV-01", "set",
        valueKind = Some("param"), valueParam = Some("NoSuchParam"))
      assert(res.isLeft)

    it("rejects an unknown CM tag"):
      assert(ProjectMutations.setCommand(proj, "cell1", "U-01", "EM-01", "open", "NO-TAG", "open").isLeft)

    it("rejects an unknown state"):
      assert(ProjectMutations.setCommand(proj, "cell1", "U-01", "EM-01", "NoSuch", "XV-01", "open").isLeft)

    it("rejects an unknown valueKind"):
      val res = ProjectMutations.setCommand(proj, "cell1", "U-01", "EM-01", "open", "XV-01", "set",
        valueKind = Some("hex"))
      assert(res.isLeft)

  describe("clearCommand"):

    it("removes the command for the CM from the state"):
      val res = ProjectMutations.clearCommand(proj, "cell1", "U-01", "EM-01", "open", "XV-01")
      assert(res.isRight)
      val cmds = firstUnit(res.toOption.get).equipmentModules.head.states.head.commands
      assert(!cmds.exists(_.target.tag.value == "XV-01"))

    it("succeeds silently when no command targets the CM (idempotent)"):
      val res = ProjectMutations.clearCommand(proj, "cell1", "U-01", "EM-02", "idle", "XV-02_OPEN")
      assert(res.isRight)

    it("rejects an unknown EM"):
      assert(ProjectMutations.clearCommand(proj, "cell1", "U-01", "EM-99", "open", "XV-01").isLeft)

    it("rejects an unknown state"):
      assert(ProjectMutations.clearCommand(proj, "cell1", "U-01", "EM-01", "NoSuch", "XV-01").isLeft)

  // ── phase device-status CRUD (M16.2) ──────────────────────────────────────

  private def fillExecute(p: SigmaProject) = firstUnit(p).phases.phases.head.execute.assignments

  describe("addDeviceStatus"):

    it("adds a new EM assignment to an outer state"):
      val res = ProjectMutations.addDeviceStatus(proj, "cell1", "U-01", "fill", "execute", "EM-02", "idle")
      assert(res.isRight)
      val ex = fillExecute(res.toOption.get)
      assert(ex.exists(ds => ds.device.id == "EM-02" && ds.status.name == "idle"))
      assert(ex.length == 2)

    it("rejects adding an EM that already has an assignment in that outer state"):
      val res = ProjectMutations.addDeviceStatus(proj, "cell1", "U-01", "fill", "execute", "EM-01", "open")
      assert(res.isLeft)

    it("rejects an unknown phase"):
      assert(ProjectMutations.addDeviceStatus(proj, "cell1", "U-01", "NoPhase", "execute", "EM-02", "idle").isLeft)

    it("rejects an unknown outer state"):
      assert(ProjectMutations.addDeviceStatus(proj, "cell1", "U-01", "fill", "badState", "EM-02", "idle").isLeft)

  describe("removeDeviceStatus"):

    it("removes an existing EM assignment from an outer state"):
      val res = ProjectMutations.removeDeviceStatus(proj, "cell1", "U-01", "fill", "execute", "EM-01")
      assert(res.isRight)
      assert(fillExecute(res.toOption.get).isEmpty)

    it("rejects removing an EM that has no assignment in that outer state"):
      val res = ProjectMutations.removeDeviceStatus(proj, "cell1", "U-01", "fill", "execute", "EM-02")
      assert(res.isLeft)

    it("rejects an unknown phase"):
      assert(ProjectMutations.removeDeviceStatus(proj, "cell1", "U-01", "NoPhase", "execute", "EM-01").isLeft)

    it("rejects an unknown outer state"):
      assert(ProjectMutations.removeDeviceStatus(proj, "cell1", "U-01", "fill", "badState", "EM-01").isLeft)

  // ── phase inner-machine mutations (M17.6) ─────────────────────────────────

  private def execSlot(p: SigmaProject) = firstUnit(p).phases.phases.head.execute

  describe("convertToMachine / convertToFlat"):

    it("converts a Flat slot to Machine seeding one 'default' sub-status"):
      val res = ProjectMutations.convertToMachine(proj, "cell1", "U-01", "fill", "execute")
      assert(res.isRight)
      execSlot(res.toOption.get) match
        case PhaseSlot.Machine(subs, _) =>
          assert(subs.length == 1)
          assert(subs.head.name == "default")
          assert(subs.head.assignments == fillPhase.execute.assignments)
        case _ => fail("expected Machine slot")

    it("round-trips Flat → Machine → Flat preserving first-sub assignments"):
      val machine = ProjectMutations.convertToMachine(proj, "cell1", "U-01", "fill", "execute").toOption.get
      val flat    = ProjectMutations.convertToFlat(machine, "cell1", "U-01", "fill", "execute").toOption.get
      assert(execSlot(flat) == fillPhase.execute)

    it("rejects converting an already-Machine slot to Machine"):
      val machine = ProjectMutations.convertToMachine(proj, "cell1", "U-01", "fill", "execute").toOption.get
      assert(ProjectMutations.convertToMachine(machine, "cell1", "U-01", "fill", "execute").isLeft)

    it("rejects an unknown outer state"):
      assert(ProjectMutations.convertToMachine(proj, "cell1", "U-01", "fill", "badState").isLeft)

  describe("addSubStatus / removeSubStatus"):

    def machineProj: SigmaProject =
      ProjectMutations.convertToMachine(proj, "cell1", "U-01", "fill", "execute").toOption.get

    it("appends a new empty sub-status"):
      val res = ProjectMutations.addSubStatus(machineProj, "cell1", "U-01", "fill", "execute", "fast")
      assert(res.isRight)
      execSlot(res.toOption.get) match
        case PhaseSlot.Machine(subs, _) =>
          assert(subs.map(_.name) == Vector("default", "fast"))
        case _ => fail("expected Machine")

    it("rejects a blank sub-status name"):
      assert(ProjectMutations.addSubStatus(machineProj, "cell1", "U-01", "fill", "execute", " ").isLeft)

    it("rejects a duplicate sub-status name"):
      assert(ProjectMutations.addSubStatus(machineProj, "cell1", "U-01", "fill", "execute", "default").isLeft)

    it("rejects adding to a Flat slot"):
      assert(ProjectMutations.addSubStatus(proj, "cell1", "U-01", "fill", "execute", "x").isLeft)

    it("removes a sub-status and purges transitions pointing to it"):
      val withTrans = ProjectMutations.addTransition(machineProj, "cell1", "U-01", "fill", "execute",
        "High level", "SubStatus", "default").toOption.get
      val res = ProjectMutations.removeSubStatus(withTrans, "cell1", "U-01", "fill", "execute", "default")
      assert(res.isRight)
      execSlot(res.toOption.get) match
        case PhaseSlot.Machine(subs, trans) =>
          assert(subs.isEmpty)
          assert(trans.isEmpty)
        case _ => fail("expected Machine")

    it("rejects removing an unknown sub-status"):
      assert(ProjectMutations.removeSubStatus(machineProj, "cell1", "U-01", "fill", "execute", "NoSuch").isLeft)

  describe("renameSubStatus (M23.3)"):

    def machineProj: SigmaProject =
      ProjectMutations.convertToMachine(proj, "cell1", "U-01", "fill", "execute").toOption.get

    def machineWith2: SigmaProject =
      ProjectMutations.addSubStatus(machineProj, "cell1", "U-01", "fill", "execute", "step2").toOption.get

    it("renames a sub-status"):
      val res = ProjectMutations.renameSubStatus(machineWith2, "cell1", "U-01", "fill", "execute", "default", "step1")
      assert(res.isRight)
      execSlot(res.toOption.get) match
        case PhaseSlot.Machine(subs, _) =>
          assert(subs.map(_.name) == Vector("step1", "step2"))
        case _ => fail("expected Machine")

    it("updates transitions that target the renamed sub-status"):
      val withTrans = ProjectMutations.addTransition(machineWith2, "cell1", "U-01", "fill", "execute",
        "High level", "SubStatus", "default").toOption.get
      val res = ProjectMutations.renameSubStatus(withTrans, "cell1", "U-01", "fill", "execute", "default", "step1")
      assert(res.isRight)
      execSlot(res.toOption.get) match
        case PhaseSlot.Machine(_, trans) =>
          assert(trans.head.target == TransitionTarget.ToSubStatus("step1"))
        case _ => fail("expected Machine")

    it("is a no-op when old and new names are equal"):
      val res = ProjectMutations.renameSubStatus(machineProj, "cell1", "U-01", "fill", "execute", "default", "default")
      assert(res.isRight)

    it("rejects a blank new name"):
      assert(ProjectMutations.renameSubStatus(machineWith2, "cell1", "U-01", "fill", "execute", "default", " ").isLeft)

    it("rejects renaming to an existing sub-status name"):
      assert(ProjectMutations.renameSubStatus(machineWith2, "cell1", "U-01", "fill", "execute", "default", "step2").isLeft)

    it("rejects renaming an unknown sub-status"):
      assert(ProjectMutations.renameSubStatus(machineProj, "cell1", "U-01", "fill", "execute", "NoSuch", "x").isLeft)

    it("rejects renaming in a Flat slot"):
      assert(ProjectMutations.renameSubStatus(proj, "cell1", "U-01", "fill", "execute", "default", "x").isLeft)

  describe("setSubStatusDeviceStatus / removeSubStatusDeviceStatus"):

    def machineProj: SigmaProject =
      ProjectMutations.convertToMachine(proj, "cell1", "U-01", "fill", "execute").toOption.get

    it("upserts a device status in a sub-status"):
      val res = ProjectMutations.setSubStatusDeviceStatus(
        machineProj, "cell1", "U-01", "fill", "execute", "default", "EM-02", "idle")
      assert(res.isRight)
      execSlot(res.toOption.get) match
        case PhaseSlot.Machine(subs, _) =>
          assert(subs.head.assignments.exists(ds => ds.device.id == "EM-02" && ds.status.name == "idle"))
        case _ => fail("expected Machine")

    it("updates an existing assignment for the same EM"):
      val r1 = ProjectMutations.setSubStatusDeviceStatus(
        machineProj, "cell1", "U-01", "fill", "execute", "default", "EM-01", "closed").toOption.get
      execSlot(r1) match
        case PhaseSlot.Machine(subs, _) =>
          assert(subs.head.assignments.count(_.device.id == "EM-01") == 1)
          assert(subs.head.assignments.find(_.device.id == "EM-01").get.status.name == "closed")
        case _ => fail("expected Machine")

    it("rejects an unknown sub-status"):
      assert(ProjectMutations.setSubStatusDeviceStatus(
        machineProj, "cell1", "U-01", "fill", "execute", "NoSuch", "EM-01", "open").isLeft)

    it("removes an EM assignment from a sub-status"):
      val res = ProjectMutations.removeSubStatusDeviceStatus(
        machineProj, "cell1", "U-01", "fill", "execute", "default", "EM-01")
      assert(res.isRight)
      execSlot(res.toOption.get) match
        case PhaseSlot.Machine(subs, _) => assert(subs.head.assignments.isEmpty)
        case _                          => fail("expected Machine")

    it("rejects removing an EM that has no assignment"):
      assert(ProjectMutations.removeSubStatusDeviceStatus(
        machineProj, "cell1", "U-01", "fill", "execute", "default", "EM-99").isLeft)

  describe("addTransition / removeTransition"):

    def machineProj: SigmaProject =
      ProjectMutations.convertToMachine(proj, "cell1", "U-01", "fill", "execute").toOption.get

    it("appends a ToSubStatus transition"):
      val res = ProjectMutations.addTransition(
        machineProj, "cell1", "U-01", "fill", "execute", "High level", "SubStatus", "default")
      assert(res.isRight)
      execSlot(res.toOption.get) match
        case PhaseSlot.Machine(_, trans) =>
          assert(trans.exists(t => t.condition.name == "High level" &&
            t.target == TransitionTarget.ToSubStatus("default")))
        case _ => fail("expected Machine")

    it("appends a ToOuterState transition"):
      val res = ProjectMutations.addTransition(
        machineProj, "cell1", "U-01", "fill", "execute", "High level", "OuterState", "completing")
      assert(res.isRight)

    it("rejects an unknown targetKind"):
      assert(ProjectMutations.addTransition(
        machineProj, "cell1", "U-01", "fill", "execute", "High level", "BadKind", "x").isLeft)

    it("appends a ToPhase transition targeting an existing phase (M28.5)"):
      // "fill" is the fixture's only phase; self-reference is legal (batch loop).
      val res = ProjectMutations.addTransition(
        machineProj, "cell1", "U-01", "fill", "execute", "High level", "Phase", "fill")
      assert(res.isRight)
      res.toOption.get.cells.head.units.head.phases.phases.head.execute match
        case PhaseSlot.Machine(_, ts) =>
          assert(ts.exists(_.target == TransitionTarget.ToPhase("fill")))
        case _ => fail("expected Machine")

    it("rejects a ToPhase transition naming an unknown phase (validation gate) (M28.5)"):
      assert(ProjectMutations.addTransition(
        machineProj, "cell1", "U-01", "fill", "execute", "High level", "Phase", "ghost").isLeft)

    it("rejects a duplicate condition in transitions"):
      val r1 = ProjectMutations.addTransition(
        machineProj, "cell1", "U-01", "fill", "execute", "High level", "OuterState", "completing").toOption.get
      assert(ProjectMutations.addTransition(
        r1, "cell1", "U-01", "fill", "execute", "High level", "SubStatus", "default").isLeft)

    it("rejects adding to a Flat slot"):
      assert(ProjectMutations.addTransition(
        proj, "cell1", "U-01", "fill", "execute", "High level", "OuterState", "completing").isLeft)

    it("removes a transition by condition name"):
      val r1 = ProjectMutations.addTransition(
        machineProj, "cell1", "U-01", "fill", "execute", "High level", "OuterState", "completing").toOption.get
      val res = ProjectMutations.removeTransition(r1, "cell1", "U-01", "fill", "execute", "High level")
      assert(res.isRight)
      execSlot(res.toOption.get) match
        case PhaseSlot.Machine(_, trans) => assert(trans.isEmpty)
        case _                           => fail("expected Machine")

    it("rejects removing an unknown transition"):
      assert(ProjectMutations.removeTransition(
        machineProj, "cell1", "U-01", "fill", "execute", "NoSuch").isLeft)

  // ── promoteToClass (M18.3) ────────────────────────────────────────────────

  /** A minimal project with only primitive CMs — needed because promoteToClass
    * rejects composite CMs (CM_V2S / CM_M2S / etc.). */
  private val primUnit: ProcessUnit = ProcessUnit(
    id   = "U-01",
    role = "Tank",
    conditions = ConditionCatalog(
      byName = Map("High level" -> Condition.OverThreshold(lt, Threshold.Param(ParamRef("EM-01.Max level")))),
      order  = Vector("High level")
    ),
    equipmentModules = Vector(em1),
    phases           = Phases(PhaseModelKind.StateMachine, Vector(fillPhase))
  )

  private val primProj: SigmaProject =
    SigmaProject(cells = Vector(ProcessCell("cell1", "Test cell", Vector(primUnit))))

  describe("promoteToClass"):

    it("produces a class-bound unit with correct classRef"):
      val res = ProjectMutations.promoteToClass(primProj, "cell1", "U-01", "InletTank")
      assert(res.isRight)
      val u = res.toOption.get.cells.head.units.head
      assert(u.classRef == Some("InletTank"))

    it("strips inline EMs and conditions from the bound unit"):
      val res = ProjectMutations.promoteToClass(primProj, "cell1", "U-01", "InletTank")
      val u   = res.toOption.get.cells.head.units.head
      assert(u.equipmentModules.isEmpty)
      assert(u.conditions.byName.isEmpty)
      assert(u.phases.phases.isEmpty)

    it("adds one EmClass per EM with the correct shape"):
      val res = ProjectMutations.promoteToClass(primProj, "cell1", "U-01", "InletTank")
      val classes = res.toOption.get.classes
      assert(classes.emClasses.contains("InletTank_EM-01"))
      val ec = classes.emClasses("InletTank_EM-01")
      assert(ec.defaultRole == "Inlet")
      assert(ec.controlModules.map(_.cmType).toSet == Set(CmType.AI, CmType.DO))

    it("adds a UnitClass with one EmSlot per EM"):
      val res = ProjectMutations.promoteToClass(primProj, "cell1", "U-01", "InletTank")
      val uc  = res.toOption.get.classes.unitClasses("InletTank")
      assert(uc.emSlots.map(_.slotName) == Vector("EM-01"))
      assert(uc.emSlots.head.emClassName == "InletTank_EM-01")

    it("creates identity tagBindings in EmBindings"):
      val res = ProjectMutations.promoteToClass(primProj, "cell1", "U-01", "InletTank")
      val eb  = res.toOption.get.cells.head.units.head.emBindings.head
      assert(eb.slotName == "EM-01")
      assert(eb.instanceId == "EM-01")
      assert(eb.tagBindings("LT-01") == "LT-01")
      assert(eb.tagBindings("XV-01") == "XV-01")

    it("promoted unit passes Flatten.unit"):
      val p   = ProjectMutations.promoteToClass(primProj, "cell1", "U-01", "InletTank").toOption.get
      val u   = p.cells.head.units.head
      assert(Flatten.unit(u, p.classes).isRight)

    it("rejects a blank class name"):
      assert(ProjectMutations.promoteToClass(primProj, "cell1", "U-01", " ").isLeft)

    it("rejects a duplicate class name"):
      val p2 = ProjectMutations.promoteToClass(primProj, "cell1", "U-01", "InletTank").toOption.get
      assert(ProjectMutations.promoteToClass(p2, "cell1", "U-01", "InletTank").isLeft)

    it("rejects a unit that is already class-bound"):
      val p2 = ProjectMutations.promoteToClass(primProj, "cell1", "U-01", "InletTank").toOption.get
      assert(ProjectMutations.promoteToClass(p2, "cell1", "U-01", "AnotherClass").isLeft)

    it("rejects when the unit contains composite CMs"):
      assert(ProjectMutations.promoteToClass(proj, "cell1", "U-01", "BadClass").isLeft)

    it("rejects an unknown cell"):
      assert(ProjectMutations.promoteToClass(primProj, "noCell", "U-01", "Cls").isLeft)

    it("rejects an unknown unit"):
      assert(ProjectMutations.promoteToClass(primProj, "cell1", "NO-UNIT", "Cls").isLeft)

    // The M26 defect this milestone closes: nested EMs used to vanish here.
    it("carries an inner EM into the class as an innerEmSlot"):
      val p = ProjectMutations.addInnerEm(primProj, "cell1", "U-01", "EM-01", "P-01", "Pump").toOption.get
      val r = ProjectMutations.promoteToClass(p, "cell1", "U-01", "InletTank").toOption.get
      assert(r.classes.emClasses("InletTank_EM-01").innerEmSlots.map(_.slotName) == Vector("P-01"))
      assert(r.classes.emClasses.contains("InletTank_EM-01_P-01"))
      val binding = r.cells.head.units.head.emBindings.head
      assert(binding.innerBindings.map(_.instanceId) == Vector("P-01"))
      assert(Flatten.unit(r.cells.head.units.head, r.classes).toOption.get
        .equipmentModules.head.equipmentModules.map(_.id) == Vector("P-01"))

  // ── promoteEmToClass / unbindEm (M40.4, M40.5) ────────────────────────────

  describe("promoteEmToClass (M40.4)"):

    it("binds the EM to a new class and strips its inline structure"):
      val p  = ProjectMutations.promoteEmToClass(primProj, "cell1", "U-01", "EM-01", "PumpClass").toOption.get
      val em = p.cells.head.units.head.equipmentModules.head
      assert(em.classRef == Some("PumpClass"))
      assert(em.inlineData.isEmpty)
      assert(em.id == "EM-01" && em.role == "Inlet")

    it("mints a class carrying the EM's parameters, CMs and states"):
      val p  = ProjectMutations.promoteEmToClass(primProj, "cell1", "U-01", "EM-01", "PumpClass").toOption.get
      val ec = p.classes.emClasses("PumpClass")
      assert(ec.defaultRole == "Inlet")
      assert(ec.controlModules.map(_.cmType).toSet == Set(CmType.AI, CmType.DO))

    it("resolves back to exactly the module that was promoted"):
      val before = primProj.cells.head.units.head.equipmentModules.head
      val p      = ProjectMutations.promoteEmToClass(primProj, "cell1", "U-01", "EM-01", "PumpClass").toOption.get
      val after  = p.cells.head.units.head.equipmentModules.head
      assert(Flatten.em(after, p.classes) == Right(before))

    it("promotes an inner EM on its own, by slash path"):
      val p = ProjectMutations.addInnerEm(primProj, "cell1", "U-01", "EM-01", "P-01", "Pump").toOption.get
      val r = ProjectMutations.promoteEmToClass(p, "cell1", "U-01", "EM-01/P-01", "PumpClass").toOption.get
      val inner = r.cells.head.units.head.equipmentModules.head.equipmentModules.head
      assert(inner.classRef == Some("PumpClass"))

    it("refuses a class name already in the catalog rather than merging into it"):
      val p = ProjectMutations.promoteEmToClass(primProj, "cell1", "U-01", "EM-01", "PumpClass").toOption.get
      assert(ProjectMutations.promoteEmToClass(p, "cell1", "U-01", "EM-01", "PumpClass").isLeft)

    // 1.24b1 — before CmShape carried configParams, extraction dropped them and the
    // round-trip proof above rejected the promotion, so a configured EM could not be
    // made into a class at all.
    it("promotes an EM whose control module carries config params, and keeps them"):
      val cmTag = primProj.cells.head.units.head.equipmentModules.head
        .controlModules.collect { case c: PrimitiveCM if c.cmType == CmType.AI => c.tag.value }.head
      val cfg = ProjectMutations
        .setCmConfigParam(primProj, "cell1", "U-01", "EM-01", cmTag, "Config_MaxRaw", 42.0).toOption.get
      val p  = ProjectMutations.promoteEmToClass(cfg, "cell1", "U-01", "EM-01", "PumpClass").toOption.get
      val shape = p.classes.emClasses("PumpClass").controlModules.find(_.slotTag == cmTag).get
      assert(shape.configParams == Map("Config_MaxRaw" -> 42.0))

    it("resolves a configured EM back to exactly the module that was promoted"):
      val cmTag = primProj.cells.head.units.head.equipmentModules.head
        .controlModules.collect { case c: PrimitiveCM if c.cmType == CmType.AI => c.tag.value }.head
      val cfg = ProjectMutations
        .setCmConfigParam(primProj, "cell1", "U-01", "EM-01", cmTag, "Config_MaxRaw", 42.0).toOption.get
      val before = cfg.cells.head.units.head.equipmentModules.head
      val p      = ProjectMutations.promoteEmToClass(cfg, "cell1", "U-01", "EM-01", "PumpClass").toOption.get
      val after  = p.cells.head.units.head.equipmentModules.head
      assert(Flatten.em(after, p.classes) == Right(before))

    it("refuses an EM that is already class-bound"):
      val p = ProjectMutations.promoteEmToClass(primProj, "cell1", "U-01", "EM-01", "PumpClass").toOption.get
      assert(ProjectMutations.promoteEmToClass(p, "cell1", "U-01", "EM-01", "Other").isLeft)

    it("refuses a blank name and an unknown EM"):
      assert(ProjectMutations.promoteEmToClass(primProj, "cell1", "U-01", "EM-01", " ").isLeft)
      assert(ProjectMutations.promoteEmToClass(primProj, "cell1", "U-01", "GHOST", "C").isLeft)

    it("refuses an EM holding composite control modules"):
      assert(ProjectMutations.promoteEmToClass(proj, "cell1", "U-01", "EM-02", "C").isLeft)

  describe("unbindEm (M40.5)"):

    it("returns a promoted EM to exactly its pre-promotion form"):
      val before = primProj.cells.head.units.head.equipmentModules.head
      val p      = ProjectMutations.promoteEmToClass(primProj, "cell1", "U-01", "EM-01", "PumpClass").toOption.get
      val back   = ProjectMutations.unbindEm(p, "cell1", "U-01", "EM-01").toOption.get
      assert(back.cells.head.units.head.equipmentModules.head == before)

    it("leaves the class in the catalog — other instances may still use it"):
      val p    = ProjectMutations.promoteEmToClass(primProj, "cell1", "U-01", "EM-01", "PumpClass").toOption.get
      val back = ProjectMutations.unbindEm(p, "cell1", "U-01", "EM-01").toOption.get
      assert(back.classes.emClasses.contains("PumpClass"))

    it("refuses an EM that is not class-bound"):
      assert(ProjectMutations.unbindEm(primProj, "cell1", "U-01", "EM-01").isLeft)

  /** `primProj` with EM-01 promoted — the starting point for the M40.6 guard tests. */
  private def bound: SigmaProject =
    ProjectMutations.promoteEmToClass(primProj, "cell1", "U-01", "EM-01", "PumpClass").toOption.get

  /** M40.6 introduced these as *refusals*; 1.24b2 turned them into routing, because a
    * structure reachable from neither the instance nor the class is not editable at
    * all. What M40.6 established and 1.24b2 keeps is the split: structure belongs to
    * the class, identity and wiring stay on the instance. */
  describe("structural edits to a class-bound EM (M40.6, routed since 1.24b2)"):

    it("a new state lands on the class, and the instance stays free of inline data"):
      val p = ProjectMutations.addState(bound, "cell1", "U-01", "EM-01", "Running").toOption.get
      assert(p.classes.emClasses("PumpClass").states.map(_.name).contains("Running"))
      assert(p.cells.head.units.head.equipmentModules.head.inlineData.isEmpty)

    it("adding and removing control modules lands on the class"):
      val added = ProjectMutations.addCm(bound, "cell1", "U-01", "EM-01", "DO", "XV-99", "d").toOption.get
      assert(added.classes.emClasses("PumpClass").controlModules.exists(_.slotTag == "XV-99"))
      val removed = ProjectMutations.removeCm(added, "cell1", "U-01", "EM-01", "XV-99").toOption.get
      assert(!removed.classes.emClasses("PumpClass").controlModules.exists(_.slotTag == "XV-99"))

    it("an inner EM needs a class, and then adds a slot to the bound EM's class"):
      assert(ProjectMutations.addInnerEm(bound, "cell1", "U-01", "EM-01", "P-01", "Pump").isLeft)
      val withClass = ProjectMutations.addEmClass(bound, "PumpClass2", "Pump").toOption.get
      val p = ProjectMutations
        .addInnerEm(withClass, "cell1", "U-01", "EM-01", "P-01", "Pump", Some("PumpClass2")).toOption.get
      assert(p.classes.emClasses("PumpClass").innerEmSlots.map(_.slotName) == Vector("P-01"))
      val em = p.cells.head.units.head.equipmentModules.head
      assert(em.innerBindings.map(_.slotName) == Vector("P-01"))
      assert(em.equipmentModules.isEmpty)

    it("removing it drops the slot and the binding together"):
      val withClass = ProjectMutations.addEmClass(bound, "PumpClass2", "Pump").toOption.get
      val p0 = ProjectMutations
        .addInnerEm(withClass, "cell1", "U-01", "EM-01", "P-01", "Pump", Some("PumpClass2")).toOption.get
      val p  = ProjectMutations.removeInnerEm(p0, "cell1", "U-01", "EM-01", "P-01").toOption.get
      assert(p.classes.emClasses("PumpClass").innerEmSlots.isEmpty)
      assert(p.cells.head.units.head.equipmentModules.head.innerBindings.isEmpty)

    it("an inner EM's role is wiring, so it stays on the instance"):
      val withClass = ProjectMutations.addEmClass(bound, "PumpClass2", "Pump").toOption.get
      val p0 = ProjectMutations
        .addInnerEm(withClass, "cell1", "U-01", "EM-01", "P-01", "Pump", Some("PumpClass2")).toOption.get
      val p  = ProjectMutations.setInnerEmRole(p0, "cell1", "U-01", "EM-01", "P-01", "Feed pump").toOption.get
      assert(p.cells.head.units.head.equipmentModules.head
        .innerBindings.find(_.slotName == "P-01").get.instanceRole == "Feed pump")
      // …and the class is untouched: another instance may name it differently.
      assert(p.classes.emClasses("PumpClass2").defaultRole == "Pump")

    it("setEmClassDefaultRole reaches the one EM class field no instance edit can"):
      val p = ProjectMutations.setEmClassDefaultRole(bound, "PumpClass", "Dosing skid").toOption.get
      assert(p.classes.emClasses("PumpClass").defaultRole == "Dosing skid")

    it("still allows the instance-level role, which is not the class's to own"):
      assert(ProjectMutations.setEmDescription(bound, "cell1", "U-01", "EM-01", "Renamed").isRight)

  // ── class catalog CRUD (M18.5) ─────────────────────────────────────────────

  // Fixture: one class-bound unit referencing UnitClass "Tank" / EmClass "Valve"
  private def classProj: SigmaProject =
    val vc  = EmClass("Valve", Vector.empty, Vector(CmShape(CmType.DO, "cmd", "valve cmd")), Vector(State("open", Vector.empty)))
    val tc  = UnitClass(Vector(EmSlot("inlet", "Valve")), ConditionCatalog(Map.empty), Phases(PhaseModelKind.StateMachine, Vector.empty))
    val cat = ClassCatalog(unitClasses = Map("Tank" -> tc), emClasses = Map("Valve" -> vc))
    val u   = ProcessUnit("U-01", "Tank instance", ConditionCatalog(Map.empty), Vector.empty,
                          Phases(PhaseModelKind.StateMachine, Vector.empty),
                          classRef = Some("Tank"),
                          emBindings = Vector(EmBinding("inlet", "EM-01", "Inlet valve", Map("cmd" -> "XV-01"), Map.empty)))
    SigmaProject(cells = Vector(ProcessCell("c1", "Cell", Vector(u))), classes = cat)

  describe("addUnitClass (M18.5)"):

    it("adds an empty UnitClass to the catalog"):
      val p = ProjectMutations.addUnitClass(classProj, "NewClass").toOption.get
      assert(p.classes.unitClasses.contains("NewClass"))
      assert(p.classes.unitClasses("NewClass").emSlots.isEmpty)

    it("rejects a blank name"):
      assert(ProjectMutations.addUnitClass(classProj, " ").isLeft)

    it("rejects a duplicate name"):
      assert(ProjectMutations.addUnitClass(classProj, "Tank").isLeft)

  describe("removeUnitClass (M18.5)"):

    it("removes an unbound UnitClass"):
      val p0 = ProjectMutations.addUnitClass(classProj, "Spare").toOption.get
      val p1 = ProjectMutations.removeUnitClass(p0, "Spare").toOption.get
      assert(!p1.classes.unitClasses.contains("Spare"))

    it("rejects removal of an unknown class"):
      assert(ProjectMutations.removeUnitClass(classProj, "NoSuch").isLeft)

    it("rejects removal when instances are still bound"):
      assert(ProjectMutations.removeUnitClass(classProj, "Tank").isLeft)

  describe("renameUnitClass (M18.5)"):

    it("renames the class and updates classRef on all bound units"):
      val p = ProjectMutations.renameUnitClass(classProj, "Tank", "Tank2").toOption.get
      assert(!p.classes.unitClasses.contains("Tank"))
      assert(p.classes.unitClasses.contains("Tank2"))
      assert(p.cells.head.units.head.classRef == Some("Tank2"))

    it("rejects a duplicate new name"):
      val p0 = ProjectMutations.addUnitClass(classProj, "Other").toOption.get
      assert(ProjectMutations.renameUnitClass(p0, "Tank", "Other").isLeft)

    it("rejects blank new name"):
      assert(ProjectMutations.renameUnitClass(classProj, "Tank", "").isLeft)

  describe("addEmClass (M18.5)"):

    it("adds an empty EmClass to the catalog"):
      val p = ProjectMutations.addEmClass(classProj, "Pump", "pump").toOption.get
      assert(p.classes.emClasses.contains("Pump"))

    it("rejects a duplicate name"):
      assert(ProjectMutations.addEmClass(classProj, "Valve", "x").isLeft)

  describe("removeEmClass (M18.5)"):

    it("removes an unreferenced EmClass"):
      val p0 = ProjectMutations.addEmClass(classProj, "Spare", "").toOption.get
      val p1 = ProjectMutations.removeEmClass(p0, "Spare").toOption.get
      assert(!p1.classes.emClasses.contains("Spare"))

    it("rejects removal when a UnitClass slot still references it"):
      assert(ProjectMutations.removeEmClass(classProj, "Valve").isLeft)

  describe("renameEmClass (M18.5)"):

    it("renames EmClass and updates all referencing UnitClass slots"):
      val p = ProjectMutations.renameEmClass(classProj, "Valve", "Valve2").toOption.get
      assert(!p.classes.emClasses.contains("Valve"))
      assert(p.classes.emClasses.contains("Valve2"))
      val slot = p.classes.unitClasses("Tank").emSlots.head
      assert(slot.emClassName == "Valve2")

  describe("addEmSlot (M18.5)"):

    it("adds a slot to an existing UnitClass"):
      val p0 = ProjectMutations.addEmClass(classProj, "Pump", "pump").toOption.get
      val p1 = ProjectMutations.addEmSlot(p0, "Tank", "outlet", "Pump").toOption.get
      assert(p1.classes.unitClasses("Tank").emSlots.map(_.slotName).contains("outlet"))

    it("rejects unknown UnitClass"):
      assert(ProjectMutations.addEmSlot(classProj, "NoSuch", "s", "Valve").isLeft)

    it("rejects unknown EmClass"):
      assert(ProjectMutations.addEmSlot(classProj, "Tank", "s", "NoSuch").isLeft)

    it("rejects duplicate slot name"):
      assert(ProjectMutations.addEmSlot(classProj, "Tank", "inlet", "Valve").isLeft)

  describe("removeEmSlot (M18.5)"):

    it("removes an existing slot"):
      val p = ProjectMutations.removeEmSlot(classProj, "Tank", "inlet").toOption.get
      assert(p.classes.unitClasses("Tank").emSlots.isEmpty)

    it("rejects unknown slot"):
      assert(ProjectMutations.removeEmSlot(classProj, "Tank", "noSlot").isLeft)

  describe("updateEmBinding (M18.5)"):

    it("updates the tagBindings of an existing binding"):
      val p = ProjectMutations.updateEmBinding(classProj, "c1", "U-01", "inlet", Map("cmd" -> "XV-02"), Map.empty).toOption.get
      val b = p.cells.head.units.head.emBindings.head
      assert(b.tagBindings("cmd") == "XV-02")

    it("rejects unknown slot name"):
      assert(ProjectMutations.updateEmBinding(classProj, "c1", "U-01", "noSlot", Map.empty, Map.empty).isLeft)

    it("rejects on a standalone unit"):
      assert(ProjectMutations.updateEmBinding(primProj, "cell1", "U-01", "inlet", Map.empty, Map.empty).isLeft)

  describe("forkClass (M18.5)"):

    it("creates a new UnitClass and rebinds the unit"):
      val p = ProjectMutations.forkClass(classProj, "c1", "U-01", "TankB").toOption.get
      assert(p.classes.unitClasses.contains("TankB"))
      assert(p.cells.head.units.head.classRef == Some("TankB"))
      assert(p.classes.unitClasses.contains("Tank"))  // original class unchanged in catalog

    it("copies each referenced EmClass with a new name"):
      val p = ProjectMutations.forkClass(classProj, "c1", "U-01", "TankB").toOption.get
      val slots = p.classes.unitClasses("TankB").emSlots
      assert(slots.nonEmpty)
      val newEcName = slots.head.emClassName
      assert(p.classes.emClasses.contains(newEcName))
      assert(newEcName != "Valve")  // new name, not original

    it("rejects when unit is standalone"):
      assert(ProjectMutations.forkClass(primProj, "cell1", "U-01", "Fork").isLeft)

    it("rejects a duplicate new class name"):
      assert(ProjectMutations.forkClass(classProj, "c1", "U-01", "Tank").isLeft)

    it("rejects a blank new class name"):
      assert(ProjectMutations.forkClass(classProj, "c1", "U-01", "").isLeft)

  // ── the class-catalog validation gate (1.24a) ──────────────────────────────

  /** A catalog with a *nested* EM class: `Skid.innerEmSlots` points at `Valve`.
    * `promoteEmToClass` mints exactly this shape for an EM with children, so it is
    * the ordinary case rather than a contrived one. */
  private def nestedProj: SigmaProject =
    // 'Inner' is reachable *only* through Skid's inner slot, so no unit-class slot can
    // be what refuses its removal.
    val inner = EmClass("Inner", Vector.empty, Vector.empty, Vector(State("on", Vector.empty)))
    val skid  = EmClass("Skid", Vector.empty, Vector.empty, Vector.empty,
      innerEmSlots = Vector(EmSlot("v1", "Inner")))
    classProj.copy(classes = classProj.classes.copy(
      emClasses = classProj.classes.emClasses ++ Map("Inner" -> inner, "Skid" -> skid)))

  /** `classProj` grown into the fixture the gate tests need: a spare unit class and a
    * spare EM class nothing references (so removal is not refused for another reason),
    * a cell class whose slot points at `Tank`, and a phase, a condition and a device
    * status on `Tank` for the class-level mutations to act on. Valid by construction —
    * asserted below, because every test here turns on that being true. */
  private def gateBase: SigmaProject =
    val grown = classProj.copy(classes = classProj.classes.copy(
      unitClasses = classProj.classes.unitClasses + ("Ghost" -> UnitClass()),
      emClasses   = classProj.classes.emClasses + ("SpareEm" -> EmClass("spare")),
      cellClasses = Map("Line" -> CellClass(Vector(UnitSlot("mixer", "Tank"))))))
    val res = for
      p1 <- ProjectMutations.addClassPhase(grown, "Tank", "Fill")
      p2 <- ProjectMutations.addClassCondition(p1,
              ClassConditionMutationRequest("Tank", "tick", "Clock", periodMs = Some(500L)))
      p3 <- ProjectMutations.setClassDeviceStatus(p2, "Tank", "Fill", "execute", "inlet", "open")
    yield p3
    res.toOption.get

  /** `gateBase` made invalid by one fault *no mutation below repairs*: a cell naming a
    * cell class that is not in the catalog. Any edit that reaches the gate must refuse. */
  private def danglingProj: SigmaProject =
    gateBase.copy(cells = gateBase.cells.map(_.copy(classRef = Some("GhostCellClass"))))

  describe("class-catalog mutations honour the validation gate (1.24a)"):

    it("removeEmClass rejects removal when an EmClass inner slot still references it"):
      val res = ProjectMutations.removeEmClass(nestedProj, "Inner")
      assert(res.isLeft)
      assert(res.left.exists(_.contains("Skid")))

    it("renameEmClass rewrites the inner slots of every referencing EmClass"):
      val p = ProjectMutations.renameEmClass(nestedProj, "Inner", "Inner2").toOption.get
      assert(p.classes.emClasses("Skid").innerEmSlots.head.emClassName == "Inner2")
      assert(ProjectMutations.validate(p).isRight)

    it("removeUnitClass rejects removal when a CellClass unit slot still references it"):
      // 'Ghost' has no instances, so only the cell-class reference can refuse it —
      // pointing 'Line' at Ghost isolates the new guard from the existing instance one.
      assert(ProjectMutations.removeUnitClass(gateBase, "Ghost").isRight)
      val p = gateBase.copy(classes = gateBase.classes.copy(
        cellClasses = Map("Line" -> CellClass(Vector(UnitSlot("mixer", "Ghost"))))))
      val res = ProjectMutations.removeUnitClass(p, "Ghost")
      assert(res.isLeft)
      assert(res.left.exists(_.contains("Line")))

    it("renameUnitClass rewrites the unit slots of every referencing CellClass"):
      val p = ProjectMutations.renameUnitClass(gateBase, "Tank", "Tank2").toOption.get
      assert(p.classes.cellClasses("Line").unitSlots.head.unitClassName == "Tank2")
      assert(ProjectMutations.validate(p).isRight)

    // The gate itself, proved the same way for every catalog mutation: each edit runs
    // twice — against a valid project, where it must succeed, and against one already
    // failing validation for an unrelated reason, where it must refuse. A mutation that
    // skips the gate returns Right on the second and hands back a project the rest of
    // the layer guarantees it never produces.
    val gated: Vector[(String, SigmaProject => Either[String, SigmaProject])] = Vector(
      "addUnitClass"           -> (ProjectMutations.addUnitClass(_, "Fresh")),
      "removeUnitClass"        -> (ProjectMutations.removeUnitClass(_, "Ghost")),
      "renameUnitClass"        -> (ProjectMutations.renameUnitClass(_, "Ghost", "Ghost2")),
      "addEmClass"             -> (ProjectMutations.addEmClass(_, "Fresh", "role")),
      "removeEmClass"          -> (ProjectMutations.removeEmClass(_, "SpareEm")),
      "renameEmClass"          -> (ProjectMutations.renameEmClass(_, "Valve", "Valve2")),
      "addEmSlot"              -> (ProjectMutations.addEmSlot(_, "Tank", "outlet", "SpareEm")),
      "removeEmSlot"           -> (ProjectMutations.removeEmSlot(_, "Tank", "inlet")),
      "updateEmBinding"        -> (ProjectMutations.updateEmBinding(_, "c1", "U-01", "inlet", Map.empty, Map.empty)),
      "forkClass"              -> (ProjectMutations.forkClass(_, "c1", "U-01", "TankB")),
      "addCellClass"           -> (ProjectMutations.addCellClass(_, "Fresh")),
      "removeCellClass"        -> (ProjectMutations.removeCellClass(_, "Line")),
      "renameCellClass"        -> (ProjectMutations.renameCellClass(_, "Line", "Line2")),
      "addUnitSlot"            -> (ProjectMutations.addUnitSlot(_, "Line", "second", "Tank")),
      "removeUnitSlot"         -> (ProjectMutations.removeUnitSlot(_, "Line", "mixer")),
      "addClassPhase"          -> (ProjectMutations.addClassPhase(_, "Tank", "Drain")),
      "removeClassPhase"       -> (ProjectMutations.removeClassPhase(_, "Tank", "Fill")),
      "addClassCondition"      -> (ProjectMutations.addClassCondition(_,
        ClassConditionMutationRequest("Tank", "tock", "Clock", periodMs = Some(250L)))),
      "removeClassCondition"   -> (ProjectMutations.removeClassCondition(_, "Tank", "tick")),
      "setClassDeviceStatus"   -> (ProjectMutations.setClassDeviceStatus(_, "Tank", "Fill", "starting", "inlet", "open")),
      "removeClassDeviceStatus" -> (ProjectMutations.removeClassDeviceStatus(_, "Tank", "Fill", "execute", "inlet"))
    )

    it("the gate fixture is itself valid"):
      assert(ProjectMutations.validate(gateBase).isRight)
      assert(ProjectMutations.validate(danglingProj).isLeft)

    gated.foreach { (name, f) =>
      it(s"$name applies on a valid project and refuses on an invalid one"):
        assert(f(gateBase).isRight, s"$name failed on a valid project: ${f(gateBase).left.getOrElse("")}")
        assert(f(danglingProj).isLeft, s"$name skipped the validation gate")
    }

  // ── instantiate from class (M27.4) ─────────────────────────────────────────

  describe("instantiateUnitClass (M27.4)"):

    it("creates a new class-bound unit with a skeleton EmBinding per slot"):
      val p = ProjectMutations.instantiateUnitClass(classProj, "c1", "U-02", "Tank").toOption.get
      val u = p.cells.head.units.find(_.id == "U-02").get
      assert(u.classRef == Some("Tank"))
      assert(u.emBindings.map(_.slotName) == Vector("inlet"))
      assert(u.emBindings.head.tagBindings.isEmpty)
      assert(u.emBindings.head.paramOverrides.isEmpty)
      assert(u.emBindings.head.instanceId == "inlet")

    it("rejects a blank unit id"):
      assert(ProjectMutations.instantiateUnitClass(classProj, "c1", " ", "Tank").isLeft)

    it("rejects a duplicate unit id"):
      assert(ProjectMutations.instantiateUnitClass(classProj, "c1", "U-01", "Tank").isLeft)

    it("rejects an unknown unit class"):
      assert(ProjectMutations.instantiateUnitClass(classProj, "c1", "U-02", "NoSuchClass").isLeft)

    it("rejects an unknown cell"):
      assert(ProjectMutations.instantiateUnitClass(classProj, "noCell", "U-02", "Tank").isLeft)

  describe("assignUnitToClass (M27.4)"):

    def emptyUnitProj: SigmaProject =
      val emptyUnit = ProcessUnit("U-empty", "", ConditionCatalog(Map.empty), Vector.empty,
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      classProj.copy(cells = classProj.cells.map(c => c.copy(units = c.units :+ emptyUnit)))

    it("binds an empty unit to the class with a skeleton EmBinding"):
      val p = ProjectMutations.assignUnitToClass(emptyUnitProj, "c1", "U-empty", "Tank").toOption.get
      val u = p.cells.head.units.find(_.id == "U-empty").get
      assert(u.classRef == Some("Tank"))
      assert(u.emBindings.map(_.slotName) == Vector("inlet"))

    it("rejects a unit that already has equipment modules"):
      val nonEmptyUnit = primUnit.copy(id = "U-full")
      val proj2 = classProj.copy(cells = classProj.cells.map(c => c.copy(units = c.units :+ nonEmptyUnit)))
      assert(ProjectMutations.assignUnitToClass(proj2, "c1", "U-full", "Tank").isLeft)

    it("rejects a unit that is already class-bound"):
      assert(ProjectMutations.assignUnitToClass(classProj, "c1", "U-01", "Tank").isLeft)

    it("rejects an unknown unit class"):
      assert(ProjectMutations.assignUnitToClass(emptyUnitProj, "c1", "U-empty", "NoSuchClass").isLeft)

    it("rejects an unknown unit"):
      assert(ProjectMutations.assignUnitToClass(classProj, "c1", "NO-UNIT", "Tank").isLeft)

  describe("instantiateCellClass (M27.4)"):

    def cellClassProj: SigmaProject =
      val cc = CellClass(unitSlots = Vector(UnitSlot("mixer", "Tank")))
      classProj.copy(classes = classProj.classes.copy(cellClasses = Map("StandardLine" -> cc)))

    it("creates a new cell with one class-bound unit per slot"):
      val p = ProjectMutations.instantiateCellClass(cellClassProj, "StandardLine", "Line-1").toOption.get
      val cell = p.cells.find(_.name == "Line-1").get
      assert(cell.classRef == Some("StandardLine"))
      assert(cell.units.map(_.id) == Vector("mixer"))
      assert(cell.units.head.classRef == Some("Tank"))
      assert(cell.units.head.emBindings.map(_.slotName) == Vector("inlet"))

    it("rejects a blank cell name"):
      assert(ProjectMutations.instantiateCellClass(cellClassProj, "StandardLine", " ").isLeft)

    it("rejects a duplicate cell name"):
      assert(ProjectMutations.instantiateCellClass(cellClassProj, "StandardLine", "c1").isLeft)

    it("rejects an unknown cell class"):
      assert(ProjectMutations.instantiateCellClass(cellClassProj, "NoSuchCellClass", "Line-1").isLeft)

    it("rejects a cell class whose unit-slot references an unknown unit class"):
      val bad = classProj.copy(classes = classProj.classes.copy(
        cellClasses = Map("Bad" -> CellClass(unitSlots = Vector(UnitSlot("x", "Ghost"))))
      ))
      assert(ProjectMutations.instantiateCellClass(bad, "Bad", "Line-1").isLeft)

  describe("instantiateEmClass (M27.4)"):

    def emClassProj: SigmaProject =
      val vc = EmClass("Valve", Vector.empty, Vector(CmShape(CmType.DO, "cmd", "valve cmd")), Vector(State("open", Vector.empty)))
      val standaloneUnit = ProcessUnit("U-01", "Tank", ConditionCatalog(Map.empty), Vector.empty,
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      SigmaProject(cells = Vector(ProcessCell("c1", "Cell", Vector(standaloneUnit))),
        classes = ClassCatalog(emClasses = Map("Valve" -> vc)))

    it("stamps a concrete EM with the class's shape into a standalone unit"):
      val p  = ProjectMutations.instantiateEmClass(emClassProj, "c1", "U-01", "EM-01", "Valve").toOption.get
      val em = p.cells.head.units.head.equipmentModules.head
      assert(em.id == "EM-01")
      assert(em.role == "Valve")
      assert(em.states.map(_.name) == Vector("open"))
      assert(em.controlModules.size == 1)

    it("uses the CmShape's slotTag as a placeholder physical tag"):
      val p  = ProjectMutations.instantiateEmClass(emClassProj, "c1", "U-01", "EM-01", "Valve").toOption.get
      val cm = p.cells.head.units.head.equipmentModules.head.controlModules.head.asInstanceOf[PrimitiveCM]
      assert(cm.tag.value == "cmd")

    it("does not create a live link — later EmClass edits do not propagate"):
      val p = ProjectMutations.instantiateEmClass(emClassProj, "c1", "U-01", "EM-01", "Valve").toOption.get
      assert(p.cells.head.units.head.classRef.isEmpty)

    it("rejects a blank EM id"):
      assert(ProjectMutations.instantiateEmClass(emClassProj, "c1", "U-01", " ", "Valve").isLeft)

    it("rejects a duplicate EM id"):
      val p = ProjectMutations.instantiateEmClass(emClassProj, "c1", "U-01", "EM-01", "Valve").toOption.get
      assert(ProjectMutations.instantiateEmClass(p, "c1", "U-01", "EM-01", "Valve").isLeft)

    it("rejects an unknown EM class"):
      assert(ProjectMutations.instantiateEmClass(emClassProj, "c1", "U-01", "EM-01", "NoSuch").isLeft)

    it("rejects a class-bound unit"):
      assert(ProjectMutations.instantiateEmClass(classProj, "c1", "U-01", "EM-01", "Valve").isLeft)

  describe("CellClass catalog CRUD (M27.4)"):

    it("addCellClass adds an empty CellClass"):
      val p = ProjectMutations.addCellClass(classProj, "NewCellClass").toOption.get
      assert(p.classes.cellClasses("NewCellClass").unitSlots.isEmpty)

    it("addCellClass rejects a blank or duplicate name"):
      assert(ProjectMutations.addCellClass(classProj, " ").isLeft)
      val p = ProjectMutations.addCellClass(classProj, "Dup").toOption.get
      assert(ProjectMutations.addCellClass(p, "Dup").isLeft)

    it("addUnitSlot appends a slot referencing a known UnitClass"):
      val p0 = ProjectMutations.addCellClass(classProj, "Line").toOption.get
      val p1 = ProjectMutations.addUnitSlot(p0, "Line", "mixer", "Tank").toOption.get
      assert(p1.classes.cellClasses("Line").unitSlots == Vector(UnitSlot("mixer", "Tank")))

    it("addUnitSlot rejects an unknown unit class"):
      val p0 = ProjectMutations.addCellClass(classProj, "Line").toOption.get
      assert(ProjectMutations.addUnitSlot(p0, "Line", "mixer", "Ghost").isLeft)

    it("addUnitSlot rejects a duplicate slot name"):
      val p0 = ProjectMutations.addCellClass(classProj, "Line").toOption.get
      val p1 = ProjectMutations.addUnitSlot(p0, "Line", "mixer", "Tank").toOption.get
      assert(ProjectMutations.addUnitSlot(p1, "Line", "mixer", "Tank").isLeft)

    it("removeUnitSlot removes an existing slot"):
      val p0 = ProjectMutations.addCellClass(classProj, "Line").toOption.get
      val p1 = ProjectMutations.addUnitSlot(p0, "Line", "mixer", "Tank").toOption.get
      val p2 = ProjectMutations.removeUnitSlot(p1, "Line", "mixer").toOption.get
      assert(p2.classes.cellClasses("Line").unitSlots.isEmpty)

    it("removeUnitSlot rejects an unknown slot"):
      val p0 = ProjectMutations.addCellClass(classProj, "Line").toOption.get
      assert(ProjectMutations.removeUnitSlot(p0, "Line", "noSuchSlot").isLeft)

    it("removeCellClass rejects while a cell is still bound to it"):
      val cc  = CellClass(unitSlots = Vector(UnitSlot("mixer", "Tank")))
      val p0  = classProj.copy(classes = classProj.classes.copy(cellClasses = Map("Line" -> cc)))
      val p1  = ProjectMutations.instantiateCellClass(p0, "Line", "Line-1").toOption.get
      assert(ProjectMutations.removeCellClass(p1, "Line").isLeft)

    it("renameCellClass updates both the catalog key and bound cells' classRef"):
      val cc  = CellClass(unitSlots = Vector(UnitSlot("mixer", "Tank")))
      val p0  = classProj.copy(classes = classProj.classes.copy(cellClasses = Map("Line" -> cc)))
      val p1  = ProjectMutations.instantiateCellClass(p0, "Line", "Line-1").toOption.get
      val p2  = ProjectMutations.renameCellClass(p1, "Line", "Line2").toOption.get
      assert(!p2.classes.cellClasses.contains("Line"))
      assert(p2.classes.cellClasses.contains("Line2"))
      assert(p2.cells.find(_.name == "Line-1").get.classRef == Some("Line2"))

  /** M18.5 made these refusals; 1.24b4a is converting them to routing, one surface at
    * a time. What stays true throughout is that the edit must not land on the instance. */
  describe("class-bound unit guards (M18.5, routed since 1.24b4a)"):

    it("addEm on a class-bound unit adds a slot, and needs an EM class to do it"):
      assert(ProjectMutations.addEm(classProj, "c1", "U-01", "EM-X", "role").isLeft)
      val p = ProjectMutations.addEm(classProj, "c1", "U-01", "EM-X", "role", Some("Valve")).toOption.get
      assert(p.classes.unitClasses("Tank").emSlots.map(_.slotName).contains("EM-X"))
      assert(p.cells.head.units.head.equipmentModules.isEmpty)

    it("addPhase lands on the class, not on the instance"):
      val p = ProjectMutations.addPhase(classProj, "c1", "U-01", "fill").toOption.get
      assert(p.classes.unitClasses("Tank").phases.phases.map(_.name) == Vector("fill"))
      assert(p.cells.head.units.head.phases.phases.isEmpty)

    it("addCondition lands on the class too"):
      val p = ProjectMutations.addCondition(classProj,
        ConditionMutationRequest("c1", "U-01", "cond1", "Clock", periodMs = Some(1000L))).toOption.get
      assert(p.classes.unitClasses("Tank").conditions.byName.contains("cond1"))
      assert(p.cells.head.units.head.conditions.byName.isEmpty)

  // ── class-level mutations (M22.9) ──────────────────────────────────────────

  describe("addClassPhase (M22.9)"):

    it("adds a phase with all Flat slots to the UnitClass"):
      val p = ProjectMutations.addClassPhase(classProj, "Tank", "fill").toOption.get
      val uc = p.classes.unitClasses("Tank")
      assert(uc.phases.phases.exists(_.name == "fill"))

    it("rejects a blank phase name"):
      assert(ProjectMutations.addClassPhase(classProj, "Tank", "").isLeft)

    it("rejects a duplicate phase name"):
      val p = ProjectMutations.addClassPhase(classProj, "Tank", "fill").toOption.get
      assert(ProjectMutations.addClassPhase(p, "Tank", "fill").isLeft)

    it("rejects an unknown class"):
      assert(ProjectMutations.addClassPhase(classProj, "NoSuch", "fill").isLeft)

  describe("removeClassPhase (M22.9)"):

    it("removes the phase from the UnitClass"):
      val p0 = ProjectMutations.addClassPhase(classProj, "Tank", "fill").toOption.get
      val p1 = ProjectMutations.removeClassPhase(p0, "Tank", "fill").toOption.get
      assert(!p1.classes.unitClasses("Tank").phases.phases.exists(_.name == "fill"))

    it("rejects an unknown phase"):
      assert(ProjectMutations.removeClassPhase(classProj, "Tank", "noPhase").isLeft)

  describe("addClassCondition (M22.9)"):

    it("adds a Clock condition to the UnitClass catalog"):
      val req = ClassConditionMutationRequest("Tank", "running", "Clock", periodMs = Some(500L))
      val p   = ProjectMutations.addClassCondition(classProj, req).toOption.get
      assert(p.classes.unitClasses("Tank").conditions.byName.contains("running"))

    it("rejects a blank name"):
      assert(ProjectMutations.addClassCondition(classProj,
        ClassConditionMutationRequest("Tank", "", "Clock", periodMs = Some(1000L))).isLeft)

    it("rejects a duplicate condition name"):
      val req = ClassConditionMutationRequest("Tank", "c1", "Clock", periodMs = Some(1000L))
      val p   = ProjectMutations.addClassCondition(classProj, req).toOption.get
      assert(ProjectMutations.addClassCondition(p,
        ClassConditionMutationRequest("Tank", "c1", "Clock", periodMs = Some(2000L))).isLeft)

    it("rejects an unknown class"):
      assert(ProjectMutations.addClassCondition(classProj,
        ClassConditionMutationRequest("NoSuch", "c1", "Clock", periodMs = Some(1000L))).isLeft)

  describe("removeClassCondition (M22.9)"):

    it("removes the condition from the UnitClass catalog"):
      val req = ClassConditionMutationRequest("Tank", "c1", "Clock", periodMs = Some(1000L))
      val p0  = ProjectMutations.addClassCondition(classProj, req).toOption.get
      val p1  = ProjectMutations.removeClassCondition(p0, "Tank", "c1").toOption.get
      assert(!p1.classes.unitClasses("Tank").conditions.byName.contains("c1"))

    it("rejects an unknown condition"):
      assert(ProjectMutations.removeClassCondition(classProj, "Tank", "noSuch").isLeft)

  describe("setClassDeviceStatus (M22.9)"):

    it("sets a Flat slot assignment in a class phase"):
      val p0 = ProjectMutations.addClassPhase(classProj, "Tank", "fill").toOption.get
      val p1 = ProjectMutations.setClassDeviceStatus(p0, "Tank", "fill", "execute", "inlet", "open").toOption.get
      val slot = p1.classes.unitClasses("Tank").phases.phases.find(_.name == "fill").get.execute
      slot match
        case PhaseSlot.Flat(assignments) => assert(assignments.exists(ds => ds.device.id == "inlet" && ds.status.name == "open"))
        case _                           => fail("expected Flat slot")

    it("rejects an unknown phase"):
      assert(ProjectMutations.setClassDeviceStatus(classProj, "Tank", "noPhase", "execute", "inlet", "open").isLeft)

    it("rejects an unknown outer state"):
      val p = ProjectMutations.addClassPhase(classProj, "Tank", "fill").toOption.get
      assert(ProjectMutations.setClassDeviceStatus(p, "Tank", "fill", "badState", "inlet", "open").isLeft)

  describe("removeClassDeviceStatus (M22.9)"):

    it("removes a slot assignment from a class phase"):
      val p0 = ProjectMutations.addClassPhase(classProj, "Tank", "fill").toOption.get
      val p1 = ProjectMutations.setClassDeviceStatus(p0, "Tank", "fill", "execute", "inlet", "open").toOption.get
      val p2 = ProjectMutations.removeClassDeviceStatus(p1, "Tank", "fill", "execute", "inlet").toOption.get
      val slot = p2.classes.unitClasses("Tank").phases.phases.find(_.name == "fill").get.execute
      slot match
        case PhaseSlot.Flat(assignments) => assert(!assignments.exists(_.device.id == "inlet"))
        case _                           => fail("expected Flat slot")

    it("rejects removing a slot with no assignment"):
      val p = ProjectMutations.addClassPhase(classProj, "Tank", "fill").toOption.get
      assert(ProjectMutations.removeClassDeviceStatus(p, "Tank", "fill", "execute", "inlet").isLeft)

  // ── phase timer CRUD (M24.5) ───────────────────────────────────────────────

  private def fillTimers(p: SigmaProject) = firstUnit(p).phases.phases.head.timers

  describe("addPhaseTimer (M24.5)"):

    it("adds a PhaseDuration timer to the phase"):
      val res = ProjectMutations.addPhaseTimer(proj, "cell1", "U-01", "fill", "t_fill", "PhaseDuration", None)
      assert(res.isRight)
      val timers = fillTimers(res.toOption.get)
      assert(timers.length == 1)
      assert(timers.head.name == "t_fill")
      assert(timers.head.kind == TimerKind.PhaseDuration)

    it("adds a StateDuration timer with a stateKey"):
      val res = ProjectMutations.addPhaseTimer(proj, "cell1", "U-01", "fill", "t_exec", "StateDuration", Some("execute"))
      assert(res.isRight)
      val timers = fillTimers(res.toOption.get)
      assert(timers.head.kind == TimerKind.StateDuration("execute"))

    it("adds a SubstateDuration timer"):
      val res = ProjectMutations.addPhaseTimer(proj, "cell1", "U-01", "fill", "t_sub", "SubstateDuration", None)
      assert(res.isRight)
      assert(fillTimers(res.toOption.get).head.kind == TimerKind.SubstateDuration)

    it("rejects a blank timer name"):
      assert(ProjectMutations.addPhaseTimer(proj, "cell1", "U-01", "fill", "  ", "PhaseDuration", None).isLeft)

    it("rejects a duplicate timer name"):
      val p = ProjectMutations.addPhaseTimer(proj, "cell1", "U-01", "fill", "t_fill", "PhaseDuration", None).toOption.get
      assert(ProjectMutations.addPhaseTimer(p, "cell1", "U-01", "fill", "t_fill", "PhaseDuration", None).isLeft)

    it("rejects StateDuration with a missing stateKey"):
      assert(ProjectMutations.addPhaseTimer(proj, "cell1", "U-01", "fill", "t", "StateDuration", None).isLeft)

    it("rejects an unknown timer kind"):
      assert(ProjectMutations.addPhaseTimer(proj, "cell1", "U-01", "fill", "t", "BadKind", None).isLeft)

    it("rejects an unknown phase"):
      assert(ProjectMutations.addPhaseTimer(proj, "cell1", "U-01", "NoPhase", "t", "PhaseDuration", None).isLeft)

  describe("removePhaseTimer (M24.5)"):

    def projWithTimer: SigmaProject =
      ProjectMutations.addPhaseTimer(proj, "cell1", "U-01", "fill", "t_fill", "PhaseDuration", None).toOption.get

    it("removes an existing timer"):
      val res = ProjectMutations.removePhaseTimer(projWithTimer, "cell1", "U-01", "fill", "t_fill")
      assert(res.isRight)
      assert(fillTimers(res.toOption.get).isEmpty)

    it("rejects an unknown timer name"):
      assert(ProjectMutations.removePhaseTimer(projWithTimer, "cell1", "U-01", "fill", "NoSuch").isLeft)

    it("rejects an unknown phase"):
      assert(ProjectMutations.removePhaseTimer(projWithTimer, "cell1", "U-01", "NoPhase", "t_fill").isLeft)

  describe("renamePhaseTimer (M24.5)"):

    def projWithTimer2: SigmaProject =
      ProjectMutations.addPhaseTimer(proj, "cell1", "U-01", "fill", "t_fill", "PhaseDuration", None).toOption.get

    it("renames an existing timer"):
      val res = ProjectMutations.renamePhaseTimer(projWithTimer2, "cell1", "U-01", "fill", "t_fill", "t_phase")
      assert(res.isRight)
      val timers = fillTimers(res.toOption.get)
      assert(timers.map(_.name) == Vector("t_phase"))

    it("is a no-op when old and new names are equal"):
      val res = ProjectMutations.renamePhaseTimer(projWithTimer2, "cell1", "U-01", "fill", "t_fill", "t_fill")
      assert(res.isRight)

    it("rejects a blank new name"):
      assert(ProjectMutations.renamePhaseTimer(projWithTimer2, "cell1", "U-01", "fill", "t_fill", "  ").isLeft)

    it("rejects renaming to an existing timer name"):
      val p = ProjectMutations.addPhaseTimer(projWithTimer2, "cell1", "U-01", "fill", "t_other", "PhaseDuration", None).toOption.get
      assert(ProjectMutations.renamePhaseTimer(p, "cell1", "U-01", "fill", "t_fill", "t_other").isLeft)

    it("rejects an unknown timer name"):
      assert(ProjectMutations.renamePhaseTimer(projWithTimer2, "cell1", "U-01", "fill", "NoSuch", "t_new").isLeft)

    it("rejects an unknown phase"):
      assert(ProjectMutations.renamePhaseTimer(projWithTimer2, "cell1", "U-01", "NoPhase", "t_fill", "t_new").isLeft)

  // ── TimerOver condition (M24.5) ───────────────────────────────────────────

  describe("addCondition TimerOver (M24.5)"):

    def projWithTimer3: SigmaProject =
      ProjectMutations.addPhaseTimer(proj, "cell1", "U-01", "fill", "t_fill", "PhaseDuration", None).toOption.get

    it("adds a TimerOver condition with a literal threshold"):
      val req = ConditionMutationRequest("cell1", "U-01", "fillDone", "TimerOver",
        timerRef = Some("t_fill"), thresholdLiteral = Some(120.0))
      val res = ProjectMutations.addCondition(projWithTimer3, req)
      assert(res.isRight)
      val cond = catalog(res.toOption.get).byName("fillDone")
      assert(cond == Condition.TimerOver("t_fill", Threshold.Literal(120.0)))

    it("rejects TimerOver with no timerRef"):
      val req = ConditionMutationRequest("cell1", "U-01", "fillDone", "TimerOver",
        thresholdLiteral = Some(60.0))
      assert(ProjectMutations.addCondition(projWithTimer3, req).isLeft)

    it("rejects TimerOver with an unknown timer ref (validation gate)"):
      val req = ConditionMutationRequest("cell1", "U-01", "fillDone", "TimerOver",
        timerRef = Some("no_such_timer"), thresholdLiteral = Some(60.0))
      assert(ProjectMutations.addCondition(projWithTimer3, req).isLeft)

  // ── setCmConfigParam (M25.6) ───────────────────────────────────────────────

  describe("setCmConfigParam (M25.6)"):

    it("sets a known config param on a primitive CM"):
      val res = ProjectMutations.setCmConfigParam(proj, "cell1", "U-01", "EM-01", "LT-01", "Config_H", 80.0)
      assert(res.isRight)
      val cm = firstUnit(res.toOption.get).equipmentModules.head.controlModules
        .collectFirst { case c: PrimitiveCM if c.tag.value == "LT-01" => c }.get
      assert(cm.configParams("Config_H") == 80.0)

    it("updates an already-set config param"):
      val p1 = ProjectMutations.setCmConfigParam(proj, "cell1", "U-01", "EM-01", "LT-01", "Config_H", 80.0).toOption.get
      val res = ProjectMutations.setCmConfigParam(p1, "cell1", "U-01", "EM-01", "LT-01", "Config_H", 85.0)
      assert(res.isRight)
      val cm = firstUnit(res.toOption.get).equipmentModules.head.controlModules
        .collectFirst { case c: PrimitiveCM if c.tag.value == "LT-01" => c }.get
      assert(cm.configParams("Config_H") == 85.0)

    it("rejects an unknown config field name (validation gate)"):
      val res = ProjectMutations.setCmConfigParam(proj, "cell1", "U-01", "EM-01", "LT-01", "Config_NoSuch", 1.0)
      assert(res.isLeft)

    it("rejects an unknown CM tag"):
      val res = ProjectMutations.setCmConfigParam(proj, "cell1", "U-01", "EM-01", "NO-TAG", "Config_H", 80.0)
      assert(res.isLeft)

    it("rejects an unknown EM"):
      val res = ProjectMutations.setCmConfigParam(proj, "cell1", "U-01", "EM-99", "LT-01", "Config_H", 80.0)
      assert(res.isLeft)

  // ── removeCmConfigParam (M25.6) ────────────────────────────────────────────

  describe("removeCmConfigParam (M25.6)"):

    def projWithParam: SigmaProject =
      ProjectMutations.setCmConfigParam(proj, "cell1", "U-01", "EM-01", "LT-01", "Config_H", 80.0).toOption.get

    it("removes a previously set config param"):
      val res = ProjectMutations.removeCmConfigParam(projWithParam, "cell1", "U-01", "EM-01", "LT-01", "Config_H")
      assert(res.isRight)
      val cm = firstUnit(res.toOption.get).equipmentModules.head.controlModules
        .collectFirst { case c: PrimitiveCM if c.tag.value == "LT-01" => c }.get
      assert(!cm.configParams.contains("Config_H"))

    it("is a no-op when the param is not set (does not fail)"):
      val res = ProjectMutations.removeCmConfigParam(proj, "cell1", "U-01", "EM-01", "LT-01", "Config_H")
      assert(res.isRight)

    it("rejects an unknown CM tag"):
      val res = ProjectMutations.removeCmConfigParam(proj, "cell1", "U-01", "EM-01", "NO-TAG", "Config_H")
      assert(res.isLeft)

  // ── EM-level edit-through (1.24b2) ─────────────────────────────────────────

  /** `primProj` with EM-01 promoted: the EM keeps only its wiring, its structure
    * lives in the EM class `Valve`. The state the user's use case starts from. */
  private def boundEmProj: SigmaProject =
    ProjectMutations.promoteEmToClass(primProj, "cell1", "U-01", "EM-01", "Valve").toOption.get

  /** The same class with a *second* bound instance, in its own unit, whose slot tags
    * map to different physical tags — so a class edit can be seen arriving at an
    * instance the edit did not name. */
  private def twoInstanceProj: SigmaProject =
    val p    = boundEmProj
    val bound = p.cells.head.units.head.equipmentModules.head
    val other = bound.copy(id = "EM-09", role = "Outlet",
      tagBindings = bound.tagBindings.map { case (slot, _) => slot -> s"$slot-B" })
    val u2 = ProcessUnit("U-02", "Tank B", ConditionCatalog(Map.empty), Vector(other),
      Phases(PhaseModelKind.StateMachine, Vector.empty))
    p.copy(cells = p.cells.map(c => c.copy(units = c.units :+ u2)))

  /** What the screen shows for EM `emId`: the module as [[Flatten]] resolves it. */
  private def resolved(p: SigmaProject, unitId: String, emId: String): EquipmentModule =
    val u = p.cells.head.units.find(_.id == unitId).get
    Flatten.unit(u, p.classes).toOption.get.equipmentModules.find(_.id == emId).get

  describe("EM-level edit-through (1.24b2)"):

    it("the fixture is a bound EM whose structure is entirely in the class"):
      val em = boundEmProj.cells.head.units.head.equipmentModules.head
      assert(em.classRef == Some("Valve"))
      assert(em.inlineData.isEmpty)
      assert(boundEmProj.classes.emClasses("Valve").states.map(_.name) == Vector("open", "closed"))

    it("addState on a bound EM adds the state to its class, not to the instance"):
      val p = ProjectMutations.addState(boundEmProj, "cell1", "U-01", "EM-01", "purging").toOption.get
      assert(p.classes.emClasses("Valve").states.map(_.name).contains("purging"))
      assert(p.cells.head.units.head.equipmentModules.head.inlineData.isEmpty)
      assert(resolved(p, "U-01", "EM-01").states.map(_.name).contains("purging"))

    it("removeState and renameState route to the class too"):
      val p1 = ProjectMutations.renameState(boundEmProj, "cell1", "U-01", "EM-01", "open", "opened").toOption.get
      assert(p1.classes.emClasses("Valve").states.map(_.name) == Vector("opened", "closed"))
      val p2 = ProjectMutations.removeState(p1, "cell1", "U-01", "EM-01", "closed").toOption.get
      assert(p2.classes.emClasses("Valve").states.map(_.name) == Vector("opened"))

    it("setCmDescription rewrites the class's CmShape, addressed by physical tag"):
      val tag = resolved(boundEmProj, "U-01", "EM-01").controlModules
        .collect { case c: PrimitiveCM if c.cmType == CmType.DO => c.tag.value }.head
      val p = ProjectMutations.setCmDescription(boundEmProj, "cell1", "U-01", "EM-01", tag, "Feed valve").toOption.get
      assert(p.classes.emClasses("Valve").controlModules.exists(_.description == "Feed valve"))
      assert(resolved(p, "U-01", "EM-01").controlModules.exists(_.description == "Feed valve"))

    it("setCmConfigParam writes onto the class's CmShape"):
      val tag = resolved(boundEmProj, "U-01", "EM-01").controlModules
        .collect { case c: PrimitiveCM if c.cmType == CmType.AI => c.tag.value }.head
      val p = ProjectMutations
        .setCmConfigParam(boundEmProj, "cell1", "U-01", "EM-01", tag, "Config_MaxRaw", 42.0).toOption.get
      val shape = p.classes.emClasses("Valve").controlModules.find(_.cmType == CmType.AI).get
      assert(shape.configParams == Map("Config_MaxRaw" -> 42.0))

    it("an edit through one instance reaches the other, with its own tags"):
      val tag = resolved(twoInstanceProj, "U-01", "EM-01").controlModules
        .collect { case c: PrimitiveCM if c.cmType == CmType.DO => c.tag.value }.head
      val p = ProjectMutations
        .setCmDescription(twoInstanceProj, "cell1", "U-01", "EM-01", tag, "Feed valve").toOption.get
      val other = resolved(p, "U-02", "EM-09")
      assert(other.controlModules.exists(_.description == "Feed valve"))
      // …and the sibling still carries its own physical tags, not the edited one's.
      assert(!other.controlModules.exists { case c: PrimitiveCM => c.tag.value == tag; case _ => false })

    it("removeCm drops the shape and the now-orphan tag binding"):
      val tag = resolved(boundEmProj, "U-01", "EM-01").controlModules
        .collect { case c: PrimitiveCM if c.cmType == CmType.DO => c.tag.value }.head
      // the DO is referenced by both states' commands, so drop them first
      val p0 = ProjectMutations.removeState(boundEmProj, "cell1", "U-01", "EM-01", "open")
        .flatMap(ProjectMutations.removeState(_, "cell1", "U-01", "EM-01", "closed")).toOption.get
      val p  = ProjectMutations.removeCm(p0, "cell1", "U-01", "EM-01", tag).toOption.get
      assert(p.classes.emClasses("Valve").controlModules.forall(_.cmType != CmType.DO))
      assert(!p.cells.head.units.head.equipmentModules.head.tagBindings.values.exists(_ == tag))

    it("addCm adds a slot to the class and binds it on the edited instance only"):
      val p = ProjectMutations.addCm(twoInstanceProj, "cell1", "U-01", "EM-01", "DO", "XV-99", "Vent").toOption.get
      val ec = p.classes.emClasses("Valve")
      assert(ec.controlModules.exists(_.slotTag == "XV-99"))
      val edited = p.cells.head.units.find(_.id == "U-01").get.equipmentModules.head
      assert(edited.tagBindings.get("XV-99") == Some("XV-99"))
      // The sibling is deliberately left unbound: a physical tag has no safe default,
      // and seeding one would give two units the same PLC address.
      val sibling = p.cells.head.units.find(_.id == "U-02").get.equipmentModules.head
      assert(!sibling.tagBindings.contains("XV-99"))
      assert(Flatten.em(sibling, p.classes).isLeft)

    it("an inner-EM edit addresses the class's slots, so an unknown one is refused"):
      // Since 1.24b5 this routes to `removeInnerEmSlot` rather than being refused
      // outright; 'nothing' is simply not a slot of the class.
      val res = ProjectMutations.removeInnerEm(boundEmProj, "cell1", "U-01", "EM-01", "nothing")
      assert(res.isLeft)
      assert(res.swap.toOption.get.contains("Valve"))

  // ── parameters and sibling repair on removal (1.24b3) ──────────────────────

  describe("parameter mutations on a class-bound EM (1.24b3)"):

    it("the fixture's class owns the parameter, and the instance may override it"):
      assert(boundEmProj.classes.emClasses("Valve").parameters.map(_.name) == Vector("Max level"))

    it("addParameter lands on the class, not on the instance"):
      val p = ProjectMutations.addParameter(boundEmProj, "cell1", "U-01", "EM-01", "Dwell", "s", 0.0, 60.0).toOption.get
      assert(p.classes.emClasses("Valve").parameters.map(_.name).contains("Dwell"))
      assert(p.cells.head.units.head.equipmentModules.head.inlineData.isEmpty)
      assert(resolved(p, "U-01", "EM-01").parameters.map(_.name).contains("Dwell"))

    it("updateParameter rewrites the class's schema"):
      val p = ProjectMutations.updateParameter(boundEmProj, "cell1", "U-01", "EM-01", "Max level", "m", 0.0, 5.0).toOption.get
      val par = p.classes.emClasses("Valve").parameters.find(_.name == "Max level").get
      assert((par.unit, par.max) == ("m", 5.0))

    it("removeParameter drops the parameter from the class"):
      // the condition on the unit references the parameter, so drop it first
      val p0 = ProjectMutations.removeCondition(boundEmProj, "cell1", "U-01", "High level").toOption.get
      val p  = ProjectMutations.removeParameter(p0, "cell1", "U-01", "EM-01", "Max level").toOption.get
      assert(p.classes.emClasses("Valve").parameters.isEmpty)

  // SIGMA F_0051 — the grammar matrix of a bound EM: a command is structure (it lives in a
  // class state), so setting or clearing one is routed to the class like every other
  // structural edit. The second instance's physical tags differ from the slot names,
  // which is what shows whether the class keeps slots or picks up one instance's tags.
  describe("commands on a class-bound EM route to its class (SIGMA F_0051)"):

    def doTag(p: SigmaProject, unit: String, em: String): String =
      resolved(p, unit, em).controlModules.collect { case c: PrimitiveCM if c.cmType == CmType.DO => c.tag.value }.head
    def classCommands(p: SigmaProject, state: String): Vector[Command] =
      p.classes.emClasses("Valve").states.find(_.name == state).get.commands

    it("setCommand lands in the class's state"):
      val tag = doTag(boundEmProj, "U-01", "EM-01")
      val p   = ProjectMutations.setCommand(boundEmProj, "cell1", "U-01", "EM-01", "closed", tag, "start")
      assert(p.isRight, p.swap.toOption.getOrElse(""))
      assert(resolved(p.toOption.get, "U-01", "EM-01").states.find(_.name == "closed").get
        .commands.exists(c => c.target.tag.value == tag && c.action == "start"))

    it("stores the slot, not the editing instance's physical tag"):
      val slot = doTag(twoInstanceProj, "U-01", "EM-01")        // U-01's tag is the slot name
      val phys = doTag(twoInstanceProj, "U-02", "EM-09")        // U-02's is `<slot>-B`
      assert(phys != slot)
      val p = ProjectMutations.setCommand(twoInstanceProj, "cell1", "U-02", "EM-09", "closed", phys, "start").toOption.get
      assert(classCommands(p, "closed").exists(_.target.tag.value == slot))
      assert(!classCommands(p, "closed").exists(_.target.tag.value == phys))
      // and each instance sees its own physical tag
      assert(resolved(p, "U-01", "EM-01").states.find(_.name == "closed").get.commands.exists(_.target.tag.value == slot))
      assert(resolved(p, "U-02", "EM-09").states.find(_.name == "closed").get.commands.exists(_.target.tag.value == phys))

    it("clearCommand removes it from the class"):
      val tag = doTag(boundEmProj, "U-01", "EM-01")
      val p1  = ProjectMutations.setCommand(boundEmProj, "cell1", "U-01", "EM-01", "closed", tag, "start").toOption.get
      val p2  = ProjectMutations.clearCommand(p1, "cell1", "U-01", "EM-01", "closed", tag)
      assert(p2.isRight, p2.swap.toOption.getOrElse(""))
      assert(!classCommands(p2.toOption.get, "closed").exists(_.target.tag.value == tag))

    // The fold every state edit through an instance goes through: before SIGMA F_0051 it wrote the
    // view's states back with the instance's physical tags, unnoticed while slot == physical.
    it("renaming a state through the second instance keeps the class's command targets as slots"):
      val slots = twoInstanceProj.classes.emClasses("Valve").states.flatMap(_.commands.map(_.target.tag.value)).toSet
      val p = ProjectMutations.renameState(twoInstanceProj, "cell1", "U-02", "EM-09", "open", "opened").toOption.get
      assert(p.classes.emClasses("Valve").states.flatMap(_.commands.map(_.target.tag.value)).toSet == slots)

  // SIGMA F_0049 — the edited view is `Flatten`'s, where an override *is* the parameter's
  // `initial`; folding that view back must not make one instance's value the class's.
  describe("an edit through a bound EM leaves the class's starting values alone (SIGMA F_0049)"):

    /** U-01's instance overrides `Max level` with 7; U-02's does not. */
    def oneOverridden(classInitial: Option[Double]): SigmaProject =
      val p = twoInstanceProj
      val ec = p.classes.emClasses("Valve")
      p.copy(
        classes = p.classes.copy(emClasses = p.classes.emClasses + ("Valve" ->
          ec.copy(parameters = ec.parameters.map(_.copy(initial = classInitial))))),
        cells = p.cells.map(c => c.copy(units = c.units.map(u =>
          if u.id != "U-01" then u
          else u.copy(equipmentModules = u.equipmentModules.map(e =>
            if e.isClassBound then e.copy(paramOverrides = Map("Max level" -> 7.0)) else e))))))

    def classInitial(p: SigmaProject): Option[Double] =
      p.classes.emClasses("Valve").parameters.find(_.name == "Max level").flatMap(_.initial)

    it("keeps an unset class default unset"):
      val p = ProjectMutations.addParameter(oneOverridden(None), "cell1", "U-01", "EM-01", "Dwell", "s", 0.0, 60.0).toOption.get
      assert(classInitial(p) == None)

    it("keeps an authored class default, and the sibling keeps reading it"):
      val p = ProjectMutations.updateParameter(oneOverridden(Some(3.0)), "cell1", "U-01", "EM-01", "Max level", "m", 0.0, 50.0).toOption.get
      assert(classInitial(p) == Some(3.0))
      assert(resolved(p, "U-02", "EM-09").parameters.find(_.name == "Max level").flatMap(_.initial) == Some(3.0))
      assert(resolved(p, "U-01", "EM-01").parameters.find(_.name == "Max level").flatMap(_.initial) == Some(7.0))

  describe("sibling repair when a class member is removed (1.24b3)"):

    /** Two instances of `Valve`, each carrying an override of the class parameter. */
    def overridden: SigmaProject =
      val p = twoInstanceProj
      p.copy(cells = p.cells.map(c => c.copy(units = c.units.map(u =>
        u.copy(equipmentModules = u.equipmentModules.map(e =>
          if e.isClassBound then e.copy(paramOverrides = Map("Max level" -> 7.0)) else e))))))

    it("removing a class parameter drops the now-orphan override from every instance"):
      val p0 = ProjectMutations.removeCondition(overridden, "cell1", "U-01", "High level").toOption.get
      val p  = ProjectMutations.removeParameter(p0, "cell1", "U-01", "EM-01", "Max level").toOption.get
      val ems = p.cells.head.units.flatMap(_.equipmentModules).filter(_.isClassBound)
      assert(ems.size == 2)
      assert(ems.forall(_.paramOverrides.isEmpty))
      assert(ems.forall(e => Flatten.em(e, p.classes).isRight))

    it("removing a class CM drops the now-orphan tag binding from every instance"):
      val tag = resolved(twoInstanceProj, "U-01", "EM-01").controlModules
        .collect { case c: PrimitiveCM if c.cmType == CmType.DO => c.tag.value }.head
      val p0 = ProjectMutations.removeState(twoInstanceProj, "cell1", "U-01", "EM-01", "open")
        .flatMap(ProjectMutations.removeState(_, "cell1", "U-01", "EM-01", "closed")).toOption.get
      val p  = ProjectMutations.removeCm(p0, "cell1", "U-01", "EM-01", tag).toOption.get
      val slots = p.classes.emClasses("Valve").controlModules.map(_.slotTag).toSet
      val ems   = p.cells.head.units.flatMap(_.equipmentModules).filter(_.isClassBound)
      assert(ems.size == 2)
      assert(ems.forall(_.tagBindings.keySet.subsetOf(slots)))

  // ── unit-level edit-through: phases and device statuses (1.24b4a) ──────────

  /** `primProj` with the whole unit promoted: structure in `UnitClass` "InletTank",
    * the unit keeping only its `classRef` and its `emBindings`. */
  private def boundUnitProj: SigmaProject =
    ProjectMutations.promoteToClass(primProj, "cell1", "U-01", "InletTank").toOption.get

  /** The slot name the promoted EM sits in, and the instance id it resolves to. */
  private def slotOfEm(p: SigmaProject, emId: String): String =
    p.cells.head.units.head.emBindings.find(_.instanceId == emId).get.slotName

  describe("unit-level edit-through: phases (1.24b4a)"):

    it("the fixture is a bound unit whose phases live in the class"):
      val u = boundUnitProj.cells.head.units.head
      assert(u.classRef == Some("InletTank"))
      assert(u.phases.phases.isEmpty)
      assert(boundUnitProj.classes.unitClasses("InletTank").phases.phases.map(_.name) == Vector("fill"))

    it("addPhase on a bound unit appends to the class"):
      val p = ProjectMutations.addPhase(boundUnitProj, "cell1", "U-01", "drain").toOption.get
      assert(p.classes.unitClasses("InletTank").phases.phases.map(_.name) == Vector("fill", "drain"))
      assert(p.cells.head.units.head.phases.phases.isEmpty)

    it("addPhase still refuses a name the class already uses"):
      assert(ProjectMutations.addPhase(boundUnitProj, "cell1", "U-01", "fill").isLeft)

    it("removePhase on a bound unit removes it from the class"):
      val p = ProjectMutations.removePhase(boundUnitProj, "cell1", "U-01", "fill").toOption.get
      assert(p.classes.unitClasses("InletTank").phases.phases.isEmpty)

    it("removePhase still refuses a phase the class does not have"):
      assert(ProjectMutations.removePhase(boundUnitProj, "cell1", "U-01", "nosuch").isLeft)

  describe("unit-level edit-through: device statuses (1.24b4a)"):

    it("setDeviceStatus translates the EM id to its slot name"):
      val slot = slotOfEm(boundUnitProj, "EM-01")
      val p = ProjectMutations
        .setDeviceStatus(boundUnitProj, "cell1", "U-01", "fill", "starting", "EM-01", "open").toOption.get
      val ph = p.classes.unitClasses("InletTank").phases.phases.find(_.name == "fill").get
      assert(ph.slotsByState.get("starting").exists {
        case PhaseSlot.Flat(v) => v.exists(ds => ds.device.id == slot && ds.status.name == "open")
        case _                 => false
      })

    it("the assignment shows up on the instance under its own EM id"):
      val p = ProjectMutations
        .setDeviceStatus(boundUnitProj, "cell1", "U-01", "fill", "starting", "EM-01", "open").toOption.get
      val u = Flatten.unit(p.cells.head.units.head, p.classes).toOption.get
      val ph = u.phases.phases.find(_.name == "fill").get
      assert(ph.slotsByState.get("starting").exists {
        case PhaseSlot.Flat(v) => v.exists(ds => ds.device.id == "EM-01" && ds.status.name == "open")
        case _                 => false
      })

    it("removeDeviceStatus translates the EM id too"):
      val p0 = ProjectMutations
        .setDeviceStatus(boundUnitProj, "cell1", "U-01", "fill", "starting", "EM-01", "open").toOption.get
      val p  = ProjectMutations
        .removeDeviceStatus(p0, "cell1", "U-01", "fill", "starting", "EM-01").toOption.get
      val ph = p.classes.unitClasses("InletTank").phases.phases.find(_.name == "fill").get
      assert(ph.slotsByState.get("starting").forall {
        case PhaseSlot.Flat(v) => v.isEmpty
        case _                 => true
      })

    it("refuses an EM id that is not bound in this unit"):
      assert(ProjectMutations
        .setDeviceStatus(boundUnitProj, "cell1", "U-01", "fill", "starting", "NOPE", "open").isLeft)

  // ── unit-level edit-through: conditions (1.24b4b) ──────────────────────────

  describe("unit-level edit-through: conditions (1.24b4b)"):

    it("the fixture's conditions live in the class, and its tags are bound to slots"):
      val uc = boundUnitProj.classes.unitClasses("InletTank")
      assert(uc.conditions.byName.keys.toVector == Vector("High level"))
      val bound = boundUnitProj.cells.head.units.head.emBindings.flatMap(_.tagBindings).toMap
      assert(bound.get("LT-01") == Some("LT-01"))

    it("addCondition lands on the class, with the tag written as a slot reference"):
      val req = ConditionMutationRequest("cell1", "U-01", "level low", "Status", tagField = Some("LT-01"))
      val p   = ProjectMutations.addCondition(boundUnitProj, req).toOption.get
      val uc  = p.classes.unitClasses("InletTank")
      assert(uc.conditions.byName("level low") == Condition.Status(Tag("$LT-01")))
      assert(p.cells.head.units.head.conditions.byName.isEmpty)

    it("the added condition resolves back to the instance's own physical tag"):
      val req = ConditionMutationRequest("cell1", "U-01", "level low", "Status", tagField = Some("LT-01"))
      val p   = ProjectMutations.addCondition(boundUnitProj, req).toOption.get
      val u   = Flatten.unit(p.cells.head.units.head, p.classes).toOption.get
      assert(u.conditions.byName("level low") == Condition.Status(Tag("LT-01")))

    it("refuses a tag no slot of the unit is bound to"):
      val req = ConditionMutationRequest("cell1", "U-01", "bad", "Status", tagField = Some("ZZ-99"))
      val res = ProjectMutations.addCondition(boundUnitProj, req)
      assert(res.isLeft)
      assert(res.swap.toOption.get.contains("ZZ-99"))

    it("a condition needing no tag needs no translation"):
      val req = ConditionMutationRequest("cell1", "U-01", "tick", "Clock", periodMs = Some(500L))
      val p   = ProjectMutations.addCondition(boundUnitProj, req).toOption.get
      assert(p.classes.unitClasses("InletTank").conditions.byName.contains("tick"))

    it("updateCondition rewrites the class entry"):
      val add = ConditionMutationRequest("cell1", "U-01", "tick", "Clock", periodMs = Some(500L))
      val p0  = ProjectMutations.addCondition(boundUnitProj, add).toOption.get
      val upd = ConditionMutationRequest("cell1", "U-01", "tick", "Clock", periodMs = Some(2000L))
      val p   = ProjectMutations.updateCondition(p0, upd).toOption.get
      assert(p.classes.unitClasses("InletTank").conditions.byName("tick") == Condition.Clock(Duration(2000L)))

    it("updateCondition refuses a name the class does not have"):
      val upd = ConditionMutationRequest("cell1", "U-01", "nosuch", "Clock", periodMs = Some(1L))
      assert(ProjectMutations.updateCondition(boundUnitProj, upd).isLeft)

    it("removeCondition removes it from the class"):
      val p = ProjectMutations.removeCondition(boundUnitProj, "cell1", "U-01", "High level").toOption.get
      assert(p.classes.unitClasses("InletTank").conditions.byName.isEmpty)

    it("reorderCondition reorders the class catalog"):
      val add = ConditionMutationRequest("cell1", "U-01", "tick", "Clock", periodMs = Some(500L))
      val p0  = ProjectMutations.addCondition(boundUnitProj, add).toOption.get
      assert(p0.classes.unitClasses("InletTank").conditions.order == Vector("High level", "tick"))
      val p   = ProjectMutations.reorderCondition(p0, "cell1", "U-01", 2, 1).toOption.get
      assert(p.classes.unitClasses("InletTank").conditions.order == Vector("tick", "High level"))

    it("reorderCondition refuses an index outside the class catalog"):
      assert(ProjectMutations.reorderCondition(boundUnitProj, "cell1", "U-01", 1, 9).isLeft)

  // ── promotion writes slot tags into class conditions (1.25a/b) ─────────────

  /** A second instance of `InletTank`, bound to a different machine's tags. This is the
    * case every existing promotion test is structurally blind to: the promoting instance
    * resolves identically whether the class holds `LT-01` or `$LT-01`. */
  private def twoUnitsOfClass: SigmaProject =
    val p1 = ProjectMutations.instantiateUnitClass(boundUnitProj, "cell1", "U-02", "InletTank").toOption.get
    ProjectMutations.updateEmBinding(p1, "cell1", "U-02", "EM-01",
      Map("LT-01" -> "LT-07", "XV-01" -> "XV-07"), Map.empty).toOption.get

  /** A unit whose condition names an *inner* EM's tag — the case the unit-level tag map
    * could not reach, since inner bindings live in `EmBinding.innerBindings`. */
  private def innerProj: SigmaProject =
    // Built directly: `addCm` addresses an EM by id, not by slash path, so an inner
    // module's control modules cannot be reached through the mutation layer.
    val inner = EquipmentModule(id = "P-01", role = "Pump",
      controlModules = Vector(ControlModule(CmType.DI, Tag("ZS-01"), "run fb")),
      states         = Vector(State("Stopped", Vector.empty)))
    val unit = primUnit.copy(
      equipmentModules = Vector(em1.copy(equipmentModules = Vector(inner))),
      conditions = primUnit.conditions.copy(
        byName = primUnit.conditions.byName + ("pump running" -> Condition.Status(Tag("ZS-01"))),
        order  = primUnit.conditions.order :+ "pump running"))
    SigmaProject(cells = Vector(ProcessCell("cell1", "Test cell", Vector(unit))))

  describe("promoteToClass writes slot tags into the class's conditions (1.25a)"):

    it("rewrites a condition's field tag to its slot reference"):
      val uc = boundUnitProj.classes.unitClasses("InletTank")
      assert(uc.conditions.byName("High level") ==
        Condition.OverThreshold(Tag("$LT-01"), Threshold.Param(ParamRef("EM-01.Max level"))))

    it("resolves back to exactly the unit that was promoted"):
      val before = primProj.cells.head.units.head
      val after  = boundUnitProj.cells.head.units.head
      assert(Flatten.unit(after, boundUnitProj.classes) == Right(before))

  describe("a second instance reads its own tags (1.25b)"):

    it("resolves the class condition through its own bindings"):
      val u2 = twoUnitsOfClass.cells.head.units.find(_.id == "U-02").get
      val resolved = Flatten.unit(u2, twoUnitsOfClass.classes).toOption.get
      assert(resolved.conditions.byName("High level") ==
        Condition.OverThreshold(Tag("LT-07"), Threshold.Param(ParamRef("EM-01.Max level"))))

    it("drives its own control modules, as it always did"):
      val u2 = twoUnitsOfClass.cells.head.units.find(_.id == "U-02").get
      val resolved = Flatten.unit(u2, twoUnitsOfClass.classes).toOption.get
      val tags = resolved.equipmentModules.flatMap(_.controlModules).collect { case c: PrimitiveCM => c.tag.value }
      assert(tags.toSet == Set("LT-07", "XV-07"))

    it("the two instances share no condition tag"):
      val flat = twoUnitsOfClass.flattenAll.toOption.get
      def tagsOf(id: String): Set[String] =
        flat.cells.head.units.find(_.id == id).get.conditions.byName.values.flatMap {
          case Condition.OverThreshold(t, _) => Vector(t.value)
          case _                             => Vector.empty
        }.toSet
      assert(tagsOf("U-01") == Set("LT-01"))
      assert(tagsOf("U-02") == Set("LT-07"))

  describe("a condition on an inner EM's tag (1.25a)"):

    it("promotes with the inner tag written as a slot reference"):
      val p = ProjectMutations.promoteToClass(innerProj, "cell1", "U-01", "Skid").toOption.get
      assert(p.classes.unitClasses("Skid").conditions.byName("pump running") == Condition.Status(Tag("$ZS-01")))

    it("still resolves back to exactly the unit that was promoted"):
      val p = ProjectMutations.promoteToClass(innerProj, "cell1", "U-01", "Skid").toOption.get
      assert(Flatten.unit(p.cells.head.units.head, p.classes) == Right(innerProj.cells.head.units.head))

  // ── unit-level edit-through: EM slots (1.24b4c) ────────────────────────────

  describe("addEm and removeEm on a class-bound unit (1.24b4c)"):

    it("addEm adds a slot to the class and a binding to every instance"):
      val p0 = ProjectMutations.instantiateUnitClass(boundUnitProj, "cell1", "U-02", "InletTank").toOption.get
      val p  = ProjectMutations.addEm(p0, "cell1", "U-01", "EM-09", "Outlet", Some("InletTank_EM-01")).toOption.get
      assert(p.classes.unitClasses("InletTank").emSlots.map(_.slotName).contains("EM-09"))
      val bound = p.cells.head.units.filter(_.classRef.contains("InletTank"))
      assert(bound.size == 2)
      assert(bound.forall(_.emBindings.exists(_.slotName == "EM-09")))
      // The instance stays free of inline structure; the slot is the class's.
      assert(bound.forall(_.equipmentModules.isEmpty))

    it("refuses without an EM class, naming what a slot needs"):
      val res = ProjectMutations.addEm(boundUnitProj, "cell1", "U-01", "EM-09", "Outlet")
      assert(res.isLeft)
      assert(res.swap.toOption.get.contains("EM class"))

    it("refuses an EM class that is not in the catalog"):
      assert(ProjectMutations.addEm(boundUnitProj, "cell1", "U-01", "EM-09", "Outlet", Some("NoSuch")).isLeft)

    it("removeEm drops the slot and every instance's binding for it"):
      val p0 = ProjectMutations.instantiateUnitClass(boundUnitProj, "cell1", "U-02", "InletTank").toOption.get
      val p1 = ProjectMutations.addEm(p0, "cell1", "U-01", "EM-09", "Outlet", Some("InletTank_EM-01")).toOption.get
      val p  = ProjectMutations.removeEm(p1, "cell1", "U-01", "EM-09").toOption.get
      assert(!p.classes.unitClasses("InletTank").emSlots.map(_.slotName).contains("EM-09"))
      val bound = p.cells.head.units.filter(_.classRef.contains("InletTank"))
      assert(bound.forall(!_.emBindings.exists(_.slotName == "EM-09")))

    it("removeEm still refuses a slot the class does not have"):
      assert(ProjectMutations.removeEm(boundUnitProj, "cell1", "U-01", "nosuch").isLeft)

    it("an inline unit is unaffected"):
      val p = ProjectMutations.addEm(primProj, "cell1", "U-01", "EM-09", "Outlet").toOption.get
      assert(p.cells.head.units.head.equipmentModules.map(_.id).contains("EM-09"))

  // ── unit-level edit-through: phase bodies (1.24b4d) ────────────────────────

  describe("phase bodies on a class-bound unit (1.24b4d)"):

    /** The phase of the promoted class, as the class stores it. */
    def classPhase(p: SigmaProject): Phase =
      p.classes.unitClasses("InletTank").phases.phases.find(_.name == "fill").get

    it("a phase timer lands on the class's phase"):
      val p = ProjectMutations
        .addPhaseTimer(boundUnitProj, "cell1", "U-01", "fill", "dwell", "PhaseDuration", None).toOption.get
      assert(classPhase(p).timers.map(_.name) == Vector("dwell"))
      assert(p.cells.head.units.head.phases.phases.isEmpty)

    it("a phase parameter lands on the class's phase"):
      val p = ProjectMutations
        .addPhaseParam(boundUnitProj, "cell1", "U-01", "fill", "Target", "l", 0.0, 100.0).toOption.get
      assert(classPhase(p).parameters.map(_.name) == Vector("Target"))

    it("converting a slot to a machine lands on the class's phase"):
      val p = ProjectMutations
        .convertToMachine(boundUnitProj, "cell1", "U-01", "fill", "execute").toOption.get
      assert(classPhase(p).slotsByState.get("execute").exists {
        case PhaseSlot.Machine(_, _) => true
        case _                       => false
      })

    it("a sub-status assignment names the class's slot, not the instance's EM id"):
      val p0 = ProjectMutations.convertToMachine(boundUnitProj, "cell1", "U-01", "fill", "execute").toOption.get
      val sub = classPhase(p0).slotsByState("execute") match
        case PhaseSlot.Machine(ss, _) => ss.head.name
        case _                        => fail("expected a machine slot")
      val p = ProjectMutations.setSubStatusDeviceStatus(
        p0, "cell1", "U-01", "fill", "execute", sub, "EM-01", "open").toOption.get
      val slot = slotOfEm(p, "EM-01")
      classPhase(p).slotsByState("execute") match
        case PhaseSlot.Machine(ss, _) =>
          assert(ss.head.assignments.exists(_.device.id == slot))
        case _ => fail("expected a machine slot")

    it("and resolves back to the instance under its own EM id"):
      val p0 = ProjectMutations.convertToMachine(boundUnitProj, "cell1", "U-01", "fill", "execute").toOption.get
      val sub = classPhase(p0).slotsByState("execute") match
        case PhaseSlot.Machine(ss, _) => ss.head.name
        case _                        => fail("expected a machine slot")
      val p = ProjectMutations.setSubStatusDeviceStatus(
        p0, "cell1", "U-01", "fill", "execute", sub, "EM-01", "open").toOption.get
      val u = Flatten.unit(p.cells.head.units.head, p.classes).toOption.get
      u.phases.phases.find(_.name == "fill").get.slotsByState("execute") match
        case PhaseSlot.Machine(ss, _) =>
          assert(ss.head.assignments.exists(_.device.id == "EM-01"))
        case _ => fail("expected a machine slot")

    it("refuses an EM id that is not bound in this unit"):
      val p0 = ProjectMutations.convertToMachine(boundUnitProj, "cell1", "U-01", "fill", "execute").toOption.get
      val sub = classPhase(p0).slotsByState("execute") match
        case PhaseSlot.Machine(ss, _) => ss.head.name
        case _                        => fail("expected a machine slot")
      assert(ProjectMutations.setSubStatusDeviceStatus(
        p0, "cell1", "U-01", "fill", "execute", sub, "NOPE", "open").isLeft)

    it("an unknown phase is reported against the class"):
      val res = ProjectMutations
        .addPhaseTimer(boundUnitProj, "cell1", "U-01", "nosuch", "dwell", "PhaseDuration", None)
      assert(res.isLeft)
      assert(res.swap.toOption.get.contains("InletTank"))

  // ── a scenario names its cell, unit and phase by string (SIGMA F_0025) ───────────

  /** The fixture with one scenario naming `cell1` / `U-01` / `fill`. Valid: all three
    * exist, which is what `Validate.scenarios` requires. */
  private def scenarioProj: SigmaProject =
    proj.copy(scenarios = Vector(Scenario.single("s1", "cell1", "U-01", "fill")))

  describe("renaming what a scenario names (SIGMA F_0025)"):

    it("the fixture's scenario resolves before anything is renamed"):
      assert(Validate.scenarios(scenarioProj.scenarios, scenarioProj.cells).isRight)

    it("renameCell repoints the scenario"):
      val p = ProjectMutations.renameCell(scenarioProj, "cell1", "cell9").toOption.get
      assert(p.scenarios.head.cell == "cell9")
      assert(Validate.scenarios(p.scenarios, p.cells).isRight)

    it("renameUnit repoints the scenario"):
      val p = ProjectMutations.renameUnit(scenarioProj, "cell1", "U-01", "U-09").toOption.get
      assert(p.scenarios.head.units == Vector("U-09"))
      assert(Validate.scenarios(p.scenarios, p.cells).isRight)

    it("a scenario of another cell is left alone"):
      // `cell2` must exist and its scenario must resolve: the rename is now gated with
      // validateWithScenarios, so an invalid sibling scenario would refuse the whole edit.
      val p0  = ProjectMutations.addCell(scenarioProj, "cell2", "Second").toOption.get
      val p1  = ProjectMutations.addPhase(p0, "cell2", "U-01", "fill").toOption.get
      val two = p1.copy(scenarios = p1.scenarios :+ Scenario.single("s2", "cell2", "U-01", "fill"))
      val p   = ProjectMutations.renameCell(two, "cell1", "cell9").toOption.get
      assert(p.scenarios.map(_.cell) == Vector("cell9", "cell2"))

    it("renaming a cell with no scenarios still works"):
      assert(ProjectMutations.renameCell(proj, "cell1", "cell9").isRight)

  describe("removing what a scenario names (SIGMA F_0025)"):

    it("removeCell refuses, naming the scenario that blocks it"):
      // A second cell first: removeCell refuses the last cell for its own reasons.
      val p0  = ProjectMutations.addCell(scenarioProj, "cell2", "Second").toOption.get
      val res = ProjectMutations.removeCell(p0, "cell1")
      assert(res.isLeft)
      assert(res.swap.toOption.get.contains("s1"))

    it("removeUnit refuses, naming the scenario that blocks it"):
      val res = ProjectMutations.removeUnit(scenarioProj, "cell1", "U-01")
      assert(res.isLeft)
      assert(res.swap.toOption.get.contains("s1"))

    it("removal succeeds once the scenario is gone"):
      // A second unit first: removeUnit refuses the last unit in a cell for its own reasons.
      val p0 = ProjectMutations.addUnit(scenarioProj, "cell1", "U-02", "Spare").toOption.get
      assert(ProjectMutations.removeUnit(p0, "cell1", "U-01").isLeft)
      val p = ProjectMutations.removeScenario(p0, "s1").toOption.get
      assert(ProjectMutations.removeUnit(p, "cell1", "U-01").isRight)

  // ── renaming a phase (SIGMA F_0002) ──────────────────────────────────────────────

  describe("renamePhase (SIGMA F_0002)"):

    it("renames the phase"):
      val p = ProjectMutations.renamePhase(proj, "cell1", "U-01", "fill", "charge").toOption.get
      assert(firstUnit(p).phases.phases.map(_.name) == Vector("charge"))

    it("rewrites a ToPhase arc that targeted the old name"):
      // A second phase, and a machine slot on it holding an arc back to 'fill'.
      val p0 = ProjectMutations.addPhase(proj, "cell1", "U-01", "drain").toOption.get
      val p1 = ProjectMutations.convertToMachine(p0, "cell1", "U-01", "drain", "execute").toOption.get
      val p2 = ProjectMutations.addTransition(p1, "cell1", "U-01", "drain", "execute",
        "High level", "Phase", "fill").toOption.get
      val p  = ProjectMutations.renamePhase(p2, "cell1", "U-01", "fill", "charge").toOption.get
      val targets = p.cells.head.units.head.phases.phases.flatMap(_.slotsByState.values).collect {
        case PhaseSlot.Machine(_, ts) => ts.map(_.target)
      }.flatten
      assert(targets.contains(TransitionTarget.ToPhase("charge")))
      assert(!targets.contains(TransitionTarget.ToPhase("fill")))

    it("repoints a scenario that named the phase"):
      val p = ProjectMutations.renamePhase(scenarioProj, "cell1", "U-01", "fill", "charge").toOption.get
      assert(p.scenarios.head.starts.map(_.phase) == Vector("charge"))
      assert(Validate.scenarios(p.scenarios, p.cells).isRight)

    it("refuses a name another phase of the same unit already uses"):
      val p0 = ProjectMutations.addPhase(proj, "cell1", "U-01", "drain").toOption.get
      assert(ProjectMutations.renamePhase(p0, "cell1", "U-01", "fill", "drain").isLeft)

    it("refuses a blank name and an unknown phase"):
      assert(ProjectMutations.renamePhase(proj, "cell1", "U-01", "fill", "  ").isLeft)
      assert(ProjectMutations.renamePhase(proj, "cell1", "U-01", "nosuch", "charge").isLeft)

    it("renaming to the same name is accepted and changes nothing"):
      val p = ProjectMutations.renamePhase(proj, "cell1", "U-01", "fill", "fill").toOption.get
      assert(firstUnit(p).phases.phases.map(_.name) == Vector("fill"))

  describe("renamePhase on a class-bound unit (SIGMA F_0002)"):

    it("lands on the class, not on the instance"):
      val p = ProjectMutations.renamePhase(boundUnitProj, "cell1", "U-01", "fill", "charge").toOption.get
      assert(p.classes.unitClasses("InletTank").phases.phases.map(_.name) == Vector("charge"))
      assert(p.cells.head.units.head.phases.phases.isEmpty)

    it("and the instance's flattened phase carries the new name"):
      val p = ProjectMutations.renamePhase(boundUnitProj, "cell1", "U-01", "fill", "charge").toOption.get
      val u = Flatten.unit(p.cells.head.units.head, p.classes).toOption.get
      assert(u.phases.phases.map(_.name) == Vector("charge"))

    it("refuses a name the class already uses"):
      val p0 = ProjectMutations.addPhase(boundUnitProj, "cell1", "U-01", "drain").toOption.get
      assert(ProjectMutations.renamePhase(p0, "cell1", "U-01", "fill", "drain").isLeft)

