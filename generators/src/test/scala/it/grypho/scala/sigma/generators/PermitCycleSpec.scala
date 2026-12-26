package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.testkit.PermitCycleFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0126 — a condition cycle that slipped past validation compiles to FALSE, as an unresolved
  * reference does, in every PLC backend: a permit that cannot be computed denies. */
class PermitCycleSpec extends AnyFunSpec with Matchers:

  for (name, gen) <- Vector("ST" -> StGenerator) do
    it(s"$name compiles a condition cycle to FALSE"):
      val text = gen.generate(project).map(_.content).mkString("\n")
      text should include("FALSE (* SIGMA:TODO condition cycle at")
      text should not include "TRUE (* SIGMA:TODO condition cycle"
