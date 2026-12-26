package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.core.behavior.{CommandRegistry, OuterStateRegistry}
import it.grypho.scala.sigma.hmicore.{PhaseCommandNames, PhaseOuterState}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** The one copy of the outer-state table that cannot be removed (M42.9).
  *
  * `hmi-core` is cross-built for Scala.js and `core` is JVM-only, so the frontend
  * has no way to read `OuterStateRegistry` — `PhaseOuterState` must restate it.
  * Neither module can see both, so the check lives here, in `hmi`, which depends
  * on both: it fails the moment a state is added to one and not the other.
  *
  * Worth stating plainly because M42.1 collapsed five such copies inside the
  * backends after they had silently disagreed. This one survives for a structural
  * reason rather than a tolerated one, and is tested for it.
  */
class PhaseOuterStateSpec extends AnyFunSpec with Matchers:

  describe("PhaseOuterState mirrors OuterStateRegistry"):

    it("names the same states, in the same order"):
      PhaseOuterState.allKeys shouldBe OuterStateRegistry.all.map(_.key)

    it("has an entry for every registry state and no others"):
      PhaseOuterState.values.map(_.toString.toLowerCase).toSet shouldBe
        OuterStateRegistry.all.map(_.key).toSet

    it("spells each state the way the registry labels it"):
      PhaseOuterState.values.foreach { s =>
        withClue(s"$s: ") {
          OuterStateRegistry.get(s.toString.toLowerCase).map(_.label) shouldBe Some(s.toString)
        }
      }

  /** The same arrangement for the command vocabulary (M42.12).
    *
    * The frontend had its own hardcoded list and it *had* drifted: still offering
    * `Restart`, which M42 removed, and never gaining `Unhold`, `Suspend`,
    * `Unsuspend` or `Done`. Pinned here so that cannot recur.
    */
  describe("PhaseCommandNames mirrors CommandRegistry"):

    it("names the same commands, in the same order"):
      PhaseCommandNames.all shouldBe CommandRegistry.commands

    it("offers no command the registry has no arc for"):
      PhaseCommandNames.all.foreach { c =>
        withClue(s"$c: ") { CommandRegistry.arcs.exists(_.command == c) shouldBe true }
      }

    // M42.18 — the number the HMI writes into Command.CntrlCmd must be the one
    // the generated code and the simulation decode; a drift here is a button
    // that silently sends the wrong command.
    it("numbers every command as CommandRegistry.cntrlCmd does"):
      PhaseCommandNames.cntrlCmd.keySet shouldBe PhaseCommandNames.all.toSet
      PhaseCommandNames.all.foreach { c =>
        withClue(s"$c: ") { PhaseCommandNames.cntrlCmd(c) shouldBe CommandRegistry.cntrlCmd(c) }
      }
