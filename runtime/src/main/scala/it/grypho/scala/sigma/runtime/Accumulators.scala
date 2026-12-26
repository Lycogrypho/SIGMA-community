package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*

/** What a run's internal modules carry from tick to tick (SIGMA F_0010): each accumulator's count in
  * its template's own unit (a run-hour meter's seconds, a totalizer's total, a counter's count)
  * and each counter's last input, for its edge. */
final case class AccumulatorState(values: Map[String, Double] = Map.empty, last: Map[String, Boolean] = Map.empty)

/** The internal modules of a run, stepped as the generated templates step them (SIGMA F_0010;
  * SIGMA DesignNotes 5.63). One tick of the simulation is one `Tick_1s`:
  *
  *  - **reset** first, while the EM's state commands it or after an operator's reset;
  *  - **`CM_RunHour`** adds the tick's seconds while its EM is in the trigger state (an EM given
  *    no state sits in its first, as the generated `State` does), and reads in hours;
  *  - **`CM_Totalizer`** adds the source's value over `Config_RateTimeBase` seconds, above
  *    `Config_LowCutoff`;
  *  - **`CM_Counter`** adds one on each rising edge of the source.
  *
  * Each module's `Val_Eff` is written to its own signal, where a condition, the SCADA and an
  * OPC client read it as they read any module's value.
  */
object Accumulators:

  /** Every accumulator of `equipment`, with the path and the EM holding it. A `CM_AC` is internal
    * but no accumulator: its simulation is SIGMA F_0096's, and a run refuses it until then. */
  def modules(equipment: Vector[EquipmentModule]): Vector[(String, EquipmentModule, PrimitiveCM)] =
    EquipmentModule.tree(equipment).flatMap((path, em) =>
      em.controlModules.collect { case c: PrimitiveCM if c.cmType.isInternal && c.cmType != CmType.AC => (path, em, c) })

  def tags(equipment: Vector[EquipmentModule]): Set[String] = modules(equipment).map(_._3.tag.value).toSet

  /** The state the values in `signals` imply: what a rebuilt run starts from, so an edit to the
    * project does not zero a meter, as a download does not zero a retained record. */
  def seeded(equipment: Vector[EquipmentModule], signals: SignalMap): AccumulatorState =
    AccumulatorState(modules(equipment).flatMap { (_, _, cm) =>
      signals.get(cm.tag.value).map(v => cm.tag.value -> fromEff(cm.cmType, v.value))
    }.toMap)

  /** `Val_Eff` of a module of type `t` holding `v` in its own unit. */
  def eff(t: CmType, v: Double): Double = if t == CmType.RunHour then v / 3600.0 else v

  private def fromEff(t: CmType, e: Double): Double = if t == CmType.RunHour then e * 3600.0 else e

  /** One tick of `periodMs`. `resets` are the modules reset this tick, by tag.
    * @return the next state, and each module's `Val_Eff` by tag */
  def step(
      equipment: Vector[EquipmentModule], activations: Vector[EmActivation], signals: SignalMap,
      state: AccumulatorState, periodMs: Long, resets: Set[String]
  ): (AccumulatorState, Map[String, Double]) =
    val seconds = periodMs / 1000.0
    val active  = activations.flatMap(a => a.activeState.map(a.emId -> _)).toMap
    val stepped = modules(equipment).map { (path, em, cm) =>
      val tag    = cm.tag.value
      val config = CmFieldRegistry.resolve(cm.cmType, cm.configParams)
      val before = if resets(tag) then 0.0 else state.values.getOrElse(tag, 0.0)
      // What the module's text fields name, as the registry declares them: the generated wiring's.
      def named(module: Boolean) = CmFieldRegistry.textFieldsOf(cm.cmType)
        .find(_.refers.isInstanceOf[CmTextRef.Module] == module).flatMap(f => cm.configText.get(f.name))
      def source = named(module = true).map(signals.getOrOff)
      val (after, last) = cm.cmType match
        case CmType.RunHour =>
          val index   = active.get(path).map(n => em.states.indexWhere(_.name == n)).filter(_ >= 0).getOrElse(0)
          val trigger = named(module = false).map(n => em.states.indexWhere(_.name == n))
          (if trigger.contains(index) then before + seconds else before, None)
        case CmType.Totalizer =>
          val rate = source.fold(0.0)(_.value)
          val base = config.getOrElse("Config_RateTimeBase", 1.0)
          val adds = rate > config.getOrElse("Config_LowCutoff", 0.0) && base > 0.0
          (if adds then before + rate * seconds / base else before, None)
        case CmType.Counter =>
          val in   = source.exists(_.isOn)
          val edge = in && !state.last.getOrElse(tag, false)
          (if edge then before + 1.0 else before, Some(in))
        // `modules` holds the three accumulators only.
        case _ => (before, None)
      (tag, cm.cmType, after, last)
    }
    val next = AccumulatorState(
      stepped.map((t, _, v, _) => t -> v).toMap,
      stepped.collect { case (t, _, _, Some(in)) => t -> in }.toMap)
    (next, stepped.map((t, ct, v, _) => t -> eff(ct, v)).toMap)
