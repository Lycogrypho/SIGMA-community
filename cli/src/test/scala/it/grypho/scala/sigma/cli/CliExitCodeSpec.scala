package it.grypho.scala.sigma.cli

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayOutputStream, PrintStream}
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.Comparator
import scala.util.Try

/** SIGMA F_0037 — every subcommand answers an exit code a pipeline can act on.
  *
  * Until SIGMA F_0037 only `validate` and `simulate` did; `generate`, `new`,
  * `import-pid`, `reverse`, `smoke-check` and `ui` printed `ERROR` and exited 0,
  * so a script running any of them stayed green whatever happened. Each case
  * here drives `Main.run` — which returns the code instead of exiting, because
  * these tests share sbt's JVM — and asserts the code, not only that nothing
  * threw. One success per command keeps 0 meaning something.
  */
class CliExitCodeSpec extends AnyFunSpec with Matchers:

  /** Runs `args` with stdout captured, so the suite's output stays readable. */
  private def exit(args: String*): Int =
    val buf = new ByteArrayOutputStream()
    Console.withOut(new PrintStream(buf, true, StandardCharsets.UTF_8))(Main.run(args.toArray))

  private def withTempDir[A](body: Path => A): A =
    val dir = Files.createTempDirectory("sigma-exit-")
    try body(dir)
    finally Try(Files.walk(dir).sorted(Comparator.reverseOrder()).forEach(Files.delete(_)))

  /** A local port nothing listens on: bound by the OS, then released. */
  private def closedPort(): Int =
    val s = new ServerSocket(0)
    try s.getLocalPort finally s.close()

  describe("generate"):
    it("1 without a project argument"):
      exit("generate") shouldBe 1
    it("1 for a project that does not exist"):
      exit("generate", "/no/such/project") shouldBe 1

  describe("new"):
    it("1 without a name"):
      exit("new") shouldBe 1
    it("1 when the name is not first"):
      exit("new", "--at", ".") shouldBe 1
    it("1 for a name that cannot be a folder"):
      withTempDir(at => exit("new", "bad:name", "--at", at.toString)) shouldBe 1
    it("0 when it creates the project, then 1 when the folder already holds one"):
      withTempDir { at =>
        exit("new", "ColdStore", "--at", at.toString) shouldBe 0
        exit("new", "ColdStore", "--at", at.toString) shouldBe 1
      }
    it("0 for --help"):
      exit("new", "--help") shouldBe 0

  describe("import-pid"):
    it("1 without a DXF argument"):
      exit("import-pid") shouldBe 1
    it("1 for a file that does not exist"):
      exit("import-pid", "/no/such/plant.dxf") shouldBe 1
    // SIGMA F_0151 — the output may be a project's only copy.
    it("0 for a new output, 1 for one that exists, left as it was, and 0 with --force"):
      withTempDir { dir =>
        val dxf = dir.resolve("plant.dxf")
        Files.writeString(dxf, "0\nSECTION\n2\nENTITIES\n0\nENDSEC\n0\nEOF\n")
        val out = dir.resolve("plant.json")
        exit("import-pid", dxf.toString, "--out", out.toString) shouldBe 0
        Files.writeString(out, "the engineer's project")
        exit("import-pid", dxf.toString, "--out", out.toString) shouldBe 1
        Files.readString(out) shouldBe "the engineer's project"
        exit("import-pid", dxf.toString, "--out", out.toString, "--force") shouldBe 0
        Files.readString(out) should include("\"cells\"")
      }
    it("1 for an output that is a directory, even with --force"):
      withTempDir { dir =>
        val dxf = dir.resolve("plant.dxf")
        Files.writeString(dxf, "0\nSECTION\n2\nENTITIES\n0\nENDSEC\n0\nEOF\n")
        exit("import-pid", dxf.toString, "--out", dir.toString, "--force") shouldBe 1
      }

  describe("reverse"):
    it("1 without arguments"):
      exit("reverse") shouldBe 1
    it("1 without a phase file"):
      exit("reverse", "project.json") shouldBe 1
    it("1 for a project that does not exist"):
      exit("reverse", "/no/such/project.json", "phase_fill.st") shouldBe 1
    it("0 for --help"):
      exit("reverse", "--help") shouldBe 0

  describe("smoke-check"):
    it("1 for an unknown protocol"):
      exit("smoke-check", "--protocol", "mqtt") shouldBe 1
    // The check exists to fail loudly; a refused connection is a FAIL.
    it("1 when the round trip fails — nothing listening"):
      exit("smoke-check", "--protocol", "modbus", "--host", "127.0.0.1", "--port", closedPort().toString) shouldBe 1
    it("0 for --help"):
      exit("smoke-check", "--help") shouldBe 0

  describe("ui"):
    // Fails before any server starts, so the test cannot block.
    it("1 for a project that does not exist, without starting a server"):
      exit("ui", "/no/such/project") shouldBe 1
    // SIGMA F_0151 — `--port 9O00` used to serve on 8080 without a word.
    it("1 for a --port that is not a port, without starting a server"):
      for bad <- Seq(Seq("--port", "9O00"), Seq("--port", "70000"), Seq("--port", "-1"), Seq("--port")) do
        withClue(bad.mkString(" "))(exit(("ui" +: bad)*) shouldBe 1)
    it("0 for --help"):
      exit("ui", "--help") shouldBe 0
