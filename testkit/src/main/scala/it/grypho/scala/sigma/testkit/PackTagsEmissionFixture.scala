package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.matchers.should.Matchers.*

/** M42.16a — the phase-only cell, its phaseless twin and the unit whose reserved conditions drive
  * the interlock members, with the readers the backends' specs share. Shared by
  * `PackTagsEmissionSpec` and the other backends' specs (SIGMA F_0161 step 7b). */
object PackTagsEmissionFixture:

  def param(n: String) = Parameter(n, "u", 0, 100)

  // Four phase-parameter slots — Rate is declared by both phases and gets a slot in each
  // (SIGMA F_0004 step 5, decided 2026-10-13) — and two EM parameters.
  val fill  = Phase("fill",  Map.empty, Vector.empty, Vector(param("Target"), param("Rate")))
  val drain = Phase("drain", Map.empty, Vector.empty, Vector(param("Rate"), param("Delay")))
  val em    = EquipmentModule("EM-01", "valve group", parameters = Vector(param("Open"), param("Close")))
  val unit  = ProcessUnit("U-01", "tank", ConditionCatalog(Map.empty), Vector(em),
                Phases(PhaseModelKind.StateMachine, Vector(fill, drain)))
  val idle  = ProcessUnit("U-02", "spare", ConditionCatalog(Map.empty), Vector.empty,
                Phases(PhaseModelKind.StateMachine, Vector.empty))

  val phased    = SigmaProject(cells = Vector(ProcessCell("Plant", "p", Vector(unit, idle))))
  val phaseless = SigmaProject(cells = Vector(ProcessCell("Bare", "b", Vector(idle))))

  val modes = UnitMode.standard.size   // 3
  val states = OuterStateRegistry.all.size

  def file(gen: Generator, project: SigmaProject, suffix: String): String =
    gen.generate(project).find(_.path.endsWith(suffix)).map(_.content)
      .getOrElse(fail(s"no $suffix among ${gen.generate(project).map(_.path)}"))

  /** The text of one `TYPE` block, from its header to the next `END_TYPE`. */
  def typeBlock(src: String, header: String): String =
    val start = src.indexOf(header)
    withClue(s"'$header' not found: ")(start should be >= 0)
    src.substring(start, src.indexOf("END_TYPE", start))

  val reasons = PackTagRegistry.stubs.map(_.source).collect { case PackTagSource.Stub(r) => r }

  // equipmentBlocked reads a tag; equipmentStarved is built from another
  // condition, which the Rockwell compiler could not inline before 16b; and
  // materialInterlocked is absent, so its member must be written FALSE.
  val guarded = ProcessUnit("U-03", "press", ConditionCatalog(Map(
      "equipmentBlocked" -> Condition.Status(Tag("LS-01")),
      "lowLevel"         -> Condition.BelowThreshold(Tag("LT-01"), Threshold.Literal(10.0)),
      "equipmentStarved" -> Condition.Ref("lowLevel"))),
    Vector.empty, Phases(PhaseModelKind.StateMachine, Vector(fill)))
  val interlocked = SigmaProject(cells = Vector(ProcessCell("Line", "l", Vector(guarded))))
