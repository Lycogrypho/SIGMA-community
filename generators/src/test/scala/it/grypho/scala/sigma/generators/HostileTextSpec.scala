package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.testkit.HostileTextFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0115 — the user's text through every backend and export. A description that closes its
  * comment, a CDATA terminator, a quote, a dollar, a tab and a line break, in every free-text
  * field the model has: nothing of it may become code, and every file must still parse. */
class HostileTextSpec extends AnyFunSpec with Matchers:

  describe("Structured Text"):
    it("keeps the user's text inside comments and string literals"):
      neverCode(StGenerator, ".st")
    // F_0012 — the wiring's comments held the input and output aliases, and an unresolved tag, raw.
    it("keeps a CM_AC's aliases and tags inside comments"):
      neverCode(StGenerator, ".st", acProject)
    it("escapes a string literal as IEC 61131-3 does"):
      files(StGenerator).map(_.content).mkString should include("$'a$' $$1")

  describe("the SCADA exports"):
    it("keeps a Markdown table row on one line"):
      val md = files(MarkdownGenerator).map(_.content).mkString
      md.linesIterator.filter(_.startsWith("| ")).foreach(_.count(_ == '|') should be >= 2)

  describe("a name that does not fold to an identifier"):
    it("is refused by every PLC backend, naming it"):
      val bad = project.copy(cells = project.cells.map(c => c.copy(units = c.units.map(_.copy(id = "1U\"<")))))
      Seq(StGenerator).foreach { gen =>
        val e = intercept[IllegalArgumentException](Generator.source(gen, bad).map(gen.generate))
        e.getMessage should include("unit '1U\"<'")
      }

    // A state's name is an identifier too: `STATE_<name>` in every backend.
    it("refuses a state named like code"):
      val bad = project.copy(cells = project.cells.map(c => c.copy(units = c.units.map(u =>
        u.copy(equipmentModules = u.equipmentModules.map(_.copy(states = Vector(State(hostile, Vector.empty)))))))))
      Seq(StGenerator).foreach { gen =>
        intercept[IllegalArgumentException](Generator.source(gen, bad).map(gen.generate)).getMessage should
          include("state 'x *)")
      }
