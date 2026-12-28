package it.grypho.scala.sigma.core.behavior

/** The checks on the condition operands: a tag the expression's text can carry (F_0016), and the
  * two only the resolved plant can settle (SIGMA F_0101), a fault the module raises as it is
  * configured and a link the reading unit's controller keeps a watchdog on. Run by [[Validate.controllers]], so both gates run it on the
  * flattened cells and a class-bound unit's conditions are checked with physical tags. */
object ConditionOperands:

  def validate(
      cells: Vector[ProcessCell], interfaces: Vector[Interface], devices: Vector[DeviceInterface]
  ): List[ValidationError] =
    for
      cell         <- cells.toList
      unit         <- cell.units.toList
      controller    = ControllerLayout.of(cell, unit)
      modules       = primitives(unit.equipmentModules)
      (name, cond) <- unit.conditions.orderedEntries.toList
      node         <- cond.nodes.toList
      reason       <- problem(node, modules, controller, interfaces, devices).toList
    yield ValidationError.InvalidConditionParameter(s"${cell.name}/${unit.id}", name, reason)

  /** The run names of both operands a scenario may inject beside the project's tags: every
    * fault a module of `cells` raises (`fault/<tag>/<member>`), and the lost link of every
    * interface a condition names (`iface/<name>/CommLost`) — what a simulation reads them as. */
  def injectable(cells: Vector[ProcessCell]): Set[String] =
    val faults = CmFaults.all(cells).map(p => RuntimeTags.cmFault(p.cm.tag.value, p.fault.member))
    val links  = for
      cell <- cells
      unit <- cell.units
      cond <- unit.conditions.byName.values.toVector
      name <- cond.nodes.collect { case Condition.CommLost(n) => n }
    yield RuntimeTags.commLost(name)
    (faults ++ links).toSet

  /** Every primitive module of the unit's whole EM tree, by tag. */
  private def primitives(ems: Vector[EquipmentModule]): Map[String, PrimitiveCM] =
    ems.flatMap(em => em.controlModules.collect { case p: PrimitiveCM => p.tag.value -> p } ++
      primitives(em.equipmentModules)).toMap

  private def problem(
      node: Condition, modules: Map[String, PrimitiveCM], controller: String,
      interfaces: Vector[Interface], devices: Vector[DeviceInterface]
  ): Option[String] = node match
    case Condition.Status(t)            => tagProblem(t)
    case Condition.OverThreshold(t, _)  => tagProblem(t)
    case Condition.BelowThreshold(t, _) => tagProblem(t)
    case Condition.CmFault(t, m) => tagProblem(t).orElse(modules.get(t.value) match
      case None     => Some(s"fault '$m' names '${t.value}', which is no primitive control module of this unit")
      case Some(cm) => faultProblem(cm, m))
    case Condition.CommLost(n) => Interfaces.commLostSource(n, controller, interfaces, devices).left.toOption
    case _ => None

  /** Why [[ConditionExpr]] would not read `t` back as it renders it: `,` separates a leaf's
    * arguments, `(` and `)` bound them, and each is trimmed. */
  private def tagProblem(t: Tag): Option[String] =
    Option.when(t.value.exists(",()".contains(_)) || t.value.trim != t.value)(
      s"tag '${t.value}' holds a ',', a '(' or a ')', or starts or ends with a space, which a condition cannot name")

  /** Why `cm` cannot raise `member`: its type has no such fault, or its configuration turns it
    * off — a disabled alarm never latches, so a condition on it could never be true. */
  private def faultProblem(cm: PrimitiveCM, member: String): Option[String] =
    if CmFaults.of(cm).exists(_.member == member) then None
    else
      val tag = cm.tag.value
      CmFaults.byType.getOrElse(cm.cmType, Vector.empty).find(_.member == member) match
        case Some(f) =>
          val config = CmFieldRegistry.resolve(cm.cmType, cm.configParams)
          val off    = f.enabledBy.filter(field => config.getOrElse(field, 1.0) == 0.0)
          Some(s"'$tag' never raises '$member' as configured: ${off.mkString(", ")} must be on")
        case None =>
          val raised = CmFaults.byType.getOrElse(cm.cmType, Vector.empty).map(_.member)
          Some(s"a ${cm.cmType} module has no fault '$member'" +
            (if raised.isEmpty then "" else s"; its faults are ${raised.mkString(", ")}"))
