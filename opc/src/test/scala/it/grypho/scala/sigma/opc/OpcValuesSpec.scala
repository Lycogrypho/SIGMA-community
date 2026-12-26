package it.grypho.scala.sigma.opc

import it.grypho.scala.sigma.core.behavior.{BoolSignal, IntSignal, RealSignal}
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** The server's one conversion of a signal to a node's value (SIGMA F_0066), for a DINT (SIGMA F_0102). */
class OpcValuesSpec extends AnyFunSpec with Matchers:

  private val (boolean, int32, float) = (new NodeId(0, 1), new NodeId(0, 6), new NodeId(0, 10))

  private def value(dv: org.eclipse.milo.opcua.stack.core.types.builtin.DataValue): AnyRef = dv.getValue.getValue

  describe("OpcValues.toDataValue"):

    it("puts an IntSignal on an Int32 node as an Integer, exactly"):
      value(OpcValues.toDataValue(IntSignal(0x89ABCDEF), int32)) shouldBe Integer.valueOf(0x89ABCDEF)

    it("puts an IntSignal on a Float node as a Float and on a Boolean node as non-zero"):
      value(OpcValues.toDataValue(IntSignal(3), float)) shouldBe java.lang.Float.valueOf(3.0f)
      value(OpcValues.toDataValue(IntSignal(3), boolean)) shouldBe java.lang.Boolean.TRUE
      value(OpcValues.toDataValue(IntSignal(0), boolean)) shouldBe java.lang.Boolean.FALSE

  describe("OpcValues.fromDataValue"):

    it("takes an Integer written as an IntSignal, exactly, and a Float as a RealSignal"):
      def dv(v: AnyRef) = new org.eclipse.milo.opcua.stack.core.types.builtin.DataValue(
        new org.eclipse.milo.opcua.stack.core.types.builtin.Variant(v))
      OpcValues.fromDataValue(dv(Integer.valueOf(16777217))) shouldBe Some(IntSignal(16777217))
      OpcValues.fromDataValue(dv(java.lang.Float.valueOf(2.5f))) shouldBe Some(RealSignal(2.5f))

  describe("OpcValues.toDataValue, the other signals"):

    it("converts the other signals as before"):
      value(OpcValues.toDataValue(RealSignal(2.6f), int32)) shouldBe Integer.valueOf(3)
      value(OpcValues.toDataValue(BoolSignal(true), float)) shouldBe java.lang.Float.valueOf(1.0f)
