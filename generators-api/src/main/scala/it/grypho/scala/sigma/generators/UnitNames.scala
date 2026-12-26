package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{EquipmentModule, ProcessUnit}

/** How every backend names a unit's equipment modules and phases in generated code (SIGMA F_0110).
  *
  * Each name carries its unit, as `ParamVars.phaseIdent` always did: two units of one
  * controller (two instances of one unit class, the common case) may share an EM id or a phase
  * name, and an unscoped block, file or instance is then one for both. An
  * EM is named by its whole path, so two parents' inner EMs of one id get two types.
  */
private[generators] object UnitNames:

  /** The EM at `path` of `unitId`: its block type follows `FB_`, its file `em_`, and a
    * top-level EM's instance is this name itself. */
  def em(unitId: String, path: String): String =
    s"${PlcIdentifiers.ident(unitId)}_${PlcIdentifiers.ident(path)}"

  /** How code outside the EM reaches the instance at `path`: the top-level EM's instance, then
    * each inner EM by its plain id, a member of its parent's block. */
  def emAccess(unitId: String, path: String): String =
    val segs = path.split('/').toVector
    (em(unitId, segs.head) +: segs.tail.map(PlcIdentifiers.ident)).mkString(".")

  /** [[emAccess]] as SCL spells it: the top-level EM's instance is a global DB, so quoted. */
  def emDbAccess(unitId: String, path: String): String =
    val segs = path.split('/').toVector
    (s"\"${em(unitId, segs.head)}\"" +: segs.tail.map(PlcIdentifiers.ident)).mkString(".")

  /** The phase `phase` of `unitId`: its block type follows `FB_Phase_`, its file `phase_`. */
  def phase(unitId: String, phase: String): String =
    s"${PlcIdentifiers.ident(unitId)}_${PlcIdentifiers.ident(phase)}"

/** One unit's EMs as its phases reach them (SIGMA F_0110): each path's state indices, by unit, since
  * two units may share a path. */
private[generators] final case class UnitEms(unitId: String, states: Map[String, Map[String, Int]]):
  def get(path: String): Option[Map[String, Int]] = states.get(path)  // get-ok: Map.get as the lookup

private[generators] object UnitEms:

  /** Every EM path of `unit`, inner EMs included, with its states' 0-based indices. */
  def of(unit: ProcessUnit): UnitEms =
    UnitEms(unit.id, EquipmentModule.tree(unit.equipmentModules).map { (path, em) =>
      path -> em.states.zipWithIndex.map { (st, i) => st.name -> i }.toMap
    }.toMap)
