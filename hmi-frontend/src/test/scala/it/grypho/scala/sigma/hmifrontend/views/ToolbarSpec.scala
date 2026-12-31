package it.grypho.scala.sigma.hmifrontend.views

import it.grypho.scala.sigma.hmicore.GenerateResponse
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** What the toolbar says after a generate run. */
class ToolbarSpec extends AnyFunSpec with Matchers:

  describe("the message after a generate run"):

    val run = GenerateResponse("st", "exports/st", Vector("globals.st", "configuration.st"))

    it("names the files written"):
      Toolbar.generatedMessage(run) shouldBe "Generated 2 artifact(s) in exports/st:\nglobals.st\nconfiguration.st"

    it("ends with the run's notes, however many files there are (F_0091)"):
      val many = run.copy(files = Vector.tabulate(30)(i => s"f$i.st"), notes = Vector("one", "two"))
      Toolbar.generatedMessage(many) should endWith("f9.st\n\nNote: one\n\nNote: two")
