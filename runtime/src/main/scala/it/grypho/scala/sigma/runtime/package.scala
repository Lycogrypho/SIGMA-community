package it.grypho.scala.sigma

/** The simulation: a project's cells run on the JVM, before any of it reaches a controller.
  *
  * [[it.grypho.scala.sigma.runtime.CellRun CellRun]] runs every phased unit of one cell on one
  * clock, each unit a [[it.grypho.scala.sigma.runtime.RuntimeValueSource RuntimeValueSource]]
  * under its own scope (`<cell>/<unit>/`), with the interfaces between the cell's controllers
  * applied at the tick boundary. Within a unit, phase runners drive the PackML state machine and
  * its sequences, the control modules are scanned by
  * [[it.grypho.scala.sigma.runtime.CmExecutor CmExecutor]], and commands flow down the
  * equipment-module hierarchy one level at a time
  * ([[it.grypho.scala.sigma.runtime.EmHierarchy EmHierarchy]]).
  * [[it.grypho.scala.sigma.runtime.ScenarioRunner ScenarioRunner]] replays a project's scenarios
  * and checks their expectations.
  *
  * Depends on `core` only, and not on the generators: the simulation and the generated code agree
  * because both read the same rules from `core`. Runs are deterministic — one clock, units
  * stepped in order. The published guide is the page *Simulation*.
  */
package object runtime
