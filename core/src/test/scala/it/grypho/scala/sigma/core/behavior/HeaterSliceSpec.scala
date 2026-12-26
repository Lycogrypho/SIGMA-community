package it.grypho.scala.sigma.core.behavior

import it.grypho.scala.sigma.core.behavior.dsl.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Vertical slice in the hybrid style: a condition catalog plus a heater EM
  * whose digital output is interlocked by a named condition, validated by
  * reference resolution. Compare with `ReferenceProjectExtended` (the sketch),
  * where the same links are untyped strings checked by nothing.
  */
class HeaterSliceSpec extends AnyFunSpec with Matchers:

  // A small unit-level catalog of reusable, typed conditions.
  val catalog: ConditionCatalog = conditionCatalog(
    "Level over minimum" -> overThreshold(Tag("LT-01-03-01"), param("EM-01-01.Min level")),
    "Outlet valve open"  -> status(Tag("XV-01-03-02")),
    "Timer 1s"           -> clock(Duration(1000L))
  )

  // The heater EM; `interlockName` lets the test point the interlock at a good
  // or a deliberately wrong condition.
  def heater(interlockName: String): EquipmentModule =
    equipmentModule("EM-01-01", "Heater")(
      parameters(
        parameter("Min level", "l", 0.0, 10000.0)
      ),
      controls(
        ai(Tag("TT-01-01-01"), "Fluid Temperature"),
        dOut(Tag("HT-01-01-01"), "Heater", interlock = condRef(interlockName))
      )
    )

  describe("Hybrid behaviour slice"):

    it("validates a heater whose interlock resolves in the catalog"):
      val ok = heater("Level over minimum")
      Validate.equipmentModule(ok, catalog) shouldBe Right(ok)

    it("reports a precise error for an unknown interlock condition (typo)"):
      Validate.equipmentModule(heater("Level over minimms"), catalog) match
        case Left(errors) =>
          errors should contain(
            ValidationError.UnknownCondition("EM-01-01/HT-01-01-01", "Level over minimms")
          )
        case Right(_) => fail("expected a validation error")

    it("reports a precise error when a threshold references a missing parameter"):
      val catalogBadParam = conditionCatalog(
        "Level over minimum" -> overThreshold(Tag("LT-01-03-01"), param("Minimum level"))
      )
      Validate.equipmentModule(heater("Level over minimum"), catalogBadParam) match
        case Left(errors) =>
          errors should contain(
            ValidationError.UnknownParameter("condition 'Level over minimum'", "Minimum level")
          )
        case Right(_) => fail("expected a validation error")

    // SIGMA F_0004: a bare name is a phase's, and a lone EM has none to supply it.
    it("reports the EM's own parameter written bare, which names a phase's"):
      val bare = conditionCatalog("Level over minimum" -> overThreshold(Tag("LT-01-03-01"), param("Min level")))
      Validate.equipmentModule(heater("Level over minimum"), bare) shouldBe
        Left(List(ValidationError.UnknownParameter("condition 'Level over minimum'", "Min level")))

    it("keeps the control-module library typed (AI/DO) and defaults AI to AlwaysTrue interlock"):
      val cms = heater("Level over minimum").controlModules.collect { case cm: PrimitiveCM => cm }
      cms.map(_.cmType) shouldBe Vector(CmType.AI, CmType.DO)
      cms.find(_.cmType == CmType.AI).map(_.interlock) shouldBe Some(ConditionRef.AlwaysTrue)

  // ── Validate.processCell — condition-parameter numeric checks ─────────────

  private def cellWithCatalog(entries: (String, Condition)*): ProcessCell =
    ProcessCell("cell", "role", Vector(
      ProcessUnit("unit", "role",
        ConditionCatalog(entries.toMap),
        Vector.empty,
        Phases(PhaseModelKind.StateMachine, Vector.empty)
      )
    ))

  describe("Validate.processCell — SquareWave period validation"):

    it("accepts a SquareWave with a positive period and duty cycle in [0,1]"):
      val cell = cellWithCatalog("ok" -> Condition.SquareWave(Duration(500L), 0.5))
      Validate.processCell(cell) shouldBe a[Right[?, ?]]

    it("rejects a SquareWave with zero period"):
      val cell = cellWithCatalog("bad" -> Condition.SquareWave(Duration(0L), 0.5))
      Validate.processCell(cell) match
        case Left(errors) =>
          errors should contain(ValidationError.InvalidConditionParameter(
            "unit unit / condition 'bad'", "bad", "period must be > 0 ms, got 0"
          ))
        case Right(_) => fail("expected validation error for zero period")

    it("rejects a SquareWave with negative period"):
      val cell = cellWithCatalog("neg" -> Condition.SquareWave(Duration(-1L), 0.5))
      Validate.processCell(cell) match
        case Left(errors) =>
          errors.exists(_.isInstanceOf[ValidationError.InvalidConditionParameter]) shouldBe true
        case Right(_) => fail("expected validation error for negative period")

    it("rejects a SquareWave with dutyCycle > 1"):
      val cell = cellWithCatalog("dc" -> Condition.SquareWave(Duration(1000L), 1.1))
      Validate.processCell(cell) match
        case Left(errors) =>
          errors should contain(ValidationError.InvalidConditionParameter(
            "unit unit / condition 'dc'", "dc", "dutyCycle must be in [0, 1], got 1.1"
          ))
        case Right(_) => fail("expected validation error for duty cycle > 1")

    it("rejects a SquareWave with dutyCycle < 0"):
      val cell = cellWithCatalog("dc" -> Condition.SquareWave(Duration(1000L), -0.1))
      Validate.processCell(cell) match
        case Left(errors) =>
          errors.exists(_.isInstanceOf[ValidationError.InvalidConditionParameter]) shouldBe true
        case Right(_) => fail("expected validation error for negative duty cycle")

  describe("Validate.processCell — PeriodicPulse period validation"):

    it("accepts a PeriodicPulse with a positive period"):
      val cell = cellWithCatalog("ok" -> Condition.PeriodicPulse(Duration(100L)))
      Validate.processCell(cell) shouldBe a[Right[?, ?]]

    it("rejects a PeriodicPulse with zero period"):
      val cell = cellWithCatalog("bad" -> Condition.PeriodicPulse(Duration(0L)))
      Validate.processCell(cell) match
        case Left(errors) =>
          errors should contain(ValidationError.InvalidConditionParameter(
            "unit unit / condition 'bad'", "bad", "period must be > 0 ms, got 0"
          ))
        case Right(_) => fail("expected validation error for zero period")

    it("rejects a PeriodicPulse with negative period"):
      val cell = cellWithCatalog("neg" -> Condition.PeriodicPulse(Duration(-500L)))
      Validate.processCell(cell) match
        case Left(errors) =>
          errors.exists(_.isInstanceOf[ValidationError.InvalidConditionParameter]) shouldBe true
        case Right(_) => fail("expected validation error for negative period")

    it("rejects invalid periods nested inside a Negate"):
      val cell = cellWithCatalog("n" -> Condition.Negate(Condition.PeriodicPulse(Duration(0L))))
      Validate.processCell(cell) match
        case Left(errors) =>
          errors.exists(_.isInstanceOf[ValidationError.InvalidConditionParameter]) shouldBe true
        case Right(_) => fail("expected validation error for nested zero period")
