package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.*

/** SIGMA F_0069, SIGMA F_0070 — the project `ConditionReadsSpec` and the other backends' specs share: conditions on a
  * primitive module, a composite's channel and tags no module declares (SIGMA F_0161 step 7b). */
object ConditionReadsFixture:

  val valve = EquipmentModule("EM-01", "inlet", controlModules = Vector(
    CM_V2S(Tag("XV-01"), Tag("ZS-01"), "inlet valve"),
    ControlModule(CmType.DO, Tag("P-01"), "pump"),
    ControlModule(CmType.DI, Tag("LS-01"), "high level")))
  val conds = ConditionCatalog(Map(
    "closed"  -> Condition.Status(Tag("ZS-01")),
    "running" -> Condition.Status(Tag("P-01")),
    "high"    -> Condition.Status(Tag("LS-01")),
    // tags no control module declares, read by a condition only
    "remote"  -> Condition.Status(Tag("XS-99")),
    "hot"     -> Condition.OverThreshold(Tag("TT-99"), Threshold.Literal(80))))
  def guardedBy(tag: String, cond: String) = ControlModule(CmType.DO, Tag(tag), cond, ConditionRef(cond))
  val guarded = EquipmentModule("EM-02", "guard", controlModules = Vector(
    guardedBy("P-02", "closed"), guardedBy("P-03", "running"), guardedBy("P-04", "high"),
    guardedBy("P-05", "remote"), guardedBy("P-06", "hot")))
  val project = SigmaProject(cells = Vector(ProcessCell("C", "c", Vector(
    ProcessUnit("U-01", "u", conds, Vector(valve, guarded), Phases(PhaseModelKind.StateMachine, Vector.empty))))),
    ioMap = Some(IoMaps.from("C" -> IoMap(Map(Tag("XS-99") -> IOAddress("%IX9.0"))))))

  def all(files: Vector[GeneratedFile]) = files.map(_.content).mkString("\n")
