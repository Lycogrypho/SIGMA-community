package it.grypho.scala.sigma.core.behavior

/** One fault a control-module template latches, which a SCADA raises as an alarm (SIGMA F_0068).
  *
  * @param member    the record member that is TRUE while the alarm stands
  * @param describes what the alarm says, after the module's tag and description
  * @param high      a high-severity alarm rather than a medium one
  * @param enabledBy configuration fields that must all be on for the template to raise it;
  *                  a module configured without them never raises it, so it is not listed
  */
final case class CmFault(member: String, describes: String, high: Boolean, enabledBy: Vector[String] = Vector.empty)

/** A fault of one control module of the plant, where it is (SIGMA F_0068). */
final case class CmFaultPoint(controller: String, cell: String, unit: String, emPath: String, cm: PrimitiveCM,
                              fault: CmFault):
  /** Its node in the address space, under the module's own node. */
  def node(unitPath: String): String = NodePaths.cmFault(NodePaths.cm(unitPath, emPath, cm.tag.value), fault.member)

/** The faults each control-module template raises (SIGMA F_0068; decided 2026-10-21: one alarm per
  * fault kind) — one table, read by the SCADA exports and the simulation's server alike.
  * Composite modules have no template yet (SIGMA F_0076), so no fault. */
object CmFaults:

  private val on = "Config_AlmOn"

  val byType: Map[CmType, Vector[CmFault]] = Map(
    CmType.AI -> Vector(
      CmFault("Fault_AlmLL", "low-low", high = true, Vector(on, "Config_Enable_LL")),
      CmFault("Fault_AlmL", "low", high = false, Vector(on, "Config_Enable_L")),
      CmFault("Fault_AlmH", "high", high = false, Vector(on, "Config_Enable_H")),
      CmFault("Fault_AlmHH", "high-high", high = true, Vector(on, "Config_Enable_HH"))),
    CmType.DI -> Vector(
      CmFault("Fault_AlmIO", "in alarm", high = false, Vector(on)),
      CmFault("Fault_AlmDiag", "diagnostic fault", high = true)),
    // The DO template latches an auto/manual mismatch into its diagnostic alarm.
    CmType.DO -> Vector(
      CmFault("Fault_AlmDiag", "diagnostic fault or auto/manual mismatch", high = true)),
    CmType.AO -> Vector(
      CmFault("Fault_AlmRange", "setpoint out of range", high = false),
      CmFault("Fault_AlmDiag", "diagnostic fault", high = true)),
    // SIGMA F_0010 — raised only with a maintenance interval set: 0 means none.
    CmType.RunHour -> Vector(
      CmFault("Fault_AlmMaint", "maintenance due", high = false, Vector(on, "Config_MaintInterval"))),
    // SIGMA F_0096 — the advanced controller's alarms (AcRecord's Status section): the ACA's link and
    // contract, its refusal, the PLC's own range checks and edit, and what the ACA did unasked.
    // The first two leave the outputs to their EMs, so an EM transition on them is the stop.
    CmType.AC -> Vector(
      CmFault("Fault_AcaStale", "ACA heartbeat stale", high = true),
      CmFault("Fault_Contract", "ACA contract major differs", high = true),
      CmFault("Fault_Refused", "ACA refuses to step", high = false),
      CmFault("Fault_InputRange", "an input out of its range", high = false),
      CmFault("Fault_CvRange", "a controlled variable out of its range", high = false),
      CmFault("Fault_ParamRefused", "parameter edit refused", high = false),
      CmFault("Fault_PageAction", "action from the ACA's page", high = false),
      CmFault("Fault_ModelUnasked", "model changed with no request", high = false))
  )

  /** The faults module `cm` can raise as it is configured. */
  def of(cm: PrimitiveCM): Vector[CmFault] =
    val config = CmFieldRegistry.resolve(cm.cmType, cm.configParams)
    byType.getOrElse(cm.cmType, Vector.empty).filter(_.enabledBy.forall(f => config.getOrElse(f, 1.0) != 0.0))

  /** Every fault of every primitive module among `cells`, which should be resolved, in plant
    * order, inner modules included. */
  def all(cells: Vector[ProcessCell]): Vector[CmFaultPoint] =
    for
      cell      <- cells
      unit      <- cell.units
      (path, e) <- EquipmentModule.tree(unit.equipmentModules)
      cm        <- e.controlModules.collect { case p: PrimitiveCM => p }
      fault     <- of(cm)
    yield CmFaultPoint(ControllerLayout.of(cell, unit), cell.name, unit.id, path, cm, fault)
