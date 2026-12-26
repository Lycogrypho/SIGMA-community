package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.{PlatformConfig, PlcConfig, SigmaProject}

/** M36 exit criterion — the cells, the project builder and the two address maps, one per notation.
  * Shared by `M36ExitCriterionSpec` and the other backends' specs (SIGMA F_0161 step 7c). */
object M36ExitCriterionFixture:

  // ── fixture ────────────────────────────────────────────────────────────────

  val level  = Tag("LT-01")
  val heater = Tag("HT-01")

  def cellNamed(name: String, emId: String, tags: Vector[Tag]): ProcessCell =
    ProcessCell(name, "Test", Vector(ProcessUnit(
      s"U-$name", "unit", ConditionCatalog(Map.empty),
      Vector(EquipmentModule(emId, "EM",
        controlModules = tags.map(t => ControlModule(CmType.DO, t, s"CM ${t.value}")))),
      Phases(PhaseModelKind.StateMachine, Vector.empty)
    )))

  val cell = cellNamed("cell1", "EM-01", Vector(level, heater))

  def projectWith(brand: Option[String], map: IoMap, cells: Vector[ProcessCell] = Vector(cell)) =
    SigmaProject(
      cells    = cells,
      platform = brand.map(b => PlatformConfig(plc = Some(PlcConfig(b, "10.0.0.1")))),
      // SIGMA F_0143 — each entry on the controller of the cell declaring its tag.
      ioMap    = Some(IoMaps.distribute(cells, map))
    )

  def iec      = IoMap(Map(level -> IOAddress("%IW0.0.1"), heater -> IOAddress("%QX0.0.1")))
  def rockwell = IoMap(Map(level -> IOAddress("Local:1:I.Data[0]"),
                           heater -> IOAddress("Local:2:O.Data[1]")))
