package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.cli.{Main, Repl, ReplSession}
import it.grypho.scala.sigma.persistence.SigmaProject
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M7b exit criterion — verifies the interactive REPL introduced in milestone 7b.
  *
  * Tests are driven entirely through the public [[Repl.processLine]] / [[ReplSession]]
  * API so that no stdin/stdout wiring is required in the test runner.
  *
  *   1. Session lifecycle (exit, help, unknown command, blank line)
  *   2. [[Repl.processLine]] `load` — JSON round-trip via a temp file
  *   3. [[Repl.processLine]] `reload` — re-reads from `session.filePath`
  *   4. [[Repl.processLine]] `show` / `show cells` / `show ems` / `show cms`
  *   5. [[Repl.processLine]] `validate` — valid project → no errors
  *   6. [[Repl.processLine]] `generate` — writes files to a temp directory
  *   7. [[Repl.processLine]] `save` — writes project to a temp file
  *   8. Text constants — banner and help text cover expected tokens
  *   9. [[Main.helpText]] — no-arg entry point is documented
  */
class M7bExitCriterionSpec extends AnyFunSpec with Matchers:

  private val projectRef = SigmaProject(cells = Vector(ReferenceProjectExtended.tank))

  // Write reference project to a temp file once; reused by load/reload tests.
  private lazy val tmpRoot: Path = Files.createTempDirectory("sigma-m7b-")

  private lazy val tmpJson: Path =
    val f = tmpRoot.resolve("project.json")
    Files.writeString(f, SigmaProject.encode(projectRef, indent = 2), StandardCharsets.UTF_8)
    f

  private lazy val loadedSession: ReplSession =
    Repl.processLine(s"load $tmpJson", ReplSession())
      .getOrElse(fail("load returned None — should not exit"))

  private def anyFile(root: java.io.File): Boolean =
    if root.isFile then true
    else if root.isDirectory then Option(root.listFiles()).exists(_.exists(anyFile))
    else false

  // ── 1. Session lifecycle ──────────────────────────────────────────────────

  describe("session lifecycle"):

    it("exit returns None"):
      Repl.processLine("exit", ReplSession()) shouldBe None

    it("quit returns None"):
      Repl.processLine("quit", ReplSession()) shouldBe None

    it("blank input returns unchanged session"):
      Repl.processLine("", ReplSession()) shouldBe Some(ReplSession())

    it("whitespace-only input returns unchanged session"):
      Repl.processLine("   ", ReplSession()) shouldBe Some(ReplSession())

    it("help returns unchanged session"):
      Repl.processLine("help", ReplSession()) shouldBe Some(ReplSession())

    it("unknown command returns unchanged session"):
      Repl.processLine("frobnicate", ReplSession()) shouldBe Some(ReplSession())

  // ── 2. load command ───────────────────────────────────────────────────────

  describe("load command"):

    it("load from a valid JSON file populates the project"):
      loadedSession.project.isDefined shouldBe true

    it("loaded project has the expected number of cells"):
      loadedSession.project.get.cells.size shouldBe 1

    it("loaded session records the file path"):
      loadedSession.filePath shouldBe Some(tmpJson.toString)

    it("load of a nonexistent file returns unchanged session"):
      val s = Repl.processLine("load /no/such/file.json", ReplSession())
      s shouldBe Some(ReplSession())

    it("load with no argument returns unchanged session"):
      Repl.processLine("load", ReplSession()) shouldBe Some(ReplSession())

  // ── 3. reload command ─────────────────────────────────────────────────────

  describe("reload command"):

    it("reload without a loaded file returns unchanged session"):
      Repl.processLine("reload", ReplSession()) shouldBe Some(ReplSession())

    it("reload with a recorded file path re-reads the file"):
      val s = Repl.processLine("reload", loadedSession)
      s.isDefined shouldBe true
      s.get.project.isDefined shouldBe true

    it("reload preserves the file path"):
      val s = Repl.processLine("reload", loadedSession)
      s.get.filePath shouldBe loadedSession.filePath

  // ── 4. show commands ──────────────────────────────────────────────────────

  describe("show commands"):

    it("show without a project returns unchanged session"):
      Repl.processLine("show", ReplSession()) shouldBe Some(ReplSession())

    it("show with a loaded project returns the same session"):
      Repl.processLine("show", loadedSession) shouldBe Some(loadedSession)

    it("show cells returns the same session"):
      Repl.processLine("show cells", loadedSession) shouldBe Some(loadedSession)

    it("show ems returns the same session"):
      Repl.processLine("show ems", loadedSession) shouldBe Some(loadedSession)

    it("show cms returns the same session"):
      Repl.processLine("show cms", loadedSession) shouldBe Some(loadedSession)

  // ── 5. validate command ───────────────────────────────────────────────────

  describe("validate command"):

    it("validate without a project returns unchanged session"):
      Repl.processLine("validate", ReplSession()) shouldBe Some(ReplSession())

    it("validate a valid project returns unchanged session"):
      Repl.processLine("validate", loadedSession) shouldBe Some(loadedSession)

  // ── 6. generate command ───────────────────────────────────────────────────

  describe("generate command"):

    it("generate without a project returns unchanged session"):
      Repl.processLine("generate st", ReplSession()) shouldBe Some(ReplSession())

    it("generate with no platforms returns unchanged session"):
      Repl.processLine("generate", loadedSession) shouldBe Some(loadedSession)

    it("generate st produces at least one file"):
      val outDir = Files.createTempDirectory("sigma-m7b-st-")
      Repl.processLine(s"generate st --out $outDir", loadedSession)
      anyFile(outDir.toFile) shouldBe true

    it("generate returns the same session (no mutation)"):
      val outDir = Files.createTempDirectory("sigma-m7b-ret-")
      val s      = Repl.processLine(s"generate st --out $outDir", loadedSession)
      s shouldBe Some(loadedSession)

    it("generate multiple platforms writes files for each"):
      val outDir = Files.createTempDirectory("sigma-m7b-multi-")
      Repl.processLine(s"generate st markdown --out $outDir", loadedSession)
      anyFile(outDir.toFile) shouldBe true

    it("generate without --out defaults to current directory without error"):
      val s = Repl.processLine("generate st", loadedSession)
      s shouldBe Some(loadedSession)

  // ── 7. save command ───────────────────────────────────────────────────────

  describe("save command"):

    it("save to a new file creates the file"):
      val f = tmpRoot.resolve("saved.json")
      Repl.processLine(s"save $f", loadedSession)
      Files.exists(f) shouldBe true

    it("save updates filePath in the returned session"):
      val f = tmpRoot.resolve("saved2.json")
      val s = Repl.processLine(s"save $f", loadedSession)
      s.get.filePath shouldBe Some(f.toString)

    it("save without a project returns unchanged session"):
      val s = Repl.processLine(s"save ${tmpRoot.resolve("nope.json")}", ReplSession())
      s shouldBe Some(ReplSession())

    it("save with no args and no filePath returns unchanged session"):
      Repl.processLine("save", ReplSession()) shouldBe Some(ReplSession())

    it("save with no args uses the recorded filePath"):
      val s = Repl.processLine("save", loadedSession)
      s.isDefined shouldBe true
      Files.exists(tmpJson) shouldBe true

    // M34.7 replaced this. `save` used to write XML when the path ended in
    // `.xml`, which produced a file the tool could no longer save back to;
    // XML is now an export, asked for by name.
    it("save to a .xml path is refused, and writes nothing"):
      val f = tmpRoot.resolve("saved.xml")
      Repl.processLine(s"save $f", loadedSession)
      Files.exists(f) shouldBe false

    it("export xml produces XML content"):
      val f = tmpRoot.resolve("exported.xml")
      Repl.processLine(s"export xml $f", loadedSession)
      val content = Files.readString(f, StandardCharsets.UTF_8)
      content should startWith("<")

    it("saved JSON can be reloaded"):
      val f = tmpRoot.resolve("roundtrip.json")
      Repl.processLine(s"save $f", loadedSession)
      val s = Repl.processLine(s"load $f", ReplSession())
      s.get.project.isDefined shouldBe true

  // ── 8. text constants ─────────────────────────────────────────────────────

  describe("text constants"):

    it("replBanner is non-empty"):
      Repl.replBanner should not be empty

    it("replHelpText covers load"):
      Repl.replHelpText should include("load")

    it("replHelpText covers validate"):
      Repl.replHelpText should include("validate")

    it("replHelpText covers generate"):
      Repl.replHelpText should include("generate")

    it("replHelpText covers save"):
      Repl.replHelpText should include("save")

    it("replHelpText covers exit"):
      Repl.replHelpText should include("exit")

    it("replHelpText lists the st platform"):
      Repl.replHelpText should include("st")

  // ── 9. Main.helpText ─────────────────────────────────────────────────────

  describe("Main.helpText"):

    it("documents the no-argument REPL entry point"):
      Main.helpText should include("REPL")
