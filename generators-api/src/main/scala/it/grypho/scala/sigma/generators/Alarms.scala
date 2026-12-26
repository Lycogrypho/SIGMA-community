package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{CmFaults, ControllerLayout, NodePaths, ScadaAddresses, ScadaSource}
import it.grypho.scala.sigma.persistence.{ScadaPoints, SigmaProject}

/** How urgently an operator must act on an alarm. Each SCADA export maps it to its own
  * vocabulary. */
private[generators] enum AlarmSeverity:
  case High, Medium

/** One alarm a SCADA raises from a BOOL that is TRUE while the alarm stands (SIGMA F_0056).
  *
  * @param id    unique in the project, and the SCADA tag's name
  * @param point the SCADA block member holding it (SIGMA F_0066): its address, its PLC variable
  * @param group the folder an export writes it in: `interfaces`, or `alarms` for a
  *              control module's fault (SIGMA F_0068)
  */
private[generators] final case class AlarmDef(
    id:       String,
    point:    ScadaAddresses.Point,
    text:     String,
    severity: AlarmSeverity,
    group:    String = ControllerLayout.InterfaceAlarmFolder
):
  def controller: String = point.server.controller
  /** The PLC variable holding it — a member of a SCADA block, so it exists in every backend. */
  def symbol: String = point.symbol

/** Every alarm the SCADA exports declare — one collector, so the four exports cannot list
  * different alarms. Two sources, both read from the SCADA blocks (SIGMA F_0066): the interfaces
  * (SIGMA F_0056, SIGMA F_0063) — on each consumer a lost link and a layout mismatch, on a device link its
  * controller's lost link — from each controller's own block, and every control module's
  * faults, one alarm per fault kind its template raises (SIGMA F_0068), from its unit's block. */
private[generators] object Alarms:

  def all(project: SigmaProject): Vector[AlarmDef] =
    val points = ScadaPoints.all(project)
    interfaces(project, points) ++ modules(project, points)

  /** The folder control-module alarms are written in (SIGMA F_0068); a controller may not take its
    * name (SIGMA F_0119). */
  val ModuleGroup: String = ControllerLayout.ModuleAlarmFolder

  /** `alarms` by the folder each export writes them in, interfaces first — one file set per
    * group, so a module's fault is never filed among the interfaces. */
  def byGroup(alarms: Vector[AlarmDef]): Vector[(String, Vector[AlarmDef])] =
    alarms.map(_.group).distinct.map(g => g -> alarms.filter(_.group == g))

  /** SIGMA F_0068 — each fault named after its module's tag — prefixed with its controller where two
    * controllers declare the same tag. */
  private def modules(project: SigmaProject, points: Vector[ScadaAddresses.Point]): Vector[AlarmDef] =
    val faults = CmFaults.all(project.cells)
    val shared = faults.groupBy(_.cm.tag.value).collect {
      case (t, ps) if ps.map(_.controller).distinct.size > 1 => t
    }.toSet
    for
      p <- points
      case ScadaSource.ModuleMember(tag, member) <- Vector(p.member.source)
      f <- faults.find(f => f.controller == p.server.controller && f.cm.tag.value == tag && f.fault.member == member)
    yield
      val base  = s"${NodePaths.tagSegment(tag)}_${member.stripPrefix("Fault_")}"
      val id    = if shared(tag) then s"${NodePaths.tagSegment(f.controller)}_$base" else base
      val about = if f.cm.description.isEmpty then tag else s"$tag ${f.cm.description}"
      AlarmDef(id, p, s"$about: ${f.fault.describes}",
        if f.fault.high then AlarmSeverity.High else AlarmSeverity.Medium, ModuleGroup)

  private def interfaces(project: SigmaProject, points: Vector[ScadaAddresses.Point]): Vector[AlarmDef] =
    val links = InterfaceLayout.all(project)
    for
      p <- points
      case ScadaSource.InterfaceStatus(block, status) <- Vector(p.member.source)
      l <- links.find(_.block == block)
    yield
      val (text, severity) = l.device match
        // SIGMA F_0063 — a device link has no layout to mismatch: its controller's CommLost only.
        case Some(d) => (s"Interface ${d.name} with device ${d.device.id}: communication lost", AlarmSeverity.High)
        case None =>
          val about = s"Interface ${l.iface.name} from ${l.src.name}"
          if status == "CommLost" then (s"$about: communication lost", AlarmSeverity.High)
          else (s"$about: generated from a different layout; download both", AlarmSeverity.Medium)
      AlarmDef(s"${block}_$status", p, text, severity)
