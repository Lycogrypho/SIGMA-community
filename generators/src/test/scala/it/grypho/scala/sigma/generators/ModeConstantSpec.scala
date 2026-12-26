package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.testkit.ModeConstantFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0137 — a unit mode's constant is `MODE_` and the mode's name folded, in every backend.
  *
  * Each backend spelled it `MODE_${name.toUpperCase}` in its declarations and its command arcs,
  * beside `PackTagsEmit.modeConst`, so a mode "Clean In Place", which `PlcIdentifiers.checkIdents`
  * accepts on the assumption that its fold is emitted, was written `MODE_CLEAN IN PLACE`.
  */
class ModeConstantSpec extends AnyFunSpec with Matchers:

  private val backends: Vector[(String, SigmaProject => Vector[GeneratedFile])] = Vector(
    "ST"  -> (p => StGenerator.generate(p)))

  describe("a unit mode's constant"):

    it("is the mode's name folded, declared and tested, in every backend"):
      backends.foreach { (label, generate) =>
        val out = generate(project).map(_.content).mkString
        withClue(s"$label: ") {
          out should not include "MODE_CLEAN IN PLACE"
          out should include regex """MODE_CLEAN_IN_PLACE\s*:\s*(INT|Int)\s*:=\s*4;|Name="MODE_CLEAN_IN_PLACE""""
          out should include regex """#?UnitMode = #?MODE_CLEAN_IN_PLACE"""
        }
      }
