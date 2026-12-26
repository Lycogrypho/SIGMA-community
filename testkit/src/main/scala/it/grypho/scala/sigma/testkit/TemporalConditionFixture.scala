package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.generators.*
import org.scalatest.Assertions.fail

/** SIGMA F_0132 — the projects with and without temporal conditions that `TemporalConditionSpec` and
  * the other backends' specs generate, and the helpers reading what a backend wrote (SIGMA F_0161 step 7b). */
object TemporalConditionFixture:

  def unit(id: String, n: String, catalog: Map[String, Condition]): ProcessUnit =
    val valve = PrimitiveCM(CmType.DO, Tag(s"XV-$n"), "valve", ConditionRef("wave"))
    ProcessUnit(id, s"Tank $n", ConditionCatalog(catalog),
      Vector(EquipmentModule("EM-1", "Inlet", controlModules = Vector(valve))),
      Phases(PhaseModelKind.StateMachine, Vector(Phase("Fill",
        execute = PhaseSlot.Flat(Vector.empty), aborting = PhaseSlot.Flat(Vector.empty)))))

  val temporal = Map[String, Condition](
    "wave"  -> Condition.SquareWave(Duration(1000L), 0.5),
    "pulse" -> Condition.PeriodicPulse(Duration(250L)),
    "late"  -> Condition.Clock(Duration(5000L)),
    "equipmentBlocked" -> Condition.And(Condition.Ref("late"), Condition.Ref("pulse")))

  val project = SigmaProject(cells = Vector(ProcessCell("Plant", "Plant", Vector(
    unit("U-01", "01", temporal), unit("U-02", "02", temporal)))))

  /** Two units, neither using a temporal condition: nothing of the clock may appear. */
  val plain = SigmaProject(cells = Vector(ProcessCell("Plant", "Plant", Vector(
    unit("U-01", "01", Map("wave" -> Condition.Status(Tag("LS-01"))))))))

  def files(gen: Generator, p: SigmaProject): Map[String, String] =
    gen.generate(p).map(f => f.path -> f.content).toMap

  def named(fs: Map[String, String], suffix: String): String =
    fs.collectFirst { case (p, c) if p.endsWith(suffix) => c }
      .getOrElse(fail(s"no file ending '$suffix' in ${fs.keys.toVector.sorted}"))
