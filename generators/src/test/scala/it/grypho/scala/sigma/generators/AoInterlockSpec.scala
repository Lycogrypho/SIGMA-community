package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0105 — an analog output's interlock reaches the generated code, as a digital output's does and as the
  * simulation applies it. It was accepted by the model and dropped here. */
class AoInterlockSpec extends AnyFunSpec with Matchers:

  private val em = EquipmentModule("EM-01", "heating", controlModules = Vector(
    PrimitiveCM(CmType.DI, Tag("TSH-01"), "over-temperature"),
    PrimitiveCM(CmType.AO, Tag("HT-01"), "heater", ConditionRef("cool")),
    PrimitiveCM(CmType.AO, Tag("SC-01"), "speed")))
  private val project = SigmaProject(cells = Vector(ProcessCell("C", "c", Vector(ProcessUnit("U-01", "u",
    ConditionCatalog(Map("cool" -> Condition.Negate(Condition.Status(Tag("TSH-01"))))), Vector(em),
    Phases(PhaseModelKind.StateMachine, Vector.empty))))))

  private def at(suffix: String, layout: CmLayout = CmLayout.PerInstance): String =
    StGenerator.generate(project, GenerateOptions(layout)).find(_.path.endsWith(suffix)).fold(fail(s"no $suffix"))(_.content)

  it("is evaluated before the module's call, FALSE where the output has none"):
    val scan = at("/cm_ao.st")
    val set  = "HT_01.Val_Interlock := NOT (NOT (TSH_01.Val_Eff));"
    scan should include(set)
    scan should include("SC_01.Val_Interlock := FALSE;")
    scan.indexOf(set) should be < scan.indexOf("FB_HT_01(rec := HT_01")

  it("is evaluated on the module's slot in the batched layout"):
    at("/cm_ao.st", CmLayout.Batched) should include("CM_AO_Recs[IDX_HT_01].Val_Interlock := NOT (NOT (CM_DI_Recs[IDX_TSH_01].Val_Eff));")

  it("forces the output to 0 in the block, before simulation, auto and manual"):
    val library = at("/cm_ao_library.st")
    library should include regex raw"(?m)^\s+Val_Interlock\s+: BOOL\s+:= FALSE;"
    // After the range check: the alarm is of the value asked for, as in the simulation.
    library should include regex raw"rec\.Fault_AlmRangeCond := [^;]+;\s+\(\*[^*]*\*\)\s+" +
      raw"IF \(NOT rec\.Status_Enabled\) OR rec\.Val_Interlock THEN\s+rec\.Val_Eff := 0\.0;\s+rec\.Val_Act := 0\.0;"

  it("is in the I/O list, as a digital output's permit is"):
    val list = at("/cm_ao_iolist.md")
    list should include("| Tag | Description | Channel Address | Permit Condition |")
    list should include regex raw"(?m)^\| SC-01 \|.*\| AlwaysTrue \|$$"
