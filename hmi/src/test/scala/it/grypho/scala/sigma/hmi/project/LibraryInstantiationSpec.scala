package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.{
  CellLibraryEntry, LibraryEntryMeta, LibraryKind, SigmaProject, UnitLibraryEntry}
import org.scalatest.funspec.AnyFunSpec

/** Merging a library entry into a project's catalog (M19, SIGMA F_0100): every name that collides is
  * renamed, and every reference to it inside the bundle follows the rename. */
class LibraryInstantiationSpec extends AnyFunSpec:

  private def meta(kind: LibraryKind, name: String) = LibraryEntryMeta(kind, name, "", "1.0", 0L)

  private val pump    = EmClass(defaultRole = "Pump", controlModules = Vector(CmShape(CmType.DO, "run", "pump")))
  private val skid    = EmClass(defaultRole = "Skid", innerEmSlots = Vector(EmSlot("P1", "Pump")))
  private val reactor = UnitClass(emSlots = Vector(EmSlot("skid", "Skid")))
  private val line    = CellClass(Vector(UnitSlot("R1", "Reactor"), UnitSlot("R2", "Reactor")))

  private val unitEntry = UnitLibraryEntry(meta(LibraryKind.Unit, "Reactor"), reactor,
    Map("Skid" -> skid, "Pump" -> pump))
  private val cellEntry = CellLibraryEntry(meta(LibraryKind.Cell, "Line"), line,
    Map("Reactor" -> reactor), Map("Skid" -> skid, "Pump" -> pump))

  /** A project that already holds a different class under every name the bundle uses. */
  private val crowded = SigmaProject(cells = Vector.empty, classes = ClassCatalog(
    unitClasses = Map("Reactor" -> UnitClass()),
    emClasses   = Map("Pump" -> EmClass(defaultRole = "Other"), "Skid" -> EmClass(defaultRole = "Other")),
    cellClasses = Map("Line" -> CellClass())))

  private val empty = SigmaProject(cells = Vector.empty)

  describe("instantiateUnitClass from a library entry"):

    it("adds the classes under their own names into an empty catalog"):
      val c = ProjectMutations.instantiateUnitClass(empty, unitEntry).toOption.get.classes
      assert(c.unitClasses == Map("Reactor" -> reactor))
      assert(c.emClasses == Map("Skid" -> skid, "Pump" -> pump))

    it("renames on a collision and points the inner slot at the renamed class"):
      val c = ProjectMutations.instantiateUnitClass(crowded, unitEntry).toOption.get.classes
      assert(c.unitClasses("Reactor_1").emSlots == Vector(EmSlot("skid", "Skid_1")))
      // The inner slot used to keep naming "Pump": the project's own, unrelated class.
      assert(c.emClasses("Skid_1").innerEmSlots == Vector(EmSlot("P1", "Pump_1")))
      assert(c.emClasses("Pump_1") == pump)
      assert(c.emClasses("Pump") == crowded.classes.emClasses("Pump"))

  describe("instantiateCellClass from a library entry (SIGMA F_0100)"):

    it("adds the cell class, its unit classes and their EM classes into an empty catalog"):
      val c = ProjectMutations.instantiateCellClass(empty, cellEntry).toOption.get.classes
      assert(c.cellClasses == Map("Line" -> line))
      assert(c.unitClasses == Map("Reactor" -> reactor))
      assert(c.emClasses == Map("Skid" -> skid, "Pump" -> pump))

    it("renames on a collision at every level and rewrites each reference through the renames"):
      val c = ProjectMutations.instantiateCellClass(crowded, cellEntry).toOption.get.classes
      assert(c.cellClasses("Line_1").unitSlots == Vector(UnitSlot("R1", "Reactor_1"), UnitSlot("R2", "Reactor_1")))
      assert(c.unitClasses("Reactor_1").emSlots == Vector(EmSlot("skid", "Skid_1")))
      assert(c.emClasses("Skid_1").innerEmSlots == Vector(EmSlot("P1", "Pump_1")))
      assert(c.cellClasses("Line") == CellClass())
      assert(c.unitClasses("Reactor") == UnitClass())

    it("makes a cell from the merged class through the existing instantiation"):
      val p0 = ProjectMutations.instantiateCellClass(empty, cellEntry).toOption.get
      val p  = ProjectMutations.instantiateCellClass(p0, "Line", "cellA")
      assert(p.isRight, p.left.getOrElse(""))
      val units = p.toOption.get.cells.find(_.name == "cellA").get.units
      assert(units.map(_.id) == Vector("R1", "R2"))
      assert(units.forall(_.classRef.contains("Reactor")))
