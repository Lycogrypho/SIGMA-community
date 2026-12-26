package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*

/** Computes the effective runtime state of every primitive CM in a unit for one tick.
  *
  * Mirrors the logic of the generated AOI routines (M12.6h) so the runtime simulation
  * produces the same CM output values as the PLC code:
  *
  *   - DO: `Val_Act = Commands_AutoIn AND NOT Val_Interlock` (per AOI Logic)
  *   - DI: `Val_Eff = Val_Raw` (direct pass-through)
  *   - AO: `Val_Act = if Val_Interlock then 0.0 else Val_AutoIn` (per AOI Logic)
  *   - AI: `Val_Eff = Val_Raw` (direct pass-through)
  *
  * A DO or AO in manual (SIGMA F_0066) takes the operator's value instead of its EM's command,
  * the interlock still winning. Unlike the templates, a module here starts **enabled and in
  * auto**: the templates start disabled until an operator enables them, which would leave
  * every simulation inert.
  *
  * `Val_Interlock` is `NOT (permit condition)`: TRUE when the CM is blocked, FALSE when
  * it may operate — matching `compileTiaInterlock` / `compileRockwellInterlock` in the
  * generators.
  *
  * Inputs / DI-AI raw values come from the [[SignalMap]] keyed by tag string (the `.value`
  * of each CM's `tag`), matching the `{tag}_I` I/O-glue convention.
  *
  * The result is a `Map[String, CmOutput]` keyed by tag string (not the normalised PLC
  * identifier) so callers can look up by the original instrument tag.
  */
/** An output module's operator state (SIGMA F_0066): in auto it follows its EM's commands, in
  * manual the value the operator gave it — the templates' `Status_Auto` and manual input. */
final case class CmManual(auto: Boolean = true, manIn: Double = 0.0)

