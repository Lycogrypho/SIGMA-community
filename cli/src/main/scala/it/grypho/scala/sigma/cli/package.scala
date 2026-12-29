package it.grypho.scala.sigma

/** The `sigma` command line and its REPL: the application that drives every other module.
  *
  * `Main` dispatches on a subcommand — `new`, `validate`, `generate`, `simulate`, `reverse`,
  * `import-pid`, `ui`, `smoke-check` — each in its own object, and `Repl` keeps a session for the same work
  * interactively. A project is named by its folder (`ProjectArg`). Every command exits 0 on success
  * and 1 on error. Shipped as the fat JAR, and published as a library for a command line that adds
  * platforms to this one (D_0055).
  */
package object cli:
  /** The build's version, derived from git by sbt-dynver (SIGMA F_0018). This was a
    * hard-coded "0.1.0-SNAPSHOT" that the banner printed while every project file
    * was stamped with a different, written-down version. */
  val VERSION: String = BuildInfo.version
