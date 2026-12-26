package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.*
import org.scalatest.Assertions.fail

/** SIGMA F_0066 — the project `ScadaGenSpec` and the other backends' specs share: PLC-1 runs the unit and receives
  * interface `Level` from PLC-2 (SIGMA F_0161 step 7b). */
object ScadaGenFixture:

  def cm(t: CmType, tag: String) = PrimitiveCM(t, Tag(tag), "", ConditionRef.AlwaysTrue, Map.empty)
  val inner = EquipmentModule("EM-IN", "inner", controlModules = Vector(cm(CmType.DO, "XV-02")))
  val tank  = EquipmentModule("EM-01", "tank", parameters = Vector(Parameter("max", "%", 0.0, 100.0)),
    controlModules = Vector(cm(CmType.AI, "LT-01"), cm(CmType.DO, "XV-01")), equipmentModules = Vector(inner))
  val charge = Phase("Charge", execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat(),
    parameters = Vector(Parameter("dose", "kg", 0.0, 100.0)))
  val u1 = ProcessUnit("U-01", "u", ConditionCatalog(Map.empty), Vector(tank),
    Phases(PhaseModelKind.StateMachine, Vector(charge)), controller = Some("PLC-1"))
  val u2 = ProcessUnit("U-02", "u", ConditionCatalog(Map.empty),
    Vector(EquipmentModule("EM-09", "src", controlModules = Vector(cm(CmType.DI, "LS-09")))),
    Phases(PhaseModelKind.StateMachine, Vector.empty), controller = Some("PLC-2"))

  /** `protocol`: what both ends of `brand` can run, PLC-1 initiating. */
  def project(brand: String, protocol: Protocol = Protocol.OpcUa) = SigmaProject(
    cells = Vector(ProcessCell("A", "a", Vector(u1, u2))),
    controllers = Vector(
      Controller("PLC-1", Some(PlcConfig(brand, "10.0.0.1")), Some("PL1"),
        Connection(interfaceDbBase = Some(900), opcUaNamespaceUri = Some("urn:plc1"), opcUaDevice = Some("Dev1"))),
      Controller("PLC-2", Some(PlcConfig(brand, "10.0.0.2")), Some("PL2"),
        Connection(interfaceDbBase = Some(950), opcUaNamespaceUri = Some("urn:plc2"), opcUaDevice = Some("Dev2")))),
    interfaces = Vector(Interface("Level", "PLC-2", Vector("PLC-1"), protocol,
      selections = Vector(MemberSelection.OfSignal(Tag("LS-09"))))))

  def file(files: Vector[GeneratedFile], path: String): String =
    files.find(_.path == path).fold(fail(s"no $path among ${files.map(_.path)}"))(_.content)
