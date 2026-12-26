package it.grypho.scala.sigma.opc

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import org.eclipse.milo.opcua.sdk.client.OpcUaClient
import org.eclipse.milo.opcua.stack.core.AttributeId
import org.eclipse.milo.opcua.stack.core.types.builtin.{DataValue, NodeId, QualifiedName, StatusCode, Variant}
import org.eclipse.milo.opcua.stack.core.types.enumerated.TimestampsToReturn
import org.eclipse.milo.opcua.stack.core.types.structured.{ReadValueId, WriteValue}
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.{Connection, Controller, PlcConfig, SigmaProject}

/** SIGMA F_0066 — the simulation serves every SCADA block as the controllers' own servers publish
  * it: in each brand's namespace, under its node ids, read from the run and written as the
  * generated input copy applies a write (SIGMA DesignNotes §5.59). */
class ScadaNamespaceSpec extends AnyFunSpec with Matchers:

  private def cm(t: CmType, tag: String) = PrimitiveCM(t, Tag(tag), "", ConditionRef.AlwaysTrue, Map.empty)
  private def unit(id: String, ai: String, ctrl: String) = ProcessUnit(id, id, ConditionCatalog(Map.empty),
    Vector(EquipmentModule("EM-01", "tank", controlModules = Vector(cm(CmType.AI, ai), cm(CmType.DO, s"HT-$id")),
      states = Vector(State("fill", Vector.empty), State("drain", Vector.empty)))),
    Phases(PhaseModelKind.StateMachine, Vector.empty), controller = Some(ctrl))
  private val project = SigmaProject(
    cells = Vector(ProcessCell("A", "a", Vector(unit("U-01", "TT-01", "PLC-1"), unit("U-02", "TT-02", "PLC-2")))),
    controllers = Vector(
      Controller("PLC-1", Some(PlcConfig("Siemens S7-1500", "10.0.0.1")), Some("PL1")),
      Controller("PLC-2", Some(PlcConfig("Rockwell Studio 5000", "10.0.0.2")), Some("PL2"),
        Connection(opcUaNamespaceUri = Some("urn:logix:plc2")))))

  /** Answers a module's value and an EM's state index, and records every write. */
  private class Recorder extends ValueSource:
    val writes = java.util.concurrent.ConcurrentLinkedQueue[(String, SignalValue)]()
    def read(tag: Tag): Option[SignalValue] = tag.value match
      case "TT-01"                 => Some(RealSignal(42.0f))
      case "A/U-01/em/EM-01/index" => Some(RealSignal(1.0f))
      case "fault/HT-U-02/Fault_AlmDiag" => Some(RealSignal(1.0f))   // SIGMA F_0101 — a forced fault
      case _                       => None
    def write(tag: Tag, value: SignalValue): Unit = writes.add(tag.value -> value)
    def subscribe(tag: Tag, listener: SignalValue => Unit): Subscription = new Subscription { def cancel(): Unit = () }

  private def withServer[A](f: (OpcUaClient, Recorder) => A): A =
    val rec    = new Recorder
    val server = new OpcServer(OpcServerConfig(port = 0, serverName = "scada-test"))
    server.start()
    server.loadProject(project, rec, Set("A" -> "U-01", "A" -> "U-02"))
    val client = OpcUaClient.create(server.endpointUrl)
    client.connect()
    try f(client, rec)
    finally
      try client.disconnect() catch case _: Exception => ()
      server.stop()

  private def ns(client: OpcUaClient, uri: String): Int =
    val id = new ReadValueId(new NodeId(0, 2255), AttributeId.Value.uid(), null, QualifiedName.NULL_VALUE) // null-ok: Milo indexRange
    client.read(0.0, TimestampsToReturn.Neither, java.util.List.of(id)).getResults()(0)
      .getValue.getValue.asInstanceOf[Array[String]].indexOf(uri)

  private def read(client: OpcUaClient, node: NodeId): DataValue =
    val id = new ReadValueId(node, AttributeId.Value.uid(), null, QualifiedName.NULL_VALUE) // null-ok: Milo indexRange
    client.read(0.0, TimestampsToReturn.Neither, java.util.List.of(id)).getResults()(0)

  private def write(client: OpcUaClient, node: NodeId, v: AnyRef): StatusCode =
    val wv = new WriteValue(node, AttributeId.Value.uid(), null, new DataValue(new Variant(v))) // null-ok: Milo indexRange
    client.write(java.util.List.of(wv)).getResults()(0)

  private def siemens(client: OpcUaClient, block: String, member: String) =
    new NodeId(ns(client, ScadaAddresses.SiemensNamespaceUri), s""""$block"."$member"""")

  it("serves a Siemens controller's blocks in Siemens' namespace, under the node ids its server gives them"):
    withServer { (c, _) =>
      read(c, siemens(c, "PL1_SCADA_U_01", "CM_TT_01")).getValue.getValue shouldBe java.lang.Float.valueOf(42.0f)
      read(c, siemens(c, "PL1_SCADA_U_01", "EM_EM_01_State")).getValue.getValue shouldBe java.lang.Integer.valueOf(1)
      read(c, siemens(c, "PL1_SCADA_U_01", "CM_HT_U_01_Enabled")).getValue.getValue shouldBe java.lang.Boolean.TRUE
      read(c, siemens(c, "PL1_SCADA_U_01", "CM_HT_U_01_AlmDiag")).getValue.getValue shouldBe java.lang.Boolean.FALSE
    }

  it("serves a Logix controller's in the namespace its connection data names, with dotted node ids"):
    withServer { (c, _) =>
      read(c, new NodeId(ns(c, "urn:logix:plc2"), "PL2_SCADA_U_02.CM_TT_02")).getStatusCode.isGood shouldBe true
      read(c, new NodeId(ns(c, "urn:logix:plc2"), "\"PL2_SCADA_U_02\".\"CM_TT_02\"")).getStatusCode.isGood shouldBe false
    }

  // SIGMA F_0112 — a write the server answered Bad never reaches the run. An Int32 1 is one the
  // writer would act on (a text commands nothing), on a Boolean node.
  it("never applies a write the server refused"):
    withServer { (c, rec) =>
      write(c, siemens(c, "SCADA_PL1_U_01", "CM_HT_U_01_ManCmd"), java.lang.Integer.valueOf(1)).isGood shouldBe false
      rec.writes.isEmpty shouldBe true
    }

  it("routes the SCADA's writes as the generated input copy applies them, under the unit's names"):
    withServer { (c, rec) =>
      write(c, siemens(c, "SCADA_PL1_U_01", "CM_HT_U_01_ManCmd"), java.lang.Boolean.TRUE).isGood shouldBe true
      write(c, siemens(c, "SCADA_PL1_U_01", "CM_HT_U_01_ManIn"), java.lang.Boolean.TRUE).isGood shouldBe true
      write(c, siemens(c, "SCADA_PL1_U_01", "CM_HT_U_01_EnableCmd"), java.lang.Boolean.TRUE).isGood shouldBe true
      rec.writes.toArray.toSeq shouldBe Seq(
        "A/U-01/cm/HT-U-01/auto" -> BoolSignal(false), "A/U-01/cm/HT-U-01/manIn" -> BoolSignal(true))
    }

  it("refuses a write to a block the SCADA only reads"):
    withServer { (c, rec) =>
      write(c, siemens(c, "PL1_SCADA_U_01", "CM_TT_01"), java.lang.Float.valueOf(1.0f)).isGood shouldBe false
      rec.writes shouldBe empty
    }

  // The module's own node follows the run by subscription, as its value does; this recorder
  // notifies nothing, so only the SCADA block, read once at build, shows the forced fault here.
  it("reads a module's fault from the run in its SCADA block"):
    withServer { (c, _) =>
      read(c, new NodeId(ns(c, "urn:logix:plc2"), "PL2_SCADA_U_02.CM_HT_U_02_AlmDiag")).getValue.getValue shouldBe
        java.lang.Boolean.TRUE
      read(c, new NodeId(ns(c, SigmaNamespace.NAMESPACE_URI), "PLC-2/A/U-02/EM-01/HT_U_02/Fault_AlmDiag"))
        .getStatusCode.isGood shouldBe true
    }

  it("leaves the per-module address space where it was"):
    withServer { (c, _) =>
      read(c, new NodeId(ns(c, SigmaNamespace.NAMESPACE_URI), "PLC-1/A/U-01/EM-01/TT_01")).getStatusCode.isGood shouldBe true
    }
