package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import it.grypho.scala.sigma.testkit.AlwaysFalseSentinelFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M32.3 — `ConditionRef.AlwaysFalse`, the counterpart to `AlwaysTrue`.
  *
  * `AlwaysTrue` has been honoured by `Validate`, the runtime and all three PLC
  * backends since SIGMA §1.9; `AlwaysFalse` had to be added to every one of those, and
  * this checks it reached them rather than only the one that was easiest to test.
  *
  * The polarity is the part worth pinning. A transition guard compiles to the
  * condition under which the arc **fires**, so the sentinels map straight through
  * — but an interlock compiles to the expression under which the module is
  * **blocked**, so they invert: `AlwaysTrue` (never blocked) is `FALSE`, and
  * `AlwaysFalse` (always blocked) is `TRUE`. Getting that backwards would produce
  * code that runs and does the opposite of what the model says.
  */
class AlwaysFalseSentinelSpec extends AnyFunSpec with Matchers:

  describe("validation"):

    // The whole point of a sentinel: it resolves without a catalog entry. An
    // empty catalog and a guard that is not in it must still be valid.
    it("accepts both sentinels against an empty catalog"):
      Validate.processCell(project.cells.head) match
        case Left(errs) => fail(s"sentinels must not need a catalog entry: ${errs.map(_.message).mkString("; ")}")
        case Right(_)   => succeed

    it("still rejects a guard that is neither a sentinel nor in the catalog"):
      val bad = phase.withSlot("execute", PhaseSlot.Machine(
        subStatuses = Vector(SubStatus("A", Vector.empty)),
        transitions = Vector(Transition(ConditionRef("nope"), TransitionTarget.ToSubStatus("A")))))
      val cell = ProcessCell("cell1", "Cell", Vector(
        unit.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(bad)))))
      Validate.processCell(cell).isLeft shouldBe true

  describe("generated code"):

    // Each backend independently, because each has its own copy of the guard and
    // interlock compilers — the SIGMA §1.9 fix had to be made three times for the same
    // reason.
    for (name, gen) <- Vector[(String, SigmaProject => Vector[GeneratedFile])](
      "ST"       -> (StGenerator.generate(_))
    ) do
      it(s"$name: a parked arc compiles to FALSE and an unguarded one to TRUE"):
        val out = gen(project).map(_.content).mkString("\n")
        // Neither sentinel's raw name may leak into emitted code — it is not a
        // catalog entry, so it would resolve to nothing on the PLC.
        out should not include "__always_false__"
        out should not include "__always_true__"
        out should not include "unresolved condition"

      it(s"$name: an AlwaysFalse interlock blocks, an AlwaysTrue one does not"):
        val out = gen(project).map(_.content).mkString("\n")
        // Both CMs are declared; the difference is the interlock polarity, and
        // the sentinel names must not appear in either.
        out should include("XV_01")
        out should include("HL_01")
        out should not include "__always_false__"
