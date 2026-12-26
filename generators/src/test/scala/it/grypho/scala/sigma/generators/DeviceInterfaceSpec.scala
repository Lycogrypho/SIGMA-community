package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.testkit.DeviceInterfaceFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0063 — interfaces to devices outside the project, per backend (SIGMA DesignNotes §5.56): no
  * header, every point at its own address, requests over contiguous registers only, a mirror
  * reproducing an S7's offsets, the request status and the heartbeat watched. Expected text is
  * worked out by hand from the address rules. */
class DeviceInterfaceSpec extends AnyFunSpec with Matchers:

  it("passes both gates"):
    project(siemens, drive, cmd, panel).validate.isRight shouldBe true

  describe("ST, reading a meter over OPC UA"):
    val meter = DeviceInterface("Meter", "PLC-1", DeviceEnd("MTR", "10.0.0.40", namespaceUri = Some("urn:meter")),
      protocol = Protocol.OpcUa, points = Vector(DevicePoint("Flow", analog = true, at = Some("plant.Flow")), DevicePoint("Valid")))
    lazy val out = StGenerator.generate(project("CODESYS Control Win", meter)).find(_.path == "st/PLC-1/interfaces.st")
      .fold(fail("no ST interfaces"))(_.content)

    it("declares the block without a header and reads the device's nodes by their identifiers"):
      out should include("TYPE MTR_PL1_Meter_T :\nSTRUCT\n    Flow : REAL;")
      out should include("Connect(Execute := TRUE, ServerEndpointUrl := 'opc.tcp://10.0.0.40:4840', Timeout := T#5S);")
      out should include("NsUris[0] := 'urn:meter';")
      out should include("NodeIds[0].Identifier := 'plant.Flow';")
      out should include("NodeIds[1].Identifier := 'Valid';")

    it("watches the request and copies into the received variables"):
      out should include("IF Exchange.Done THEN Ok := TRUE; END_IF")
      out should include("CommLost := StaleSeconds >= 5;")
      out should include("MTR_Flow := MTR_PL1_Meter.Flow;")

  describe("the alarms"):
    it("raise a device link's CommLost on its controller, and no version alarm"):
      Alarms.all(project(siemens, drive, cmd)).filter(_.group == "interfaces").map(a => (a.id, a.controller, a.symbol)) shouldBe Vector(
        ("DRV_PL1_Drive_CommLost", "PLC-1", "PL1_SCADA.DRV_PL1_Drive_CommLost"),
        ("PL1_S7X_Cmd_CommLost", "PLC-1", "PL1_SCADA.PL1_S7X_Cmd_CommLost"))
