package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.testkit.TemporalConditionFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0132 — a clock, a square wave and a periodic pulse compile for real, the same on every
  * backend: each unit that uses one keeps its own clock, first in the scan, restarted on a
  * hand-off. The formula itself is checked against the runtime in `examples`
  * (`TemporalRuntimeAgreementSpec`). */
class TemporalConditionSpec extends AnyFunSpec with Matchers:

  describe("the formula"):
    it("is the runtime's, in integer milliseconds, through MOD rather than division"):
      val k = PermitExpr.UnitClock("E", "R")
      PermitExpr.Temporal.expr(Condition.Clock(Duration(5000L)), k) shouldBe "(E >= 5000)"
      PermitExpr.Temporal.expr(Condition.SquareWave(Duration(1000L), 0.3), k) shouldBe "((E MOD 1000) < 300)"
      PermitExpr.Temporal.expr(Condition.PeriodicPulse(Duration(250L)), k) shouldBe
        "((E > 0) AND ((E - (E MOD 250)) > (R - (R MOD 250))))"

    it("denies a period no PLC clock can hold, rather than emit a MOD by zero or a DINT overflow"):
      val k = PermitExpr.UnitClock("E", "R")
      PermitExpr.Temporal.expr(Condition.SquareWave(Duration(0L), 0.5), k) should startWith("FALSE")
      PermitExpr.Temporal.expr(Condition.PeriodicPulse(Duration(0L)), k) should startWith("FALSE")
      PermitExpr.Temporal.expr(Condition.Clock(Duration(Int.MaxValue.toLong + 1)), k) should startWith("FALSE")

  describe("the ST backend"):
    val fs = files(StGenerator, project)

    it("compiles the condition against its unit's clock"):
      named(fs, "cm_do.st") should include("XV_01.Val_Interlock := NOT (((U_01_ElapsedMs MOD 1000) < 500))")
      named(fs, "cm_do.st") should include("XV_02.Val_Interlock := NOT (((U_02_ElapsedMs MOD 1000) < 500))")
      named(fs, "phase_sequencer_U_01.st") should include(
        "((U_01_ElapsedMs >= 5000) AND ((U_01_ElapsedMs > 0) AND ((U_01_ElapsedMs - (U_01_ElapsedMs MOD 250)) > (U_01_PrevElapsedMs - (U_01_PrevElapsedMs MOD 250)))))")
      fs.values.mkString should not include "SIGMA:TODO temporal"

    it("declares one clock per unit"):
      val g = named(fs, "globals.st")
      Vector("U_01", "U_02").foreach { u =>
        g should include(s"${u}_ElapsedMs")
        g should include(s"${u}_PrevElapsedMs")
        g should include(s"${u}_ClockRestart")
      }

    it("runs every clock first in the scan, the previous value kept before the new one is read"):
      val clocks = named(fs, "clocks.st")
      clocks should include("U_01_Clock(IN := TRUE, PT := T#24D20H31M23S647MS);")
      clocks should include("U_02_Clock(IN := TRUE, PT := T#24D20H31M23S647MS);")
      clocks.indexOf("U_01_PrevElapsedMs := U_01_ElapsedMs;") should be < clocks.indexOf("U_01_ElapsedMs := TIME_TO_DINT(U_01_Clock.ET);")
      val config = named(fs, "configuration.st")
      config.indexOf("Plant_Clocks") should be > 0
      config.indexOf("Plant_Clocks") should be < config.indexOf("PROGRAM U_01_Seq")
      config.indexOf("Plant_Clocks") should be < config.indexOf("Control modules resolve first")

    it("restarts a unit's clock on a hand-off, as the simulation does"):
      named(fs, "phase_sequencer_U_01.st") should include("U_01_ClockRestart := TRUE;")
      named(fs, "clocks.st") should include("IF U_01_ClockRestart THEN")

    it("emits nothing of the clock for a project without temporal conditions"):
      val out = files(StGenerator, plain)
      out.values.mkString should not include "ElapsedMs"
      out.keys.exists(_.endsWith("clocks.st")) shouldBe false
