package it.grypho.scala.sigma.comm

import it.grypho.scala.sigma.signals.*
import org.eclipse.milo.opcua.stack.core.types.builtin.{DataValue, Variant}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** What [[OpcValueSource]] makes of a node's value and of a signal it writes (SIGMA F_0102). The round
  * trip over a live server is `hmi`'s `OpcValueSourceSpec`. */
class OpcValueSourceConversionSpec extends AnyFunSpec with Matchers:

  private def dv(v: AnyRef) = new DataValue(new Variant(v))

  describe("OpcValueSource.toSignal"):

    it("reads an Int32 as an IntSignal, exactly beyond a Float's 2^24"):
      OpcValueSource.toSignal(dv(Integer.valueOf(0x89ABCDEF))) shouldBe Some(IntSignal(0x89ABCDEF))
      OpcValueSource.toSignal(dv(Integer.valueOf(16777217))) shouldBe Some(IntSignal(16777217))

    it("reads an Int16 and an SByte as an IntSignal too"):
      OpcValueSource.toSignal(dv(java.lang.Short.valueOf((-7).toShort))) shouldBe Some(IntSignal(-7))
      OpcValueSource.toSignal(dv(java.lang.Byte.valueOf(5.toByte))) shouldBe Some(IntSignal(5))

    it("keeps a Boolean, a Float and a String as they were"):
      OpcValueSource.toSignal(dv(java.lang.Boolean.TRUE)) shouldBe Some(BoolSignal(true))
      OpcValueSource.toSignal(dv(java.lang.Float.valueOf(1.5f))) shouldBe Some(RealSignal(1.5f))
      OpcValueSource.toSignal(dv("text")) shouldBe Some(TextSignal("text"))

    it("answers nothing for a value it has no signal for"):
      OpcValueSource.toSignal(dv(java.lang.Double.valueOf(1.0))) shouldBe None
      OpcValueSource.toSignal(new DataValue(Variant.NULL_VALUE)) shouldBe None

  describe("OpcValueSource.toVariant"):

    it("writes an IntSignal as an Int32"):
      OpcValueSource.toVariant(IntSignal(-42)) shouldBe Integer.valueOf(-42)

    it("writes the other signals as before"):
      OpcValueSource.toVariant(BoolSignal(true)) shouldBe java.lang.Boolean.TRUE
      OpcValueSource.toVariant(RealSignal(2.5f)) shouldBe java.lang.Float.valueOf(2.5f)
      OpcValueSource.toVariant(TextSignal("x")) shouldBe "x"
