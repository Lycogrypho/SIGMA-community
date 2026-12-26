package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*

/** What the configuration sets in each `CM_AC` record of a cell (SIGMA F_0096 step 6): the checksum,
  * Ts, the slots in use and each slot's initial parameters, from
  * [[it.grypho.scala.sigma.core.behavior.AcRecord.initial AcRecord.initial]]. One computation for
  * the three backends, each spelling the values in its dialect.
  *
  * The checksum is the controller's entry's (SIGMA F_0098), named and on its PLC, taken through the
  * port [[it.grypho.scala.sigma.core.behavior.AcEntryChecksum AcEntryChecksum]] (SIGMA F_0160 step 5a):
  * what the ACA's file will say and the simulated record carries, so the three agree; 0 with no
  * provider installed.
  */
private[generators] object AcInit:

  /** A record value: the member, its PLC type, its value. */
  final case class Value(member: String, plcType: AcPlcType, value: Double)

  private lazy val order: Map[String, Int] = AcRecord.members.map(_._1).zipWithIndex.toMap

  /** Each `CM_AC` controller `controller` runs among `cells`, by tag, with the values its
    * configuration sets, in record order. Each is named by its own cell, never by the cell a
    * backend lays the controller out as (`ControllerLayout.controllerCells`), which takes the
    * controller's name: the simulation and the ACA's file name it so (SIGMA F_0098). */
  def of(cells: Vector[ProcessCell], controller: String): Map[String, Vector[Value]] =
    (for
      cell    <- cells
      unit    <- cell.units if ControllerLayout.of(cell, unit) == controller
      (_, em) <- EquipmentModule.tree(unit.equipmentModules)
      cm      <- em.controlModules.collect { case p: PrimitiveCM if p.cmType == CmType.AC => p }
      a       <- cm.ac.toVector
    yield
      val sum = AcEntryChecksum.current.checksum(cell, unit, cm, a)
      cm.tag.value -> AcRecord.initial(a, sum).toVector
        .flatMap((k, v) => AcRecord.find(k).map(m => Value(k, m.plcType, v)))
        .sortBy(v => order.getOrElse(v.member, Int.MaxValue))
    ).toMap

  /** `v` as an IEC literal (ST and SCL): `TRUE`/`FALSE`, a whole number, a REAL. */
  def iec(v: Value): String = v.plcType match
    case AcPlcType.Bool => if v.value != 0.0 then "TRUE" else "FALSE"
    case AcPlcType.Dint => v.value.toLong.toString
    case AcPlcType.Real => GeneratedText.real(v.value)

  /** `v` as a Logix literal: a BOOL is `1` or `0`. */
  def logix(v: Value): String = v.plcType match
    case AcPlcType.Bool => if v.value != 0.0 then "1" else "0"
    case _              => iec(v)
