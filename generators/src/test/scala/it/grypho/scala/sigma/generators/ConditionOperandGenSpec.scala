package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.testkit.InterfaceFixture
import it.grypho.scala.sigma.testkit.ConditionOperandGenFixture.*
import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0101 — a module's fault and an interface's lost link as condition operands: each backend
  * reads them where its SCADA copy reads them, through the one `TagReads` map, so the pump of
  * the interface fixture can be interlocked on its own diagnostic fault and on the tank's link. */
class ConditionOperandGenSpec extends AnyFunSpec with Matchers:

  private val codesys = guarded(InterfaceFixture.project(protocol = Protocol.ModbusTcp, consumer = "CODESYS Control Win"))

  describe("validation"):
    it("accepts the fixture's guard"):
      guarded(InterfaceFixture.project()).validate.isRight shouldBe true

  describe("the consumer's logic"):

    it("ST reads the record's fault and the input copy's status"):
      val out = logic(StGenerator.generate(codesys), "st/PLC-2/")
      out should include(
        "P_02.Val_Interlock := NOT ((PL1_LS_01 AND NOT ((P_02.Fault_AlmDiag OR PL1_PL2_Tank_In.CommLost))));")
      out should not include "SIGMA:TODO 'P-02' raises no fault"

    it("ST reads them the same way in the batched layout, through the record's slot"):
      val out = logic(StGenerator.generate(codesys, GenerateOptions(cmLayout = CmLayout.Batched)), "st/PLC-2/")
      out should include("CM_DO_Recs[IDX_P_02].Val_Interlock := NOT ((PL1_LS_01 AND NOT " +
        "((CM_DO_Recs[IDX_P_02].Fault_AlmDiag OR PL1_PL2_Tank_In.CommLost))));")

    it("ST's I/O list names them as a document does"):
      StGenerator.generate(codesys).find(_.path == "st/PLC-2/cm_do_iolist.md").fold(fail("no I/O list"))(_.content) should
        include("| P-02 | pump | (unbound) | (PL1_LS_01 AND NOT ((P_02.Fault_AlmDiag OR CommLost(Tank)))) |")

    it("says where a lost link has no watchdog on the controller, rather than reading nothing"):
      // PLC-1 produces `Tank`: the watchdog is the consumer's, and validation refuses this guard there.
      TagReads.noLink("Tank") shouldBe "FALSE (* SIGMA:TODO no interface 'Tank' has a watchdog on this controller *)"
