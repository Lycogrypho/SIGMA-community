package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.testkit.InterfaceFixture
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0191 — what every backend reads of the register image from the layout: each member's
  * word, each word's request, each end's IPv4 address. */
class InterfaceLayoutSpec extends AnyFunSpec with Matchers:

  import InterfaceFixture.tankIface

  private val src = Controller("PLC-1", Some(PlcConfig("Siemens S7-1500", "10.0.0.1")))
  private val dst = Controller("PLC-2", Some(PlcConfig("Siemens S7-1500", "plc2.local")))

  private def reals(n: Int) =
    Vector.tabulate(n)(i => InterfaceLayout.Member(f"R$i%03d", analog = true, 8 + 4 * i, 0))
  private def bools(n: Int, from: Int) =
    Vector.tabulate(n)(i => InterfaceLayout.Member(f"B$i%03d", analog = false, from + i / 8, i % 8))
  private def layout(members: Vector[InterfaceLayout.Member], protocol: Protocol = Protocol.ModbusTcp) =
    InterfaceLayout(tankIface.copy(protocol = protocol), src, dst, members)

  describe("realWord and boolBit"):

    it("place the reals after the header, two words each, then the bools sixteen to a word"):
      val l  = layout(reals(3) ++ bools(20, 20))
      val bs = l.members.filterNot(_.analog)
      l.members.filter(_.analog).map(l.realWord) shouldBe Vector(4, 6, 8)
      bs.take(2).map(l.boolBit) shouldBe Vector((10, 0), (10, 1))
      l.boolBit(bs(17)) shouldBe (11, 1)
      l.wordCount shouldBe 12

  describe("sliceOf"):

    it("names each word's request and its place in it"):
      val l = layout(reals(70))   // 4 + 140 words; the consumer reads, 125 at a time
      l.registerSlices shouldBe Vector((0, 125), (125, 19))
      Vector(0, 124, 125, 143).map(l.sliceOf) shouldBe Vector((0, 0), (0, 124), (1, 0), (1, 18))

    it("refuses a word outside the image"):
      val l = layout(reals(1))
      intercept[IllegalStateException](l.sliceOf(6)).getMessage shouldBe s"word 6 outside the image of ${l.block}"

  describe("ipv4"):

    it("reads a controller's PLC address as four numbers"):
      layout(reals(1)).ipv4(src) shouldBe Vector(10, 0, 0, 1)

    it("refuses a host name, naming the interface's own transport"):
      intercept[IllegalArgumentException](layout(reals(1)).ipv4(dst)).getMessage shouldBe
        "interface 'Tank': Modbus TCP needs controller 'PLC-2''s IPv4 address in its PLC address"
      intercept[IllegalArgumentException](layout(reals(1), Protocol.TsendTrcv).ipv4(dst)).getMessage should
        startWith("interface 'Tank': TSEND_C/TRCV_C needs")

    // F_0048 — the parts that were not numbers were dropped and no range was checked, so a typing
    // mistake became another address in the generated code.
    it("refuses anything but four numbers from 0 to 255"):
      def at(address: String) = src.copy(plc = Some(PlcConfig("Siemens S7-1500", address)))
      Seq("10.0.a.0.5", "999.1.1.1", "10.0.0.256", "10.0.0", "10.0.0.5..", "10.0.0.5.", "10..0.0.5", "10.0.0.+5",
        "10.0.0.-5", "").foreach { a =>
        withClue(s"'$a': ")(an[IllegalArgumentException] should be thrownBy layout(reals(1)).ipv4(at(a)))
      }
      layout(reals(1)).ipv4(at("0.255.10.1")) shouldBe Vector(0, 255, 10, 1)

  // SIGMA F_0201 — one spelling per brand, ScadaAddresses.nodeId's: a server of no known brand is
  // not taken for CODESYS (validation refuses one as an interface end; the SCADA reaches one
  // by the dot spelling, and so does the simulation's server).
  describe("nodeIds"):

    it("spell a server of no known brand as ScadaAddresses.nodeId does, needing no device"):
      val l = layout(reals(1), Protocol.OpcUa)
      l.nodeIds shouldBe Vector("Heartbeat", "Version", "R000").map(v =>
        ScadaAddresses.nodeId(None, "", "", l.block, v))
      l.nodeIds.head shouldBe s"${l.block}.Heartbeat"

    it("still refuse a CODESYS server with no device name"):
      val l = layout(reals(1), Protocol.OpcUa).copy(srcBrand = Some(PlcBrand.Iec61131))
      intercept[IllegalArgumentException](l.nodeIds).getMessage should include("no OPC UA device name")
