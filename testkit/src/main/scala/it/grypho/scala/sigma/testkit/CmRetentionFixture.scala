package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.*
import org.scalatest.Assertions.fail

/** SIGMA F_0010 step 1 — the project `CmRetentionSpec` and the other backends' specs share: one EM with a module of
  * each primitive type, the AI configured (SIGMA F_0161 step 7b). */
object CmRetentionFixture:

  val em = EquipmentModule("EM-01", "tank", controlModules = Vector(
    PrimitiveCM(CmType.DO, Tag("XV-01"), "valve"), PrimitiveCM(CmType.DI, Tag("LS-01"), "switch"),
    PrimitiveCM(CmType.AO, Tag("SP-01"), "speed"), PrimitiveCM(CmType.AI, Tag("LT-01"), "level",
      configParams = Map("Config_H" -> 80.0))))
  val project = SigmaProject(cells = Vector(ProcessCell("Cell", "Cell", Vector(
    ProcessUnit("U-01", "unit", ConditionCatalog(Map.empty), Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))))))

  def at(files: Vector[GeneratedFile], suffix: String): String =
    files.find(_.path.endsWith(suffix)).getOrElse(fail(s"no file ending with '$suffix'")).content
