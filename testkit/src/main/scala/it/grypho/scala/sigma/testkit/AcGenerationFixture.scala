package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import it.grypho.scala.sigma.generators.*
import org.scalatest.Assertions.fail

import java.util.UUID

/** SIGMA F_0096 — the `CM_AC` project that `AcGenerationSpec` and the other backends' specs generate, and the
  * variants their describe blocks share (SIGMA F_0161 step 7b).
  *
  * The backends take the record's checksum through the port
  * [[it.grypho.scala.sigma.core.behavior.AcEntryChecksum AcEntryChecksum]], whose provider is
  * the contract's, which the open modules cannot see (SIGMA F_0164): a spec generates [[withChecksum]],
  * under [[NamedChecksum]], and finds its value in the record. The checksum itself is tested where
  * the contract is installed. */
object AcGenerationFixture:

  /** A stand-in checksum that changes with the controller's unit-scoped name and its PLC, which
    * the real one covers too. */
  object NamedChecksum extends AcEntryChecksum:
    def checksum(cell: ProcessCell, unit: ProcessUnit, cm: PrimitiveCM, a: AcConfig): Int =
      (RuntimeTags.unitScope(cell.name, unit.id) + cm.tag.value + "@" + ControllerLayout.of(cell, unit)).hashCode

  /** `body`, generated with [[NamedChecksum]] behind the port. */
  def withChecksum[A](body: => A): A = AcEntryChecksum.using(NamedChecksum)(body)

  val ac = AcConfig(
    identity = AcId(UUID.fromString("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57")), kind = "mpc", aca = "edge-1", ts = 2,
    inputs = Vector(AcInput("PT1", CmRef(Tag("PT-01")), "bar", range = AcRange(0, 10)),
      AcInput("PT2", CmRef(Tag("PT-02")), "bar", range = AcRange(0, 10))),
    cvs = Vector(AcCv("dP", "bar", Map("PT1" -> 1.0, "PT2" -> -1.0), AcCvRole.Upper, AcRange(0, 5), learnUpper = Some(4.5))),
    outputs = Vector(AcOutput("P1", CmRef(Tag("P-01")), "%", AcRange(10, 90), 2.5, AcRange(20, 80), 0.25)))
  val acCm = PrimitiveCM(CmType.AC, Tag("AC-01"), "dP limit", ac = Some(ac))
  val em = EquipmentModule("EM-01", "skid", controlModules = Vector(
    PrimitiveCM(CmType.AI, Tag("PT-01"), "inlet"), PrimitiveCM(CmType.AI, Tag("PT-02"), "outlet"),
    PrimitiveCM(CmType.AO, Tag("P-01"), "pump"), acCm))
  val unit    = ProcessUnit("U-01", "unit", ConditionCatalog(Map.empty), Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))
  val cell    = ProcessCell("Cell", "Cell", Vector(unit))
  val project = SigmaProject(cells = Vector(cell), acas = Vector(AcaInstance("edge-1")))
  val sum     = NamedChecksum.checksum(cell, unit, acCm, ac)

  def at(files: Vector[GeneratedFile], suffix: String): String =
    files.find(_.path.endsWith(suffix)).getOrElse(fail(s"no file ending with '$suffix'")).content

  /** SIGMA F_0098 step 3: the project on a declared controller. */
  object OnController:
    val onPlc = project.copy(cells = Vector(cell.copy(controller = Some("PLC1"))), controllers = Vector(Controller("PLC1")))
    val named = NamedChecksum.checksum(onPlc.cells.head, unit, acCm, ac)

  /** SIGMA F_0096 step 4 (DECISION A): a state hands the AO to the controller's output. */
  object HandedAo:
    val handing = em.copy(
      parameters = Vector(Parameter("fallback", "%", 0, 100)),
      states = Vector(
        State("run", Vector(Command(CmRef(Tag("P-01")), "set",
          Some(CommandValue.Ac(Tag("AC-01"), "P1", CommandValue.Literal(5.0)))))),
        State("auto", Vector(Command(CmRef(Tag("P-01")), "set",
          Some(CommandValue.Ac(Tag("AC-01"), "P1", CommandValue.Param(ParamRef("fallback")))), Vector(ConditionRef("ok")))))))
    val catalog = ConditionCatalog(Map("ok" -> Condition.OverThreshold(Tag("PT-01"), Threshold.Literal(1.0))))
    val p = project.copy(cells = Vector(cell.copy(units = Vector(unit.copy(conditions = catalog, equipmentModules = Vector(handing))))))

  /** SIGMA F_0096 step 5 (DECISION B): the states command the controller by the contract's member path. */
  object Commanded:
    def to(action: String, v: Option[CommandValue] = None, guards: Vector[ConditionRef] = Vector.empty) =
      Command(CmRef(Tag("AC-01")), action, v, guards)
    val commanding = em.copy(
      parameters = Vector(Parameter("st", "", 0, 1)),
      states = Vector(
        State("auto", Vector(to("mode", Some(CommandValue.Literal(2))), to("station", Some(CommandValue.Param(ParamRef("st")))),
          to("excitation.allowed", Some(CommandValue.Literal(1)), Vector(ConditionRef("ok"))), to("autotune.request"))),
        State("restore", Vector(to("restore.request", Some(CommandValue.Literal(3))),
          to("cv.dP.limit", Some(CommandValue.Literal(4.5)))))))
    val catalog = ConditionCatalog(Map("ok" -> Condition.OverThreshold(Tag("PT-01"), Threshold.Literal(1.0))))
    val p = project.copy(cells = Vector(cell.copy(units = Vector(unit.copy(conditions = catalog, equipmentModules = Vector(commanding))))))
