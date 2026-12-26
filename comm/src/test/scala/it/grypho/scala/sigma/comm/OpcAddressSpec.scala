package it.grypho.scala.sigma.comm

import org.eclipse.milo.opcua.stack.core.types.builtin.{ByteString, NodeId}
import org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.util.UUID

/** SIGMA F_0108 - an OPC UA address as AIACE's contract 2.1 spells it: a NodeId's text without its
  * namespace index, the index resolved from the PLC entry's URI. One renderer, one parser. */
class OpcAddressSpec extends AnyFunSpec with Matchers:

  private val guid = UUID.fromString("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57")

  describe("a round trip"):

    it("keeps a string identifier verbatim, slashes, dots and quotes included"):
      Vector("Cell1.UF1.AC01.Input1_Value", "Cell/Unit/EM/HT_01", "\"PL1_SCADA_U_01\".\"CM_AC_01_Mode\"",
        "|var|Dev.Application.GVL_Scada.X", "a=b;c").foreach { id =>
        val n = new NodeId(4, id)
        OpcAddress.render(n) shouldBe s"s=$id"
        OpcAddress.parse(OpcAddress.render(n), 4) shouldBe Right(n)
      }

    it("renders and parses a numeric, a GUID and an opaque identifier"):
      Vector(new NodeId(2, Unsigned.uint(4294967295L)), new NodeId(2, guid),
        new NodeId(2, ByteString.of(Array[Byte](1, 2, 3, -1)))).foreach { n =>
        OpcAddress.parse(OpcAddress.render(n), 2) shouldBe Right(n)
      }
      OpcAddress.render(new NodeId(2, Unsigned.uint(85))) shouldBe "i=85"
      OpcAddress.render(new NodeId(2, guid)) shouldBe s"g=$guid"
      OpcAddress.render(new NodeId(2, ByteString.of(Array[Byte](1, 2, 3)))) shouldBe "b=AQID"

    it("drops the index, so one address serves any server's namespace table"):
      OpcAddress.render(new NodeId(7, "X")) shouldBe OpcAddress.render(new NodeId(3, "X"))
      OpcAddress.parse("s=X", 3) shouldBe Right(new NodeId(3, "X"))

    it("matches the contract's pattern"):
      val pattern = "^([sigb]=.+|(Coil|DiscreteInput|HoldingRegister|HoldingDint):[0-9]+)$".r
      Vector(new NodeId(1, "A"), new NodeId(1, Unsigned.uint(1)), new NodeId(1, guid))
        .foreach(n => pattern.matches(OpcAddress.render(n)) shouldBe true)

  describe("a refusal, quoting the text"):

    it("refuses ns= and nsu=: the namespace is the PLC entry's"):
      Vector("ns=2;s=X", "nsu=urn:x;s=X").foreach { t =>
        OpcAddress.parse(t, 2).left.map(_.contains(s"'$t'")) shouldBe Left(true)
      }

    it("refuses an unknown form or an empty identifier"):
      Vector("", "s=", "i=", "g=", "b=", "x=1", "S=X", "Coil:5").foreach(t => withClue(t)(OpcAddress.parse(t, 2).isLeft shouldBe true))

    it("refuses a malformed number, GUID or Base64"):
      Vector("i=-1", "i=1.5", "i=4294967296", "i=0x10", "g=not-a-guid", "g=1-2-3-4-5", "b=***")
        .foreach(t => withClue(t)(OpcAddress.parse(t, 2).isLeft shouldBe true))

    it("refuses a namespace index the URI did not resolve to"):
      OpcAddress.parse("s=X", -1).isLeft shouldBe true
      OpcAddress.parse("s=X", 65536).isLeft shouldBe true
