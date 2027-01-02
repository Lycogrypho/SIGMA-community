package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.generators.{Generator, StGenerator}
import it.grypho.scala.sigma.testkit.GoldenOutputs
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0101 — a generated block whose `CASE` has no branch for the value its variable starts at does nothing
  * after a download, whatever it is told. No block of any example project is in that place. */
class GeneratedStartStateSpec extends AnyFunSpec with Matchers:

  /** Each `CASE <variable> OF` of `content` that has a branch and whose variable the file declares as an
    * INT, with the value it starts at, 0 when the declaration gives none, and whether that one has a
    * branch. A branch is written one step to the right of its `CASE`. */
  private def starts(content: String): Vector[(String, Int, Boolean)] =
    val lines    = content.linesIterator.toVector
    val declared = raw"\s*(\w+)\s*: INT(?: := (\d+))?;.*".r
    val startOf  = lines.collect { case declared(name, value) => name -> Option(value).fold(0)(_.toInt) }.toMap
    val opened   = raw"( *)CASE (\w+) OF.*".r
    lines.zipWithIndex.collect { case (opened(indent, name), i) if startOf.contains(name) =>
      val body     = lines.drop(i + 1).takeWhile(l => !l.startsWith(s"${indent}END_CASE"))
      val branches = body.flatMap(l => s"$indent    (\\d+):.*".r.findFirstMatchIn(l).filter(_.start == 0).map(_.group(1).toInt))
      Option.when(branches.nonEmpty)((name, startOf(name), branches.contains(startOf(name))))
    }.flatten

  it("finds the start of a CASE, and one that has no branch"):
    def block(start: String) = s"VAR\n    State : INT$start;\nEND_VAR\nCASE State OF\n    1:  (* a *)\n        CASE Sub OF\n            0:  (* b *)\n        END_CASE\nEND_CASE"
    starts(block(" := 1")) shouldBe Vector(("State", 1, true))
    starts(block("")) shouldBe Vector(("State", 0, false))

  // The fixture as it stands has an interface that Structured Text refuses; its variant for CODESYS stands for it.
  GoldenOutputs.projects.filterNot(_._1 == "examples/M35Fixture.project").foreach { (name, project) =>
    Generator.source(StGenerator, project).foreach { source =>
      it(s"every block of $name starts in a branch of its own"):
        val stuck = for
          file                    <- StGenerator.generate(source)
          (variable, start, runs) <- starts(file.content)
          if !runs
        yield s"${file.path}: $variable starts at $start"
        stuck shouldBe empty
    }
  }
