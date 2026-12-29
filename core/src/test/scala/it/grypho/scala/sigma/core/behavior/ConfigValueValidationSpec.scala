package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0028 - a numeric configuration value fits its field's PLC type. Only the field's name was
  * checked: `-1` for a `UINT` generated a literal that does not compile, and `1.7` was cut to `1`
  * without a word. */
class ConfigValueValidationSpec extends AnyFunSpec with Matchers:

  private def messages(t: CmType, config: (String, Double)*): List[String] =
    val cm   = PrimitiveCM(t, Tag("CM-01"), "module", configParams = config.toMap)
    val unit = ProcessUnit("U-01", "unit", ConditionCatalog(Map.empty),
      Vector(EquipmentModule("EM-01", "tank", equipmentModules = Vector(
        EquipmentModule("inner", "inner", controlModules = Vector(cm))))),
      Phases(PhaseModelKind.StateMachine, Vector.empty))
    Validate.processCell(ProcessCell("C", "c", Vector(unit))).left.getOrElse(Nil)
      .map(_.message).filter(_.contains("config field 'Config_")).filterNot(_.contains("must be set"))

  private def refuses(t: CmType, field: String, values: Double*): Unit =
    for v <- values do
      withClue(s"$field = $v: "):
        val found = messages(t, field -> v)
        found should have size 1
        found.head should startWith(s"EM-01/inner/CM-01: config field '$field' is $v, and a")

  private def accepts(t: CmType, field: String, values: Double*): Unit =
    for v <- values do withClue(s"$field = $v: ")(messages(t, field -> v) shouldBe empty)

  it("refuses a UINT out of its range or with a fraction"):
    refuses(CmType.AI, "Config_LDelay", -1.0, 65536.0, 1.7)
    accepts(CmType.AI, "Config_LDelay", 0.0, 65535.0)

  it("refuses an INT out of its range or with a fraction"):
    refuses(CmType.DO, "Config_AlmClass", -32769.0, 32768.0, 0.5)
    accepts(CmType.DO, "Config_AlmClass", -32768.0, 32767.0)

  it("refuses a DINT out of its range or with a fraction"):
    refuses(CmType.RunHour, "Config_MaintInterval", -2147483649.0, 2147483648.0, 1.5)
    accepts(CmType.RunHour, "Config_MaintInterval", -2147483648.0, 2147483647.0)

  it("refuses a REAL no 32-bit number holds"):
    refuses(CmType.AO, "Config_Max", 1e39, -1e39)
    accepts(CmType.AO, "Config_Max", 1.7, -3e38)

  it("takes any number for a BOOL, which reads nonzero as TRUE"):
    accepts(CmType.DO, "Config_Invert", 0.0, 1.0, 2.0)

  it("accepts every field's own default"):
    for (t, fields) <- CmFieldRegistry.fields; f <- fields do accepts(t, f.name, f.default)
