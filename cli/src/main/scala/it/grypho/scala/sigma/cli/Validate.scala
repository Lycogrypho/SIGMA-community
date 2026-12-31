package it.grypho.scala.sigma.cli

import it.grypho.scala.sigma.core.behavior.{ModelNotes, ValidationError}
import it.grypho.scala.sigma.persistence.SigmaProject

/** Implements the `sigma validate` command.
  *
  * Opens a project — a project folder, or a legacy `.json` / `.xml` file read as an
  * import — runs every check [[it.grypho.scala.sigma.persistence.SigmaProject.validate]]
  * composes, and reports each finding prefixed with `[validate] ERROR:`. What is allowed and
  * probably not meant follows, prefixed with `[validate] NOTE:` (F_0091).
  */
object Validate:

  /** Parse `args`, open the project, validate it.
    *
    * Opened through [[ProjectArg.open]] like every other project-taking command. It read
    * its argument as a file of its own until SIGMA D_0040, so the folder `sigma new` creates
    * — the only shape a project has since M34 — ended in an uncaught exception.
    *
    * @return 0 if the project is valid; 1 on any validation failure or input error
    */
  def run(args: Array[String]): Int =
    if args.contains("--help") || args.contains("-h") then
      println(validateHelpText)
      return 0
    ProjectArg.positional(args) match
      case None =>
        println("[validate] ERROR: project argument is required.")
        println()
        println(validateHelpText)
        1
      case Some(path) =>
        ProjectArg.open(java.nio.file.Path.of(path), args, "validate")
          .fold(1)(opened => report(opened.project, "validate"))

  /** Run every check on `project` and print the outcome, each line prefixed `[tag]`.
    *
    * The one body of `validate`, shared with the REPL's (SIGMA F_0079), which ran
    * `Validate.processCell` alone and so passed what this refuses.
    *
    * @return 0 when the project is valid, whatever its notes; 1 otherwise
    */
  def report(project: SigmaProject, tag: String): Int =
    // `project.validate` composes every check (M36.6). This used to run two
    // of them by hand and the I/O map not at all — `Validate.ioMap` existed and
    // was called from nowhere, so no project had ever been checked for
    // unbound tags, orphan addresses or a malformed address.
    val errors = project.validate.left.getOrElse(Nil)
    if errors.isEmpty then
      val addressed = project.ioMap.fold("")(m => s", ${m.entries.size} I/O address(es)")
      println(s"[$tag] OK — ${project.cells.size} cell(s)$addressed, no errors found.")
    else errors.foreach(e => println(s"[$tag] ERROR: ${formatError(e)}"))
    ModelNotes.of(project.flattenAll.getOrElse(project).cells).foreach(n => println(s"[$tag] NOTE: $n"))
    if errors.isEmpty then 0 else 1

  /** Render a finding for the console.
    *
    * Delegates to [[ValidationError.message]], the single core-side renderer
    * shared with the HMI mutation gate; kept as a named alias because `Reverse`
    * and `Repl` call it and the indirection is the natural place to hang any
    * CLI-only decoration later. */
  private[cli] def formatError(e: ValidationError): String = e.message

  val validateHelpText: String =
    s"""|Usage: sigma validate <project>
        |
        |Validates the structural integrity of a SIGMA project.
        |
        |Arguments:
        |  <project>         A project folder, or a legacy .json / .xml file (read as an import)
        |
        |Options:
        |  -h, --help        Show this help message
        |${ProjectArg.missingModelHelp}
        |
        |Checks performed:
        |  - Every cell: references to conditions, control modules, equipment modules,
        |    states and parameters resolve, and each is of a kind its use allows
        |  - The class catalog: every unit, EM and cell class named exists
        |  - The I/O map, against the address grammar of each controller's brand
        |  - Scenarios, unit modes, controllers and the interfaces between them
        |
        |A NOTE is something allowed that probably does not do what was meant. It is no error,
        |and does not change the exit status.
        |
        |Exit status:
        |  0   Validation passed — no errors found
        |  1   Validation failed — at least one error found (or input error)
        |
        |Examples:
        |  sigma validate ColdStore
        |  sigma validate /path/to/legacy-project.json
        |""".stripMargin
