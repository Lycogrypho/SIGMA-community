package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.testkit.ModuleAlarmFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0068 — control-module faults as SCADA alarms: one per fault kind, in a folder of their own
  * in every export — each on its member of the unit's SCADA block, a real PLC variable
  * (SIGMA F_0066). */
class ModuleAlarmSpec extends AnyFunSpec with Matchers:

  private val alarms = Alarms.all(project)

  it("raises each fault the module can raise, on its block member, with its text and severity"):
    alarms.filter(_.cm("LT-01")).map(a => (a.id, a.point.address, a.symbol, a.text, a.severity, a.group)) shouldBe Vector(
      ("LT_01_AlmH", "nsu=urn:sigma:scada:PLC_1;s=PLC_1_SCADA_U_01.CM_LT_01_AlmH", "PLC_1_SCADA_U_01.CM_LT_01_AlmH",
        "LT-01 Level: high", AlarmSeverity.Medium, "alarms"),
      ("LT_01_AlmHH", "nsu=urn:sigma:scada:PLC_1;s=PLC_1_SCADA_U_01.CM_LT_01_AlmHH", "PLC_1_SCADA_U_01.CM_LT_01_AlmHH",
        "LT-01 Level: high-high", AlarmSeverity.High, "alarms"))

  it("prefixes the controller where two controllers declare the same tag"):
    alarms.filter(_.cm("XV-01")).map(a => (a.id, a.controller)) shouldBe Vector(
      ("PLC_1_XV_01_AlmDiag", "PLC-1"), ("PLC_2_XV_01_AlmDiag", "PLC-2"))

  extension (a: AlarmDef) private def cm(tag: String): Boolean = a.point.member.source match
    case ScadaSource.ModuleMember(t, _) => t == tag
    case _                              => false
