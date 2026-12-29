package it.grypho.scala.sigma.cli

import it.grypho.scala.sigma.persistence.{LayoutSidecar, ProjectFolder, SigmaProject}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.OptionValues.*
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.nio.file.{Files, Path}

/** M34.9 — the CLI's half of "a project is a folder".
  *
  * Two things are worth pinning. First, `sigma new` produces the whole shape, not
  * just a file — every later feature assumes the subfolders are there. Second,
  * [[ProjectArg]] resolves *both* shapes the same way for every command, since
  * `generate`, `reverse` and `ui` each used to carry their own extension branch
  * and could drift apart.
  *
  * The failure paths are tested too, which they could not be while `ProjectArg`
  * ended the process: a `sys.exit` inside a shared resolver took the whole test
  * JVM with it, and would take the REPL with it as well.
  */
class ProjectArgSpec extends AnyFunSpec with Matchers:

  private def tmp(prefix: String): Path = Files.createTempDirectory(prefix)

  private def project: SigmaProject = SigmaProject(cells = Vector.empty)

  /** Run `body` with stdout captured — these commands narrate, and the narration
    * is the only thing a user sees. */
  private def captured(body: => Unit): String =
    val buf = new ByteArrayOutputStream()
    Console.withOut(buf)(body)
    buf.toString

  describe("sigma new"):

    it("creates the folder, the model named after it, and the three subfolders"):
      val at  = tmp("cli-new")
      val out = captured(NewProject.run(Array("ColdStore", "--at", at.toString)))
      val dir = at.resolve("ColdStore")
      Files.exists(dir.resolve("ColdStore.json")) shouldBe true
      Files.isDirectory(dir.resolve(".sigma"))    shouldBe true
      Files.isDirectory(dir.resolve("assets"))    shouldBe true
      Files.isDirectory(dir.resolve("exports"))   shouldBe true
      SigmaProject.decode(Files.readString(dir.resolve("ColdStore.json"))).isRight shouldBe true
      // Says how to open what it just made — otherwise the folder is a dead end.
      out should include ("sigma ui")

    it("writes an empty sidecar, so a new folder is complete on disk"):
      val at = tmp("cli-new-sidecar")
      captured(NewProject.run(Array("Plant", "--at", at.toString)))
      Files.exists(at.resolve("Plant").resolve(".sigma").resolve("layout.json")) shouldBe true

    it("help documents the folder layout"):
      NewProject.helpText should include ("<name>.json")
      NewProject.helpText should include ("exports/")

  describe("ProjectArg.open"):

    it("opens a folder and reports it as one"):
      val dir = tmp("cli-arg-folder").resolve("Tank")
      Files.createDirectories(dir)
      Files.writeString(ProjectFolder.projectFile(dir), SigmaProject.encode(project))
      val opened = openOrFail(dir)
      opened.folder shouldBe Some(dir)
      opened.source shouldBe ProjectFolder.projectFile(dir)

    // An import has no folder, and that is the whole point: `generate` must not
    // invent an `exports/` next to a file the user never asked SIGMA to own.
    it("opens a legacy file as an import, with no folder"):
      val file = tmp("cli-arg-file").resolve("legacy.json")
      Files.writeString(file, SigmaProject.encode(project))
      val opened = openOrFail(file)
      opened.folder shouldBe None
      opened.exportsFor("st") shouldBe None

    it("reads a legacy .xml too"):
      val file = tmp("cli-arg-xml").resolve("legacy.xml")
      Files.writeString(file, SigmaProject.encodeXml(project))
      openOrFail(file).folder shouldBe None

    it("--create resolves a folder with no model"):
      val dir = tmp("cli-arg-create")
      val opened = openOrFail(dir, "--create")
      opened.folder shouldBe Some(dir)
      Files.exists(ProjectFolder.projectFile(dir)) shouldBe true

    it("--from adopts a named file, leaving the original in place"):
      val dir = tmp("cli-arg-from")
      val src = dir.resolve("other.json")
      Files.writeString(src, SigmaProject.encode(project))
      val out = new ByteArrayOutputStream()
      val opened = Console.withOut(out)(ProjectArg.open(dir, Array("--from", src.toString), "test")).value
      opened.folder shouldBe Some(dir)
      Files.exists(ProjectFolder.projectFile(dir)) shouldBe true
      Files.exists(src) shouldBe true
      out.toString should include ("copied")

    // "copied" would be a lie: an XML is decoded and re-written as JSON.
    it("--from says 'converted' for an .xml"):
      val dir = tmp("cli-arg-from-xml")
      val src = dir.resolve("legacy.xml")
      Files.writeString(src, SigmaProject.encodeXml(project))
      val out = new ByteArrayOutputStream()
      Console.withOut(out)(ProjectArg.open(dir, Array("--from", src.toString), "test"))
      out.toString should include ("converted")
      SigmaProject.decode(Files.readString(ProjectFolder.projectFile(dir))).isRight shouldBe true

    // These used to end the JVM. They return `None` now, which is what makes a
    // bad argument survivable in the REPL as well as in this spec.
    it("answers None for a file that is not there"):
      val missing = tmp("cli-arg-missing").resolve("nope.json")
      Console.withOut(new ByteArrayOutputStream())(
        ProjectArg.open(missing, Array.empty, "test")) shouldBe None

    it("answers None, and lists the candidates, for a folder with no model"):
      val dir = tmp("cli-arg-nomodel")
      Files.writeString(dir.resolve("stray.json"), SigmaProject.encode(project))
      val out = new ByteArrayOutputStream()
      Console.withOut(out)(ProjectArg.open(dir, Array.empty, "test")) shouldBe None
      out.toString should include ("stray.json")
      out.toString should include ("--create")
      Files.exists(ProjectFolder.projectFile(dir)) shouldBe false

    it("exports resolve inside the folder, per platform"):
      val dir = tmp("cli-arg-exports").resolve("Plant")
      Files.createDirectories(dir)
      Files.writeString(ProjectFolder.projectFile(dir), SigmaProject.encode(project))
      openOrFail(dir).exportsFor("tia") shouldBe Some(dir.resolve("exports").resolve("tia"))

  describe("command help texts describe the folder shape"):

    it("the top-level help lists 'new' and explains the missing-model flags"):
      Main.helpText should include ("new <name>")
      Main.helpText should include ("--create")
      Main.helpText should include ("--from <file>")

    it("generate documents the exports/ default"):
      Generate.generateHelpText should include ("exports/")

    it("ui documents both shapes"):
      Ui.uiHelpText should include ("project-folder")
      Ui.uiHelpText should include ("import")

    it("ui documents --opc-host and that --token does not cover it (SIGMA F_0078)"):
      Ui.uiHelpText should include ("--opc-host <addr>")
      Ui.uiHelpText should include ("--token does not cover it")

  /** Open quietly, failing the test rather than the assertion chain if the
    * argument was rejected — `None` there means a *different* bug. */
  private def openOrFail(path: Path, flags: String*): OpenedProject =
    Console.withOut(new ByteArrayOutputStream())(ProjectArg.open(path, flags.toArray, "test"))
      .getOrElse(fail(s"ProjectArg refused $path"))

  // SIGMA D_0040 — each command took "the first argument not starting with '-'", or (generate) the
  // last, so a flag's value became the project: `ui --port 9000` opened "9000", and
  // `generate <folder> --from <file>` generated the file instead of the folder.
  describe("ProjectArg.positional"):

    it("skips the value of every value-taking flag"):
      ProjectArg.positional(Array("--port", "9000", "--host", "0.0.0.0", "Plant")) shouldBe Some("Plant")
      ProjectArg.positional(Array("Plant", "--from", "old.json")) shouldBe Some("Plant")
      ProjectArg.positional(Array("--scenario", "fills", "Plant")) shouldBe Some("Plant")
      ProjectArg.positional(Array("--opc-host", "0.0.0.0", "Plant")) shouldBe Some("Plant")
      ProjectArg.positional(Array("--root", "projects", "--insecure", "Plant")) shouldBe Some("Plant")

    it("answers None when only flags and their values are given"):
      ProjectArg.positional(Array("--port", "9000")) shouldBe None

    it("is what generate takes as its project, with --from present"):
      val dir = tmp("cli-gen-from").resolve("Plant")
      Files.createDirectories(dir)
      ProjectFolder.save(dir, project, LayoutSidecar.empty)
      val out = tmp("cli-gen-from-out")
      captured {
        Generate.run(Array(dir.toString, "--from", "ignored.json", "--platform", "markdown", "--out", out.toString)) shouldBe 0
      }
