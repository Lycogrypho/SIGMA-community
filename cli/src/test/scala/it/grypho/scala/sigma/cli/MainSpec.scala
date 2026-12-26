package it.grypho.scala.sigma.cli

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class MainSpec extends AnyFunSpec with Matchers:

  describe("CLI Main"):

    it("prints help without errors"):
      Main.run(Array("help"))
      succeed

    it("helpText includes the smoke-check command"):
      Main.helpText should include ("smoke-check")

    it("helpText documents the --protocol flag"):
      Main.helpText should include ("--protocol")

    it("helpText documents the --platform flag"):
      Main.helpText should include ("--platform")

    it("helpText documents the --out flag"):
      Main.helpText should include ("--out")

    it("names in every help text only the platforms installed (SIGMA F_0165)"):
      for text <- Seq(Main.helpText, Generate.generateHelpText, Reverse.reverseHelpText) do
        text should not include regex ("(?i)\\b(tia|rockwell|scl|l5x)\\b")
      Main.helpText should include ("array per type on st")
      Reverse.reverseHelpText should include (".st")

    it("main with no args launches the REPL and exits on EOF"):
      val eof = new java.io.ByteArrayInputStream(Array.empty[Byte])
      Console.withIn(eof)(Main.run(Array.empty))
      succeed

    it("run with an unknown command answers exit code 1, so a typo fails a pipeline"):
      Main.run(Array("unknown-command")) shouldBe 1

    it("run with help answers exit code 0"):
      Main.run(Array("help")) shouldBe 0

  describe("SmokeCheck help"):

    it("smokeHelpText documents the --protocol flag"):
      SmokeCheck.smokeHelpText should include ("--protocol")

    it("smokeHelpText documents opc-ua as a protocol option"):
      SmokeCheck.smokeHelpText should include ("opc-ua")

    it("smokeHelpText documents modbus as a protocol option"):
      SmokeCheck.smokeHelpText should include ("modbus")

    it("smokeHelpText documents the --host flag"):
      SmokeCheck.smokeHelpText should include ("--host")

    it("smokeHelpText documents the --port flag"):
      SmokeCheck.smokeHelpText should include ("--port")

    it("SmokeCheck.run with --help prints help without errors"):
      SmokeCheck.run(Array("--help"))
      succeed

    it("SmokeCheck.run with unknown protocol prints error without throwing"):
      SmokeCheck.run(Array("--protocol", "mqtt"))
      succeed
