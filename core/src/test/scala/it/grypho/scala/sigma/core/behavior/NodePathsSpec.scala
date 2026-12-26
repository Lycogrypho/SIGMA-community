package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0142 — a tag's node name is the one identifier fold, not a copy of it. */
class NodePathsSpec extends AnyFunSpec with Matchers:

  it("folds a tag as Validate.normalizedName does, '/' included"):
    for t <- Vector("FT-01", "M.01.01", "Level sensor", "FT/01") do
      withClue(t)(NodePaths.tagSegment(t) shouldBe Validate.normalizedName(t))

  it("puts a module's node under its EM's path"):
    NodePaths.cm("PLC/Cell/U-01", "E1/FT", "LS-02") shouldBe "PLC/Cell/U-01/E1/FT/LS_02"
