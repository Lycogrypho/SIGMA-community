package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0010 step 2 — a module's text configuration: what `Validate` refuses, and the one rename
  * instantiation, promotion and folding share, exercised against hand-made fields so each rule is
  * seen on its own; the accumulators' own are `AccumulatorModelSpec`'s. */
class ConfigTextValidationSpec extends AnyFunSpec with Matchers with org.scalatest.LoneElement:

  private val fields = Vector(
    CmTextField("Config_TriggerState", CmTextRef.EmState, "Val_Input"),
    CmTextField("Config_SourceTag", CmTextRef.Module(Set(CmType.AI)), "Val_Rate", required = false))
  private val modules = Map("FT-01" -> CmType.AI, "XV-01" -> CmType.DO)
  private val states  = Set("Running", "Idle")

  private def errors(text: Map[String, String]) =
    Validate.configTextErrorsOf("EM-01/RH-01", PrimitiveCM(CmType.DO, Tag("RH-01"), "hours", configText = text),
      fields, states, modules)

  describe("configTextErrorsOf"):

    it("accepts a state of the module's EM and a module of the unit of an accepted type"):
      errors(Map("Config_TriggerState" -> "Running", "Config_SourceTag" -> "FT-01")) shouldBe empty

    it("refuses a required field unset or blank, and lets an optional one be absent"):
      errors(Map.empty) shouldBe Vector(ValidationError.MissingCmConfigText("EM-01/RH-01", "Config_TriggerState"))
      errors(Map("Config_TriggerState" -> " ")) shouldBe Vector(ValidationError.MissingCmConfigText("EM-01/RH-01", "Config_TriggerState"))

    it("refuses a state the EM does not have"):
      errors(Map("Config_TriggerState" -> "Ghost")).map(_.message).loneElement should include("'Ghost', no state of its equipment module")

    it("refuses a module the unit does not have, and one of a type the field does not take"):
      errors(Map("Config_TriggerState" -> "Running", "Config_SourceTag" -> "NOPE")).map(_.message).loneElement should
        include("'NOPE', no control module of its unit")
      errors(Map("Config_TriggerState" -> "Running", "Config_SourceTag" -> "XV-01")).map(_.message).loneElement should
        include("'XV-01', a DO module, where AI is expected")

    it("refuses a field the type does not have"):
      errors(Map("Config_TriggerState" -> "Running", "Config_Nope" -> "x")) shouldBe
        Vector(ValidationError.UnknownCmConfigField("EM-01/RH-01", "Config_Nope"))

  describe("Validate.processCell"):

    // A DO declares no text field, so any is unknown — at any depth.
    it("refuses a text field a primitive type does not declare, in an inner EM too"):
      val inner = EquipmentModule("pump", "pump", controlModules = Vector(
        PrimitiveCM(CmType.DO, Tag("P-01"), "pump", configText = Map("Config_Nope" -> "x"))))
      val unit = ProcessUnit("U-01", "unit", ConditionCatalog(Map.empty),
        Vector(EquipmentModule("EM-01", "tank", equipmentModules = Vector(inner))),
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      Validate.processCell(ProcessCell("C", "c", Vector(unit))).left.getOrElse(Nil) should contain(
        ValidationError.UnknownCmConfigField("EM-01/pump/P-01", "Config_Nope"))

  describe("instantiation"):

    // Before SIGMA F_0010 the field did not exist; a class shape's text must reach every instance.
    it("carries a class shape's text configuration into each bound module"):
      val classes = ClassCatalog(emClasses = Map("Tank" -> EmClass("tank",
        controlModules = Vector(CmShape(CmType.DO, "$xv", "valve", configText = Map("Config_TriggerState" -> "Running"))))))
      val bound = EquipmentModule("EM-01", "tank", classRef = Some("Tank"), tagBindings = Map("$xv" -> "XV-01"))
      Flatten.em(bound, classes).map(_.controlModules) shouldBe Right(Vector(
        PrimitiveCM(CmType.DO, Tag("XV-01"), "valve", configText = Map("Config_TriggerState" -> "Running"))))

  describe("renameModuleRefs"):

    it("renames a module reference it knows, keeps one it does not, and never touches a state"):
      val rename = Map("$flow" -> "FT-01", "Running" -> "WRONG").get
      CmFieldRegistry.renameModuleRefs(fields, Map("Config_SourceTag" -> "$flow", "Config_TriggerState" -> "Running"), rename) shouldBe
        Map("Config_SourceTag" -> "FT-01", "Config_TriggerState" -> "Running")
      CmFieldRegistry.renameModuleRefs(fields, Map("Config_SourceTag" -> "$other"), rename) shouldBe
        Map("Config_SourceTag" -> "$other")
