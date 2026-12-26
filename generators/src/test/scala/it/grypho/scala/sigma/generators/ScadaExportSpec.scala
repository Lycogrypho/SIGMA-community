package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0191 — the SCADA exports group the points by controller, though the model interleaves them. */
class ScadaExportSpec extends AnyFunSpec with Matchers:

  private def unit(id: String, ctrl: String): ProcessUnit =
    val em = EquipmentModule("EM-01", "Em", controlModules = Vector(PrimitiveCM(CmType.DO, Tag(s"M-$id"), "Motor")))
    ProcessUnit(id, id, ConditionCatalog(Map.empty), Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty),
      controller = Some(ctrl))

  // PLC-1's units come before and after PLC-2's.
  private val project = SigmaProject(cells = Vector(
    ProcessCell("A", "A", Vector(unit("U-01", "PLC-1"), unit("U-02", "PLC-2"))),
    ProcessCell("B", "B", Vector(unit("U-03", "PLC-1")))))

  describe("ScadaExport.byController"):

    it("gives each controller's server once, with its points in order"):
      val by = ScadaExport.byController(project)
      by.map(_._1.controller) shouldBe Vector("PLC-1", "PLC-2")
      by.flatMap(_._2) shouldBe ScadaPoints.all(project)
      by.foreach((s, ps) => ps.map(_.server).distinct shouldBe Vector(s))