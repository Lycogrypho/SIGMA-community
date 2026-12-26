package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0068 — the faults each control-module template raises, as its configuration allows,
  * and where each lives in the address space. */
class CmFaultsSpec extends AnyFunSpec with Matchers:

  private def cm(t: CmType, tag: String, config: Map[String, Double] = Map.empty) =
    PrimitiveCM(t, Tag(tag), "", ConditionRef.AlwaysTrue, config)

  it("lists one fault per kind each template raises"):
    CmFaults.of(cm(CmType.AI, "LT-01")).map(_.member) shouldBe
      Vector("Fault_AlmLL", "Fault_AlmL", "Fault_AlmH", "Fault_AlmHH")
    CmFaults.of(cm(CmType.DI, "LS-01")).map(_.member) shouldBe Vector("Fault_AlmIO", "Fault_AlmDiag")
    CmFaults.of(cm(CmType.DO, "XV-01")).map(_.member) shouldBe Vector("Fault_AlmDiag")
    CmFaults.of(cm(CmType.AO, "SC-01")).map(_.member) shouldBe Vector("Fault_AlmRange", "Fault_AlmDiag")

  it("lists the advanced controller's faults, each a Status flag of its record (SIGMA F_0096)"):
    val faults = CmFaults.byType(CmType.AC)
    faults.map(_.member).toSet shouldBe
      AcRecord.scalars.filter(m => m.section == AcSection.Status && m.pattern.startsWith("Fault_")).map(_.pattern).toSet
    faults.filter(_.high).map(_.member) shouldBe Vector("Fault_AcaStale", "Fault_Contract")

  it("leaves out what the module's configuration switches off"):
    CmFaults.of(cm(CmType.AI, "LT-01", Map("Config_Enable_H" -> 0.0))).map(_.member) shouldBe
      Vector("Fault_AlmLL", "Fault_AlmL", "Fault_AlmHH")
    CmFaults.of(cm(CmType.AI, "LT-01", Map("Config_AlmOn" -> 0.0))) shouldBe empty
    CmFaults.of(cm(CmType.DI, "LS-01", Map("Config_AlmOn" -> 0.0))).map(_.member) shouldBe Vector("Fault_AlmDiag")

  it("finds every fault of the plant, inner modules included, under its module's node"):
    val inner = EquipmentModule("EM-IN", "inner", controlModules = Vector(cm(CmType.DO, "XV-02")))
    val outer = EquipmentModule("EM-01", "outer", controlModules = Vector(cm(CmType.DO, "XV-01")),
      equipmentModules = Vector(inner))
    val cells = Vector(ProcessCell("A", "a", Vector(ProcessUnit("U-01", "u", ConditionCatalog(Map.empty),
      Vector(outer), Phases(PhaseModelKind.StateMachine, Vector.empty), controller = Some("PLC-1")))))
    CmFaults.all(cells).map(p => p.node(NodePaths.unit("PLC-1", "A", "U-01"))) shouldBe Vector(
      "PLC-1/A/U-01/EM-01/XV_01/Fault_AlmDiag", "PLC-1/A/U-01/EM-01/EM-IN/XV_02/Fault_AlmDiag")
