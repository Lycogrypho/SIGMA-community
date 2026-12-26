package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmi.project.ProjectMutations
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0001 exit criterion — a class is editable after instances exist, and the instances
  * follow.
  *
  * The entry opened with a use case, and this asserts exactly that sequence rather than any
  * single mutation: **create an equipment module in a unit, promote it to a class, then
  * modify it.** Before SIGMA §1.24 the third step was impossible from either end — the class view
  * offered no editor and the instance view refused every structural edit — so the module's
  * structure was frozen the moment it was promoted.
  *
  * Each step asserts the *flattened* form, because that is what a generator, the simulator
  * and the OPC address space actually consume. Asserting the stored class alone would prove
  * the edit was recorded, not that it reached the instance — and reaching the instance is
  * the whole claim. The repository's recurring failure is a step nothing consumes reporting
  * success forever; an exit criterion that stopped at the catalog would be one.
  *
  * The second half is the part no single-instance test can see: a *second* module bound to
  * the same class, wired to different physical tags, must receive the same structural edit
  * while keeping its own wiring.
  */
class F0001ExitCriterionSpec extends AnyFunSpec with Matchers:

  // ── Step 1: a unit with an inline equipment module ─────────────────────────

  private val valve = EquipmentModule(
    id             = "EM-01",
    role           = "Inlet valve",
    parameters     = Vector(Parameter("openTime", "s", 0.0, 60.0)),
    controlModules = Vector(PrimitiveCM(CmType.DO, Tag("XV-01"), "open command")),
    states         = Vector(State("open", Vector(Command(CmRef(Tag("XV-01")), "set"))))
  )

  private val unit = ProcessUnit(
    id               = "U-01",
    role             = "Tank",
    conditions       = ConditionCatalog(Map.empty),
    equipmentModules = Vector(valve),
    phases           = Phases(PhaseModelKind.StateMachine, Vector.empty)
  )

  private val project = SigmaProject(cells = Vector(ProcessCell("cell1", "Cell", Vector(unit))))

  /** Step 2: the module is promoted, so its structure now lives in an `EmClass`. */
  private def promoted: SigmaProject =
    ProjectMutations.promoteEmToClass(project, "cell1", "U-01", "EM-01", "Valve")
      .fold(e => fail(s"promotion failed: $e"), identity)

  /** The module as every consumer sees it: resolved from its class. */
  private def resolved(p: SigmaProject, unitId: String, emId: String): EquipmentModule =
    val u = p.cells.head.units.find(_.id == unitId).getOrElse(fail(s"no unit '$unitId'"))
    Flatten.unit(u, p.classes).fold(es => fail(es.map(_.message).mkString("; ")), identity)
      .equipmentModules.find(_.id == emId).getOrElse(fail(s"no module '$emId'"))

  describe("SIGMA F_0001 — the use case the entry opened with"):

    it("promotes the module, leaving it with wiring only and its structure in the class"):
      val em = promoted.cells.head.units.head.equipmentModules.head
      em.classRef  shouldBe Some("Valve")
      em.inlineData shouldBe empty
      promoted.classes.emClasses("Valve").states.map(_.name) shouldBe Vector("open")

    it("adds a state to the promoted class through the instance, and the instance has it"):
      val p = ProjectMutations.addState(promoted, "cell1", "U-01", "EM-01", "closed")
        .fold(e => fail(e), identity)
      p.classes.emClasses("Valve").states.map(_.name) should contain("closed")
      resolved(p, "U-01", "EM-01").states.map(_.name) should contain("closed")

    it("adds a control module, which becomes a class slot bound on this instance"):
      val p = ProjectMutations.addCm(promoted, "cell1", "U-01", "EM-01", "DI", "ZS-01", "closed fb")
        .fold(e => fail(e), identity)
      p.classes.emClasses("Valve").controlModules.map(_.slotTag) should contain("ZS-01")
      resolved(p, "U-01", "EM-01").controlModules.collect {
        case c: PrimitiveCM => c.tag.value
      } should contain("ZS-01")

    it("adds a parameter, and sets a control module's config field"):
      val withParam = ProjectMutations
        .addParameter(promoted, "cell1", "U-01", "EM-01", "dwell", "s", 0.0, 30.0)
        .fold(e => fail(e), identity)
      withParam.classes.emClasses("Valve").parameters.map(_.name) should contain("dwell")
      resolved(withParam, "U-01", "EM-01").parameters.map(_.name) should contain("dwell")

      val withCfg = ProjectMutations
        .setCmConfigParam(promoted, "cell1", "U-01", "EM-01", "XV-01", "Config_FailSafe", 1.0)
        .fold(e => fail(e), identity)
      withCfg.classes.emClasses("Valve").controlModules
        .find(_.slotTag == "XV-01").map(_.configParams) shouldBe Some(Map("Config_FailSafe" -> 1.0))

    it("renames a state, and the rename reaches the instance"):
      val p = ProjectMutations.renameState(promoted, "cell1", "U-01", "EM-01", "open", "opened")
        .fold(e => fail(e), identity)
      resolved(p, "U-01", "EM-01").states.map(_.name) shouldBe Vector("opened")

    it("removes a state, and the instance loses it"):
      val p = ProjectMutations.removeState(promoted, "cell1", "U-01", "EM-01", "open")
        .fold(e => fail(e), identity)
      resolved(p, "U-01", "EM-01").states shouldBe empty

  // ── The half a single instance cannot prove ────────────────────────────────

  /** A second module bound to `Valve`, in its own unit, wired to a different valve.
    *
    * Built directly: there is no mutation that binds a *second* EM to an existing EM class
    * — `instantiateEmClass` stamps an independent copy by design — so the shape a real
    * project reaches through a shared unit class is constructed here instead.
    */
  private def twoInstances: SigmaProject =
    val p     = promoted
    val first = p.cells.head.units.head.equipmentModules.head
    val other = first.copy(id = "EM-09", role = "Outlet valve",
      tagBindings = first.tagBindings.map { case (slot, _) => slot -> s"$slot-B" })
    val u2 = ProcessUnit("U-02", "Tank B", ConditionCatalog(Map.empty), Vector(other),
      Phases(PhaseModelKind.StateMachine, Vector.empty))
    p.copy(cells = p.cells.map(c => c.copy(units = c.units :+ u2)))

  describe("SIGMA F_0001 — an edit through one instance reaches the others"):

    it("both instances resolve, each to its own physical tag"):
      resolved(twoInstances, "U-01", "EM-01").controlModules.collect {
        case c: PrimitiveCM => c.tag.value
      } shouldBe Vector("XV-01")
      resolved(twoInstances, "U-02", "EM-09").controlModules.collect {
        case c: PrimitiveCM => c.tag.value
      } shouldBe Vector("XV-01-B")

    it("a state added through the first appears on the second"):
      val p = ProjectMutations.addState(twoInstances, "cell1", "U-01", "EM-01", "closed")
        .fold(e => fail(e), identity)
      resolved(p, "U-02", "EM-09").states.map(_.name) should contain("closed")

    it("and the second keeps its own wiring, not the first's"):
      val p = ProjectMutations
        .setCmDescription(twoInstances, "cell1", "U-01", "EM-01", "XV-01", "Feed valve")
        .fold(e => fail(e), identity)
      val other = resolved(p, "U-02", "EM-09")
      other.controlModules.map(_.description) shouldBe Vector("Feed valve")
      other.controlModules.collect { case c: PrimitiveCM => c.tag.value } shouldBe Vector("XV-01-B")

    it("removing a class member drops the now-orphan wiring from every instance"):
      val p = ProjectMutations.removeState(twoInstances, "cell1", "U-01", "EM-01", "open")
        .flatMap(ProjectMutations.removeCm(_, "cell1", "U-01", "EM-01", "XV-01"))
        .fold(e => fail(e), identity)
      p.cells.head.units.flatMap(_.equipmentModules).filter(_.isClassBound)
        .flatMap(_.tagBindings.keys) shouldBe empty

  describe("SIGMA F_0001 — the project stays valid and loadable throughout"):

    it("every step leaves a project that passes the mutation gate"):
      // Each mutation already runs the gate internally; this asserts the *project*
      // check too, which additionally covers scenarios, the I/O map and unit modes.
      val edited = ProjectMutations.addState(twoInstances, "cell1", "U-01", "EM-01", "closed")
        .fold(e => fail(e), identity)
      edited.validate.isRight shouldBe true

    it("and survives a JSON round trip with the class edits intact"):
      val edited = ProjectMutations.addState(twoInstances, "cell1", "U-01", "EM-01", "closed")
        .fold(e => fail(e), identity)
      val back = SigmaProject.decode(SigmaProject.encode(edited))
        .fold(e => fail(e.message), identity)
      back.classes.emClasses("Valve").states.map(_.name) should contain("closed")
      resolved(back, "U-02", "EM-09").states.map(_.name) should contain("closed")
