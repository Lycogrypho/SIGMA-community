package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.{Connection, Controller, OpcUaIdentity, PlcConfig, SigmaProject}

import java.util.UUID

/** Two units on two controllers, each with a `CM_AC`, and the controllers' OPC UA identities:
  * shared by `ControllerSecurityDslSpec` and the ACA configuration's spec (SIGMA F_0161 step 7d). */
object AcaConfigFixture:

  def config(id: String, aca: String, ao: String) = AcConfig(
    identity = AcId(UUID.fromString(id)), kind = "mpc", aca = aca, ts = 2,
    inputs = Vector(AcInput("PT1", CmRef(Tag("PT-01")), "bar", range = AcRange(0, 10)),
      AcInput("PT2", CmRef(Tag("PT-02")), "bar", range = AcRange(0, 10))),
    cvs = Vector(AcCv("dP", "bar", Map("PT1" -> 1.0, "PT2" -> -1.0), AcCvRole.Upper, AcRange(0, 5), learnUpper = Some(4.5))),
    outputs = Vector(AcOutput("P1", CmRef(Tag(ao)), "%", AcRange(10, 90), 2.5, AcRange(20, 80), 0.25)))

  def unit(id: String, ac: AcConfig, controller: String) = ProcessUnit(id, "unit", ConditionCatalog(Map.empty),
    Vector(EquipmentModule("EM-01", "skid", controlModules = Vector(
      PrimitiveCM(CmType.AI, Tag("PT-01"), "inlet"), PrimitiveCM(CmType.AI, Tag("PT-02"), "outlet"),
      PrimitiveCM(CmType.AO, Tag("P-01"), "pump"), PrimitiveCM(CmType.AC, Tag("AC-01"), "dP limit", ac = Some(ac))))),
    Phases(PhaseModelKind.StateMachine, Vector.empty), controller = Some(controller))

  // Two units on two controllers, a Siemens and a CODESYS one, both on ACA edge-1; a third on another ACA.
  val u1 = unit("U-01", config("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57", "edge-1", "P-01"), "PLC-1")
  val u2 = unit("U-02", config("1b2c3d4e-5f60-4718-9a0b-c1d2e3f40516", "edge-1", "P-01"), "PLC-2")
  val u3 = unit("U-03", config("2b2c3d4e-5f60-4718-9a0b-c1d2e3f40516", "edge 2", "P-01"), "PLC-2")
  val cell = ProcessCell("Cell", "cell", Vector(u1, u2, u3))
  val project = SigmaProject(cells = Vector(cell),
    controllers = Vector(
      Controller("PLC-1", Some(PlcConfig("Siemens S7-1500", "10.0.0.1")), Some("PL1")),
      Controller("PLC-2", Some(PlcConfig("Codesys", "10.0.0.2")), Some("PL2"),
        Connection(opcUaNamespaceUri = Some("urn:site:plc2"), opcUaDevice = Some("Dev2")))),
    acas = Vector(AcaInstance("edge-1"), AcaInstance("edge 2"), AcaInstance("idle")))

  /** `project` with PLC-1's connection `c1` and PLC-2's `c2`, PLC-2 keeping its namespace. */
  def secured(c1: Connection, c2: Connection) = project.copy(controllers = project.controllers.map {
    case c if c.name == "PLC-1" => c.copy(conn = c1)
    case c                      => c.copy(conn = c2.copy(opcUaNamespaceUri = Some("urn:site:plc2")))
  })

  val user = Connection(opcUaSecurityPolicy = Some("Aes128_Sha256_RsaOaep"), opcUaSecurityMode = Some("Sign"),
    opcUaIdentity = Some(OpcUaIdentity.User), opcUaUser = Some("aca-edge"))
  val anonymous = Connection(opcUaSecurityPolicy = Some("None"))
