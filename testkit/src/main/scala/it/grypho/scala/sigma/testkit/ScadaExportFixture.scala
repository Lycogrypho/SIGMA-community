package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.GeneratedFile
import it.grypho.scala.sigma.persistence.*

/** SIGMA F_0066 — one unit on PLC-1: an AI, a DO, an AO and a two-state valve, no phases. Its block the
  * SCADA reads has 18 members — each primitive's value, enable status, auto status for the two
  * outputs, faults; both valve channels; the EM state — and the block it writes 14, seven
  * commands for each primitive output. Shared by the four SCADA exports' specs. */
object ScadaExportFixture:

  val siemensNs = "http://www.siemens.com/simatic-s7-opcua"

  private def unit(controller: Option[String]) = ProcessUnit("U-01", "Test Unit", ConditionCatalog(Map.empty),
    Vector(EquipmentModule("EM-01", "Heater", controlModules = Vector(
      ControlModule(CmType.AI, Tag("TT-01-01-01"), "Temperature Sensor"),
      ControlModule(CmType.DO, Tag("HT-01-01-01"), "Heater"),
      ControlModule(CmType.AO, Tag("PMP.01.01.01"), "Pump speed"),
      CM_V2S(Tag("V01-cmd"), Tag("V01-fb"), "Feed Valve")))),
    Phases(PhaseModelKind.StateMachine, Vector.empty), controller = controller)

  def project(brand: String = "Siemens S7-1500", conn: Connection = Connection()): SigmaProject = SigmaProject(
    cells = Vector(ProcessCell("TankCell", "Tank Cell", Vector(unit(Some("PLC-1"))))),
    controllers = Vector(Controller("PLC-1", Some(PlcConfig(brand, "10.0.0.1")), Some("PL1"), conn)))

  /** No controller declared: the cell is its own, of no known brand. */
  val implicitProject: SigmaProject = SigmaProject(cells = Vector(ProcessCell("TankCell", "Tank Cell", Vector(unit(None)))))

  val readMembers  = 18
  val writeMembers = 14

  def file(files: Vector[GeneratedFile], path: String): String =
    files.find(_.path == path).fold(throw AssertionError(s"no $path among ${files.map(_.path)}"))(_.content)

  /** The rows of a delimited file, its header dropped. */
  def rows(content: String): Vector[String] = content.split("\n").toVector.tail.filter(_.nonEmpty)

  /** The fields of one CSV row, a quoted field unquoted. */
  def fields(row: String, delimiter: Char = ','): Vector[String] =
    val out = Vector.newBuilder[String]
    val cur = StringBuilder()
    var quoted = false
    var i = 0
    while i < row.length do
      val c = row(i)
      if quoted then
        if c == '"' && i + 1 < row.length && row(i + 1) == '"' then { cur += '"'; i += 1 }
        else if c == '"' then quoted = false
        else cur += c
      else if c == '"' then quoted = true
      else if c == delimiter then { out += cur.toString; cur.clear() }
      else cur += c
      i += 1
    out += cur.toString
    out.result()
