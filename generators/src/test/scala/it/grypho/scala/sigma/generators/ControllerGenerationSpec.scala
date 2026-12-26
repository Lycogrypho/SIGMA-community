package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.testkit.ControllerGenerationFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0048 — one artefact per controller (SIGMA DesignNotes §5.51): a cell split across two PLCs
  * generates two programs, and a controller with a PLC of its own is generated only in its
  * dialect. A project without controllers generates as before, which every other generator
  * spec pins. */
class ControllerGenerationSpec extends AnyFunSpec with Matchers:

  private def file(g: Generator, p: SigmaProject, suffix: String) =
    g.generate(p).find(_.path.endsWith(suffix)).map(_.content).getOrElse(fail(s"no $suffix"))

  describe("a cell split across two controllers"):

    it("generates one ST program per controller, each with its own unit"):
      val ps = paths(StGenerator, split)
      ps should contain("st/PLC-1/globals.st")
      ps should contain("st/PLC-2/globals.st")
      file(StGenerator, split, "st/PLC-1/globals.st") should include("XV_U_01")
      file(StGenerator, split, "st/PLC-1/globals.st") should not include "XV_U_02"
      file(StGenerator, split, "st/PLC-2/globals.st") should include("XV_U_02")

  describe("a controller with a PLC of its own"):

    it("is generated only in its own dialect"):
      paths(StGenerator, mixed).exists(_.startsWith("st/PLC-2/")) shouldBe false

    it("leaves a controller without one to the platform asked for"):
      paths(StGenerator, mixed).exists(_.startsWith("st/PLC-1/")) shouldBe true
