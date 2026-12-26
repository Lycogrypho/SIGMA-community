package it.grypho.scala.sigma.hmifrontend.views

import it.grypho.scala.sigma.hmicore.CommandNode
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import Shared.{GrammarCell, grammarCellText, parseGrammarCell}

/** The state matrix's command text and its reading back, one pair: an action, `action=value`,
  * and since SIGMA F_0096 `action=<controller>.<output> else value`, an AO handed to a `CM_AC`. */
class GrammarCellSpec extends AnyFunSpec with Matchers:

  it("reads an action, a literal and a parameter as before"):
    parseGrammarCell("start") shouldBe GrammarCell("start")
    parseGrammarCell("set=12.5") shouldBe GrammarCell("set", Some("literal"), None, Some(12.5))
    parseGrammarCell("set = Speed") shouldBe GrammarCell("set", Some("param"), Some("Speed"), None)

  it("reads a hand-over to a controller's output, the value after 'else' its fallback (SIGMA F_0096)"):
    parseGrammarCell("set=AC-01.P1 else 5") shouldBe
      GrammarCell("set", Some("literal"), None, Some(5.0), Some("AC-01"), Some("P1"))
    parseGrammarCell("set=AC.01.P1 else fallback") shouldBe
      GrammarCell("set", Some("param"), Some("fallback"), None, Some("AC.01"), Some("P1"))

  it("shows each command as the text it reads back"):
    val nodes = Vector(
      CommandNode("P-01", "start"),
      CommandNode("P-01", "set", Some("literal"), None, Some(12.5)),
      CommandNode("P-01", "set", Some("param"), Some("Speed")),
      CommandNode("P-01", "set", Some("literal"), None, Some(5.0), controller = Some("AC-01"), controllerOutput = Some("P1")))
    nodes.map(grammarCellText) shouldBe Vector("start", "set=12.5", "set=Speed", "set=AC-01.P1 else 5")
    nodes.map { n =>
      val g = parseGrammarCell(grammarCellText(n))
      CommandNode(n.cmTag, g.action, g.valueKind, g.valueParam, g.valueLiteral, controller = g.controller,
        controllerOutput = g.controllerOutput)
    } shouldBe nodes
