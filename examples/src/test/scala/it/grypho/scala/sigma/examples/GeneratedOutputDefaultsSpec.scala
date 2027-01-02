package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.generators.{CmLayout, GenerateOptions, Generator, StGenerator}
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.testkit.{CommandGuardFixture, CompositeCmCommandFixture, GoldenOutputs}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0104 — an output that the equipment module's state does not command is off, or at 0, as in the
  * simulation: each state gives that value to every output that only other states command. */
class GeneratedOutputDefaultsSpec extends AnyFunSpec with Matchers:

  private def isBlock(path: String): Boolean = raw".*/em_(?!scan_)[^/]*\.st".r.matches(path)

  /** An equipment module's block before its `CASE`, and the branch of each state by its name. */
  private def split(block: String): (String, Map[String, String]) =
    val at = block.indexOf("CASE State OF")
    if at < 0 then fail(s"no CASE in:\n$block")
    val states = raw"(?ms)^    \d+:  \(\* (.*?) \*\)$$(.*?)(?=^    \d+:  \(\*|^END_CASE)".r
    (block.take(at), states.findAllMatchIn(block.drop(at)).map(m => m.group(1) -> m.group(2)).toMap)

  private def blockOf(project: SigmaProject): String =
    StGenerator.generate(project).find(f => isBlock(f.path)).fold(fail("no equipment module's block"))(_.content)

  describe("a state that does not command an output"):

    it("turns a composite's command off, and only there: a guard may read the channel before it is written"):
      val (before, states) = split(blockOf(CompositeCmCommandFixture.project))
      // Idle does not name the motor, M-01: it kept running when the module went back to Idle.
      states("Idle") should include("M_01_cmd := FALSE;  (* not commanded in this state *)")
      states.values.filter(_.contains("M_01_cmd := TRUE;")) should not be empty
      states.values.filter(_.contains("M_01_cmd := TRUE;")).foreach(_ should not include "M_01_cmd := FALSE;")
      before should not include "M_01_cmd"

    it("gives an analog output 0.0"):
      val (_, states) = split(blockOf(CommandGuardFixture.project))
      states.values.count(_.contains("M_01.Val_AutoIn := 0.0;  (* not commanded in this state *)")) should be > 0

  GoldenOutputs.projects.filterNot(_._1 == "examples/M35Fixture.project").foreach { (name, project) =>
    Generator.source(StGenerator, project).foreach { source =>
      it(s"no state of $name leaves an output of another one on"):
        val command = raw"([\w\[\].]+(?:\.Commands_AutoIn|\.Val_AutoIn|_cmd)) :=".r
        val kept = for
          layout       <- CmLayout.values.toVector.filter(StGenerator.cmLayouts)
          file         <- StGenerator.generate(source, GenerateOptions(layout)) if isBlock(file.path)
          (_, states)   = split(file.content)
          written       = states.view.mapValues(command.findAllMatchIn(_).map(_.group(1)).toSet).toMap
          (state, outs) <- written
          output       <- written.values.flatten.toSet -- outs
        yield s"$layout ${file.path}: $output in $state"
        kept shouldBe empty
    }
  }
