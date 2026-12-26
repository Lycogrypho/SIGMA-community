package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{AcRecord, Condition, ConditionCatalog, ConditionRef, PrimitiveCM, Tag}

/** What an EM command's guards do in generated code (SIGMA F_0044; SIGMA DesignNotes §5.46).
  *
  * Decided 2026-10-13: a command applies only *while* all its guards hold; while
  * one does not, the CM gets its not-commanded value — a DO `FALSE`, an AO `0.0`. The three
  * backends' EM emitters read the rule from here, so it has one definition; each passes its
  * own permit compiler, which is the one its CM interlocks use, so a condition means the same
  * as a guard and as an interlock.
  *
  * A command with no guards — or only `AlwaysTrue` — emits exactly what it did before.
  */
private[generators] object CommandGuards:

  /** The permit `guards` impose, or `None` when nothing gates the command.
    *
    * `AlwaysFalse` makes the whole permit `FALSE`. A name the catalog lacks — which
    * `Validate` refuses — compiles to `FALSE` with a TODO: a guard that cannot be read
    * de-energises rather than permits. */
  def permit(guards: Vector[ConditionRef], catalog: ConditionCatalog)(compile: Condition => String): Option[String] =
    val live = guards.filterNot(_ == ConditionRef.AlwaysTrue).distinct
    if live.contains(ConditionRef.AlwaysFalse) then Some("FALSE")
    else
      val parts = live.map { g =>
        catalog.get(g).fold(s"FALSE (* SIGMA:TODO unresolved guard ref: ${GeneratedText.comment(g.name)} *)")(compile)
      }
      parts match
        case Vector()  => None
        case Vector(p) => Some(p)
        case ps        => Some(ps.map(p => s"($p)").mkString(" AND "))

  /** A digital command: an on-action follows the permit, an off-action is `FALSE` either way. */
  def digital(target: String, on: Boolean, permit: Option[String]): String =
    val v = if !on then "FALSE" else permit.getOrElse("TRUE")
    s"$target := $v;"

  /** A digital command that follows a `Bool` parameter (SIGMA F_0014): its value while the permit
    * holds, `FALSE` otherwise — the action does not choose it. */
  def follows(target: String, value: String, permit: Option[String]): String =
    permit match
      case None    => s"$target := $value;"
      case Some(p) => s"$target := $value AND ($p);"

  /** An analog command: the value while the permit holds, `0.0` otherwise. One line, so
    * the caller indents it like any other assignment. */
  def analog(target: String, value: String, permit: Option[String]): String =
    permit match
      case None    => s"$target := $value;"
      case Some(p) => s"IF $p THEN $target := $value; ELSE $target := 0.0; END_IF;"

  /** An analog command handed to an advanced controller's output (SIGMA F_0096, DECISION A): the
    * output's `applied` value while the controller is `active`, `otherwise` while it is not, and
    * `0.0` while the permit fails, as [[analog]]. */
  def handed(target: String, active: String, applied: String, otherwise: String, permit: Option[String]): String =
    permit match
      case None    => s"IF $active THEN $target := $applied; ELSE $target := $otherwise; END_IF;"
      case Some(p) =>
        s"IF ($p) AND $active THEN $target := $applied; ELSIF $p THEN $target := $otherwise; ELSE $target := 0.0; END_IF;"

  /** What an AO handed to output `output` of `controller` reads: the controller's record member
    * holding the output's applied value, if `controller` is one of `cms`' `CM_AC`s with that
    * output. `None` is what validation refuses; the caller then writes `otherwise` alone. */
  def appliedMember(cms: Map[Tag, PrimitiveCM], controller: Tag, output: String): Option[String] =
    cms.get(controller).flatMap(_.ac).flatMap(AcRecord.applied(_, output))
