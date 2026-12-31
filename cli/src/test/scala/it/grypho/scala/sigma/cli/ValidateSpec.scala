package it.grypho.scala.sigma.cli

import it.grypho.scala.sigma.core.behavior.{Validate as _, *}
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

class ValidateSpec extends AnyFunSpec with Matchers:

  // ── Helpers ────────────────────────────────────────────────────────────────

  /** Captures everything printed to stdout during `body`. */
  private def captureOut(body: => Unit): String =
    val baos = new ByteArrayOutputStream()
    val ps   = new PrintStream(baos, true, "UTF-8")
    Console.withOut(ps)(body)
    ps.flush()
    baos.toString("UTF-8")

  /** `body`'s value, its console output discarded. */
  private def captureOutValue[A](body: => A): A =
    var a: Option[A] = None
    captureOut { a = Some(body) }
    a.getOrElse(fail("no value"))

  /** Writes `content` to a temp file and returns its path. */
  private def writeTempFile(content: String): Path =
    val p = Files.createTempFile("sigma-validate-test", ".sigma")
    Files.writeString(p, content, StandardCharsets.UTF_8)
    p

  // A valid minimal project: one cell, one unit, no interlock cross-refs
  private val validJson =
    """|{
       |  "sigmaFormatVersion": 1,
       |  "sigmaVersion": "test",
       |  "cells": [{
       |    "name": "test_cell",
       |    "role": "test",
       |    "units": [{
       |      "id": "TK-01",
       |      "role": "tank",
       |      "conditions": {"byName": {}},
       |      "equipmentModules": [{
       |        "id": "EM-01",
       |        "role": "heater",
       |        "parameters": [],
       |        "controlModules": [
       |          {"cmType":"AI","tag":"TT-01","description":"temperature","interlock":{"name":"__always_true__"}}
       |        ],
       |        "states": []
       |      }],
       |      "phases": {"kind":"StateMachine","phases":[]}
       |    }]
       |  }],
       |  "platform": null,
       |  "binding": null
       |}""".stripMargin

  // Invalid: CM interlock references a condition that is absent from the catalog
  private val invalidJson =
    """|{
       |  "sigmaFormatVersion": 1,
       |  "sigmaVersion": "test",
       |  "cells": [{
       |    "name": "test_cell",
       |    "role": "test",
       |    "units": [{
       |      "id": "TK-01",
       |      "role": "tank",
       |      "conditions": {"byName": {}},
       |      "equipmentModules": [{
       |        "id": "EM-01",
       |        "role": "heater",
       |        "parameters": [],
       |        "controlModules": [
       |          {"cmType":"AI","tag":"TT-01","description":"temperature","interlock":{"name":"nonexistent_condition"}}
       |        ],
       |        "states": []
       |      }],
       |      "phases": {"kind":"StateMachine","phases":[]}
       |    }]
       |  }],
       |  "platform": null,
       |  "binding": null
       |}""".stripMargin

  // ── Missing / bad arguments ────────────────────────────────────────────────

  describe("Validate.run — argument handling"):

    it("returns 1 when no argument is given"):
      Validate.run(Array.empty) shouldBe 1

    it("prints an error message when no argument is given"):
      val out = captureOut(Validate.run(Array.empty))
      out should include("[validate] ERROR")

    it("returns 1 for a non-existent file"):
      Validate.run(Array("/no/such/file.sigma")) shouldBe 1

    it("prints 'file not found' for a non-existent file"):
      val out = captureOut(Validate.run(Array("/no/such/file.sigma")))
      out should include("file not found")

    it("returns 1 for malformed JSON"):
      val f = writeTempFile("{ not valid json !!!")
      try Validate.run(Array(f.toAbsolutePath.toString)) shouldBe 1
      finally Files.deleteIfExists(f)

    it("prints an error message for malformed JSON"):
      val f = writeTempFile("{ not valid json !!!")
      try
        val out = captureOut(Validate.run(Array(f.toAbsolutePath.toString)))
        out should include("[validate] ERROR")
      finally Files.deleteIfExists(f)

  // ── Valid project ──────────────────────────────────────────────────────────

  describe("Validate.run — valid project"):

    it("returns 0 for a structurally valid project"):
      val f = writeTempFile(validJson)
      try Validate.run(Array(f.toAbsolutePath.toString)) shouldBe 0
      finally Files.deleteIfExists(f)

    it("prints OK when the project has no errors"):
      val f = writeTempFile(validJson)
      try
        val out = captureOut(Validate.run(Array(f.toAbsolutePath.toString)))
        out should include("OK")
      finally Files.deleteIfExists(f)

    it("notes an exit that has no effect, and still returns 0 (F_0091)"):
      val fill = Phase.empty("fill").withSlot("completing", PhaseSlot.Machine(Vector(SubStatus("a")),
        Vector(Transition(ConditionRef.AlwaysTrue, TransitionTarget.ToOuterState("aborting")))))
      val project = SigmaProject(cells = Vector(ProcessCell("C", "c", Vector(ProcessUnit("U1", "u",
        ConditionCatalog(Map.empty), Vector.empty, Phases(PhaseModelKind.StateMachine, Vector(fill)))))))
      var rc  = -1
      val out = captureOut { rc = Validate.report(project, "validate") }
      rc shouldBe 0
      out should include("[validate] OK")
      out should include("[validate] NOTE: cell 'C' / unit 'U1' / phase 'fill' / completing")

  // ── Invalid project (structural errors) ───────────────────────────────────

  describe("Validate.run — invalid project"):

    it("returns 1 when a CM interlock references a missing condition"):
      val f = writeTempFile(invalidJson)
      try Validate.run(Array(f.toAbsolutePath.toString)) shouldBe 1
      finally Files.deleteIfExists(f)

    it("prints ERROR prefix for each validation error"):
      val f = writeTempFile(invalidJson)
      try
        val out = captureOut(Validate.run(Array(f.toAbsolutePath.toString)))
        out should include("[validate] ERROR:")
      finally Files.deleteIfExists(f)

    it("names the missing condition in the error message"):
      val f = writeTempFile(invalidJson)
      try
        val out = captureOut(Validate.run(Array(f.toAbsolutePath.toString)))
        out should include("nonexistent_condition")
      finally Files.deleteIfExists(f)

  // ── project folders (SIGMA D_0040) ───────────────────────────────────────────────
  // `validate` read its argument as a file, so the project folder every other command
  // takes — and `sigma new` creates — ended in an uncaught FileNotFoundException.

  describe("Validate.run — a project folder"):

    /** A folder named `name` holding `<name>.json` with `content`. */
    def folder(name: String, content: Option[String]): Path =
      val dir = Files.createTempDirectory("sigma-validate-test").resolve(name)
      Files.createDirectories(dir)
      content.foreach(c => Files.writeString(dir.resolve(s"$name.json"), c, StandardCharsets.UTF_8))
      dir

    it("validates the folder's project and exits 0"):
      val dir = folder("Demo", Some(validJson))
      var rc  = -1
      val out = captureOut { rc = Validate.run(Array(dir.toString)) }
      rc shouldBe 0
      out should include("[validate] OK")

    it("reports the folder's validation errors and exits 1"):
      val dir = folder("Demo", Some(invalidJson))
      var rc  = -1
      val out = captureOut { rc = Validate.run(Array(dir.toString)) }
      rc shouldBe 1
      out should include("nonexistent_condition")

    it("exits 1 with the choices, not an exception, for a folder without its project file"):
      val dir = folder("Empty", None)
      var rc  = -1
      val out = captureOut { noException should be thrownBy { rc = Validate.run(Array(dir.toString)) } }
      rc shouldBe 1
      out should include("--create")

  describe("ProjectArg.open — a legacy single file (SIGMA D_0040)"):

    it("migrates it to the current format version, as a folder's project is"):
      val f = writeTempFile(validJson)   // format version 1
      try
        val opened = captureOutValue(ProjectArg.open(f, Array.empty, "test"))
        opened.map(_.project.sigmaFormatVersion) shouldBe
          Some(SigmaProject.CurrentFormatVersion)
      finally Files.deleteIfExists(f)

  // ── class-catalog findings (1.8) ───────────────────────────────────────────

  describe("Validate.run — class catalog"):

    /** `validJson` plus a class catalog whose EM slot names a class that does not exist. */
    val danglingEmClassJson = validJson.replace(
      """  "platform": null,""",
      """  "classes": {
        |    "unitClasses": {"Tank": {"emSlots": [{"slotName":"inlet","emClassName":"GhostEmClass"}]}},
        |    "emClasses": {}
        |  },
        |  "platform": null,""".stripMargin)

    it("reports a dangling EM class reference that processCell alone cannot see"):
      val f = writeTempFile(danglingEmClassJson)
      try
        val out = captureOut(Validate.run(Array(f.toAbsolutePath.toString)))
        out should include("[validate] ERROR:")
        out should include("GhostEmClass")
      finally Files.deleteIfExists(f)

    it("exits non-zero for a dangling class reference"):
      val f = writeTempFile(danglingEmClassJson)
      try captureOut { Validate.run(Array(f.toAbsolutePath.toString)) shouldBe 1 }
      finally Files.deleteIfExists(f)

    it("still reports OK for a project with no class catalog"):
      val f = writeTempFile(validJson)
      try
        val out = captureOut(Validate.run(Array(f.toAbsolutePath.toString)))
        out should include("[validate] OK")
      finally Files.deleteIfExists(f)

  // ── --help flag ───────────────────────────────────────────────────────────

  describe("Validate.run --help"):

    it("returns 0 for --help"):
      Validate.run(Array("--help")) shouldBe 0

    it("does not throw for --help"):
      noException should be thrownBy Validate.run(Array("--help"))

    it("does not throw for -h"):
      noException should be thrownBy Validate.run(Array("-h"))

  // ── validateHelpText content ──────────────────────────────────────────────

  describe("Validate.validateHelpText"):

    it("documents the <project> argument, folder or file"):
      Validate.validateHelpText should include("<project>")
      Validate.validateHelpText should include("--create")

    it("lists exit status 0 and 1"):
      Validate.validateHelpText should include("0")
      Validate.validateHelpText should include("1")

    it("includes a usage example"):
      Validate.validateHelpText should include("sigma validate")

  // ── Main dispatch ─────────────────────────────────────────────────────────

  describe("Main.helpText after validate wiring"):

    it("mentions validate command"):
      Main.helpText should include("validate")

    it("mentions sigma validate --help in the footer"):
      Main.helpText should include("validate --help")
