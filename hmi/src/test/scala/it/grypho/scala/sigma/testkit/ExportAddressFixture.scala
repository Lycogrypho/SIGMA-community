package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.Generator
import it.grypho.scala.sigma.hmi.OpcTestClient
import it.grypho.scala.sigma.opc.{OpcServer, OpcServerConfig}
import it.grypho.scala.sigma.persistence.{Connection, Controller, PlcConfig, SigmaProject}
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.scalatest.Assertions.withClue
import org.scalatest.matchers.should.Matchers.*

/** The SCADA exports' addresses against a live server, shared by the
  * exports' address specs (SIGMA F_0161 step 7c). */
object ExportAddressFixture:

  private def unit(id: String, tag: String, controller: Option[String] = None) =
    ProcessUnit(id, id, ConditionCatalog(Map.empty),
      Vector(EquipmentModule(s"EM-$id", "em", controlModules = Vector(
        ControlModule(CmType.DO, Tag(tag), "valve"),
        CM_V2S(Tag(s"$tag-O"), Tag(s"$tag-C"), "two-state valve")))),
      Phases(PhaseModelKind.StateMachine, Vector.empty), controller = controller)

  // An implicit controller of no known brand, a Siemens one and a CODESYS one: every spelling.
  val project = SigmaProject(
    cells = Vector(ProcessCell("Plant", "p", Vector(unit("U-01", "XV-01"), unit("U-02", "XV-02", Some("PLC-2")),
      unit("U-03", "XV-03", Some("PLC-3"))))),
    controllers = Vector(
      Controller("PLC-2", Some(PlcConfig("Siemens S7-1500", "10.0.0.2")), Some("PL2")),
      Controller("PLC-3", Some(PlcConfig("CODESYS", "10.0.0.3")), Some("PL3"),
        Connection(opcUaNamespaceUri = Some("urn:codesys:plc3"), opcUaDevice = Some("Dev3")))))

  /** `nsu=<uri>;s=<id>`, once a CSV's doubled quotes and a JSON string's escaped ones are undone. */
  private val address =
    """nsu=([A-Za-z0-9:/._\-]+);s=("[A-Za-z0-9_]+"\."[A-Za-z0-9_]+"|\|var\|[A-Za-z0-9_.]+|[A-Za-z0-9_]+\.[A-Za-z0-9_]+)""".r

  private def addresses(content: String): Vector[(String, String)] =
    address.findAllMatchIn(content.replace("\\\"", "\"").replace("\"\"", "\"")).map(m => (m.group(1), m.group(2))).toVector

  /** Every address `generators` write, each checked against the simulation's server; all of them,
    * for the caller's own assertions. */
  def checkedAddresses(generators: Vector[Generator]): Vector[(String, String)] =
    val opc = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-export-test"))
    opc.start()
    try
      opc.loadProject(project)
      val client = OpcTestClient(opc.endpointUrl)
      client.connect()
      try
        val exports = generators
          .map(g => g.getClass.getSimpleName -> g.generate(project).map(_.content).flatMap(addresses))
        exports.foreach { (name, found) =>
          withClue(s"$name: "):
            found should not be empty
            found.filterNot((uri, id) => client.readValue(new NodeId(client.namespaceIndex(uri), id)).getStatusCode.isGood) shouldBe
              empty
        }
        exports.flatMap(_._2)
      finally client.disconnect()
    finally opc.stop()