package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Found in SIGMA F_0010: an inner EM's modules were checked by nothing — an interlock naming no
  * condition and a configuration field no type has both passed, at any depth below the top. */
class InnerEmModuleValidationSpec extends AnyFunSpec with Matchers:

  private val inner = EquipmentModule("pump", "pump", controlModules = Vector(
    PrimitiveCM(CmType.DO, Tag("P-01"), "pump", ConditionRef("ghost"), Map("Config_Nope" -> 1.0))))
  private val unit = ProcessUnit("U-01", "unit", ConditionCatalog(Map.empty),
    Vector(EquipmentModule("EM-01", "tank", equipmentModules = Vector(inner))),
    Phases(PhaseModelKind.StateMachine, Vector.empty))

  it("reports an inner module's unknown interlock and unknown configuration field, by path"):
    Validate.processCell(ProcessCell("C", "c", Vector(unit))).left.getOrElse(Nil) should contain allOf(
      ValidationError.UnknownCondition("EM-01/pump/P-01", "ghost"),
      ValidationError.UnknownCmConfigField("EM-01/pump/P-01", "Config_Nope"))
