package it.grypho.scala.sigma.cli

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.charset.StandardCharsets

/** SIGMA F_0133 — `sigma ui --token` takes a real value or nothing.
  *
  * `--token "$SIGMA_TOKEN"` with the variable unset gave `Some("")`: the non-loopback warning
  * was skipped, "auth enabled" printed, and an empty token admitted every request carrying one.
  * `--token=abc` was ignored, so auth stayed off without a word. Each refusal here returns 1
  * before a server starts, so none of these tests can block.
  */
class UiTokenSpec extends AnyFunSpec with Matchers:

  private def exit(args: String*): Int = run(args*)._1

  private def run(args: String*): (Int, String) =
    val buf  = new ByteArrayOutputStream()
    val code = Console.withOut(new PrintStream(buf, true, StandardCharsets.UTF_8))(Main.run(args.toArray))
    (code, buf.toString(StandardCharsets.UTF_8))

  // F_0054 — a widened HMI started with a warning alone, and wrote wherever a request said.
  describe("sigma ui --host beyond this machine"):

    it("is refused without --insecure, before the project folder is touched"):
      val dir = java.nio.file.Files.createTempDirectory("sigma-ui-insecure")
      val (code, out) = run("ui", dir.toString, "--create", "--host", "0.0.0.0")
      code shouldBe 1
      out should include("--insecure")
      out should include("SSH tunnel")
      dir.toFile.list() shouldBe empty

    it("accepts --insecure, and loopback without it"):
      Ui.insecureBind("0.0.0.0", Array("--host", "0.0.0.0", "--insecure")) shouldBe None
      Ui.insecureBind("localhost", Array.empty) shouldBe None

    it("needs a folder to keep its files in"):
      val (code, out) = run("ui", "--host", "0.0.0.0", "--insecure")
      code shouldBe 1
      out should include("--root")

    it("refuses a --root that is no folder"):
      val (code, out) = run("ui", "--root", "no-such-folder")
      code shouldBe 1
      out should include("no-such-folder is not a folder")

  // F_0026 — a widened --host said nothing of the token crossing the network in clear.
  describe("Ui.bindWarnings"):
    it("is silent while both servers are on loopback"):
      Ui.bindWarnings("127.0.0.1", "localhost") shouldBe empty

    it("warns of the HMI, naming the address, when --host is widened"):
      val text = Ui.bindWarnings("0.0.0.0", "127.0.0.1").mkString("\n")
      text should include("plain HTTP; bound to 0.0.0.0")
      text should include("SSH tunnel")
      text should not include "OPC UA"

    it("warns of the simulation's server alone when only --opc-host is"):
      val text = Ui.bindWarnings("127.0.0.1", "192.168.1.5").mkString("\n")
      text should include("to 192.168.1.5, anyone who reaches it")
      text should not include "plain HTTP"

  describe("Ui.tokenArg"):

    it("is no token without the flag"):
      Ui.tokenArg(Array("--host", "0.0.0.0")) shouldBe Right(None)

    it("reads both --token <value> and --token=<value>"):
      Ui.tokenArg(Array("--token", "s3cret")) shouldBe Right(Some("s3cret"))
      Ui.tokenArg(Array("--token=s3cret")) shouldBe Right(Some("s3cret"))

    it("keeps a value that starts with one dash, as a random token may"):
      Ui.tokenArg(Array("--token", "-x9")) shouldBe Right(Some("-x9"))

    it("refuses an empty or blank value"):
      for args <- Seq(Array("--token", ""), Array("--token", "  "), Array("--token=")) do
        Ui.tokenArg(args).isLeft shouldBe true

    it("refuses a missing value and a flag taken for one"):
      Ui.tokenArg(Array("--token")).isLeft shouldBe true
      Ui.tokenArg(Array("--token", "--host", "0.0.0.0")).isLeft shouldBe true

    it("refuses the flag given twice"):
      Ui.tokenArg(Array("--token", "a", "--token=b")).isLeft shouldBe true

  describe("Ui.resolveToken (SIGMA F_0173)"):

    val noEnv: String => Option[String] = _ => None
    def env(v: String): String => Option[String] = k => Option.when(k == Ui.TokenEnv)(v)

    it("takes --token first, then the environment"):
      Ui.resolveToken(Array("--token", "a"), env("b")) shouldBe Right("a" -> Ui.TokenSource.Flag)
      Ui.resolveToken(Array.empty, env("b")) shouldBe Right("b" -> Ui.TokenSource.Environment)

    it("generates one when neither gives it: long, URL-safe, and new each time"):
      val Right((t1, s1)) = Ui.resolveToken(Array.empty, noEnv): @unchecked
      val Right((t2, _))  = Ui.resolveToken(Array.empty, noEnv): @unchecked
      s1 shouldBe Ui.TokenSource.Generated
      t1.length should be >= 43
      t1 should fullyMatch regex "[A-Za-z0-9_-]+"
      t1 should not be t2

    it("refuses a blank environment variable, as it refuses a blank --token"):
      Ui.resolveToken(Array.empty, env("  ")).isLeft shouldBe true

    it("still refuses a bad --token, whatever the environment holds"):
      Ui.resolveToken(Array("--token", ""), env("b")).isLeft shouldBe true

  describe("sigma ui"):

    it("exits 1 on a refused token, before any server starts"):
      exit("ui", "--token", "") shouldBe 1
      exit("ui", "--host", "0.0.0.0", "--token=") shouldBe 1
      exit("ui", "--token") shouldBe 1
