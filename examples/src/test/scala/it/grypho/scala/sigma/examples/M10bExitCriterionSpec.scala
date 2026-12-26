package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.cli.{Repl, ReplSession}
import it.grypho.scala.sigma.core.behavior.Validate as CoreValidate
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.charset.StandardCharsets
import java.nio.file.Files

/** M10b exit criterion — verifies the REPL mutation commands backed by the
  * [[it.grypho.scala.sigma.hmi.project.ProjectMutations]] layer.
  *
  * All tests are driven through [[Repl.processLine]] / [[ReplSession]] so no
  * stdin/stdout wiring is needed.  The reference project
  * [[ReferenceProjectExtended.tank]] is used throughout (tank_cell / TK-01 /
  * EM-01-01…03).
  *
  * Exit criterion: `rename cell`, `rename em`, and `set description` wired to
  * `ProjectMutations`; failed mutations preserve session state; `undo` reverts
  * the last successful mutation; `sbt test` green.
  */
class M10bExitCriterionSpec extends AnyFunSpec with Matchers:

  private val project    = SigmaProject(cells = Vector(ReferenceProjectExtended.tank))
  private val loaded     = ReplSession(project = Some(project))

  private def cell(s: ReplSession) = s.project.get.cells.head
  private def unit(s: ReplSession) = cell(s).units.head
  private def em01(s: ReplSession) = unit(s).equipmentModules.find(_.id == "EM-01-01").get

  private def assertValid(s: ReplSession): Unit =
    val proj = s.project.getOrElse(fail("no project in session"))
    proj.cells.foreach(c => assert(CoreValidate.processCell(c).isRight, s"cell ${c.name} failed validation"))

  private def line(cmd: String, s: ReplSession): ReplSession =
    Repl.processLine(cmd, s).getOrElse(fail(s"command '$cmd' returned None — should not exit"))

  // ── rename cell ──────────────────────────────────────────────────────────────

  describe("rename cell"):

    it("returns an updated session with the new cell name"):
      val s = line("rename cell tank_cell tank_cell_v2", loaded)
      cell(s).name shouldBe "tank_cell_v2"

    it("returned project passes validation"):
      val s = line("rename cell tank_cell renamed_cell", loaded)
      assertValid(s)

    it("pushes the previous project onto the undo stack"):
      val s = line("rename cell tank_cell rc2", loaded)
      s.history should have length 1
      s.history.head.cells.head.name shouldBe "tank_cell"

    it("rejects renaming to an already-existing name (session unchanged)"):
      val s = line("rename cell tank_cell tank_cell", loaded)
      s shouldBe loaded

    it("rejects renaming a non-existent cell (session unchanged)"):
      val s = line("rename cell no_such_cell new_name", loaded)
      s shouldBe loaded

  // ── rename em ────────────────────────────────────────────────────────────────

  describe("rename em"):

    it("returns an updated session with the renamed EM"):
      val s = line("rename em tank_cell TK-01 EM-01-01 EM-01-01-NEW", loaded)
      unit(s).equipmentModules.map(_.id) should contain ("EM-01-01-NEW")

    it("returned project passes validation"):
      val s = line("rename em tank_cell TK-01 EM-01-02 EM-01-02b", loaded)
      assertValid(s)

    it("pushes the previous project onto the undo stack"):
      val s = line("rename em tank_cell TK-01 EM-01-03 EM-01-03b", loaded)
      s.history should have length 1

    it("rejects renaming a non-existent EM (session unchanged)"):
      val s = line("rename em tank_cell TK-01 EM-99-99 EM-99-99b", loaded)
      s shouldBe loaded

  // ── set description cell ─────────────────────────────────────────────────────

  describe("set description cell"):

    it("updates the cell role"):
      val s = line("set description cell tank_cell Primary mixing tank", loaded)
      cell(s).role shouldBe "Primary mixing tank"

    it("returned project passes validation"):
      val s = line("set description cell tank_cell Role text", loaded)
      assertValid(s)

    it("supports multi-word descriptions (space-joined)"):
      val s = line("set description cell tank_cell Word one two three", loaded)
      cell(s).role shouldBe "Word one two three"

    it("pushes the previous project onto the undo stack"):
      val s = line("set description cell tank_cell New role", loaded)
      s.history should have length 1

  // ── set description unit ─────────────────────────────────────────────────────

  describe("set description unit"):

    it("updates the unit role"):
      val s = line("set description unit tank_cell TK-01 Stirred-tank reactor", loaded)
      unit(s).role shouldBe "Stirred-tank reactor"

    it("returned project passes validation"):
      val s = line("set description unit tank_cell TK-01 New unit role", loaded)
      assertValid(s)

  // ── set description em ───────────────────────────────────────────────────────

  describe("set description em"):

    it("updates the EM role"):
      val s = line("set description em tank_cell TK-01 EM-01-01 Electric heater", loaded)
      unit(s).equipmentModules.find(_.id == "EM-01-01").get.role shouldBe "Electric heater"

    it("returned project passes validation"):
      val s = line("set description em tank_cell TK-01 EM-01-02 Agitator drive", loaded)
      assertValid(s)

  // ── add cm ───────────────────────────────────────────────────────────────────

  describe("add cm"):

    it("adds a CM and grows the EM's control-module count"):
      val before = em01(loaded).controlModules.size
      val s      = line("add cm tank_cell TK-01 EM-01-01 AI PT-01-99 Aux pressure", loaded)
      em01(s).controlModules.size shouldBe before + 1

    it("returned project passes validation"):
      val s = line("add cm tank_cell TK-01 EM-01-01 DO SOL-01-99 Solenoid", loaded)
      assertValid(s)

    it("pushes previous project onto undo stack"):
      val s = line("add cm tank_cell TK-01 EM-01-01 AI FT-01-99 Flow", loaded)
      s.history should have length 1

    it("rejects adding a CM with a duplicate tag (session unchanged)"):
      val s = line("add cm tank_cell TK-01 EM-01-01 AI TT-01-01-01 dup", loaded)
      s shouldBe loaded

    it("rejects an unknown CM type (session unchanged)"):
      val s = line("add cm tank_cell TK-01 EM-01-01 XYZ BAD-01 bad", loaded)
      s shouldBe loaded

  // ── remove cm ────────────────────────────────────────────────────────────────

  describe("remove cm"):

    it("removes a CM and shrinks the EM's control-module count"):
      // Add a fresh CM so we can remove it without validation concerns
      val s1 = line("add cm tank_cell TK-01 EM-01-01 AI TEMP-PROBE-99 spare", loaded)
      val before = em01(s1).controlModules.size
      val s2 = line("remove cm tank_cell TK-01 EM-01-01 TEMP-PROBE-99", s1)
      em01(s2).controlModules.size shouldBe before - 1

    it("returned project passes validation"):
      val s1 = line("add cm tank_cell TK-01 EM-01-01 DO SOL-SPARE-99 Spare solenoid", loaded)
      val s2 = line("remove cm tank_cell TK-01 EM-01-01 SOL-SPARE-99", s1)
      assertValid(s2)

    it("rejects removing a non-existent tag (session unchanged)"):
      val before = loaded.history.size
      val s = line("remove cm tank_cell TK-01 EM-01-01 NO-SUCH-TAG", loaded)
      s.project shouldBe loaded.project
      s.history.size shouldBe before

  // ── undo ─────────────────────────────────────────────────────────────────────

  describe("undo"):

    it("reverts the last mutation"):
      val s1 = line("rename cell tank_cell temp_name", loaded)
      val s2 = line("undo", s1)
      cell(s2).name shouldBe "tank_cell"

    it("undo clears the last history entry"):
      val s1 = line("rename cell tank_cell temp_name", loaded)
      val s2 = line("undo", s1)
      s2.history shouldBe empty

    it("undo twice reverts two mutations in order"):
      val s1 = line("rename cell tank_cell name_a", loaded)
      val s2 = line("rename cell name_a name_b", s1)
      val s3 = line("undo", s2)
      cell(s3).name shouldBe "name_a"
      val s4 = line("undo", s3)
      cell(s4).name shouldBe "tank_cell"

    it("undo with no history leaves session unchanged"):
      val s = line("undo", loaded)
      s shouldBe loaded

  // ── error handling ────────────────────────────────────────────────────────────

  describe("error handling"):

    it("mutation without a loaded project leaves session unchanged"):
      val empty = ReplSession()
      val s = line("rename cell tank_cell foo", empty)
      s shouldBe empty

    it("failed mutation leaves the project unchanged"):
      val s = line("rename cell no_such_cell something", loaded)
      s.project shouldBe loaded.project

    it("failed mutation does not push to history"):
      val s = line("rename cell no_such_cell something", loaded)
      s.history shouldBe empty

  // ── help text coverage ────────────────────────────────────────────────────────

  describe("replHelpText"):

    it("covers rename"):
      Repl.replHelpText should include("rename")

    it("covers set description"):
      Repl.replHelpText should include("set description")

    it("covers add cm"):
      Repl.replHelpText should include("add cm")

    it("covers remove cm"):
      Repl.replHelpText should include("remove cm")

    it("covers undo"):
      Repl.replHelpText should include("undo")
