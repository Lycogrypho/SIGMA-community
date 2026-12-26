package it.grypho.scala.sigma.core.behavior

/** Which controller every unit runs on — the one definition of it (SIGMA F_0048; SIGMA DesignNotes §5.51).
  *
  * A unit names its controller, or takes its cell's; a cell that names none is its own
  * implicit controller, named after it. So a project that declares no controller lays out
  * exactly as before controllers existed: one controller per cell, holding that cell.
  *
  * Generators, the OPC namespace, validation and the HMI all read this, and nothing else
  * decides it.
  */
object ControllerLayout:

  /** The folder the SCADA exports write the interfaces' alarms in, beside a folder per
    * controller (SIGMA F_0056, SIGMA F_0119). */
  val InterfaceAlarmFolder: String = "interfaces"

  /** The folder the SCADA exports write the control modules' fault alarms in (SIGMA F_0068, SIGMA F_0119). */
  val ModuleAlarmFolder: String = "alarms"

  /** SIGMA F_0119 — whether `controller` would name the same folder as an alarm folder, compared as a
    * case-insensitive file system does. */
  def reserved(controller: String): Boolean =
    Set(InterfaceAlarmFolder, ModuleAlarmFolder).contains(controller.toLowerCase(java.util.Locale.ROOT))

  /** The controller `unit` of `cell` runs on. */
  def of(cell: ProcessCell, unit: ProcessUnit): String =
    unit.controller.orElse(cell.controller).getOrElse(cell.name)

  /** Every controller with the units it hosts, each with its cell, in project order: a
    * controller appears where its first unit does. */
  def assignment(cells: Vector[ProcessCell]): Vector[(String, Vector[(ProcessCell, ProcessUnit)])] =
    val pairs = for cell <- cells; unit <- cell.units yield (of(cell, unit), (cell, unit))
    pairs.map(_._1).distinct.map(c => c -> pairs.collect { case (`c`, cu) => cu })

  /** Each controller as the cell its generated code is laid out for: its units, under its
    * name. A controller holding exactly one whole cell under that cell's name *is* that cell,
    * returned unchanged — which is what keeps a project without controllers generating
    * byte for byte as before. A cell with no unit stays its own controller, as it always
    * generated something of its own. */
  def controllerCells(cells: Vector[ProcessCell]): Vector[ProcessCell] =
    val hosted = assignment(cells).toMap
    // In project order: an empty cell where it stands, a controller where its first unit is.
    val order = cells.flatMap(c =>
      if c.units.isEmpty then Vector(Left(c)) else c.units.map(u => Right(of(c, u)))).distinct
    order.map {
      case Left(empty) => empty
      case Right(name) =>
        val cus = hosted.getOrElse(name, Vector.empty)
        cus.map(_._1).distinct match
          case Vector(only) if only.name == name && only.units == cus.map(_._2) => only
          case from =>
            ProcessCell(name, from.map(_.role).distinct.mkString(" + "), cus.map(_._2), controller = Some(name))
    }
