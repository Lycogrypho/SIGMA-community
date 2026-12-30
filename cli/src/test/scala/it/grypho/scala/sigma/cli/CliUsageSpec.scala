package it.grypho.scala.sigma.cli

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.Comparator
import scala.util.Try

/** F_0032 — a command line that cannot mean what was typed is refused, not run on a default.
  *
  * `generate p --platform` generated `st`, `smoke-check --protcol modbus` checked OPC UA, and
  * `new ..` made a project of the parent folder. Every project path here is one that does not
  * exist, so a command that is not refused still ends: `ui` would otherwise serve until stopped.
  * Such a command exits 1 too, so each case asserts the message as well.
  */
class CliUsageSpec extends AnyFunSpec with Matchers:

  private val Missing = "/no/such/project"

  private def run(args: String*): (Int, String) =
    val buf  = new ByteArrayOutputStream()
    val code = Console.withOut(new PrintStream(buf, true, StandardCharsets.UTF_8))(Main.run(args.toArray))
    (code, buf.toString(StandardCharsets.UTF_8))

  private def refused(message: String, args: String*): Unit =
    withClue(args.mkString("sigma ", " ", ": ")) {
      val (code, out) = run(args*)
      out should include(s"[${args.head}] ERROR: $message")
      code shouldBe 1
    }

  private def withTempDir[A](body: Path => A): A =
    val dir = Files.createTempDirectory("sigma-usage-")
    try body(dir)
    finally Try(Files.walk(dir).sorted(Comparator.reverseOrder()).forEach(Files.delete(_)))

  /** Each command with the arguments it needs, none of which exists. */
  private val Commands: Vector[Vector[String]] = Vector(
    Vector("generate", Missing),
    Vector("validate", Missing),
    Vector("simulate", Missing),
    Vector("reverse", Missing, "phase_fill.st"),
    Vector("import-pid", "/no/such/plant.dxf"),
    Vector("ui", Missing),
    Vector("smoke-check", "--host", "127.0.0.1", "--port", "1"))

  describe("a flag the command does not have"):

    it("is refused by every command, by name"):
      Commands.foreach(c => refused("unknown option --bogus", (c :+ "--bogus")*))
      withTempDir(at => refused("unknown option --bogus", "new", "Tank", "--at", at.toString, "--bogus"))

    it("is refused when it is a misspelt one, wherever it is"):
      refused("unknown option --protcol", "smoke-check", "--protcol", "modbus", "--port", "1")
      refused("unknown option --plaform", "generate", "--plaform", "scala", Missing)

    it("is refused when another command has it"):
      refused("unknown option --scenario", "validate", Missing, "--scenario", "fills")

    it("is refused with one dash"):
      refused("unknown option -force", "generate", Missing, "-force")

    it("is not echoed with its value, which may be a token"):
      val (_, out) = run("ui", Missing, "--tokn=s3cret")
      out should include("unknown option --tokn")
      out should not include "s3cret"

    it("writes nothing"):
      withTempDir { at =>
        run("new", "Tank", "--att", at.toString, "--at", at.toString)._1 shouldBe 1
        Files.exists(at.resolve("Tank")) shouldBe false
      }

  describe("a flag without its value"):

    it("is refused at the end of the line"):
      refused("--platform needs a value", "generate", Missing, "--platform")
      refused("--out needs a value", "generate", Missing, "--out")
      refused("--cm-layout needs a value", "generate", Missing, "--cm-layout")
      refused("--from needs a value", "validate", Missing, "--from")
      refused("--scenario needs a value", "simulate", Missing, "--scenario")
      refused("--cell needs a value", "reverse", Missing, "phase_fill.st", "--cell")
      refused("--out needs a value", "import-pid", "/no/such/plant.dxf", "--out")
      refused("--protocol needs a value", "smoke-check", "--port", "1", "--protocol")
      refused("--root needs a value", "ui", Missing, "--root")

    it("is refused before another flag, which used to be its value"):
      refused("--out needs a value", "generate", Missing, "--out", "--force")
      refused("--host needs a value", "smoke-check", "--host", "--port", "1")

    it("is refused by new, which used to create the project in the current folder"):
      // The name is refused as well, so nothing is created here whichever check comes first.
      refused("--at needs a value", "new", "bad:name", "--at")

    it("says how to write a value joined with ="):
      refused("--out takes its value after a space", "generate", Missing, "--out=dir")

  describe("an argument too many"):

    it("is refused, naming the first"):
      refused("unexpected argument 'other'", "generate", Missing, "other")
      refused("unexpected argument 'modbus'", "smoke-check", "modbus", "--port", "1")
      withTempDir(at => refused("unexpected argument 'Store'", "new", "Cold", "Store", "--at", at.toString))

  describe("what stays accepted"):

    it("a value that starts with one dash, which the command then judges"):
      run("smoke-check", "--port", "-1")._2 should include("--port takes a whole number")

    it("--token=<value>, as ui documents"):
      run("ui", Missing, "--token=s3cret")._2 should include("file not found")

    it("--help beside anything"):
      run("generate", "--bogus", "--help")._1 shouldBe 0

  describe("new: a name that cannot be its folder's"):

    it("is refused, and nothing is created"):
      withTempDir { root =>
        val at = Files.createDirectory(root.resolve("at"))
        for name <- Seq(".", "..", "Tank.", "...", ". ", " ", "a/b", "bad:name") do
          withClue(s"'$name': ") {
            val (code, out) = run("new", name, "--at", at.toString)
            out should include("[new] ERROR: ")
            code shouldBe 1
          }
        Files.list(at).count() shouldBe 0L
        Files.list(root).count() shouldBe 1L
      }

    it("is trimmed, as the web interface trims it"):
      withTempDir { at =>
        run("new", " Tank ", "--at", at.toString)._1 shouldBe 0
        Files.exists(at.resolve("Tank").resolve("Tank.json")) shouldBe true
      }
