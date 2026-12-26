package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class LibraryStoreSpec extends AnyFunSpec with Matchers with BeforeAndAfterAll:

  private val prefix = "_libspec_"

  private def meta(kind: LibraryKind, name: String) =
    LibraryEntryMeta(kind, name, "test", "1.0", 0L)

  private val anEm  = EmClass(defaultRole = "Valve", controlModules = Vector(CmShape(CmType.DO, "cmd", "valve")))
  private val aCm   = CmShape(CmType.AI, "sensor", "level sensor")
  private val aUnit = UnitClass(emSlots = Vector(EmSlot("slot1", "MyEm")))

  override protected def afterAll(): Unit =
    for kind <- LibraryKind.values do
      LibraryStore.list()
        .filter(e => e.kind == kind && e.name.startsWith(prefix))
        .foreach(e => LibraryStore.delete(kind, e.name))

  describe("LibraryKind"):

    it("fromSlug round-trips for all values"):
      for kind <- LibraryKind.values do
        LibraryKind.fromSlug(kind.slug) shouldBe Right(kind)

    it("fromSlug returns Left for unknown slug"):
      LibraryKind.fromSlug("nope") shouldBe a[Left[?, ?]]
      LibraryKind.fromSlug("") shouldBe a[Left[?, ?]]

  describe("EmLibraryEntry"):

    it("round-trips through save/get"):
      val name  = prefix + "em1"
      val entry = EmLibraryEntry(meta(LibraryKind.Em, name), anEm)
      LibraryStore.saveEm(entry)
      val got = LibraryStore.getEm(name)
      got shouldBe defined
      got.get.emClass shouldBe anEm
      got.get.meta.name shouldBe name
      got.get.meta.description shouldBe "test"

    it("getEm returns None for nonexistent entry"):
      LibraryStore.getEm(prefix + "ghost_em") shouldBe None

    it("delete removes the entry and returns true"):
      val name = prefix + "em_del"
      LibraryStore.saveEm(EmLibraryEntry(meta(LibraryKind.Em, name), anEm))
      LibraryStore.delete(LibraryKind.Em, name) shouldBe true
      LibraryStore.getEm(name) shouldBe None

    it("delete returns false if entry does not exist"):
      LibraryStore.delete(LibraryKind.Em, prefix + "absent") shouldBe false

  // SIGMA F_0124 — `Tank A`, `Tank.A` and `Tank_A` are stored in one file: saving one replaced another.
  describe("names stored in one file"):

    it("refuse to replace each other, and read and delete only the name stored"):
      val (a, b) = (prefix + "Tank A", prefix + "Tank.A")
      LibraryStore.saveEm(EmLibraryEntry(meta(LibraryKind.Em, a), anEm)) shouldBe Right(())
      LibraryStore.saveEm(EmLibraryEntry(meta(LibraryKind.Em, b), anEm))
        .left.map(m => m.contains(a) && m.contains(b)) shouldBe Left(true)
      LibraryStore.getEm(b) shouldBe None
      LibraryStore.delete(LibraryKind.Em, b) shouldBe false
      LibraryStore.getEm(a).map(_.meta.name) shouldBe Some(a)
      LibraryStore.saveEm(EmLibraryEntry(meta(LibraryKind.Em, a), anEm)) shouldBe Right(())

  describe("CmLibraryEntry"):

    it("round-trips through save/get"):
      val name  = prefix + "cm1"
      val entry = CmLibraryEntry(meta(LibraryKind.Cm, name), aCm)
      LibraryStore.saveCm(entry)
      val got = LibraryStore.getCm(name)
      got shouldBe defined
      got.get.shape shouldBe aCm

    it("getCm returns None for nonexistent entry"):
      LibraryStore.getCm(prefix + "ghost_cm") shouldBe None

  describe("UnitLibraryEntry"):

    it("round-trips through save/get with bundled EM classes"):
      val name  = prefix + "unit1"
      val entry = UnitLibraryEntry(meta(LibraryKind.Unit, name), aUnit, Map("MyEm" -> anEm))
      LibraryStore.saveUnit(entry)
      val got = LibraryStore.getUnit(name)
      got shouldBe defined
      got.get.unitClass shouldBe aUnit
      got.get.emClasses shouldBe Map("MyEm" -> anEm)

    it("getUnit returns None for nonexistent entry"):
      LibraryStore.getUnit(prefix + "ghost_unit") shouldBe None

  describe("list"):

    it("includes saved entries in the listing"):
      val name = prefix + "list_em"
      LibraryStore.saveEm(EmLibraryEntry(meta(LibraryKind.Em, name), anEm))
      LibraryStore.list().exists(m => m.kind == LibraryKind.Em && m.name == name) shouldBe true

    it("metadata matches saved fields"):
      val name = prefix + "list_meta"
      val ts   = 9876543210L
      LibraryStore.saveEm(EmLibraryEntry(LibraryEntryMeta(LibraryKind.Em, name, "my desc", "2.5", ts), anEm))
      val found = LibraryStore.list().find(_.name == name)
      found shouldBe defined
      found.get.description shouldBe "my desc"
      found.get.version shouldBe "2.5"

  // ── cell entries and bundles (SIGMA F_0100) ────────────────────────────────────────

  /** A pump class nested in a skid class: the inner slot is what the unit bundle used to drop. */
  private val pump    = EmClass(defaultRole = "Pump", controlModules = Vector(CmShape(CmType.DO, "run", "pump")))
  private val skid    = anEm.copy(defaultRole = "Skid", innerEmSlots = Vector(EmSlot("P1", "Pump")))
  private val reactor = UnitClass(emSlots = Vector(EmSlot("skid", "Skid")))
  private val dosing  = UnitClass(emSlots = Vector(EmSlot("valve", "MyEm")))
  private val line    = CellClass(Vector(UnitSlot("R1", "Reactor"), UnitSlot("R2", "Reactor"), UnitSlot("D1", "Dosing")))
  private val catalog = ClassCatalog(
    unitClasses = Map("Reactor" -> reactor, "Dosing" -> dosing, "Unused" -> UnitClass()),
    emClasses   = Map("Skid" -> skid, "Pump" -> pump, "MyEm" -> anEm, "Spare" -> anEm),
    cellClasses = Map("Line" -> line))

  describe("reachedEmClasses (SIGMA F_0100)"):

    it("follows inner EM slots"):
      LibraryEntry.reachedEmClasses(Vector("Skid"), catalog.emClasses) shouldBe
        Right(Map("Skid" -> skid, "Pump" -> pump))

    it("refuses a name the catalog does not hold, rather than dropping it"):
      val res = LibraryEntry.reachedEmClasses(Vector("Skid"), catalog.emClasses - "Pump")
      res shouldBe a[Left[?, ?]]
      res.left.toOption.get should include ("Pump")

    it("terminates on a cycle"):
      val a = anEm.copy(innerEmSlots = Vector(EmSlot("b", "B")))
      val b = anEm.copy(innerEmSlots = Vector(EmSlot("a", "A")))
      LibraryEntry.reachedEmClasses(Vector("A"), Map("A" -> a, "B" -> b)).map(_.keySet) shouldBe Right(Set("A", "B"))

  describe("unitBundle (SIGMA F_0100)"):

    it("bundles the EM classes inner slots reach"):
      val e = LibraryEntry.unitBundle(catalog, "Reactor", meta(LibraryKind.Unit, "Reactor"))
      e.map(_.emClasses.keySet) shouldBe Right(Set("Skid", "Pump"))

    it("refuses an unknown unit class"):
      LibraryEntry.unitBundle(catalog, "Nope", meta(LibraryKind.Unit, "Nope")) shouldBe a[Left[?, ?]]

  describe("cellBundle (SIGMA F_0100)"):

    it("bundles the cell class, the unit classes its slots name and every EM class they reach"):
      val e = LibraryEntry.cellBundle(catalog, "Line", meta(LibraryKind.Cell, "Line")).toOption.get
      e.cellClass shouldBe line
      e.unitClasses.keySet shouldBe Set("Reactor", "Dosing")
      e.emClasses.keySet shouldBe Set("Skid", "Pump", "MyEm")

    it("refuses a slot whose unit class is not in the catalog"):
      val res = LibraryEntry.cellBundle(catalog.copy(unitClasses = catalog.unitClasses - "Dosing"), "Line",
        meta(LibraryKind.Cell, "Line"))
      res.left.toOption.get should include ("Dosing")

    it("refuses an unknown cell class"):
      LibraryEntry.cellBundle(catalog, "Nope", meta(LibraryKind.Cell, "Nope")) shouldBe a[Left[?, ?]]

  describe("CellLibraryEntry (SIGMA F_0100)"):

    it("round-trips through save/get"):
      val name  = prefix + "cell1"
      val entry = LibraryEntry.cellBundle(catalog, "Line", meta(LibraryKind.Cell, name)).toOption.get
      LibraryStore.saveCell(entry)
      LibraryStore.getCell(name) shouldBe Some(entry)
      LibraryStore.list().exists(m => m.kind == LibraryKind.Cell && m.name == name) shouldBe true

    it("getCell returns None for nonexistent entry"):
      LibraryStore.getCell(prefix + "ghost_cell") shouldBe None

    it("fromSlug names every kind in its refusal"):
      LibraryKind.fromSlug("nope").left.toOption.get should include ("cell")

  describe("safe name"):

    it("entry name with spaces is stored and retrieved"):
      val name = prefix + "em with spaces"
      LibraryStore.saveEm(EmLibraryEntry(meta(LibraryKind.Em, name), anEm))
      val got = LibraryStore.getEm(name)
      got shouldBe defined
      got.get.meta.name shouldBe name
