package it.grypho.scala.sigma.cli

import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.runtime.{ScenarioResult, ScenarioRunner}

/** Implements `sigma simulate` — replays a project's scenarios and reports what
  * they proved (M38.9).
  *
  * This is the command that makes a scenario an *acceptance test* rather than a
  * saved session: headless, exit-coded, and runnable from CI. A scenario that
  * disagrees with the model exits 1, so a regression in phase logic fails a
  * pipeline the same way a failing unit test does.
  */
object Simulate:

  /** Parse `args`, load the project, run one scenario or all of them.
    *
    * @return 0 when every scenario passed; 1 on any failure or input error
    */
  def run(args: Array[String]): Int =
    if args.contains("--help") || args.contains("-h") then
      println(helpText)
      return 0

    val only     = ProjectArg.optValue(args, "--scenario")
    // The first bare argument is the project; the rest are flags. Same shape as
    // every other project-taking command (M34.9).
    val pathArg  = ProjectArg.positional(args)

    pathArg.flatMap(p => ProjectArg.open(java.nio.file.Path.of(p), args, "simulate")) match
      case None =>
        if pathArg.isEmpty then
          println("[simulate] ERROR: project argument is required.")
          println()
          println(helpText)
        1
      case Some(opened) =>
        val project = opened.project
        // Class-bound units are resolved first, for the same reason simulation
        // does it: a scenario names a phase, and a bound unit's phases live on
        // its class until flattened.
        val resolved  = project.flattenAll.getOrElse(project)
        val selected  = only match
          case Some(name) => project.scenarios.filter(_.name == name)
          case None       => project.scenarios

        if selected.isEmpty then
          only match
            case Some(name) =>
              println(s"[simulate] ERROR: no scenario named '$name' in this project.")
              1
            case None =>
              // Not an error: a project with no scenarios has nothing to prove,
              // and failing CI over it would punish projects that have not
              // adopted the feature.
              println("[simulate] no scenarios defined — nothing to run.")
              0
        else
          val results = selected.map(sc => ScenarioRunner.run(resolved.cells, sc, resolved.modes, resolved.wiring))
          results.foreach(report)
          val failed = results.count(!_.passed)
          println(s"[simulate] ${results.size - failed}/${results.size} scenario(s) passed.")
          if failed == 0 then 0 else 1

  /** One scenario's outcome, in enough detail to act on without re-running. */
  private def report(r: ScenarioResult): Unit =
    r.error match
      case Some(why) =>
        // Distinguished from a failure on purpose: this one says nothing about
        // the phase logic, only that the scenario is wrong about the project.
        println(s"[simulate] ERROR  ${r.name}: $why")
      case None =>
        val mark = if r.passed then "PASS " else "FAIL "
        println(s"[simulate] $mark ${r.name}  (${r.results.count(_.passed)}/${r.results.size} assertions)")
        r.results.filterNot(_.passed).foreach: a =>
          println(s"[simulate]        tick ${a.tick}: expected ${a.expected}, was ${a.actual}")

  private val helpText: String =
    """Usage: sigma simulate <project> [--scenario <name>]
      |
      |Replays the project's scenarios headlessly and reports the result.
      |Exits 1 if any scenario fails, so it can gate a CI pipeline.
      |
      |  <project>            project folder, or a legacy project file
      |  --scenario <name>    run only this scenario (default: all of them)
      |  -h, --help           show this message
      |""".stripMargin
