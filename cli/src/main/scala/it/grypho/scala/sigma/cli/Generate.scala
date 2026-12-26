package it.grypho.scala.sigma.cli

import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.SigmaProject
import java.nio.file.Path

/** Implements the `sigma generate` command.
  *
  * Opens a SIGMA project — a folder, or a legacy single file as an import —
  * selects the generator backend identified by `--platform`, and writes all
  * produced files under `--out`, which defaults to the project's own
  * `exports/<platform>/` (M34.8).
  */
object Generate:

  /** Returns the process exit code: 0 on success (and for `--help`), 1 when
    * nothing could be generated or written (SIGMA F_0037 — it used to return Unit,
    * so every failure exited 0 and a pipeline running `generate` stayed green). */
  def run(args: Array[String], platforms: Platforms = Platforms.installed): Int =
    if args.contains("--help") || args.contains("-h") then
      println(helpText(platforms))
      return 0
    val p = parseArgs(args)
    p.projectFile match
      case None =>
        println("[generate] ERROR: project file or folder argument is required.")
        println()
        println(helpText(platforms))
        1
      // SIGMA F_0125 — an unknown platform is refused before the project is opened; it used to
      // fall back to `st` with a warning, so a typo in a pipeline emitted the wrong code.
      case Some(_) if platforms.named(p.platform).isLeft =>
        platforms.named(p.platform).left.foreach(err => println(s"[generate] ERROR: $err."))
        1
      // Folder or legacy file, one implementation (M34.9). `None` means the
      // reason has already been printed.
      case Some(path) => ProjectArg.open(Path.of(path), args, "generate").fold(1) { opened =>
        // M34.8 — with no --out, artifacts land in the project's own
        // exports/<platform>/. This changes where an existing script's output
        // appears, so the destination is printed before anything is written
        // rather than only in the summary line.
        val outRoot = p.outDir.map(Path.of(_))
          .orElse(opened.exportsFor(p.platform))
          .getOrElse(Path.of("."))
        if p.outDir.isEmpty then println(s"[generate] no --out given; writing to $outRoot")
        emit(opened.project, opened.folder, p.platform, outRoot, p.force, p.cmLayout, "generate", platforms)
      }

  /** Generate `project` for `platform` and write it under `outRoot`, each line prefixed
    * `[tag]`: flattened first unless the backend opts out, the batched layout's indices kept,
    * and every file written through
    * [[it.grypho.scala.sigma.generators.GuardedOutput GuardedOutput]], recorded in `folder`'s manifest.
    *
    * The one body of `generate`, shared with the REPL's (SIGMA F_0079); since SIGMA F_0125 the run itself is
    * [[it.grypho.scala.sigma.generators.GenerateRun GenerateRun]]'s, shared with the HMI's
    * route, and this only reports it.
    *
    * @return 0 when written, or there was nothing to write; 1 when refused, an unknown platform
    *         included
    */
  def emit(project: SigmaProject, folder: Option[Path], platform: String, outRoot: Path,
           force: Boolean, cmLayout: Option[String], tag: String,
           platforms: Platforms = Platforms.installed): Int =
    platforms.named(platform) match
      case Left(unknown) =>
        println(s"[$tag] ERROR: $unknown.")
        1
      case Right(pf) =>
        GenerateRun.run(pf, project, outRoot, folder, force, cmLayout) match
          case Left(GenerateRefused.Unresolved(why)) =>
            // SIGMA §1.25c, SIGMA F_0095 — nothing useful comes of a half-resolved project: say what is unresolved.
            println(s"[$tag] ERROR: nothing generated, for ${why.size} reason(s):")
            why.foreach(w => println(s"  - $w"))
            1
          case Left(GenerateRefused.Layout(err)) =>
            println(s"[$tag] ERROR: $err.")
            1
          // M39.2 — never silently discard a commissioning edit: the guard's refusal, as the HMI's.
          case Left(GenerateRefused.Output(refusal)) =>
            println(s"[$tag] ERROR: ${refusal.message}")
            1
          case Right(result) if result.files.isEmpty =>
            // A project with nothing to emit is not a failure of the command.
            println(s"[$tag] WARNING: generator produced no output files.")
            result.notes.foreach(n => println(s"[$tag] NOTE: $n"))
            0
          case Right(result) =>
            result.written.foreach(dest => println(s"[$tag] wrote ${outRoot.relativize(dest)}"))
            // SIGMA F_0202 — what the run could not check, said beside what it wrote.
            result.notes.foreach(n => println(s"[$tag] NOTE: $n"))
            println(s"[$tag] done — ${result.written.size} file(s) written to $outRoot")
            0

  private case class Params(
    projectFile: Option[String] = None,
    platform:    String = "st",
    /** `None` means "not given" — which since M34.8 resolves to the project
      * folder's exports/, not to the working directory. A plain default of "."
      * could not express the difference. */
    outDir:      Option[String] = None,
    /** Overwrite generated files that have been edited since SIGMA wrote them
      * (M39.2). Off by default: the refusal is the feature. */
    force:       Boolean = false,
    /** `--cm-layout`: `per-instance` (the default) or `batched` (SIGMA F_0011). */
    cmLayout:    Option[String] = None
  )

  private def parseArgs(raw: Array[String]): Params =
    var p = Params()
    var i = 0
    while i < raw.length do
      raw(i) match
        case "--platform" if i + 1 < raw.length => p = p.copy(platform = raw(i + 1)); i += 2
        case "--out"      if i + 1 < raw.length => p = p.copy(outDir   = Some(raw(i + 1))); i += 2
        case "--force"                          => p = p.copy(force = true); i += 1
        case "--cm-layout" if i + 1 < raw.length => p = p.copy(cmLayout = Some(raw(i + 1))); i += 2
        case "--help" | "-h"                    => i += 1
        // Another value-taking flag (`--from`): its value is not the project (SIGMA D_0040).
        case flag if ProjectArg.ValueFlags(flag) => i += 2
        case arg if !arg.startsWith("-")        => p = p.copy(projectFile = p.projectFile.orElse(Some(arg))); i += 1
        case _                                  => i += 1
    p

  /** The help text for the installed platforms. */
  def generateHelpText: String = helpText(Platforms.installed)

  /** The help text for `platforms`: the `--platform` choices and the platform list are the
    * registry's (SIGMA F_0125), so a platform that is not installed is not offered. */
  def helpText(platforms: Platforms): String =
    val width = (platforms.names.map(_.length) :+ 8).max + 2
    val list  = platforms.all.map(p => s"  ${p.name.padTo(width, ' ')}${p.description}").mkString("\n")
    val batched = platforms.offering(CmLayout.Batched).mkString(", ")
    s"""|Usage: sigma generate <project-folder-or-file> [options]
       |
       |Generates code artifacts from a SIGMA project.
       |
       |Arguments:
       |  <project-folder>                            SIGMA project folder; with no --out,
       |                                              artifacts go to its exports/<platform>/
       |  <project-file>                              …or a legacy .json / .xml file, read as
       |                                              an import (then --out defaults to ".")
       |
       |Options:
       |  --platform [${platforms.names.mkString("|")}]  Generator backend (default: st)
       |  --out <dir>                                                    Output root (default: the project's exports/<platform>/)
       |  --force                                                        Overwrite generated files edited since SIGMA wrote them
       |  --cm-layout [per-instance|batched]                             one record and FB call per control module (default),
       |                                                                 or, on $batched, one array per type scanned in a FOR loop;
       |                                                                 batched keeps each module's index in cm_layout.txt
       |  -h, --help                                                     Show this help message
       |
       |Platforms:
       |$list
       |
       |Examples:
       |  sigma generate ColdStore/                          (→ ColdStore/exports/st/)
       |  sigma generate ColdStore/ --platform markdown      (→ ColdStore/exports/markdown/)
       |  sigma generate ColdStore/ --out /tmp/st-output
       |  sigma generate legacy-project.json --platform scala --out ./out
       |""".stripMargin
