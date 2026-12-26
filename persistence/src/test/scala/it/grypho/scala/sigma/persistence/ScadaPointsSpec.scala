package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0191 — the SCADA points controller by controller, though the model interleaves them. */
class ScadaPointsSpec extends AnyFunSpec with Matchers:

  private def unit(id: String, ctrl: String): ProcessUnit =
    val em = EquipmentModule("EM-01", "Em", controlModules = Vector(PrimitiveCM(CmType.DO, Tag(s"M-$id"), "Motor")))
    ProcessUnit(id, id, ConditionCatalog(Map.empty), Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty),
      controller = Some(ctrl))

  // PLC-1's units come before and after PLC-2's.
  private val project = SigmaProject(cells = Vector(
    ProcessCell("A", "A", Vector(unit("U-01", "PLC-1"), unit("U-02", "PLC-2"))),
    ProcessCell("B", "B", Vector(unit("U-03", "PLC-1")))))

  private val blocks = ScadaBlocks.all(project.cells, project.wiring.ids, project.interfaces, project.deviceInterfaces)

  describe("ScadaPoints.all"):

    it("lists the points controller by controller, each controller's blocks in their order"):
      val ctrls = blocks.map(_.controller)
      ctrls.lastIndexOf("PLC-1") should be > ctrls.indexOf("PLC-2")   // interleaved in the model
      val points = ScadaPoints.all(project)
      points.map(_.block).distinct shouldBe
        blocks.filter(_.controller == "PLC-1") ++ blocks.filter(_.controller == "PLC-2")
      points.filter(_.block == blocks.head).map(_.member) shouldBe blocks.head.members
      points.foreach(p => p.server.controller shouldBe p.block.controller)
