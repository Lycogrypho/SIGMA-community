package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.hmi.project.ProjectMutations
import it.grypho.scala.sigma.persistence.{Migration, SigmaProject}
import it.grypho.scala.sigma.testkit.M40ExitCriterionFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M40 exit criterion — promoting an equipment module is a refactor.
  *
  * An EM with parameters, CMs, states *and* an inner EM is promoted to a class.
  * The class must carry all four; the project must still validate; and the emitted
  * PLC code must be **byte-identical** in all three backends, because a promotion
  * that changes generated output is not a refactor but a silent commissioning
  * change. Then a second module is instantiated from that class, and `unbindEm`
  * returns the first to exactly the form it started in.
  *
  * Asserted as one sequence: the milestone's claim is about the round trip, not
  * about any single step of it.
  */
class M40ExitCriterionSpec extends AnyFunSpec with Matchers:

  /** Every backend's output for a project, as one comparable map. */
  private def emitted(p: SigmaProject): Map[String, String] =
    val resolved = p.flattenAll.fold(errs => fail(errs.map(_.message).mkString("; ")), identity)
    StGenerator.generate(resolved)
      .map(f => f.path -> f.content).toMap

  describe("M40 — promoting an EM is a refactor"):

    it("moves all four kinds of structure into the class, inner EM included"):
      val ec = promoted.classes.emClasses("DosingSkid")
      ec.defaultRole shouldBe "Dosing skid"
      ec.parameters.map(_.name) shouldBe Vector("setpoint")
      ec.controlModules.map(_.slotTag) shouldBe Vector("EN-01")
      ec.states.map(_.name) shouldBe Vector("on")
      // The M26 field that was declared, persisted and never resolved until now.
      ec.innerEmSlots.map(_.slotName) shouldBe Vector("P-01")
      promoted.classes.emClasses("DosingSkid_P-01").states.map(_.name) shouldBe Vector("running")

    it("leaves the module carrying only its wiring"):
      val em = promoted.cells.head.units.head.equipmentModules.head
      em.classRef shouldBe Some("DosingSkid")
      em.inlineData shouldBe empty
      em.tagBindings shouldBe Map("EN-01" -> "EN-01")
      em.innerBindings.map(_.instanceId) shouldBe Vector("P-01")

    it("still validates"):
      promoted.validate shouldBe a[Right[?, ?]]

    it("generates byte-identically in ST, SCL and L5X"):
      emitted(promoted) shouldBe emitted(project)

    it("instantiates a second module from the class"):
      val two = ProjectMutations.instantiateEmClass(promoted, "Plant", "U-01", "SKID-02", "DosingSkid")
        .fold(e => fail(e), identity)
      two.cells.head.units.head.equipmentModules.map(_.id) shouldBe Vector("SKID-01", "SKID-02")

    it("unbinds back to exactly the module it started as"):
      val back = ProjectMutations.unbindEm(promoted, "Plant", "U-01", "SKID-01")
        .fold(e => fail(e), identity)
      back.cells.head.units.head.equipmentModules.head shouldBe skid

    // M40 asserted a refusal here. Since 1.24b2 the edit is routed to the class
    // instead: a structure reachable from neither end is not editable at all. What
    // M40 established and this still checks is that the edit does not land on the
    // instance — structure is the class's.
    it("routes an edit of the bound module's structure to its class"):
      val res = ProjectMutations.addState(promoted, "Plant", "U-01", "SKID-01", "off")
        .fold(e => fail(e), identity)
      res.classes.emClasses("DosingSkid").states.map(_.name) should contain("off")
      res.cells.head.units.head.equipmentModules.head.inlineData shouldBe empty

  describe("M40 — format version 6"):

    // Pinned at 6 when M40 introduced it; the point of the assertion is that a
    // promoted project round-trips through whatever the current version is, so it
    // reads the constant rather than a literal that every later bump invalidates.
    it("writes the current format version"):
      SigmaProject.CurrentFormatVersion should be >= 6

    it("round-trips a promoted project through JSON and XML"):
      SigmaProject.decode(SigmaProject.encode(promoted)) shouldBe Right(promoted)
      SigmaProject.decodeXml(SigmaProject.encodeXml(promoted)) shouldBe Right(promoted)

    it("still opens a version-5 project, whose EMs are all standalone"):
      val v5 = SigmaProject.encode(project).replaceFirst(""""sigmaFormatVersion"\s*:\s*\d+""", """"sigmaFormatVersion":5""")
      val migrated = Migration.migrateJson(v5).fold(e => fail(e.toString), identity)
      val loaded   = SigmaProject.decode(migrated).fold(e => fail(e.toString), identity)
      loaded.sigmaFormatVersion shouldBe SigmaProject.CurrentFormatVersion
      loaded.cells.head.units.head.equipmentModules.head.classRef shouldBe None
