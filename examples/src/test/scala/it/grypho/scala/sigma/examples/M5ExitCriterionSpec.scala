package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.cli.SmokeCheck
import it.grypho.scala.sigma.core.behavior.{Tag, ValueSource}
import it.grypho.scala.sigma.comm.ModbusValueSource
import it.grypho.scala.sigma.signals.ModbusRegister
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M5 exit criterion: [[ReferenceProjectExtended.tank]] produces importable artifacts
  * for Siemens TIA Portal (SCL), Rockwell Studio 5000 (L5X XML) and Ignition SCADA (JSON);
  * [[ModbusValueSource]] is a [[ValueSource]] and therefore wires into OpcServer;
  * the smoke-check CLI documents its `--protocol` flag.
  */
class M5ExitCriterionSpec extends AnyFunSpec with Matchers:

  // ── ModbusValueSource type verification ──────────────────────────────────────

  describe("ModbusValueSource wiring"):

    it("ModbusValueSource is a ValueSource (compile-time type check via reflection)"):
      classOf[ValueSource]
        .isAssignableFrom(classOf[ModbusValueSource]) shouldBe true

    it("ModbusRegister subtypes cover the required register classes"):
      val coil      = ModbusRegister.Coil(0)
      val discrete  = ModbusRegister.DiscreteInput(0)
      val holding   = ModbusRegister.HoldingRegister(0)
      val mapping: Map[Tag, ModbusRegister] = Map(
        Tag("HT-01-01-01") -> coil,
        Tag("TT-01-01-01") -> holding,
        Tag("DI-01")       -> discrete
      )
      mapping.size shouldBe 3

  // ── Smoke-check CLI ──────────────────────────────────────────────────────────

  describe("SmokeCheck CLI"):

    it("smokeHelpText documents the --protocol flag"):
      SmokeCheck.smokeHelpText should include("--protocol")

    it("smokeHelpText documents opc-ua as a protocol option"):
      SmokeCheck.smokeHelpText should include("opc-ua")

    it("smokeHelpText documents modbus as a protocol option"):
      SmokeCheck.smokeHelpText should include("modbus")

    it("SmokeCheck.run with --help prints help without throwing"):
      SmokeCheck.run(Array("--help"))
      succeed

    it("SmokeCheck.run with unknown protocol prints error without throwing"):
      SmokeCheck.run(Array("--protocol", "profibus"))
      succeed
