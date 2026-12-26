package it.grypho.scala.sigma.testkit

import org.eclipse.milo.opcua.sdk.client.OpcUaClient
import org.eclipse.milo.opcua.stack.core.AttributeId
import org.eclipse.milo.opcua.stack.core.types.builtin.{NodeId, QualifiedName}
import org.eclipse.milo.opcua.stack.core.types.structured.ReadValueId
import org.eclipse.milo.opcua.stack.core.types.enumerated.TimestampsToReturn
import org.scalatest.Assertions.fail
import it.grypho.scala.sigma.core.behavior.*
// `execute` renamed: ScalaTest's suites have a method of that name, which would shadow it.
import it.grypho.scala.sigma.core.behavior.dsl.{device, emRef, execute as inExecute, phase, stateRef}
import it.grypho.scala.sigma.opc.{OpcServer, OpcServerConfig}
import it.grypho.scala.sigma.persistence.{Controller, PlcConfig, SigmaProject}
import it.grypho.scala.sigma.runtime.{CellRun, RuntimeValueSource}

import java.util.UUID

/** A `CM_AC` served by the simulation at the SCADA's addresses, shared by `ScadaAcSpec` and
  * the other backends' specs (SIGMA F_0161 step 7c). */
object ScadaAcFixture:

  val ac = AcConfig(
    identity = AcId(UUID.fromString("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57")), kind = "follow", aca = "edge-1", ts = 2,
    inputs = Vector(AcInput("L", CmRef(Tag("LT-01")), "%", range = AcRange(0, 100))),
    outputs = Vector(AcOutput("S", CmRef(Tag("SC-01")), "%", AcRange(10, 90), rate = 5.0, AcRange(40, 60), 0.5)))
  val controller = PrimitiveCM(CmType.AC, Tag("AC-01"), "ctl", ac = Some(ac))
  val em = EquipmentModule("EM-01", "skid",
    controlModules = Vector(PrimitiveCM(CmType.AI, Tag("LT-01"), "level"), PrimitiveCM(CmType.AO, Tag("SC-01"), "speed"),
      controller),
    states = Vector(State("Running", Vector(
      Command(CmRef(Tag("AC-01")), "mode", Some(CommandValue.Literal(2))),
      Command(CmRef(Tag("SC-01")), "set", Some(CommandValue.Ac(Tag("AC-01"), "S", CommandValue.Literal(25))))))))
  val unit = ProcessUnit("U-01", "u", ConditionCatalog(Map.empty), Vector(em),
    Phases(PhaseModelKind.StateMachine, Vector(phase("run")(inExecute(device(emRef("EM-01"), stateRef("Running")))))),
    controller = Some("PLC-1"))
  val cell    = ProcessCell("A", "a", Vector(unit))
  val project = SigmaProject(cells = Vector(cell),
    controllers = Vector(Controller("PLC-1", Some(PlcConfig("Siemens S7-1500", "10.0.0.1")), Some("PL1"))))

  /** A run in Execute, served on an OPC UA server with its SCADA blocks, and a client on it. */
  def withRun[A](f: (OpcUaClient, CellRun, RuntimeValueSource) => A): A =
    val run = CellRun(cell, UnitMode.standard).fold(e => fail(e), identity)
    val vs  = run.source("U-01").getOrElse(fail("no U-01"))
    Vector("Reset", "Start").foreach { c =>
      vs.write(vs.tag(RuntimeTags.cmd(c)), BoolSignal(true))
      (1 to 3).foreach(_ => run.stepOnce())
    }
    val server = new OpcServer(OpcServerConfig(port = 0, serverName = "scada-ac-test"))
    server.start()
    server.loadProject(project, run, Set("A" -> "U-01"))
    val client = OpcUaClient.create(server.endpointUrl)
    client.connect()
    try f(client, run, vs)
    finally
      try client.disconnect() catch case _: Exception => ()
      server.stop()

  /** The index of the Siemens namespace on the server `c` is connected to. */
  def namespace(c: OpcUaClient): Int =
    val id = new ReadValueId(new NodeId(0, 2255), AttributeId.Value.uid(), null, QualifiedName.NULL_VALUE) // null-ok: Milo indexRange
    c.read(0.0, TimestampsToReturn.Neither, java.util.List.of(id)).getResults()(0)
      .getValue.getValue.asInstanceOf[Array[String]].indexOf(ScadaAddresses.SiemensNamespaceUri)

  def int(v: AnyRef): Int = v match
    case i: java.lang.Integer => i.intValue
    case other                => fail(s"not an Int32: $other")