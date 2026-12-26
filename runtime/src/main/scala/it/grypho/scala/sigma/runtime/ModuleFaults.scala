package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*

/** What raises each control module's faults in a run (SIGMA F_0101; SIGMA DesignNotes G.4).
  *
  * A fault a condition reads (`fault(TAG, member)`) is held under
  * [[it.grypho.scala.sigma.core.behavior.RuntimeTags.cmFault RuntimeTags.cmFault]] and is
  * TRUE while its cause stands or while it is forced — written by an operator, an OPC client
  * or a scenario's injection. The causes the simulation can see are the templates' own:
  *
  *  - `CM_AI` — each limit alarm, as [[CmExecutor]] computes it;
  *  - `CM_AO` `Fault_AlmRange` — the selected value outside `Config_Min..Config_Max`, with
  *    `Config_AlmOn` (the interlock does not change it, as in the template);
  *  - `CM_RunHour` `Fault_AlmMaint` — the hours reached `Config_MaintInterval`, when set;
  *  - `CM_AC` — each fault the record's own flag of that name, as [[AcStep]] raises it (SIGMA F_0096).
  *
  * A diagnostic fault, a DI's alarm condition and a DO's auto/manual mismatch have no source in
  * a simulation, so they are raised only by forcing them. Only the faults
  * [[it.grypho.scala.sigma.core.behavior.CmFaults.of CmFaults.of]] lists are held: a fault the
  * module's configuration never raises is refused by validation before it reaches a run. */
object ModuleFaults:

  /** Every fault the primitive modules of `equipment` raise as configured, by the name the run
    * holds it under: the module and the fault's member. */
  def keys(equipment: Vector[EquipmentModule]): Map[String, (PrimitiveCM, String)] =
    (for
      (_, em) <- EquipmentModule.tree(equipment)
      cm      <- em.controlModules.collect { case c: PrimitiveCM => c }
      fault   <- CmFaults.of(cm)
    yield RuntimeTags.cmFault(cm.tag.value, fault.member) -> (cm, fault.member)).toMap

  /** Whether `member` of module `cm` has a cause this tick.
    *
    * @param out     the module's computed state, when [[CmExecutor]] computes its type
    * @param manual  the module's operator state, which selects an AO's value
    * @param signals the run's signals, where an internal module's value is
    * @param record  the module's record, when it is a `CM_AC` */
  def caused(cm: PrimitiveCM, member: String, out: Option[CmOutput], manual: Option[CmManual],
             signals: SignalMap, record: Option[AcRecordState] = None): Boolean =
    lazy val config = CmFieldRegistry.resolve(cm.cmType, cm.configParams)
    lazy val almOn  = config.getOrElse("Config_AlmOn", 0.0) != 0.0
    if cm.cmType == CmType.AC then record.exists(_.flag(member))
    else (member, out) match
      case ("Fault_AlmHH", Some(a: AiOutput))    => a.hiHi
      case ("Fault_AlmH", Some(a: AiOutput))     => a.hi
      case ("Fault_AlmL", Some(a: AiOutput))     => a.lo
      case ("Fault_AlmLL", Some(a: AiOutput))    => a.loLo
      case ("Fault_AlmRange", Some(a: AoOutput)) =>
        val selected = manual.filterNot(_.auto).fold(a.valAutoIn)(_.manIn)
        almOn && (selected < config.getOrElse("Config_Min", Double.NegativeInfinity) ||
          selected > config.getOrElse("Config_Max", Double.PositiveInfinity))
      case ("Fault_AlmMaint", _)                 =>
        val interval = config.getOrElse("Config_MaintInterval", 0.0)
        almOn && interval > 0.0 && signals.getOrOff(cm.tag.value).value >= interval
      case _                                     => false
