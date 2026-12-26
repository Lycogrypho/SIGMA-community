package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.testkit.AlarmExportFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0056 — the interfaces' alarms reach every SCADA export from one collector, on the
  * consumer's own SCADA block (SIGMA F_0066); a project without interfaces exports none. */
class AlarmExportSpec extends AnyFunSpec with Matchers:

  describe("the collector"):
    it("raises a lost link and a layout mismatch on the consumer, on its SCADA block"):
      Alarms.all(project).filter(_.group == "interfaces").map(a => (a.id, a.controller, a.symbol, a.severity)) shouldBe Vector(
        ("PL1_PL2_Tank_CommLost", "PLC-2", "PL2_SCADA.PL1_PL2_Tank_CommLost", AlarmSeverity.High),
        ("PL1_PL2_Tank_VersionMismatch", "PLC-2", "PL2_SCADA.PL1_PL2_Tank_VersionMismatch", AlarmSeverity.Medium))

  describe("the exports"):
    it("the OPC tag list: the consumer's PLC symbols, and none on the producer"):
      val files = OpcTagGenerator.generate(project)
      file(files, "opc/PLC-2/tags.json") should include("\"tag\": \"PL2_SCADA.PL1_PL2_Tank_CommLost\"")
      file(files, "opc/PLC-1/tags.json") should not include "CommLost"
