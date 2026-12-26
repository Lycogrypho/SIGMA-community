package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.testkit.InterfaceFixture
import it.grypho.scala.sigma.testkit.StMechanismFixture.*
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0061 — an interface between a Siemens producer and a CODESYS consumer, over Modbus TCP
  * and OPC UA (SIGMA DesignNotes §5.54): the ST side's blocks, programs and transports, and both
  * ends agreeing on registers and node ids. */
class StMechanismSpec extends AnyFunSpec with Matchers:

  import InterfaceFixture.project

  private def st(p: SigmaProject, file: String): String =
    StGenerator.generate(p).find(_.path == s"st/PLC-2/$file").fold(fail(s"no st/PLC-2/$file"))(_.content)

  describe("Modbus TCP, the CODESYS consumer reading a Siemens producer"):
    val p = project(protocol = Protocol.ModbusTcp, consumer = codesys)

    it("reads the producer's registers with ModbusFB, slice by slice, where the producer serves them"):
      val in = st(p, "interfaces.st")
      in should include("Client.aIPaddr[0] := 10;\nClient.aIPaddr[1] := 0;\nClient.aIPaddr[2] := 0;\nClient.aIPaddr[3] := 1;")
      in should include("1: Request(rClient := Client, uiUnitId := 1, uiStartItem := 100, uiQuantity := 7, " +
        "pData := ADR(PL1_PL2_Tank_Img_S1), xExecute := Period.Q);")
      in should include("Request : ModbusFB.ClientRequestReadHoldingRegisters;")

    it("unpacks a REAL through a pointer, a bool by its bit"):
      val in = st(p, "interfaces.st")
      in should include("pDw := ADR(PL1_PL2_Tank.LT_01);\npDw^ := SHL(UINT_TO_DWORD(PL1_PL2_Tank_Img_S1[4]), 16) " +
        "OR UINT_TO_DWORD(PL1_PL2_Tank_Img_S1[5]);")
      in should include("PL1_PL2_Tank.LS_01 := (UINT_TO_WORD(PL1_PL2_Tank_Img_S1[6]) AND SHL(WORD#1, 0)) <> 0;")

    it("copies into the received variables, which the globals declare and the logic reads"):
      st(p, "interfaces.st") should include("        PL1_LS_01 := PL1_PL2_Tank.LS_01;")
      val globals = st(p, "globals.st")
      globals should include("PL1_LS_01 : BOOL;  (* received:")
      globals should include("PL1_LT_01 : REAL;  (* received:")
      StGenerator.generate(p).filter(_.path.startsWith("st/PLC-2/")).map(_.content).mkString should include(
        "(PL1_LS_01 AND (PL1_LT_01 > 50.0))")

    it("runs the input program first in the configuration"):
      val cfg = st(p, "configuration.st")
      cfg should include("PROGRAM PL1_PL2_Tank_In WITH Main : PRG_PL1_PL2_Tank_In;")
      cfg.indexOf("PL1_PL2_Tank_In") should be < cfg.indexOf("CM_DO_Scan")

    it("names the library it needs"):
      st(p, "interfaces.st") should include("SIGMA:TODO add the CODESYS library ModbusFB to the project.")

  describe("Modbus TCP, the Siemens producer writing to the CODESYS consumer"):
    val p = project(protocol = Protocol.ModbusTcp, initiator = Initiator.Producer, consumer = codesys)

    it("serves the registers with ServerTCP, stating the data model to map"):
      val in = st(p, "interfaces.st")
      in should include("Server(xEnable := TRUE, uiPort := 502);")
      in should include("SIGMA:TODO map holding registers 0..6 of Server's data model onto PL2_Modbus")
      in should include("PL2_Modbus : ARRAY[0..6] OF UINT;")

  describe("Modbus TCP, a CODESYS controller serving two interfaces (SIGMA F_0177)"):
    val ack = Interface("Ack", "PLC-2", Vector("PLC-1"), Protocol.ModbusTcp, 500, 2,
      Vector(MemberSelection.OfEm("A", "U-02", "EM-02")))
    val base = project(protocol = Protocol.ModbusTcp, initiator = Initiator.Producer, consumer = codesys)
    val p = base.copy(interfaces = base.interfaces :+ ack)
    def count(s: String, of: String) = s.sliding(of.length).count(_ == of)

    it("listens once, with one ServerTCP over the whole image, run before the input programs"):
      val in = st(p, "interfaces.st")
      count(in, "ModbusFB.ServerTCP") shouldBe 1
      count(in, "Server(xEnable := TRUE, uiPort := 502);") shouldBe 1
      in should include("PROGRAM PRG_PL2_Modbus_Server")
      val top = "PL2_Modbus : ARRAY\\[0\\.\\.(\\d+)\\] OF UINT".r.findFirstMatchIn(in).map(_.group(1)).getOrElse(fail("no image"))
      in should include(s"SIGMA:TODO map holding registers 0..$top of Server's data model onto PL2_Modbus")
      val cfg = st(p, "configuration.st")
      cfg should include("PROGRAM PL2_Modbus_Server WITH Main : PRG_PL2_Modbus_Server;")
      cfg.indexOf("PL2_Modbus_Server") should be < cfg.indexOf("PL1_PL2_Tank_In")

  describe("OPC UA"):
    it("has the CODESYS consumer read the Siemens block through the PLCopen client blocks"):
      val in = st(project(protocol = Protocol.OpcUa, consumer = codesys), "interfaces.st")
      in should include("Connect(Execute := TRUE, ServerEndpointUrl := 'opc.tcp://10.0.0.1:4840', Timeout := T#5S);")
      in should include("NsUris[0] := 'http://www.siemens.com/simatic-s7-opcua';")
      in should include("NodeIds[2].Identifier := '\"PL1_PL2_Tank\".\"LT_01\"';")
      in should include("Exchange : UA_ReadList;")

    it("has the Siemens producer write to the CODESYS mirror by its device's node ids"):
      val conn = Connection(opcUaDevice = Some("Dev"), opcUaNamespaceUri = Some("urn:codesys:dev"))
      val p = project(protocol = Protocol.OpcUa, initiator = Initiator.Producer, consumer = codesys, consumerConn = conn)
      st(p, "interfaces.st") should include("SIGMA:TODO expose PL1_PL2_Tank through the symbol configuration of PLC-2")
