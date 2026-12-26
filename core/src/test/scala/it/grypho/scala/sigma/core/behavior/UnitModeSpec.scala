package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M42.10 / M42.11 — PackML unit modes.
  *
  * A mode declares which of the seventeen states a machine may enter while in it,
  * and may gate a command behind a condition. The phase's slot structure is
  * unchanged: a mode restricts reachability, it does not fork the logic.
  *
  * The mode *numbers* are verified (OPC 30050 §4.2.4). The per-mode state sets
  * and the mode-change rule are not — no free source publishes them — so the
  * tests below pin SIGMA's choices as choices, in the same spirit as the
  * `CntrlCmd` values.
  */
class UnitModeSpec extends AnyFunSpec with Matchers:

  private def unit(conditions: ConditionCatalog = ConditionCatalog(Map.empty)): ProcessUnit =
    ProcessUnit("U-01", "Unit", conditions, Vector.empty,
      Phases(PhaseModelKind.StateMachine, Vector.empty))

  private def cells(u: ProcessUnit = unit()): Vector[ProcessCell] =
    Vector(ProcessCell("c", "C", Vector(u)))

  // ── The standard modes ─────────────────────────────────────────────────────

  describe("the three standard modes (M42.10)"):

    // Verified against OPC 30050 §4.2.4.
    it("numbers them as the standard does"):
      UnitMode.standard.map(m => m.name -> m.number) shouldBe
        Vector("Producing" -> 1, "Maintenance" -> 2, "Manual" -> 3)

    it("gives Producing the whole state model"):
      UnitMode.Producing.states shouldBe OuterStateRegistry.all.map(_.key).toSet
      UnitMode.Producing.states should have size 17

    // The one per-mode difference the document actually gives.
    it("omits the Suspend family from Maintenance and Manual"):
      Seq(UnitMode.Maintenance, UnitMode.Manual).foreach { m =>
        withClue(s"${m.name}: ") {
          m.allows("suspended") shouldBe false
          m.allows("suspending") shouldBe false
          m.allows("unsuspending") shouldBe false
          m.allows("execute") shouldBe true
        }
      }

    it("reserves 1–3 for the standard modes and starts user-defined ones at 4"):
      UnitMode.FirstUserDefinedNumber shouldBe 4

  // ── Validation ─────────────────────────────────────────────────────────────

  describe("Validate.unitModes (M42.11)"):

    it("accepts the standard vocabulary"):
      Validate.unitModes(UnitMode.standard, cells()) shouldBe Right(UnitMode.standard)

    it("rejects two modes sharing a number"):
      val modes = Vector(UnitMode.Producing, UnitMode("Clean", 1, UnitMode.allStates))
      Validate.unitModes(modes, cells()) match
        case Left(errs) => errs.map(_.message).mkString should include("share mode number 1")
        case Right(_)   => fail("expected a duplicate number to be rejected")

    // SIGMA F_0137 — a mode's PLC constant is MODE_ and its name folded, and IEC and Logix ignore case:
    // two names that fold to one constant would declare it twice.
    it("rejects two modes whose names fold to one PLC constant"):
      Seq(
        Vector(UnitMode.Producing, UnitMode("producing", 4, UnitMode.allStates)),
        Vector(UnitMode("Clean In Place", 4, UnitMode.allStates), UnitMode("Clean-In-Place", 5, UnitMode.allStates))
      ).foreach { modes =>
        Validate.unitModes(modes, cells()) match
          case Left(errs) => errs.map(_.message).mkString should include("all generate the same name")
          case Right(_)   => fail(s"expected ${modes.map(_.name)} to be rejected")
      }

    it("rejects a user-defined mode that squats on a reserved number"):
      val modes = UnitMode.standard :+ UnitMode("Clean", 2, UnitMode.allStates)
      Validate.unitModes(modes, cells()).isLeft shouldBe true

    it("accepts a user-defined mode numbered from 4"):
      val modes = UnitMode.standard :+ UnitMode("Clean", 4, UnitMode.allStates)
      Validate.unitModes(modes, cells()) shouldBe Right(modes)

    it("rejects a mode naming a state that does not exist"):
      val modes = Vector(UnitMode("Odd", 4, Set("execute", "nonesuch")))
      Validate.unitModes(modes, cells()) match
        case Left(errs) => errs.map(_.message).mkString should include("unknown state 'nonesuch'")
        case Right(_)   => fail("expected an unknown state to be rejected")

    // The rule that lets the runtime refuse a successor the mode lacks instead of
    // inventing one: a machine reaching Suspending in a mode without Suspended
    // would have nowhere to go and no command to move it.
    it("rejects a mode that keeps a transitional state but not what it advances to"):
      val modes = Vector(UnitMode("Odd", 4, UnitMode.allStates - "suspended"))
      Validate.unitModes(modes, cells()) match
        case Left(errs) => errs.map(_.message).mkString should include("would stall")
        case Right(_)   => fail("expected a dangling auto-advance to be rejected")

    it("accepts dropping a whole family, successor included"):
      Validate.unitModes(Vector(UnitMode.Maintenance), cells()) shouldBe Right(Vector(UnitMode.Maintenance))

    it("holds for every standard mode"):
      UnitMode.standard.foreach { m =>
        withClue(s"${m.name}: ") {
          m.states.filter(k => OuterStateRegistry.get(k).exists(_.isTransitional))
            .flatMap(k => OuterStateRegistry.get(k).flatMap(_.autoNext))
            .foreach(next => m.allows(next) shouldBe true)
        }
      }

    it("rejects a mode with no states, which nothing could run in"):
      Validate.unitModes(Vector(UnitMode("Empty", 4, Set.empty)), cells()).isLeft shouldBe true

    it("rejects a project that declares no modes at all"):
      Validate.unitModes(Vector.empty, cells()).isLeft shouldBe true

    // The scoping decision: a mode is project-wide but its guard names a
    // condition, and conditions live in a unit's catalog.
    it("reports a guard whose condition a unit does not have, naming the unit"):
      val modes = Vector(UnitMode.Producing.copy(
        commandGuards = Map("Start" -> ConditionRef("safeToStart"))))
      Validate.unitModes(modes, cells()) match
        case Left(errs) =>
          errs should contain(ValidationError.UnknownModeGuard("Producing", "Start", "U-01", "safeToStart"))
        case Right(_) => fail("expected an unresolvable guard to be reported")

    it("accepts a guard every unit can resolve"):
      val catalog = ConditionCatalog(Map("safeToStart" -> Condition.Status(Tag("XV-01"))), Vector("safeToStart"))
      val modes   = Vector(UnitMode.Producing.copy(
        commandGuards = Map("Start" -> ConditionRef("safeToStart"))))
      Validate.unitModes(modes, cells(unit(catalog))) shouldBe Right(modes)

    it("ignores a sentinel guard, which means no extra condition"):
      val modes = Vector(UnitMode.Producing.copy(
        commandGuards = Map("Start" -> ConditionRef.AlwaysTrue)))
      Validate.unitModes(modes, cells()) shouldBe Right(modes)
      modes.head.guardFor("Start") shouldBe None

  // ── The mode-change rule ───────────────────────────────────────────────────

  describe("when a mode change is accepted (M42.11)"):

    // Provisional: no free source publishes the rule. Resting states are safe by
    // construction — a running sequence cannot have its state set pulled away.
    it("allows it in a resting state"):
      Seq("stopped", "idle", "complete", "aborted", "held")
        .foreach(s => withClue(s"$s: ")(UnitMode.allowsModeChange(s) shouldBe true))

    it("refuses it mid-sequence"):
      Seq("execute", "starting", "aborting", "holding", "completing", "clearing")
        .foreach(s => withClue(s"$s: ")(UnitMode.allowsModeChange(s) shouldBe false))
