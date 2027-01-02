package it.grypho.scala.sigma.core.behavior

/** What a model holds that is allowed and probably not meant (F_0091). [[Validate]] refuses what cannot
  * be right; a note refuses nothing, and is shown beside the outcome by `sigma validate` and by a
  * generate run.
  */
object ModelNotes:

  /** One line for each thing to note in `cells`, which are flattened, so that a class-bound unit's
    * phases and equipment are seen. */
  def of(cells: Iterable[ProcessCell]): Vector[String] =
    for
      cell <- cells.toVector
      unit <- cell.units
      note <- unit.phases.phases.flatMap(p => exitsWithoutEffect(p).map(n => s"phase '${p.name}' / $n")) ++ startsOn(unit) ++
                logScalesFromZero(unit) ++ interlocksWithoutEffect(unit)
    yield s"cell '${cell.name}' / unit '${unit.id}' / $note"

  /** The modules of `unit` that have an interlock and no output for it to block (F_0105): neither the
    * simulation nor the generated code reads it. */
  private def interlocksWithoutEffect(unit: ProcessUnit): Vector[String] =
    for
      (path, em) <- EquipmentModule.tree(unit.equipmentModules)
      cm         <- em.controlModules.collect { case p: PrimitiveCM if !p.cmType.isOutput => p }
      if cm.interlock != ConditionRef.AlwaysTrue
    yield s"equipment module '$path' / the interlock of '${cm.tag.value}' has no effect, because only an output is blocked by one. " +
      "Put it on the outputs it has to stop"

  /** The modules of `unit` whose logarithmic scale starts at 0 or less, as the default range does
    * (F_0123). The generated module takes no logarithm of it, and gives the low end for every value. */
  private def logScalesFromZero(unit: ProcessUnit): Vector[String] =
    for
      (path, em) <- EquipmentModule.tree(unit.equipmentModules)
      cm         <- em.controlModules.collect { case p: PrimitiveCM => p }
      field      <- Map(CmType.AO -> "Config_Min", CmType.AI -> "Config_MinRaw").get(cm.cmType).toVector
      config      = CmFieldRegistry.resolve(cm.cmType, cm.configParams)
      if config("Config_LinearScale") == 0.0 && config(field) <= 0.0
    yield s"equipment module '$path' / '${cm.tag.value}' has a logarithmic scale that starts at ${config(field)}, which has no " +
      s"logarithm, so it stays at the low end of its range. Give it a $field above 0"

  /** The equipment modules of `unit` that turn an output on before any phase runs (D_0100). After a
    * download a generated module is in its first declared state, and an inner one in the state that
    * state names for it. One whose state the unit's first phase sets in Stopped, which runs from the
    * first scan, is where its author put it. */
  private def startsOn(unit: ProcessUnit): Vector[String] =
    val inStopped = unit.phases.phases.headOption.map(_.slot("stopped")).fold(Vector.empty[DeviceStatus]) {
      case PhaseSlot.Flat(assignments)       => assignments
      case PhaseSlot.Machine(subStatuses, _) => subStatuses.headOption.fold(Vector.empty)(_.assignments)
    }.map(ds => ds.device.id -> ds.status.name).toMap
    // `commanded` is the state named for `em`, `chosen` whether that comes from Stopped.
    def notes(path: String, em: EquipmentModule, commanded: Option[String], chosen: Boolean): Vector[String] =
      val state = commanded.fold(em.states.headOption)(name => em.states.find(_.name == name))
      val here  = state.filterNot(_ => chosen).toVector.flatMap { s =>
        val on    = s.commands.filter(turnsOn(em)).map(_.target.tag.value).distinct
        val where = commanded.fold(s"its first state, '${s.name}',")(_ => s"state '${s.name}', by its parent's first state,")
        Option.when(on.nonEmpty)(s"equipment module '$path' / after a download it is in $where which turns on " +
          s"${on.mkString(", ")} before any phase runs. Declare a safe state first")
      }
      here ++ em.equipmentModules.flatMap { child =>
        val named = state.flatMap(_.children.find(_.device.id == child.id)).map(_.status.name)
        notes(s"$path/${child.id}", child, named, chosen && named.isDefined)
      }
    unit.equipmentModules.flatMap(em => notes(em.id, em, inStopped.get(em.id), inStopped.contains(em.id)))

  /** Whether a command of `em` turns its output on: a digital one started or opened, an analog one
    * given a parameter or a number other than 0. One handed to a controller takes its `otherwise`, since
    * a controller is inactive after a download (F_0102). What a parameter of a digital output gives is
    * not known here. */
  private def turnsOn(em: EquipmentModule): Command => Boolean =
    val types = CompositeCm.commandChannels(em.controlModules) ++
      em.controlModules.collect { case c: PrimitiveCM => c.tag -> c.cmType }
    def drives(v: CommandValue): Boolean = v match
      case CommandValue.Literal(x)          => x != 0.0
      case CommandValue.Param(_)            => true
      case CommandValue.Ac(_, _, otherwise) => drives(otherwise)
    c => !c.guards.contains(ConditionRef.AlwaysFalse) && ((types.get(c.target.tag), c.value) match
      case (Some(CmType.DO), None)    => Set("start", "on", "open")(c.action.toLowerCase)
      case (Some(CmType.AO), Some(v)) => drives(v)
      case _                          => false)

  /** The transitions of `phase` that leave a transitional state. It advances by itself, so such an exit
    * moves nothing: the simulation and the generated code only start the sub-statuses again (F_0069).
    * One that is parked on `AlwaysFalse` is never taken, wherever it stands. */
  private def exitsWithoutEffect(phase: Phase): Vector[String] =
    for
      state      <- OuterStateRegistry.all.filter(_.isTransitional)
      next       <- state.autoNext.map(OuterStateRegistry.label).toVector
      transition <- transitions(phase.slot(state.key))
      if transition.condition != ConditionRef.AlwaysFalse
      target     <- exit(transition.target)
    yield s"${state.key}: the transition to $target has no effect, because ${state.label} goes on to $next " +
      "by itself. Put it in a stable state, such as Execute"

  private def transitions(slot: PhaseSlot): Vector[Transition] = slot match
    case PhaseSlot.Machine(_, transitions) => transitions
    case _: PhaseSlot.Flat                 => Vector.empty

  /** `target` in words, when it leaves the state. */
  private def exit(target: TransitionTarget): Option[String] = target match
    case TransitionTarget.ToSubStatus(_)    => None
    case TransitionTarget.ToOuterState(key) => Some(s"state '$key'")
    case TransitionTarget.ToPhase(name)     => Some(s"phase '$name'")
