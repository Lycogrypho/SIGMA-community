package it.grypho.scala.sigma

/** The repository guards: conventions that would otherwise decay silently, each a check that
  * fails (METHODOLOGY §7). One entry point, `Guards`, dispatches on a subcommand; each guard is
  * an object with a spec beside it, and `sbt checks` runs their tests and then every guard, as CI
  * does. Outside the root aggregate, forked, run from the repository root.
  */
package object guards
