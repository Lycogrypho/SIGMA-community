package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{
  CompositeCm, ControlModule, EquipmentModule, PrimitiveCM, ProcessCell, UnitMode, Validate
}

/** The one rule for turning a model name into a PLC identifier, shared by the ST,
  * SCL and L5X backends (SIGMA F_0003).
  *
  * Each backend used to carry its own copy, and they disagreed: ST's replaced `/`
  * and TIA's and Rockwell's did not. Harmless while no identifier an integrator
  * binds to came from a model name — and no longer harmless once the PackTags
  * instances did: a unit id containing `/` was `A_B_Command` in ST and an illegal
  * `A/B_Command` in the other two. None of the four characters is legal in an
  * IEC 61131-3 or Logix identifier, so each becomes an underscore everywhere.
  */
private[generators] object PlcIdentifiers:

  /** [[it.grypho.scala.sigma.core.behavior.Validate.normalizedName Validate.normalizedName]]:
    * the fold the collision checks predict is the fold the backends emit (SIGMA F_0126). */
  def ident(name: String): String = Validate.normalizedName(name)

  private val Identifier = "[A-Za-z_][A-Za-z0-9_]*".r

  /** Whether `name`, folded, is an IEC 61131-3 and Logix identifier. */
  def valid(name: String): Boolean = Identifier.matches(ident(name))

  /** The name of `cell`, every unit id, EM id, EM state, phase, parameter and module tag of it,
    * every tag only a condition reads (F_0016), and every unit mode, that a backend folds into an
    * identifier (`STATE_<state>`, `MODE_<mode>` included), refused when the fold is not one (SIGMA F_0115): `ident` folds four characters only, so a `"`, a
    * `<`, a `(` or a leading digit reached a declaration, an L5X attribute or a comment as it
    * was. Checked beside [[ParamVars.checkEmIdents]] by every PLC backend. */
  def checkIdents(cell: ProcessCell, modes: Vector[UnitMode]): Unit =
    def tags(cm: ControlModule): Vector[String] = cm match
      case p: PrimitiveCM => Vector(p.tag.value)
      case c              => CompositeCm.channels(c).map(_.tag.value)
    val named: Vector[(String, String)] = Vector("cell" -> cell.name) ++ cell.units.flatMap { u =>
      ("unit" -> u.id) +:
        (EquipmentModule.tree(u.equipmentModules).flatMap((_, em) =>
          (("equipment module" -> em.id) +: em.parameters.map("parameter" -> _.name)) ++
            em.states.map("state" -> _.name) ++ em.controlModules.flatMap(tags).map("tag" -> _)) ++
          u.phases.phases.flatMap(ph => ("phase" -> ph.name) +: ph.parameters.map("parameter" -> _.name)))
    } ++ TagReads.conditionOnly(cell).map((t, _) => "tag" -> t) ++ modes.map("mode" -> _.name)
    val bad = named.filterNot((_, n) => valid(n)).distinct
    if bad.nonEmpty then
      throw IllegalArgumentException(
        s"${bad.map((what, n) => s"$what '$n'").mkString(", ")} in cell '${cell.name}' would not be " +
          "a PLC identifier: use letters, digits and _ (- . / and space become _), not starting with a digit")
