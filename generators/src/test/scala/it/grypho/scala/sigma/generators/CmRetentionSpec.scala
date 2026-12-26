package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.testkit.CmRetentionFixture.*

/** SIGMA F_0010 step 1 — every CM record is retentive (decided 2026-10-25; SIGMA DesignNotes §5.63), and
  * the defects the survey found on the way. */
class CmRetentionSpec extends AnyFunSpec with Matchers:

  describe("retentive CM records"):

    it("are VAR_GLOBAL RETAIN in ST, per instance and batched"):
      at(StGenerator.generate(project), "cm_do.st") should startWith("VAR_GLOBAL RETAIN\n")
      at(StGenerator.generate(project, GenerateOptions(CmLayout.Batched)), "cm_do.st") should include(
        "VAR_GLOBAL RETAIN\n    CM_DO_Recs")

  describe("the Scala DSL export"):

    it("keeps a class shape's configuration"):
      val shaped = project.copy(classes = ClassCatalog(emClasses = Map("Tank" -> EmClass("tank",
        controlModules = Vector(CmShape(CmType.AI, "$lt", "level", configParams = Map("Config_H" -> 80.0)))))))
      ScalaDslGenerator.generate(shaped).map(_.content).mkString should include(".copy(configParams = Map(\"Config_H\" -> 80.0))")
