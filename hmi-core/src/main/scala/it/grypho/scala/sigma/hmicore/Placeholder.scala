package it.grypho.scala.sigma.hmicore

import upickle.default.*

/** The PackML outer states, as the HMI wire format spells them (M42.9).
  *
  * **This is a deliberate second copy of `core.behavior.OuterStateRegistry`**, and
  * the only one left. `core` is JVM-only while this module is cross-built for
  * Scala.js, so the frontend cannot read the registry at all — the duplication is
  * structural rather than an oversight. `PhaseOuterStateSpec` (JVM) asserts the
  * two agree on names and order, so the copy cannot drift the way the five inside
  * the backends did before M42.1 collapsed them.
  */
enum PhaseOuterState derives ReadWriter:
  case Clearing, Stopped, Starting, Idle, Suspended, Execute, Stopping,
       Aborting, Aborted, Holding, Held, Unholding,
       Suspending, Unsuspending, Resetting, Completing, Complete

object PhaseOuterState:
  /** All seventeen, in PackML number order — the order a controller runs them,
    * and therefore the order the HMI lists them in. */
  val all: Vector[PhaseOuterState] = Vector(
    Clearing, Stopped, Starting, Idle, Suspended, Execute, Stopping,
    Aborting, Aborted, Holding, Held, Unholding,
    Suspending, Unsuspending, Resetting, Completing, Complete)

  /** Lowercase string keys matching `OuterStateRegistry` and `PhaseNode.slots`. */
  val allKeys: Vector[String] = all.map(_.toString.toLowerCase)

/** The PackML command vocabulary, as the HMI spells it (M42.12).
  *
  * A second structural copy of `core.behavior.CommandRegistry.commands`, for the
  * same reason as [[PhaseOuterState]] — `core` is JVM-only. `PhaseOuterStateSpec`
  * pins it against the registry, which the frontend's own hardcoded list was not:
  * that one offered five commands of ten, and had silently missed `Unhold`,
  * `Suspend` and `Unsuspend` ever since M42 added them.
  */
object PhaseCommandNames:
  /** Every command, in the order an operator meets it. Each maps to a WRITE_ONLY
    * `runtime/phase_cmd/{Name}` node in the OPC namespace. */
  val all: Vector[String] =
    Vector("Start", "Stop", "Reset", "Hold", "Unhold", "Suspend", "Unsuspend", "Abort", "Clear", "Done")

  /** The PackML `Command.CntrlCmd` number of each command (M42.18) — what the HMI
    * writes to a unit's `packml/Command/CntrlCmd` node. A structural copy of
    * `CommandRegistry.cntrlCmd`, pinned by `PhaseOuterStateSpec` like [[all]]. */
  val cntrlCmd: Map[String, Int] = Map(
    "Reset" -> 1, "Start" -> 2, "Stop" -> 3, "Hold" -> 4, "Unhold" -> 5,
    "Suspend" -> 6, "Unsuspend" -> 7, "Abort" -> 8, "Clear" -> 9, "Done" -> 10)
