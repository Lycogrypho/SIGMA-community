package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.*
import org.scalatest.Assertions.fail

import java.util.UUID

/** SIGMA F_0097 — a unit with one `CM_AC` following a level with a speed, and the members of its SCADA
  * rows the exports must mark as signed and must not. Shared by `AcScadaExportSpec` and its pro
  * halves (SIGMA F_0161 step 7b). */
object AcScadaExportFixture:

  val ac = AcConfig(
    identity = AcId(UUID.fromString("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57")), kind = "follow", aca = "edge-1", ts = 2,
    inputs = Vector(AcInput("L", CmRef(Tag("LT-01")), "%", range = AcRange(0, 100))),
    outputs = Vector(AcOutput("S", CmRef(Tag("SC-01")), "%", AcRange(10, 90), rate = 5.0, AcRange(40, 60), 0.5)))
  val em = EquipmentModule("EM-01", "skid", controlModules = Vector(
    PrimitiveCM(CmType.AI, Tag("LT-01"), "level"), PrimitiveCM(CmType.AO, Tag("SC-01"), "speed"),
    PrimitiveCM(CmType.AC, Tag("AC-01"), "ctl", ac = Some(ac))))
  val unit    = ProcessUnit("U-01", "unit", ConditionCatalog(Map.empty), Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))
  val project = SigmaProject(cells = Vector(ProcessCell("Cell", "Cell", Vector(unit))), acas = Vector(AcaInstance("edge-1")))

  def at(files: Vector[GeneratedFile], suffix: String): String =
    files.find(_.path.endsWith(suffix)).getOrElse(fail(s"no file ending with '$suffix'")).content

  /** The lines of `content` naming member `m` of the controller's rows. */
  def rows(content: String, m: String): Vector[String] =
    content.linesIterator.filter(_.contains(s"CM_AC_01_$m")).toVector

  val signed   = Vector("Edit_Output1_Rate", "Edit_Input1_RangeLo", "ParamApply")
  val unsigned = Vector("Output1_Rate", "Aca_Cycle", "Output1_Target", "AlmAck", "Plc_Cycle")
