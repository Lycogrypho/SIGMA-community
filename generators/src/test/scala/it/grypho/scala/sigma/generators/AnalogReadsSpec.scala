package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import it.grypho.scala.sigma.testkit.AccumulatorGenerationFixture
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0106 — what reads an analog input reads its value in engineering units, `Val_Act`, which is what the
  * model's thresholds are in and what the simulation compares. `Val_Eff` is the value before the scaling. */
class AnalogReadsSpec extends AnyFunSpec with Matchers:

  private val level = PrimitiveCM(CmType.AI, Tag("LT-01"), "level",
    configParams = Map("Config_MaxRaw" -> 27648.0, "Config_MaxAct" -> 100.0))
  private val em = EquipmentModule("EM-01", "tank", controlModules = Vector(level,
    PrimitiveCM(CmType.DI, Tag("LS-01"), "high"),
    PrimitiveCM(CmType.DO, Tag("XV-01"), "inlet", ConditionRef("room")),
    PrimitiveCM(CmType.DO, Tag("XV-02"), "spare", ConditionRef("high"))))
  private val project = SigmaProject(cells = Vector(ProcessCell("C", "c", Vector(ProcessUnit("U-01", "u",
    ConditionCatalog(Map("room" -> Condition.BelowThreshold(Tag("LT-01"), Threshold.Literal(80)), "high" -> Condition.Status(Tag("LS-01")))),
    Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))))))

  private def outputs(layout: CmLayout): String =
    StGenerator.generate(project, GenerateOptions(layout)).find(_.path.endsWith("/cm_do.st")).fold(fail("no cm_do.st"))(_.content)

  it("a condition compares the scaled value"):
    outputs(CmLayout.PerInstance) should include("XV_01.Val_Interlock := NOT ((LT_01.Val_Act < 80.0));")
    outputs(CmLayout.Batched) should include("CM_DO_Recs[IDX_XV_01].Val_Interlock := NOT ((CM_AI_Recs[IDX_LT_01].Val_Act < 80.0));")

  it("a digital input is read as before: it has no scaling"):
    outputs(CmLayout.PerInstance) should include("XV_02.Val_Interlock := NOT (LS_01.Val_Eff);")

  it("a totalizer adds up the scaled rate, and a counter counts a switch"):
    val files = StGenerator.generate(AccumulatorGenerationFixture.project)
    AccumulatorGenerationFixture.at(files, "cm_totalizer.st") should include("TOT_01.Val_Rate := FT_01.Val_Act;")
    AccumulatorGenerationFixture.at(files, "cm_counter.st") should include("CNT_01.Val_Input := LS_01.Val_Eff;")
