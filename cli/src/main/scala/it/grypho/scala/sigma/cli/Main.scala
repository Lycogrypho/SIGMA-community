package it.grypho.scala.sigma.cli

object Main:
  def main(args: Array[String]): Unit =
    val rc = run(args)
    if rc != 0 then sys.exit(rc)

  /** One invocation; returns the process exit code, which `main` exits with.
    *
    * Separate from `main` so a test can drive the dispatch without `sys.exit`
    * ending the test JVM — the `cli` tests are not forked. */
  def run(args: Array[String]): Int =
    println("SIGMA - Scala Industrial Generator for Modeling and Automation")
    println(s"Version $VERSION")
    println()
    if args.isEmpty then
      Repl.run()
      0
    else CliArgs.problem(args.head, args.tail) match
      // F_0032 — before the command runs: what it cannot use, it used to skip.
      case Some(why) =>
        println(s"[${args.head}] ERROR: $why")
        println(s"Run 'sigma ${args.head} --help' for its options.")
        1
      case None => args.head match
        // Every command answers its own exit code (SIGMA F_0037): a pipeline that runs
        // one must be able to tell a failure from a success. Only `validate` and
        // `simulate` did until then (M38.9); the rest exited 0 whatever happened.
        case "new"         => NewProject.run(args.tail)
        case "smoke-check" => SmokeCheck.run(args.tail)
        case "validate"    => Validate.run(args.tail)
        case "generate"    => Generate.run(args.tail)
        case "simulate"    => Simulate.run(args.tail)
        case "reverse"     => Reverse.run(args.tail)
        case "import-pid"  => ImportPid.run(args.tail)
        case "ui"          => Ui.run(args.tail)
        case "help"        => printUsage(); 0
        // A usage error, so a non-zero exit: `sigma valdiate x` in a pipeline
        // used to print the usage and exit 0, passing silently. Found the day
        // scripts/smoke.ps1 first ran, which had always expected 1 (SIGMA F_0023).
        case cmd           => println(s"Unknown command: $cmd"); println(); printUsage(); 1

  /** The usage text; the platforms are the installed ones (SIGMA F_0125). */
  def helpText: String =
    val installed = it.grypho.scala.sigma.generators.Platforms.installed
    val platforms = installed.names.mkString("|")
    val batched   = installed.offering(it.grypho.scala.sigma.generators.CmLayout.Batched).mkString(", ")
    s"""|Usage: sigma [command] [options]
       |
       |  (no command)                                          Launch the interactive REPL
       |
       |A project is a folder named after it, holding <foldername>.json plus
       |.sigma/, assets/ and exports/. Commands below that take a <project> accept
       |that folder, or a legacy single .json / .xml file read as an import.
       |
       |Commands:
       |  new <name> [--at <dir>]                               Create a project folder
       |  validate [project]                                    Validate a SIGMA project
       |  generate <project> [--platform <p>] [--out <d>]       Generate code artifacts
       |             --platform <p>                                (default: st) one of
       |                         $platforms
       |             --out <dir>                                   output root
       |                                                           (default: <project>/exports/<p>/)
       |             --cm-layout per-instance|batched              control modules per instance, or one
       |                                                           array per type on $batched (SIGMA F_0011)
       |  simulate <project> [--scenario <name>]                Replay the project's scenarios
       |                                                          (exits 1 if any fails)
       |  reverse <project> <phase.st>... [--cell <n>]          Reverse-generate: propagate
       |             [--out <path>] [--dry-run]                   PLC edits back to the project
       |  import-pid <file.dxf> [--cell <n>] [--out <f>]        Import P&ID drawing (ASCII DXF)
       |  smoke-check [--host <addr>] [--port <n>]              Check that a soft PLC answers;
       |              [--protocol opc-ua|modbus] [--register <n>] leaves it unchanged
       |  ui [project] [--port <n>]                             Launch the browser-based
       |                                                          Graphical HMI (edit/monitor/simulate)
       |  help                                                  Show this help message
       |
       |A folder with no <foldername>.json is not guessed at: pass --create to start
       |an empty one, or --from <file> to adopt an existing file (copied; XML converted).
       |
       |Run 'sigma <command> --help' for detailed options (e.g. 'sigma validate --help').
       |Every command exits 0 on success and 1 on error.
       |""".stripMargin

  def printUsage(): Unit = println(helpText)
