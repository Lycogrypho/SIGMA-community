package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.dsl.*
import it.grypho.scala.sigma.generators.StGenerator
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class ReferenceProjectExtendedSpec extends AnyFunSpec with Matchers:
  describe("Extended reference tank"):
    val cell = ReferenceProjectExtended.tank

    it("is a single-unit formulation cell"):
      cell.name shouldBe "tank_cell"
      cell.units.map(_.id) shouldBe Vector("TK-01")

    it("defines the three equipment modules"):
      cell.units.head.equipmentModules.map(_.id) shouldBe
        Vector("EM-01-01", "EM-01-02", "EM-01-03")

    it("defines three phases in a state machine"):
      val phases = cell.units.head.phases
      phases.kind shouldBe PhaseModelKind.StateMachine
      phases.phases.map(_.name) shouldBe Vector("fill", "preparation", "production")

    it("resolves every typed reference (interlocks, guards, commands, phases)"):
      Validate.processCell(cell) shouldBe Right(cell)

    it("would flag a broken reference — e.g. a phase pointing at an undefined state"):
      // Sanity check that validation actually bites: point 'fill' at a
      // non-existent state and expect a precise error.
      val u = cell.units.head
      val brokenPhase = u.phases.phases.head.withSlot("execute",
        PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01-03"), StateRef("nonsense"))))
      )
      val broken = cell.copy(units =
        Vector(u.copy(phases = u.phases.copy(phases = Vector(brokenPhase))))
      )
      Validate.processCell(broken) match
        case Left(errors) =>
          errors should contain(
            ValidationError.UnknownState("phase 'fill'", "EM-01-03", "nonsense")
          )
        case Right(_) => fail("expected a validation error")

  describe("Extended reference tank — ST generator round-trip (all four CM types)"):

    val proj  = SigmaProject(cells = Vector(ReferenceProjectExtended.tank))
    val files = StGenerator.generate(proj)
    val paths = files.map(_.path)

    def fileAt(suffix: String): String =
      files.find(_.path.endsWith(suffix))
        .getOrElse(fail(s"no file ending with '$suffix'"))
        .content

    // ── File presence ──────────────────────────────────────────────────────

    it("emits CM_DO library, instance and iolist files"):
      paths should contain("st/tank_cell/cm_do_library.st")
      paths should contain("st/tank_cell/cm_do.st")
      paths should contain("st/tank_cell/cm_do_iolist.md")

    it("emits CM_DI library, instance and iolist files"):
      paths should contain("st/tank_cell/cm_di_library.st")
      paths should contain("st/tank_cell/cm_di.st")
      paths should contain("st/tank_cell/cm_di_iolist.md")

    it("emits CM_AO library, instance and iolist files"):
      paths should contain("st/tank_cell/cm_ao_library.st")
      paths should contain("st/tank_cell/cm_ao.st")
      paths should contain("st/tank_cell/cm_ao_iolist.md")

    it("emits CM_AI library, instance and iolist files"):
      paths should contain("st/tank_cell/cm_ai_library.st")
      paths should contain("st/tank_cell/cm_ai.st")
      paths should contain("st/tank_cell/cm_ai_iolist.md")

    // ── DO content ─────────────────────────────────────────────────────────

    it("cm_do.st declares CM_DO records for heater and both valves"):
      val content = fileAt("cm_do.st")
      content should include ("HT_01_01_01 : CM_DO")
      content should include ("XV_01_03_01 : CM_DO")
      content should include ("XV_01_03_02 : CM_DO")

    it("cm_do.st calls FB_CM_DO for each digital output"):
      val content = fileAt("cm_do.st")
      content should include ("FB_HT_01_01_01(rec := HT_01_01_01)")
      content should include ("FB_XV_01_03_01(rec := XV_01_03_01)")
      content should include ("FB_XV_01_03_02(rec := XV_01_03_02)")

    it("cm_do.st emits interlock for the heater (Level over minimum condition)"):
      val content = fileAt("cm_do.st")
      // heater interlock = condRef("Level over minimum") = overThreshold(lt, param(...))
      // compiled as NOT (permit_expr) — param → TRUE default → NOT TRUE = FALSE, but
      // the condition is overThreshold with Param → defaults to TRUE; so this becomes NOT(TRUE) = FALSE
      // Actually with Param threshold → "TRUE (* SIGMA:TODO … *)" → NOT(TRUE(…))
      content should include ("HT_01_01_01.Val_Interlock")

    it("cm_do.st emits interlock for the inlet valve (Tank not at high level)"):
      val content = fileAt("cm_do.st")
      // "Tank not at high level" = !status(lsh) → Negate(Status(lsh))
      // permit expr = NOT (LSH_01_03_01) → interlock = NOT (NOT (LSH_01_03_01))
      content should include ("XV_01_03_01.Val_Interlock")
      content should include ("LSH_01_03_01")

    // ── DI content ─────────────────────────────────────────────────────────

    it("cm_di.st declares CM_DI record for the high-level switch"):
      val content = fileAt("cm_di.st")
      content should include ("LSH_01_03_01 : CM_DI")

    it("cm_di.st calls FB_CM_DI with Tick_1s"):
      val content = fileAt("cm_di.st")
      content should include ("FB_LSH_01_03_01(rec := LSH_01_03_01, Tick_1s := Tick_1s)")

    it("cm_di_iolist.md lists the high-level switch"):
      val content = fileAt("cm_di_iolist.md")
      content should include ("LSH-01-03-01")
      content should include ("Tank High-Level Safety Switch")

    // ── AO content ─────────────────────────────────────────────────────────

    it("cm_ao.st declares CM_AO record for the mixer motor"):
      val content = fileAt("cm_ao.st")
      content should include ("M_01_02_01 : CM_AO")

    it("cm_ao.st calls FB_CM_AO without Tick_1s"):
      val content = fileAt("cm_ao.st")
      content should include ("FB_M_01_02_01(rec := M_01_02_01)")
      content should not include "Tick_1s"

    it("cm_ao_iolist.md lists the mixer motor"):
      val content = fileAt("cm_ao_iolist.md")
      content should include ("M-01-02-01")
      content should include ("Mixer motor")

    // ── AI content ─────────────────────────────────────────────────────────

    it("cm_ai.st declares CM_AI records for temperature, speed and level sensors"):
      val content = fileAt("cm_ai.st")
      content should include ("TT_01_01_01 : CM_AI")
      content should include ("ST_01_02_01 : CM_AI")
      content should include ("LT_01_03_01 : CM_AI")

    it("cm_ai.st calls FB_CM_AI with Tick_1s for each analog input"):
      val content = fileAt("cm_ai.st")
      content should include ("FB_TT_01_01_01(rec := TT_01_01_01, Tick_1s := Tick_1s)")
      content should include ("FB_ST_01_02_01(rec := ST_01_02_01, Tick_1s := Tick_1s)")
      content should include ("FB_LT_01_03_01(rec := LT_01_03_01, Tick_1s := Tick_1s)")

    it("cm_ai.st emits map_io input assignments copying _I glue to Val_Raw"):
      val content = fileAt("cm_ai.st")
      content should include ("TT_01_01_01.Val_Raw := TT_01_01_01_I;")
      content should include ("ST_01_02_01.Val_Raw := ST_01_02_01_I;")
      content should include ("LT_01_03_01.Val_Raw := LT_01_03_01_I;")

    it("cm_ai_iolist.md lists all three analog inputs"):
      val content = fileAt("cm_ai_iolist.md")
      content should include ("TT-01-01-01")
      content should include ("Fluid Temperature")
      content should include ("ST-01-02-01")
      content should include ("Mixer Actual Speed")
      content should include ("LT-01-03-01")
      content should include ("Tank Level")

    // ── library templates ──────────────────────────────────────────────────

    it("all four library files contain their respective FB declarations"):
      fileAt("cm_do_library.st") should include ("FUNCTION_BLOCK FB_CM_DO")
      fileAt("cm_di_library.st") should include ("FUNCTION_BLOCK FB_CM_DI")
      fileAt("cm_ao_library.st") should include ("FUNCTION_BLOCK FB_CM_AO")
      fileAt("cm_ai_library.st") should include ("FUNCTION_BLOCK FB_CM_AI")
