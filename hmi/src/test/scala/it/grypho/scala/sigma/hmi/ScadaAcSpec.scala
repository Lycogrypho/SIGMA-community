package it.grypho.scala.sigma.hmi

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import org.eclipse.milo.opcua.sdk.client.OpcUaClient
import org.eclipse.milo.opcua.stack.core.AttributeId
import org.eclipse.milo.opcua.stack.core.types.builtin.{DataValue, NodeId, QualifiedName, StatusCode, Variant}
import org.eclipse.milo.opcua.stack.core.types.enumerated.TimestampsToReturn
import org.eclipse.milo.opcua.stack.core.types.structured.{ReadValueId, WriteValue}
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.testkit.ScadaAcFixture.*

/** SIGMA F_0097 step 2: a `CM_AC`'s record at the SCADA's addresses, served by the simulation as the
  * controller's own server would. Read from the run; written by an ACA through the block the
  * SCADA writes, which the run takes as the PLC's input copy would (SIGMA DesignNotes J.3). Here, not
  * in `opc`, because it needs a real run. */
class ScadaAcSpec extends AnyFunSpec with Matchers:

  private def node(c: OpcUaClient, block: String, member: String): NodeId =
    new NodeId(namespace(c), s"\"$block\".\"$member\"")

  /** The blocks the SCADA reads and writes, as `ScadaBlocks` names them for PLC-1's unit U-01. */
  private val (reads, writes) = ("PL1_SCADA_U_01", "SCADA_PL1_U_01")

  private def read(c: OpcUaClient, block: String, member: String): AnyRef =
    val id = new ReadValueId(node(c, block, member), AttributeId.Value.uid(), null, QualifiedName.NULL_VALUE) // null-ok: Milo indexRange
    c.read(0.0, TimestampsToReturn.Neither, java.util.List.of(id)).getResults()(0).getValue.getValue

  private def write(c: OpcUaClient, member: String, v: AnyRef): StatusCode =
    val wv = new WriteValue(node(c, writes, member), AttributeId.Value.uid(), null, new DataValue(new Variant(v))) // null-ok: Milo indexRange
    c.write(java.util.List.of(wv)).getResults()(0)

  /** A fake ACA on the PLC's server: on a new `plc.cycle`, the target, a heartbeat, its contract
    * and the cycle answered, each through the addresses the SCADA blocks give it. */
  private def answer(c: OpcUaClient, target: Float): Unit =
    val cycle = int(read(c, reads, "CM_AC_01_Plc_Cycle"))
    if cycle != int(read(c, writes, "CM_AC_01_Aca_Cycle")) then
      write(c, "CM_AC_01_Output1_Target", java.lang.Float.valueOf(target)).isGood shouldBe true
      write(c, "CM_AC_01_Aca_Heartbeat", Integer.valueOf(int(read(c, writes, "CM_AC_01_Aca_Heartbeat")) + 1)).isGood shouldBe true
      write(c, "CM_AC_01_Aca_Contract", Integer.valueOf(AcContract.Major * 100)).isGood shouldBe true
      write(c, "CM_AC_01_Aca_Cycle", Integer.valueOf(cycle)).isGood shouldBe true

  it("reads the record as the run holds it, a DINT exact, the checksum the port's"):
    withRun { (c, run, _) =>
      (1 to 2).foreach(_ => run.stepOnce())
      int(read(c, reads, "CM_AC_01_Config_Checksum")) shouldBe AcEntryChecksum.current.checksum(cell, unit, controller, ac)
      int(read(c, reads, "CM_AC_01_Mode")) shouldBe 2
      read(c, reads, "CM_AC_01_Output1_RangeHi") shouldBe java.lang.Float.valueOf(90.0f)
    }

  it("takes an ACA's writes through the block the SCADA writes, and the run hands it the AO"):
    withRun { (c, run, vs) =>
      (1 to 20).foreach { _ => run.stepOnce(); answer(c, 60f) }
      vs.acRecords("AC-01")("Output1_Target") shouldBe 60.0
      vs.acRecords("AC-01").flag(AcRecord.Active) shouldBe true
      run.read(Tag("SC-01")).collect { case RealSignal(f) => f } shouldBe Some(60.0f)
      read(c, reads, "CM_AC_01_Output1_Applied") shouldBe java.lang.Float.valueOf(60.0f)
    }

  it("stages an operator's edit and applies it on the signed apply, as the PLC's checks allow"):
    withRun { (c, run, vs) =>
      write(c, "CM_AC_01_Edit_Output1_Rate", java.lang.Float.valueOf(2.0f)).isGood shouldBe true
      run.stepOnce()
      vs.acRecords("AC-01")("Output1_Rate") shouldBe 5.0
      write(c, "CM_AC_01_ParamApply", java.lang.Boolean.TRUE).isGood shouldBe true
      run.stepOnce()
      vs.acRecords("AC-01")("Output1_Rate") shouldBe 2.0
      int(read(c, reads, "CM_AC_01_Param_Revision")) should be > 0
    }

  it("keeps the SCADA off the members the PLC writes"):
    withRun { (c, _, vs) =>
      val wv = new WriteValue(node(c, reads, "CM_AC_01_Mode"), AttributeId.Value.uid(), null, // null-ok: Milo indexRange
        new DataValue(new Variant(Integer.valueOf(0))))
      c.write(java.util.List.of(wv)).getResults()(0).isGood shouldBe false
      vs.acRecords("AC-01")("Mode") shouldBe 2.0
    }
