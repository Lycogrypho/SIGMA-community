package it.grypho.scala.sigma.core.behavior

/** One addressable signal, and where in the plant it comes from (M36b.1).
  *
  * @param tag    the signal tag, which is what an [[IoMap]] entry is keyed by
  * @param path   `cell / unit / emPath`, the emPath being the slash path that
  *               also addresses the module in an `EmRef` and names its generated
  *               files — so one string locates the signal in the model, the
  *               navigator and the emitted code
  * @param kind   the **primitive** signal type (`DO`, `DI`, `AO`, `AI`), or
  *               [[IoInventory.ConditionKind]]. A composite's channel is typed by
  *               the primitive it behaves as, because that is what the hardware
  *               and the address grammar see
  * @param origin what produced the signal: the control-module type, with the
  *               channel role for a composite (`CM_V2S command`)
  * @param controller the controller whose I/O map addresses it (SIGMA F_0143); empty where a
  *               caller asks for a unit's signals without one
  */
final case class IoSignal(tag: Tag, path: String, kind: String, origin: String, controller: String = "")

/** Every signal in a project that needs an I/O address.
  *
  * Exists so the addressing screen and [[Validate.ioMap]] cannot disagree about
  * what "addressable" means: `Validate` derives its tag set from here, so a
  * project can never report an unbound tag the screen offers no row for.
  *
  * The walk is the subtle part, and its two traps each have a bug behind them:
  * it recurses into **inner equipment modules** (SIGMA §1.16) and expands a composite
  * into **both its channels** via [[CompositeCm.channels]] rather than narrowing
  * to `PrimitiveCM` (SIGMA §1.14, §1.15). Condition tags count too — `Validate`
  * requires an address for them, so omitting them would produce an error with no
  * way to fix it from the UI.
  */
object IoInventory:

  /** `kind` for a tag that appears only inside a condition and has no control
    * module of its own; there is no primitive type to report for it. */
  val ConditionKind: String = "condition"

  /** Every addressable signal in `cells`, each with its controller, deduplicated by
    * controller and tag and ordered by location then tag — deterministic, so a CSV export of
    * an unchanged project is byte-identical and a diff between two exports means something.
    *
    * SIGMA F_0143 — a tag names one point per controller. A tag a control module declares is
    * addressed on each controller declaring it; a condition reading it elsewhere reads it
    * through an interface, so it adds no row. A tag only conditions read is addressed on each
    * controller whose logic reads it. */
  def signals(cells: Vector[ProcessCell]): Vector[IoSignal] =
    val all =
      for
        cell   <- cells
        unit   <- cell.units
        signal <- unitSignals(s"${cell.name} / ${unit.id}", unit, ControllerLayout.of(cell, unit))
      yield signal
    // SIGMA F_0010 — an internal module is owned, and may be sent, but has no channel to address.
    // A condition reading one still is no field tag: it does not count among them either.
    val internal = internalTags(cells)
    val declared = all.filter(_.kind != ConditionKind).map(_.tag.value).toSet
    all.filterNot(s => internal(s.tag.value) || (s.kind == ConditionKind && declared(s.tag.value)))
      .distinctBy(s => (s.controller, s.tag.value)).sortBy(s => (s.path, s.tag.value, s.controller))

  /** The tags of every internal module — an accumulator — among `cells`, at any depth (SIGMA F_0010). */
  def internalTags(cells: Vector[ProcessCell]): Set[String] =
    def walk(ems: Vector[EquipmentModule]): Vector[String] =
      ems.flatMap(em => em.controlModules.collect { case p: PrimitiveCM if p.cmType.isInternal => p.tag.value } ++
        walk(em.equipmentModules))
    cells.flatMap(_.units).flatMap(u => walk(u.equipmentModules)).toSet

  /** Just the tags, as [[Validate.ioMap]] needs them. */
  def tags(cells: Vector[ProcessCell]): Set[String] = signals(cells).map(_.tag.value).toSet

  /** The tags `unit`'s control modules declare — the signals it owns (SIGMA F_0048). */
  def ownedTags(unit: ProcessUnit): Set[String] =
    emSignals("", prefix = "", unit.equipmentModules).map(_.tag.value).toSet

  /** The signals `unit` owns, typed and in model order, each `path` being
    * `where / emPath` — what an interface's members are chosen from (SIGMA F_0056). */
  def ownedSignals(where: String, unit: ProcessUnit): Vector[IoSignal] =
    emSignals(where, prefix = "", unit.equipmentModules)

  /** The physical tags `unit`'s conditions read — every interlock, guard and transition
    * reads through the unit's catalog, so this is everything its logic reads (SIGMA F_0048). */
  def readTags(unit: ProcessUnit): Set[String] = conditionReads(unit).keySet

  /** The same tags, each with whether some condition reads it as a number (SIGMA F_0070). */
  def conditionReads(unit: ProcessUnit): Map[String, Boolean] =
    unit.conditions.byName.values.toVector.map(Validate.conditionIoReads)
      .foldLeft(Map.empty[String, Boolean])((acc, m) => acc ++ m.map((t, n) => t -> (n || acc.getOrElse(t, false))))

  private def unitSignals(where: String, unit: ProcessUnit, controller: String): Vector[IoSignal] =
    emSignals(where, prefix = "", unit.equipmentModules, controller) ++ conditionSignals(where, unit, controller)

  /** Over the whole EM tree, each EM at the slash path an `EmRef` would use. */
  private def emSignals(
      where:      String,
      prefix:     String,
      ems:        Vector[EquipmentModule],
      controller: String = ""
  ): Vector[IoSignal] =
    EquipmentModule.tree(ems, prefix).flatMap: (emPath, em) =>
      val here   = s"$where / $emPath"
      val direct = em.controlModules.flatMap:
        case cm: PrimitiveCM =>
          Vector(IoSignal(cm.tag, here, cm.cmType.toString, cm.cmType.toString, controller))
        case composite =>
          // Every control module is a case class, so `productPrefix` is its own
          // name — CM_V2S, CM_CV, … — and a new composite type describes itself
          // here rather than needing a fifth per-type match to be remembered.
          // The compiler proves this match total, which is the property relied on.
          val typeName = composite match
            case p: Product => p.productPrefix
          CompositeCm.channels(composite).map: ch =>
            IoSignal(ch.tag, here, ch.cmType.toString, s"$typeName ${ch.roleSuffix}", controller)
      direct

  /** Tags embedded in the unit's conditions. Dot-notation tags are inner-EM
    * parameter references rather than physical I/O, and are excluded — the same
    * rule [[Validate]] applies, since it is the same question. */
  private def conditionSignals(where: String, unit: ProcessUnit, controller: String): Vector[IoSignal] =
    unit.conditions.byName.values.toVector
      .flatMap(Validate.conditionIoTags)
      .distinct
      .map(t => IoSignal(Tag(t), where, ConditionKind, ConditionKind, controller))