object CmExecutor:

  /** Compute the [[CmOutput]] for every primitive CM reachable through `unit`.
    *
    * @param unit        the process unit whose EMs and CMs are evaluated
    * @param activations the EM activation vector produced by [[PhaseRunner]] for this tick
    * @param signals     current field-signal readings (used for DI/AI raw values and interlock evaluation)
    * @param elapsedMs   milliseconds elapsed since the phase started (used for time-based interlock conditions)
    * @param params      resolved recipe-parameter values (name → engineering value), used for AO setpoints
    *                    and parametric thresholds; missing entries default to 0.0
    * @param controllers each `CM_AC`'s record by its tag (SIGMA F_0096): an AO handed to one of its outputs
    *                    takes the output's applied value while the record says it is active, its
    *                    command's `otherwise` while not — or while no record is given
    */
  def compute(
      unit:        ProcessUnit,
      activations: Vector[EmActivation],
      signals:     SignalMap,
      elapsedMs:   Long,
      params:      Map[String, Double] = Map.empty,
      manual:      Map[String, CmManual] = Map.empty,
      controllers: Map[String, AcRecordState] = Map.empty
  ): Map[String, CmOutput] =
    val activationByPath = activations.flatMap(a => a.activeState.map(s => a.emId -> s)).toMap
    val result           = Map.newBuilder[String, CmOutput]

    // SIGMA F_0044 — a command applies only while every guard holds; otherwise the CM is
    // de-energised, as the generated code does (SIGMA DesignNotes §5.46). A guard naming
    // nothing in the catalog does not hold, again as generated.
    def guardsHold(c: Command): Boolean = holds(unit, signals, elapsedMs, params)(c)
    // SIGMA F_0014 — a DO commanded with a Bool parameter follows it, as the generated code does;
    // otherwise its action sets it.
    def doIn(path: String)(c: Command): Boolean = guardsHold(c) && (c.value match
      case Some(CommandValue.Param(p)) => paramOf(path, p, params) != 0.0
      case _                           => isOnAction(c.action))
    def aoIn(path: String, em: EquipmentModule)(c: Command): Double =
      if guardsHold(c) then resolveAoValue(path, em, c, params, controllers) else 0.0

    for (path, em) <- EquipmentModule.tree(unit.equipmentModules) do
      val activeName    = activationByPath.get(path)
      val activeState   = activeName.flatMap(n => em.states.find(_.name == n))
      val commandsByTag = activeState.fold(Map.empty[String, Command])(
        _.commands.map(cmd => cmd.target.tag.value -> cmd).toMap
      )
      for cm <- em.controlModules.collect { case c: PrimitiveCM => c } do
        val tag       = cm.tag.value
        val interlock = evalInterlock(cm.interlock, unit.conditions, signals, elapsedMs, params)
        cm.cmType match
          // SIGMA F_0066 — in manual, the operator's value rather than the EM's command, as the
          // templates select it; the interlock still wins.
          case CmType.DO =>
            val autoIn = commandsByTag.get(tag).exists(doIn(path))
            val wanted = manual.get(tag) match
              case Some(CmManual(false, manIn)) => manIn != 0.0
              case _                            => autoIn
            val valAct = !interlock && wanted
            result += tag -> DoOutput(autoIn, interlock, valAct, valAct)
          case CmType.DI =>
            val raw = signals.getOrOff(tag).isOn
            result += tag -> DiOutput(raw, raw)
          case CmType.AO =>
            val autoIn = commandsByTag.get(tag).fold(0.0)(aoIn(path, em))
            val wanted = manual.get(tag) match
              case Some(CmManual(false, manIn)) => manIn
              case _                            => autoIn
            val valAct = if interlock then 0.0 else wanted
            result += tag -> AoOutput(autoIn, interlock, valAct, valAct)
          case CmType.AI =>
            val raw    = signals.getOrOff(tag).value
            val config = CmFieldRegistry.resolve(cm.cmType, cm.configParams)
            val almOn  = config("Config_AlmOn") != 0.0
            val hiHi   = almOn && config("Config_Enable_HH") != 0.0 && raw >= config("Config_HH")
            val hi     = almOn && config("Config_Enable_H")  != 0.0 && raw >= config("Config_H")
            val lo     = almOn && config("Config_Enable_L")  != 0.0 && raw <= config("Config_L")
            val loLo   = almOn && config("Config_Enable_LL") != 0.0 && raw <= config("Config_LL")
            result += tag -> AiOutput(raw, raw, hiHi, hi, lo, loLo)
          // SIGMA F_0010 — an internal module carries state from tick to tick: [[Accumulators]] steps it.
          case _ => ()

      // SIGMA §1.14 — composites are not `PrimitiveCM`, so the loop above skips them
      // and simulation ignored every command on one, exactly as the generators
      // did. A composite is a bare I/O point: no interlock, no config params, so
      // the commanded value passes straight through and an AI feedback raises no
      // alarms. Each channel behaves as the primitive type it stands for.
      for cm <- em.controlModules do
        CompositeCm.commandChannel(cm).foreach { (t, cmType) =>
          val tag = t.value
          cmType match
            case CmType.DO =>
              val autoIn = commandsByTag.get(tag).exists(doIn(path))
              result += tag -> DoOutput(autoIn, valInterlock = false, autoIn, autoIn)
            case CmType.AO =>
              val autoIn = commandsByTag.get(tag).fold(0.0)(aoIn(path, em))
              result += tag -> AoOutput(autoIn, valInterlock = false, autoIn, autoIn)
            case _ => ()
        }
        CompositeCm.feedbackChannel(cm).foreach { (t, cmType) =>
          val tag = t.value
          cmType match
            case CmType.DI =>
              val raw = signals.getOrOff(tag).isOn
              result += tag -> DiOutput(raw, raw)
            case CmType.AI =>
              val raw = signals.getOrOff(tag).value
              result += tag -> AiOutput(raw, raw, false, false, false, false)
            case _ => ()
        }

    result.result()

  /** The tags of every output module among `equipment` — DO and AO, and a composite's
    * command channel — read from the structure, evaluating nothing (SIGMA F_0066). */
  def outputTags(equipment: Vector[EquipmentModule]): Set[String] =
    EquipmentModule.tree(equipment).flatMap((_, em) =>
      em.controlModules.collect { case c: PrimitiveCM if c.cmType.isOutput => c.tag.value } ++
        em.controlModules.flatMap(cm => CompositeCm.commandChannel(cm).map(_._1.value))
    ).toSet

  /** The internal modules the EMs' active states command `reset` this tick, by tag, their guards
    * holding — what the generated EM blocks write into `Commands_Reset` (SIGMA F_0010). */
  def resets(
      unit: ProcessUnit, activations: Vector[EmActivation], signals: SignalMap, elapsedMs: Long,
      params: Map[String, Double] = Map.empty
  ): Set[String] =
    val active = activations.flatMap(a => a.activeState.map(a.emId -> _)).toMap
    (for
      (path, em) <- EquipmentModule.tree(unit.equipmentModules)
      name       <- active.get(path).toVector
      st         <- em.states.find(_.name == name).toVector
      // SIGMA F_0096 — a controller is never reset: its commands are the contract's (`AcCommands`).
      internal    = em.controlModules.collect { case c: PrimitiveCM if c.cmType.isInternal && c.cmType != CmType.AC => c.tag }.toSet
      cmd        <- st.commands if internal(cmd.target.tag) && holds(unit, signals, elapsedMs, params)(cmd)
    yield cmd.target.tag.value).toSet

  /** What each EM's active state writes into its `CM_AC`s' records this tick, by the controller's
    * tag (SIGMA F_0096, DECISION B): [[AcCommands.writes]] for every EM, its guards and parameters
    * resolved as an AO command's are. */
  def acWrites(
      unit: ProcessUnit, activations: Vector[EmActivation], signals: SignalMap, elapsedMs: Long,
      params: Map[String, Double] = Map.empty
  ): Map[String, Map[String, Double]] =
    val active = activations.flatMap(a => a.activeState.map(a.emId -> _)).toMap
    EquipmentModule.tree(unit.equipmentModules).flatMap { (path, em) =>
      val st = active.get(path).flatMap(n => em.states.find(_.name == n))
      AcCommands.writes(em, st, holds(unit, signals, elapsedMs, params), {
        case CommandValue.Param(p)   => paramOf(path, p, params)
        case CommandValue.Literal(x) => x
      }).map((t, kv) => t.value -> kv)
    }.toMap

  /** Whether every guard of `c` holds — a name the catalog lacks does not, as generated. */
  private def holds(unit: ProcessUnit, signals: SignalMap, elapsedMs: Long, params: Map[String, Double])(c: Command): Boolean =
    c.guards.forall { g =>
      g == ConditionRef.AlwaysTrue || (g != ConditionRef.AlwaysFalse &&
        unit.conditions.get(g).exists(cond =>
          ConditionEvaluator.evaluate(cond, signals, elapsedMs, params, catalog = unit.conditions)))
    }

  private def evalInterlock(
      ref:      ConditionRef,
      catalog:  ConditionCatalog,
      signals:  SignalMap,
      elapsed:  Long,
      params:   Map[String, Double]
  ): Boolean =
    if ref == ConditionRef.AlwaysTrue then false
    // An AlwaysFalse interlock is never satisfied, so the module is always
    // blocked — the mirror of AlwaysTrue never blocking it (M32.3).
    else if ref == ConditionRef.AlwaysFalse then true
    else catalog.get(ref) match
      case Some(cond) => !ConditionEvaluator.evaluate(cond, signals, elapsed, params, catalog = catalog)
      case None       => false

  private def isOnAction(action: String): Boolean =
    action.toLowerCase match
      case "start" | "on" | "open" => true
      case _                        => false

  private def resolveAoValue(
      path: String, em: EquipmentModule, cmd: Command, params: Map[String, Double],
      controllers: Map[String, AcRecordState]
  ): Double =
    def fixed(v: CommandValue.Fixed) = v match
      case CommandValue.Param(p)   => paramOf(path, p, params)
      case CommandValue.Literal(x) => x
    cmd.value.fold(0.0) {
      case v: CommandValue.Fixed       => fixed(v)
      // SIGMA F_0096 (DECISION A) — the controller's applied value while it is active, as generated.
      case CommandValue.Ac(ac, out, w) =>
        (for
          cm     <- em.controlModules.collectFirst { case c: PrimitiveCM if c.tag == ac => c }
          a      <- cm.ac
          member <- AcRecord.applied(a, out)
          rec    <- controllers.get(ac.value) if rec.flag(AcRecord.Active)
        yield rec(member)).getOrElse(fixed(w))
    }

  /** A command's parameter, as the generated EM block reads it: the commanding EM's own,
    * which the values hold as `emPath.x` (SIGMA F_0004) — the bare name is only a caller's that
    * passes it so. Read bare alone, an EM's setpoint resolved only when some phase happened
    * to declare a parameter of the same name (found in SIGMA F_0014). Missing is 0. */
  private def paramOf(path: String, p: ParamRef, params: Map[String, Double]): Double =
    params.get(ParamNamespace.emKey(path, p.name)).orElse(params.get(p.name)).getOrElse(0.0)
