package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*

/** What a tag a condition reads is, to the code that reads it (SIGMA F_0070; SIGMA DesignNotes §5.53). */
private[generators] enum TagRead:
  /** A primitive control module's: the condition reads its record's effective value, `Val_Act` for an
    * analog input, whose `Val_Eff` is not scaled yet (F_0106), and `Val_Eff` for any other. */
  case Record(cmType: CmType)
  /** A composite module's channel: a plain variable every backend declares. */
  case Channel(analog: Boolean)
  /** No control module declares it: the backend declares a plain variable, REAL when a
    * threshold compares it. */
  case ConditionOnly(analog: Boolean)
  /** Fault `member` of primitive module `tag` (SIGMA F_0101): a member of its record, as the SCADA
    * copy reads it. */
  case Fault(tag: String, cmType: CmType, member: String)
  /** The `CommLost` of interface block `block` on this controller (SIGMA F_0101), where the SCADA
    * copy reads it. */
  case CommLost(block: String)

/** The one classification of the tags a cell's conditions read, so each backend only
  * spells it — the three condition compilers once chose their own renderings and diverged
  * three ways (SIGMA F_0070). A fault and a lost link are read through the same map, under keys
  * no tag can take (SIGMA F_0101). */
private[generators] object TagReads:

  /** The key fault `member` of module `tag` is read under: the runtime's name for it, which
    * holds a slash, as no tag does. */
  def faultKey(tag: String, member: String): String = RuntimeTags.cmFault(tag, member)

  /** The key interface `name`'s `CommLost` is read under. */
  def commLostKey(name: String): String = RuntimeTags.commLost(name)

  /** What a backend compiles a fault the map lacks to — validation refuses one, so reaching
    * this is a defect, and it is said where the code is read. */
  def noFault(tag: String, member: String): String =
    s"FALSE (* SIGMA:TODO '${GeneratedText.comment(tag)}' raises no fault $member *)"

  def noLink(name: String): String =
    s"FALSE (* SIGMA:TODO no interface '${GeneratedText.comment(name)}' has a watchdog on this controller *)"

  /** Every tag a module of `cell` declares, at any depth, and every tag its conditions read;
    * every fault its primitive modules raise; and the `CommLost` of every interface its
    * conditions name, at the block `commLost` gives (the controller's, by
    * [[it.grypho.scala.sigma.core.behavior.Interfaces.commLostBlock Interfaces.commLostBlock]]). */
  def of(cell: ProcessCell, commLost: String => Option[String] = _ => None): Map[String, TagRead] =
    val prims = for
      unit    <- cell.units
      (_, em) <- EquipmentModule.tree(unit.equipmentModules)
      p       <- em.controlModules.collect { case p: PrimitiveCM => p }
    yield p
    val declared: Map[String, TagRead] =
      (for
        unit    <- cell.units
        (_, em) <- EquipmentModule.tree(unit.equipmentModules)
        cm      <- em.controlModules
        pair    <- cm match
                     case p: PrimitiveCM => Vector(p.tag.value -> TagRead.Record(p.cmType))
                     case composite      => CompositeCm.channels(composite).map(ch =>
                       ch.tag.value -> TagRead.Channel(ch.cmType == CmType.AI || ch.cmType == CmType.AO))
      yield pair).toMap
    val read = cell.units.map(IoInventory.conditionReads)
      .foldLeft(Map.empty[String, Boolean])((acc, m) => acc ++ m.map((t, n) => t -> (n || acc.getOrElse(t, false))))
    val faults = for p <- prims; f <- CmFaults.of(p)
      yield faultKey(p.tag.value, f.member) -> TagRead.Fault(p.tag.value, p.cmType, f.member)
    val links = for
      unit  <- cell.units
      cond  <- unit.conditions.byName.values.toVector
      name  <- cond.nodes.collect { case Condition.CommLost(n) => n }
      block <- commLost(name).toVector
    yield commLostKey(name) -> TagRead.CommLost(block)
    declared ++ read.collect { case (t, n) if !declared.contains(t) => t -> TagRead.ConditionOnly(n) } ++
      faults ++ links

  /** How a document names the faults and lost links `units` read, where it names tags rather
    * than variables (an I/O list): `P_02.Fault_AlmDiag`, `CommLost(Feed)` — the Markdown and the
    * TIA documentation spelling. */
  def named(units: Vector[ProcessUnit]): Map[String, String] =
    (for
      unit    <- units
      (_, em) <- EquipmentModule.tree(unit.equipmentModules)
      p       <- em.controlModules.collect { case p: PrimitiveCM => p }
      f       <- CmFaults.of(p)
    yield faultKey(p.tag.value, f.member) -> s"${PlcIdentifiers.ident(p.tag.value)}.${f.member}").toMap ++
      (for
        unit <- units
        cond <- unit.conditions.byName.values.toVector
        name <- cond.nodes.collect { case Condition.CommLost(n) => n }
      yield commLostKey(name) -> s"CommLost($name)").toMap

  /** The tags of `cell` no module declares, with whether each is a number, by tag — what a
    * backend declares for them. */
  def conditionOnly(cell: ProcessCell): Vector[(String, Boolean)] =
    of(cell).toVector.collect { case (t, TagRead.ConditionOnly(n)) => t -> n }.sortBy(_._1)

  /** `of(cell, commLost)` spelled by a backend: each key with the expression `spell` gives its
    * kind and identifier — what `CondScope.io` carries. */
  def spelled(cell: ProcessCell, commLost: String => Option[String] = _ => None)(
      spell: (TagRead, String) => String): Map[String, String] =
    of(cell, commLost).map((t, r) => t -> spell(r, PlcIdentifiers.ident(t)))
