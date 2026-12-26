package it.grypho.scala.sigma.signals

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0108 - a Modbus address as AIACE's contract 2.1 spells it, `<register>:<address>`, zero-based:
  * one renderer and one parser, each register kind's name frozen. */
class ModbusAddressSpec extends AnyFunSpec with Matchers:

  import ModbusRegister.*

  it("renders each register kind with its frozen name, and parses it back"):
    val all = Vector(Coil(5) -> "Coil:5", DiscreteInput(7) -> "DiscreteInput:7",
      HoldingRegister(100) -> "HoldingRegister:100", HoldingDint(102) -> "HoldingDint:102", Coil(0) -> "Coil:0",
      HoldingRegister(65534) -> "HoldingRegister:65534", Coil(65535) -> "Coil:65535")
    all.foreach { (r, text) =>
      render(r) shouldBe text
      parse(text) shouldBe Right(r)
    }

  it("matches the contract's pattern for every address it renders"):
    val pattern = "^([sigb]=.+|(Coil|DiscreteInput|HoldingRegister|HoldingDint):[0-9]+)$".r
    Vector(Coil(1), DiscreteInput(2), HoldingRegister(3), HoldingDint(4)).map(render)
      .foreach(t => pattern.matches(t) shouldBe true)

  it("refuses an unknown register, quoting the text"):
    parse("InputRegister:3").left.map(_.contains("'InputRegister:3'")) shouldBe Left(true)
    parse("coil:3").isLeft shouldBe true

  it("refuses a negative, signed, spaced, non-decimal or too large address"):
    Vector("Coil:-1", "Coil:+1", "Coil: 1", "Coil:0x10", "Coil:1.0", "Coil:65536", "Coil:99999999999", "Coil:")
      .foreach(t => withClue(t)(parse(t).isLeft shouldBe true))

  // SIGMA F_0124 — a REAL or a DINT takes two registers, so its first is at most 65534.
  it("refuses a two-register value whose second register is outside the address space"):
    Vector("HoldingRegister:65535", "HoldingDint:65535")
      .foreach(t => withClue(t)(parse(t).left.map(_.contains("65534")) shouldBe Left(true)))
    parse("HoldingDint:65534") shouldBe Right(HoldingDint(65534))
    parse("DiscreteInput:65535") shouldBe Right(DiscreteInput(65535))

  it("refuses a text that is not <register>:<address>"):
    Vector("", "Coil", "Coil:1:2", ":1", "s=Cell1.AC01").foreach(t => withClue(t)(parse(t).isLeft shouldBe true))
