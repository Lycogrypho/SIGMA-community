package it.grypho.scala.sigma.cli

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class CliArgsSpec extends AnyFunSpec with Matchers:

  describe("CliArgs.port"):

    it("is no port without the flag"):
      CliArgs.port(Array("--host", "0.0.0.0")) shouldBe Right(None)

    it("reads a port from 0 to 65535"):
      CliArgs.port(Array("--port", "9000")) shouldBe Right(Some(9000))
      CliArgs.port(Array("--port", "0")) shouldBe Right(Some(0))
      CliArgs.port(Array("--port", "65535")) shouldBe Right(Some(65535))

    it("refuses a value that is not a port, naming the flag and the value"):
      for v <- Seq("9O00", "65536", "-1", "80.5", "") do
        val refused = CliArgs.port(Array("--port", v))
        refused.isLeft shouldBe true
        refused.left.toOption.exists(m => m.contains("--port") && m.contains(s"'$v'")) shouldBe true

    it("refuses a missing value and a flag taken for one"):
      CliArgs.port(Array("--port")).isLeft shouldBe true
      CliArgs.port(Array("--port", "--host", "0.0.0.0")).isLeft shouldBe true

    it("reads another flag by name"):
      CliArgs.port(Array("--opc-port", "4841"), "--opc-port") shouldBe Right(Some(4841))

  describe("CliArgs.Commands"):

    // The help text and the check are two lists of one command's flags.
    it("holds the flags each command's help names"):
      val anyProject = Set("--from", "--create", "--help")
      for (command, line) <- CliArgs.Commands do
        val help = new java.io.ByteArrayOutputStream()
        Console.withOut(help)(Main.run(Array(command, "--help"))) shouldBe 0
        val named = "--[a-z][a-z-]*".r.findAllIn(help.toString).toSet
        withClue(s"$command: ")((line.values ++ line.switches -- anyProject) shouldBe (named -- anyProject))

    it("leaves a command that is not one to the usage text"):
      CliArgs.problem("valdiate", Array("--bogus")) shouldBe None

  describe("CliArgs.wholeNumber"):

    it("holds the number to its range"):
      CliArgs.wholeNumber("--register", "65534", 65534) shouldBe Right(65534)
      CliArgs.wholeNumber("--register", "65535", 65534).isLeft shouldBe true
