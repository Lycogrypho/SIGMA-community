package it.grypho.scala.sigma.cli

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.StGenerator
import it.grypho.scala.sigma.persistence.*
import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

class ReverseSpec extends AnyFunSpec with Matchers:

  // ── Helpers ────────────────────────────────────────────────────────────────

  private def captureOut(body: => Unit): String =
    val baos = new ByteArrayOutputStream()
    val ps   = new PrintStream(baos, true, "UTF-8")
    Console.withOut(ps)(body)
    ps.flush()
    baos.toString("UTF-8")

  private def writeTempFile(content: String, suffix: String = ".tmp"): Path =
    val p = Files.createTempFile("sigma-reverse-test", suffix)
    Files.writeString(p, content, StandardCharsets.UTF_8)
    p

  // ── Fixtures ───────────────────────────────────────────────────────────────

  private val openState   = State("open",   Vector.empty)
  private val closedState = State("closed", Vector.empty)
  private val em01 = EquipmentModule("EM-01", "Valve", states = Vector(openState, closedState))

  private val fillPhase = Phase("fill",
    execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("open")))),
    aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("closed"))))
  )

  private val testUnit = ProcessUnit(
    "U-01", "Tank",
    ConditionCatalog(Map.empty),
    Vector(em01),
    Phases(PhaseModelKind.StateMachine, Vector(fillPhase))
  )

  private val testProject = SigmaProject(
    cells = Vector(ProcessCell("Plant", "Plant", Vector(testUnit)))
  )

  private val testProjectJson = SigmaProject.encode(testProject, indent = 2)

  // ST content from StGenerator (canonical format the parser understands)
  private def phaseStContent(project: SigmaProject): String =
    StGenerator.generate(project)
      .find(_.path.endsWith("phase_U_01_fill.st"))  // SIGMA F_0110 — the file carries its unit
      .getOrElse(fail("phase_U_01_fill.st not found in generated output"))
      .content

  private val originalSt: String = phaseStContent(testProject)

  // Simulate editing: change execute slot from "open" to "closed"
  private val editedSt: String = originalSt.replace(
    "U_01_EM_01.State := 0;  (* open *)",
    "U_01_EM_01.State := 1;  (* closed *)"
  )

  // ── Argument handling ─────────────────────────────────────────────────────

  describe("Reverse.run — argument handling"):

    it("prints an error and help when no arguments are given"):
      val out = captureOut(Reverse.run(Array.empty))
      out should include("[reverse] ERROR")
      out should include("sigma reverse")

    it("prints an error when only the project file is given (no ST file)"):
      val out = captureOut(Reverse.run(Array("project.json")))
      out should include("[reverse] ERROR")

    it("prints an error when the project file does not exist"):
      val out = captureOut(Reverse.run(Array("/no/such/project.json", "phase_fill.st")))
      out should include("[reverse] ERROR")

    it("prints an error when an ST file does not exist"):
      val projectFile = writeTempFile(testProjectJson, ".json")
      try
        val out = captureOut(Reverse.run(Array(projectFile.toString, "/no/such/phase.st")))
        out should include("[reverse] ERROR")
      finally Files.deleteIfExists(projectFile)

    it("prints an error when the project JSON is malformed"):
      val projectFile = writeTempFile("{ not valid json !!!", ".json")
      val stFile      = writeTempFile(editedSt, ".st")
      try
        val out = captureOut(Reverse.run(Array(projectFile.toString, stFile.toString)))
        out should include("[reverse] ERROR")
      finally
        Files.deleteIfExists(projectFile)
        Files.deleteIfExists(stFile)

    it("prints an error when the project has multiple cells and --cell is omitted"):
      val multiCellProject = testProject.copy(cells = testProject.cells :+
        ProcessCell("Cell2", "Cell2", Vector.empty))
      val projectFile = writeTempFile(SigmaProject.encode(multiCellProject, indent = 2), ".json")
      val stFile      = writeTempFile(editedSt, ".st")
      try
        val out = captureOut(Reverse.run(Array(projectFile.toString, stFile.toString)))
        out should include("[reverse] ERROR")
        out should include("--cell")
      finally
        Files.deleteIfExists(projectFile)
        Files.deleteIfExists(stFile)

  // ── No changes ────────────────────────────────────────────────────────────

  describe("Reverse.run — no changes"):

    it("prints 'No changes detected' when the ST file matches the project"):
      val projectFile = writeTempFile(testProjectJson, ".json")
      val stFile      = writeTempFile(originalSt, ".st")
      try
        val out = captureOut(Reverse.run(Array(projectFile.toString, stFile.toString)))
        out should include("No changes detected")
      finally
        Files.deleteIfExists(projectFile)
        Files.deleteIfExists(stFile)

    it("does not modify the project file when there are no changes"):
      val projectFile = writeTempFile(testProjectJson, ".json")
      val stFile      = writeTempFile(originalSt, ".st")
      try
        val before = Files.readString(projectFile)
        captureOut(Reverse.run(Array(projectFile.toString, stFile.toString)))
        Files.readString(projectFile) shouldBe before
      finally
        Files.deleteIfExists(projectFile)
        Files.deleteIfExists(stFile)

  // ── Successful round-trip ─────────────────────────────────────────────────

  describe("Reverse.run — successful change"):

    it("updates the execute slot assignment in the saved project file"):
      val projectFile = writeTempFile(testProjectJson, ".json")
      val stFile      = writeTempFile(editedSt, ".st")
      val bakFile     = Path.of(projectFile.toString + ".bak")
      try
        captureOut(Reverse.run(Array(projectFile.toString, stFile.toString)))
        val saved = SigmaProject.decode(Files.readString(projectFile)).toOption
          .getOrElse(fail("saved project is not valid JSON"))
        val execSlot = saved.cells.head.units.head.phases.phases.head.execute
        execSlot shouldBe PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("closed"))))
      finally
        Files.deleteIfExists(projectFile)
        Files.deleteIfExists(bakFile)
        Files.deleteIfExists(stFile)

    it("creates a .bak backup of the original file"):
      val projectFile = writeTempFile(testProjectJson, ".json")
      val stFile      = writeTempFile(editedSt, ".st")
      val bakFile     = Path.of(projectFile.toString + ".bak")
      try
        captureOut(Reverse.run(Array(projectFile.toString, stFile.toString)))
        bakFile.toFile.exists() shouldBe true
      finally
        Files.deleteIfExists(projectFile)
        Files.deleteIfExists(bakFile)
        Files.deleteIfExists(stFile)

    it("prints the delta line for the changed assignment"):
      val projectFile = writeTempFile(testProjectJson, ".json")
      val stFile      = writeTempFile(editedSt, ".st")
      val bakFile     = Path.of(projectFile.toString + ".bak")
      try
        val out = captureOut(Reverse.run(Array(projectFile.toString, stFile.toString)))
        out should include("[~] fill/execute/EM-01: open → closed")
      finally
        Files.deleteIfExists(projectFile)
        Files.deleteIfExists(bakFile)
        Files.deleteIfExists(stFile)

    it("prints validation success"):
      val projectFile = writeTempFile(testProjectJson, ".json")
      val stFile      = writeTempFile(editedSt, ".st")
      val bakFile     = Path.of(projectFile.toString + ".bak")
      try
        val out = captureOut(Reverse.run(Array(projectFile.toString, stFile.toString)))
        out should include("passes validation")
      finally
        Files.deleteIfExists(projectFile)
        Files.deleteIfExists(bakFile)
        Files.deleteIfExists(stFile)

  // ── Two instances of one class (SIGMA F_0130) ────────────────────────────────────────

  describe("Reverse.run — two instances of one unit class"):

    // An edit lands in the class; given both instances' files, the unedited one used to be
    // applied after the edited one and put the class back.
    it("keeps an edit from the first file when the second is unedited"):
      val tank = UnitClass(
        emSlots = Vector(EmSlot("inlet", "Valve")),
        phases  = Phases(PhaseModelKind.StateMachine, Vector(Phase("fill",
          execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("inlet"), StateRef("open")))),
          aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("inlet"), StateRef("closed"))))))))
      def instance(id: String, tag: String) = ProcessUnit(id, "Tank", ConditionCatalog(Map.empty),
        Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty), classRef = Some("Tank"),
        emBindings = Vector(EmBinding("inlet", "EM-01", "Inlet", Map("cmd" -> tag), Map.empty)))
      val project = SigmaProject(
        cells   = Vector(ProcessCell("Plant", "Plant", Vector(instance("U-01", "XV-01"), instance("U-02", "XV-02")))),
        classes = ClassCatalog(
          emClasses   = Map("Valve" -> EmClass(defaultRole = "Valve",
            controlModules = Vector(CmShape(CmType.DO, "cmd", "valve")), states = Vector(openState, closedState))),
          unitClasses = Map("Tank" -> tank)))
      val generated = StGenerator.generate(project.flattenAll.fold(es => fail(s"$es"), identity))
      def phaseOf(unit: String) = generated.find(_.path.endsWith(s"phase_${unit}_fill.st"))
        .getOrElse(fail(s"no phase file for $unit")).content
      val edited = phaseOf("U_01").replace("U_01_EM_01.State := 0;  (* open *)", "U_01_EM_01.State := 1;  (* closed *)")
      edited.contains("(* closed *)") shouldBe true

      val projectFile = writeTempFile(SigmaProject.encode(project, indent = 2), ".json")
      val first       = writeTempFile(edited, ".st")
      val second      = writeTempFile(phaseOf("U_02"), ".st")
      val bakFile     = Path.of(projectFile.toString + ".bak")
      try
        val out = captureOut(Reverse.run(Array(projectFile.toString, first.toString, second.toString)))
        out should include("1 assignment(s) changed")
        val saved = SigmaProject.decode(Files.readString(projectFile)).toOption
          .getOrElse(fail("saved project is not valid JSON"))
        saved.classes.unitClasses("Tank").phases.phases.head.execute shouldBe
          PhaseSlot.Flat(Vector(DeviceStatus(EmRef("inlet"), StateRef("closed"))))
      finally
        Files.deleteIfExists(projectFile)
        Files.deleteIfExists(bakFile)
        Files.deleteIfExists(first)
        Files.deleteIfExists(second)

  // ── --dry-run ─────────────────────────────────────────────────────────────

  describe("Reverse.run — dry-run mode"):

    it("prints the delta but does not modify the project file"):
      val projectFile = writeTempFile(testProjectJson, ".json")
      val stFile      = writeTempFile(editedSt, ".st")
      try
        val before = Files.readString(projectFile)
        val out    = captureOut(Reverse.run(Array(projectFile.toString, stFile.toString, "--dry-run")))
        out should include("[~]")
        out should include("dry-run")
        Files.readString(projectFile) shouldBe before
      finally
        Files.deleteIfExists(projectFile)
        Files.deleteIfExists(stFile)

  // ── --out flag ────────────────────────────────────────────────────────────

  describe("Reverse.run — --out flag"):

    it("writes the updated project to the specified output path"):
      val projectFile = writeTempFile(testProjectJson, ".json")
      val stFile      = writeTempFile(editedSt, ".st")
      val outFile     = Files.createTempFile("sigma-reverse-out", ".json")
      try
        captureOut(Reverse.run(Array(projectFile.toString, stFile.toString, "--out", outFile.toString)))
        val saved = SigmaProject.decode(Files.readString(outFile)).toOption
          .getOrElse(fail("output project is not valid JSON"))
        val execSlot = saved.cells.head.units.head.phases.phases.head.execute
        execSlot shouldBe PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("closed"))))
      finally
        Files.deleteIfExists(projectFile)
        Files.deleteIfExists(stFile)
        Files.deleteIfExists(outFile)

    it("does not create a .bak file when writing to a different path"):
      val projectFile = writeTempFile(testProjectJson, ".json")
      val stFile      = writeTempFile(editedSt, ".st")
      val outFile     = Files.createTempFile("sigma-reverse-out", ".json")
      val bakFile     = Path.of(projectFile.toString + ".bak")
      try
        captureOut(Reverse.run(Array(projectFile.toString, stFile.toString, "--out", outFile.toString)))
        bakFile.toFile.exists() shouldBe false
      finally
        Files.deleteIfExists(projectFile)
        Files.deleteIfExists(stFile)
        Files.deleteIfExists(outFile)

  // ── --help ────────────────────────────────────────────────────────────────

  describe("Reverse.run — help"):

    it("does not throw for --help"):
      noException should be thrownBy Reverse.run(Array("--help"))

    it("does not throw for -h"):
      noException should be thrownBy Reverse.run(Array("-h"))

    it("reverseHelpText documents the <project-file> argument"):
      Reverse.reverseHelpText should include("<project-file>")

    it("reverseHelpText documents --dry-run"):
      Reverse.reverseHelpText should include("--dry-run")

    it("reverseHelpText documents --cell"):
      Reverse.reverseHelpText should include("--cell")

    it("reverseHelpText documents --out"):
      Reverse.reverseHelpText should include("--out")

  // ── Main dispatch ─────────────────────────────────────────────────────────

  describe("Main dispatch"):

    it("routes 'reverse' to Reverse.run without throwing"):
      noException should be thrownBy Main.run(Array("reverse", "--help"))

    it("helpText mentions the reverse command"):
      Main.helpText should include("reverse")

    it("helpText documents --dry-run for the reverse command"):
      Main.helpText should include("--dry-run")

  // ── expandStFiles ─────────────────────────────────────────────────────────

  describe("Reverse.expandStFiles"):

    it("returns the path as-is for a plain file"):
      Reverse.expandStFiles(List("phase_fill.st")) shouldBe List("phase_fill.st")

    it("expands a directory to sorted phase_*.st files only"):
      val dir = Files.createTempDirectory("sigma-reverse-dir")
      val f1  = Files.createFile(dir.resolve("phase_fill.st"))
      val f2  = Files.createFile(dir.resolve("phase_drain.st"))
      val f3  = Files.createFile(dir.resolve("globals.st"))  // should be excluded
      try
        val result = Reverse.expandStFiles(List(dir.toString))
        result should contain(f2.toString)
        result should contain(f1.toString)
        result should not contain f3.toString
        result shouldBe sorted
      finally
        Files.deleteIfExists(f1); Files.deleteIfExists(f2); Files.deleteIfExists(f3)
        Files.deleteIfExists(dir)
