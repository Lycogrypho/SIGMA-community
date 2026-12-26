package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M42.16b — the reserved-condition convention, and the validator that makes a
  * magic name tolerable.
  *
  * The decision (2026-09-24) was explicit that the validator message is
  * part of the deliverable: `EquipmentBlocked` must not be silently ignored. The
  * boundary matters as much — an unrelated name must not be flagged, or the
  * check becomes noise people learn to route around. */
class ReservedConditionsSpec extends AnyFunSpec with Matchers:

  private val ls = Condition.Status(Tag("LS-01"))

  private def cell(conditions: (String, Condition)*) =
    ProcessCell("C", "c", Vector(ProcessUnit("U-01", "u", ConditionCatalog(conditions.toMap), Vector.empty,
      Phases(PhaseModelKind.StateMachine, Vector(Phase("p", Map.empty,
        Vector(PhaseTimer("T1", TimerKind.PhaseDuration)), Vector.empty))))))

  private def findings(conditions: (String, Condition)*): List[ValidationError] =
    Validate.processCell(cell(conditions*)).left.getOrElse(Nil).collect {
      case e: ValidationError.ReservedConditionNearMiss   => e
      case e: ValidationError.ReservedConditionReadsTimer => e
    }

  describe("the reserved names"):

    it("pairs each with the Status member it drives"):
      PackTagRegistry.reservedConditions.toMap shouldBe Map(
        "equipmentBlocked" -> "EquipmentBlocked", "equipmentStarved" -> "EquipmentStarved",
        "materialInterlocked" -> "MaterialInterlocked")

    it("makes those three Status members derived"):
      PackTagRegistry.reservedConditions.foreach: (_, member) =>
        PackTagRegistry.get(PackTagGroup.Status, member).map(_.isDerived) shouldBe Some(true)

  describe("Validate — near-misses"):

    it("accepts the exact names"):
      findings("equipmentBlocked" -> ls, "equipmentStarved" -> ls, "materialInterlocked" -> ls) shouldBe empty

    it("flags another case, a separator, or a one-letter slip"):
      Seq("EquipmentBlocked", "equipment_blocked", "equipment-blocked", "equipmentBlockd").foreach: n =>
        withClue(n)(findings(n -> ls) shouldBe List(
          ValidationError.ReservedConditionNearMiss(s"unit U-01 / condition '$n'", n, "equipmentBlocked")))

    it("does not flag a name two edits away — that is a different word"):
      findings("equipmentBlock" -> ls, "materialLocked" -> ls, "starved" -> ls) shouldBe empty

    it("explains itself: what the name drives, and the two ways out"):
      val msg = findings("EquipmentStarved" -> ls).map(_.message).mkString
      msg should include("Status.EquipmentStarved")
      msg should include("rename it to 'equipmentStarved' exactly")

  describe("Validate — phase timers"):

    val timer = Condition.TimerOver("T1", Threshold.Literal(5))

    it("refuses a reserved condition that reads a phase timer"):
      findings("equipmentBlocked" -> timer) shouldBe List(
        ValidationError.ReservedConditionReadsTimer("unit U-01 / condition 'equipmentBlocked'", "equipmentBlocked", "T1"))

    it("follows a reference to find the timer"):
      findings("materialInterlocked" -> Condition.And(ls, Condition.Ref("slow")), "slow" -> timer)
        .map(_.message).mkString should include("reads phase timer 'T1'")

    it("leaves an ordinary condition free to read a timer"):
      findings("slow" -> timer) shouldBe empty
