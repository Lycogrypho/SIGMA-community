package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.testkit.AcScadaExportFixture.*

/** SIGMA F_0097 steps 1 and 3 - a `CM_AC`'s SCADA rows through the whole chain: every PLC backend copies
  * them to and from the controller's record, and every SCADA export marks the signed ones (the
  * staged edit and its apply) with the one wording, and nothing else. */
class AcScadaExportSpec extends AnyFunSpec with Matchers:

  it("validates"):
    project.validate.isRight shouldBe true

  describe("the PLC backends"):

    it("copy every row of the controller to and from its record, none left undone"):
      val st  = at(StGenerator.generate(project), "scada.st")
      Vector(st).foreach { src =>
        src.linesIterator.filter(l => l.contains("SIGMA:TODO") && l.contains("CM_AC_01")).toVector shouldBe empty
      }
      st should include("AC_01.Aca_Cycle := ")
      st should include("AC_01.Edit_Output1_Rate := ")
      st should include("AC_01.Commands_ParamApply := ")
      st should include regex "\\.CM_AC_01_Plc_Cycle := AC_01\\.Plc_Cycle;"
