package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.*
import org.scalatest.Assertions.fail

/** SIGMA F_0010 steps 3-5 — the project `AccumulatorGenerationSpec` and the other backends' specs share: one EM
  * with a run-hour meter, a totalizer and a counter (SIGMA F_0161 step 7b). */
object AccumulatorGenerationFixture:

  val em = EquipmentModule("EM-01", "pump",
    controlModules = Vector(
      PrimitiveCM(CmType.AI, Tag("FT-01"), "flow"), PrimitiveCM(CmType.DI, Tag("LS-01"), "switch"),
      PrimitiveCM(CmType.DO, Tag("XV-01"), "valve"),
      dsl.runHour(Tag("RH-01"), "pump hours", "Running").asInstanceOf[PrimitiveCM]
        .copy(configParams = Map("Config_MaintInterval" -> 500.0)),
      dsl.totalizer(Tag("TOT-01"), "total", Tag("FT-01")), dsl.counter(Tag("CNT-01"), "strokes", Tag("LS-01"))),
    states = Vector(
      State("Idle", Vector(Command(CmRef(Tag("RH-01")), "reset"))),
      State("Running", Vector(Command(CmRef(Tag("XV-01")), "open")))))
  val project = SigmaProject(cells = Vector(ProcessCell("Cell", "Cell", Vector(
    ProcessUnit("U-01", "unit", ConditionCatalog(Map.empty), Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))))))

  def at(files: Vector[GeneratedFile], suffix: String): String =
    files.find(_.path.endsWith(suffix)).getOrElse(fail(s"no file ending with '$suffix'")).content
