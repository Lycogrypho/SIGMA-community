package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import upickle.default.*

/** Tests for [[ProjectDto]]: SigmaProject → HierarchyResponse mapping. */
class ProjectDtoSpec extends AnyFunSpec:

  private val hier = ProjectDto.toHierarchy(TestProjectFixture.project)

  describe("ProjectDto.toHierarchy"):

    it("produces one cell with the correct name"):
      assert(hier.cells.size == 1)
      assert(hier.cells(0).name == "cell1")
      assert(hier.cells(0).role == "Test cell")

    it("maps units"):
      val unit = hier.cells(0).units(0)
      assert(unit.id == "U-01")
      assert(unit.role == "Tank")
      assert(unit.conditions.length == 1)
      assert(unit.conditions(0).name == "High level")
      assert(unit.conditions(0).index == 1)
      assert(unit.conditions(0).kind == "OverThreshold")

    it("maps EMs"):
      val ems = hier.cells(0).units(0).ems
      assert(ems.size == 2)
      assert(ems(0).id == "EM-01")
      assert(ems(1).id == "EM-02")

    it("maps EM states"):
      assert(hier.cells(0).units(0).ems(0).states.map(_.name) == Vector("open", "closed"))
      assert(hier.cells(0).units(0).ems(1).states.map(_.name) == Vector("idle"))

    it("maps EM parameters"):
      val params = hier.cells(0).units(0).ems(0).parameters
      assert(params.size == 1)
      assert(params(0).name == "Max level")
      assert(params(0).unit == "%")

    it("maps primitive CMs"):
      val cms = hier.cells(0).units(0).ems(0).cms
      assert(cms.size == 2)
      assert(cms(0).kind == "AI")
      assert(cms(0).tags == Vector("LT-01"))
      assert(cms(1).kind == "DO")
      assert(cms(1).tags == Vector("XV-01"))

    it("maps composite CM_V2S"):
      val cm = hier.cells(0).units(0).ems(1).cms(0)
      assert(cm.kind == "V2S")
      assert(cm.tags == Vector("XV-02_OPEN", "XV-02_CLOSED"))

    it("maps phases with outer states as Flat PhaseSlotNode"):
      val phases = hier.cells(0).units(0).phases
      assert(phases.size == 1)
      val phase = phases(0)
      assert(phase.name == "fill")
      val executeSlot = phase.slots("execute")
      assert(executeSlot.kind == "Flat")
      assert(executeSlot.statuses.size == 1)
      assert(executeSlot.statuses(0).em == "EM-01")
      assert(executeSlot.statuses(0).status == "open")
      val abortingSlot = phase.slots("aborting")
      assert(abortingSlot.statuses(0).status == "closed")

    it("includes all seven outer-state keys in every phase"):
      val phase = hier.cells(0).units(0).phases(0)
      assert(PhaseOuterState.allKeys.forall(phase.slots.contains))

    it("serializes to wire-compatible JSON"):
      val json = ujson.read(write(hier, indent = 2))
      assert(json("cells")(0)("name").str == "cell1")
      val unit = json("cells")(0)("units")(0)
      assert(unit("id").str == "U-01")
      assert(unit("ems").arr.map(_("id").str) == Seq("EM-01", "EM-02"))
      val em1 = unit("ems")(0)
      assert(em1("states").arr.map(_("name").str) == Seq("open", "closed"))
      assert(em1("cms")(0)("tags")(0).str == "LT-01")
      val phase = unit("phases")(0)
      assert(phase("name").str == "fill")
      assert(phase("slots")("execute")("kind").str == "Flat")
      assert(phase("slots")("execute")("statuses")(0)("em").str == "EM-01")
      assert(phase("slots")("execute")("statuses")(0)("status").str == "open")

  describe("ProjectDto.toHierarchy with class-bound units (M18.4)"):

    def classHier: HierarchyResponse =
      val vc = EmClass(
        defaultRole    = "Valve",
        controlModules = Vector(CmShape(CmType.DO, "cmd", "valve")),
        states         = Vector(State("open", Vector.empty), State("closed", Vector.empty))
      )
      val tc = UnitClass(
        emSlots    = Vector(EmSlot("inlet", "Valve")),
        conditions = ConditionCatalog(Map("t" -> Condition.Clock(Duration(500L))), Vector("t")),
        phases     = Phases(PhaseModelKind.StateMachine, Vector(
          Phase("fill",
          execute    = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("inlet"), StateRef("open")))),
          aborting   = PhaseSlot.Flat(Vector.empty),
          resetting  = PhaseSlot.Flat(Vector.empty),
          starting   = PhaseSlot.Flat(Vector.empty),
          completing = PhaseSlot.Flat(Vector.empty),
          holding    = PhaseSlot.Flat(Vector.empty),
          held       = PhaseSlot.Flat(Vector.empty)
        )
        ))
      )
      val cat = ClassCatalog(emClasses = Map("Valve" -> vc), unitClasses = Map("Tank" -> tc))
      val u   = ProcessUnit(
        id               = "U-bound",
        role             = "Bound tank",
        conditions       = ConditionCatalog(Map.empty),
        equipmentModules = Vector.empty,
        phases           = Phases(PhaseModelKind.StateMachine, Vector.empty),
        classRef         = Some("Tank"),
        emBindings       = Vector(EmBinding("inlet", "EM-01", "Inlet valve", Map("cmd" -> "XV-01"), Map.empty))
      )
      ProjectDto.toHierarchy(SigmaProject(cells = Vector(ProcessCell("c1", "Cell", Vector(u))), classes = cat))

    it("expands the class-bound unit so EMs are visible in the hierarchy"):
      val ems = classHier.cells.head.units.head.ems
      assert(ems.size == 1)
      assert(ems.head.id == "EM-01")

    it("expands conditions from the class into the unit DTO"):
      val conds = classHier.cells.head.units.head.conditions
      assert(conds.size == 1)
      assert(conds.head.name == "t")

    it("expands phases from the class into the unit DTO"):
      val phases = classHier.cells.head.units.head.phases
      assert(phases.size == 1)
      assert(phases.head.name == "fill")

    it("preserves classRef in the UnitNode (M18.5)"):
      val u = classHier.cells.head.units.head
      assert(u.classRef == Some("Tank"))

    it("preserves emBindings in the UnitNode (M18.5)"):
      val u = classHier.cells.head.units.head
      assert(u.emBindings.size == 1)
      assert(u.emBindings.head.slotName == "inlet")
      assert(u.emBindings.head.tagBindings("cmd") == "XV-01")

    it("includes UnitClassNode with full conditions and phases in HierarchyResponse.classes (M22.9)"):
      val h = classHier
      assert(h.classes.unitClasses.map(_.name).contains("Tank"))
      val ucNode = h.classes.unitClasses.find(_.name == "Tank").get
      assert(ucNode.emSlots.size == 1)
      assert(ucNode.emSlots.head.slotName == "inlet")
      assert(ucNode.phases.size == 1)
      assert(ucNode.conditions.size == 1)
      assert(ucNode.conditions.head.kind == "Clock")

    it("lists EM classes in HierarchyResponse.classes (M18.5)"):
      assert(classHier.classes.emClassNames.contains("Valve"))

    it("derives each EM class's state names for the slot state-select"):
      // `emClassStates`, a second copy of this fact shipped beside the names, was
      // dropped in M30.2 — the states now travel inside the EM class itself and
      // one source cannot disagree with another.
      assert(classHier.classes.statesOf("Valve") == Vector("open", "closed"))
      assert(classHier.classes.statesOf("NoSuchClass").isEmpty)

    // M30.2: the catalog used to carry EM classes as bare names, so the HMI could
    // fill a dropdown and nothing else. Anything wanting to *show* an EM class had
    // no data to show.
    it("counts how many units are bound to a unit class"):
      assert(classHier.classes.unitClasses.find(_.name == "Tank").get.instanceCount == 1)

    it("counts a bound EM the browser cannot see, at any depth"):
      // `toEm` passes orig = None for a bound unit's EMs, so an EM class's instances are
      // invisible on the wire unless counted here — which is the whole reason for the field.
      val ec = EmClass("Pump", Vector.empty, Vector.empty, Vector.empty)
      val inner = EquipmentModule("P-01", "Pump", classRef = Some("Pump"))
      val outer = EquipmentModule("SKID-01", "Skid", equipmentModules = Vector(inner))
      val unit  = ProcessUnit("U-01", "", ConditionCatalog(Map.empty), Vector(outer),
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      val p = SigmaProject(cells = Vector(ProcessCell("c1", "Cell", Vector(unit))),
        classes = ClassCatalog(emClasses = Map("Pump" -> ec)))
      assert(ProjectDto.toHierarchy(p).classes.emClasses.find(_.name == "Pump").get.instanceCount == 1)

    it("counts zero for a class nothing is bound to"):
      val ec = EmClass("Spare", Vector.empty, Vector.empty, Vector.empty)
      val p  = SigmaProject(cells = Vector.empty, classes = ClassCatalog(emClasses = Map("Spare" -> ec)))
      assert(ProjectDto.toHierarchy(p).classes.emClasses.head.instanceCount == 0)

    it("carries a control module's config params, so a configured CM reads as configured"):
      val ec = EmClass("Valve", Vector.empty,
        Vector(CmShape(CmType.AO, "sp", "setpoint", configParams = Map("Config_Max" -> 42.0))), Vector.empty)
      val p  = SigmaProject(cells = Vector.empty, classes = ClassCatalog(emClasses = Map("Valve" -> ec)))
      val node = ProjectDto.toHierarchy(p).classes.emClasses.head.controlModules.head
      assert(node.configParams == Map("Config_Max" -> 42.0))

    it("carries each EM class's full contents, not just its name"):
      val vc = classHier.classes.emClasses.find(_.name == "Valve").get
      assert(vc.defaultRole.nonEmpty)
      assert(vc.states.map(_.name) == Vector("open", "closed"))
      assert(vc.controlModules.nonEmpty)
      // Slot tags stay as authored: they are what an instance's tag bindings are
      // keyed by, so stripping the sigil would break the match with the binding table.
      assert(vc.controlModules.forall(_.slotTag.nonEmpty))
