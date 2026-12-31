package it.grypho.scala.sigma.cli

import it.grypho.scala.sigma.core.behavior.{Validate as CoreValidate}
import it.grypho.scala.sigma.generators.{PhaseDialect, Platforms, StReverseGenerator}
import it.grypho.scala.sigma.persistence.{AtomicFile, SigmaProject}
import java.io.File
import java.nio.file.{Files, Path}
import scala.io.Source

/** Implements the `sigma reverse` command.
  *
  * Reads one or more edited generated phase files — ST (`.st`), or those of any
  * installed platform with a phase dialect, since M39.5 — resolves each back to
  * device-status assignment changes using [[it.grypho.scala.sigma.generators.StReverseGenerator StReverseGenerator]], and writes the
  * updated [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]] back to disk (with a `.bak` backup of the original).
  * The format is chosen by extension, among the installed platforms' dialects, via
  * [[it.grypho.scala.sigma.generators.Platforms.dialectFor]] (SIGMA F_0125).
  *
  * Only [[it.grypho.scala.sigma.core.behavior.PhaseSlot.Flat]] outer-state
  * assignments are processed; Machine sub-status slots are ignored in every
  * format, and `StReverseGenerator.preview` reports that omission (M39.4).
  */
object Reverse:

  /** Returns the process exit code: 0 when the project was updated, when there
    * was nothing to change, on `--dry-run` and on `--help`; 1 on every error,
    * including an update that fails validation and is therefore not saved
    * (SIGMA F_0037 — all ten error paths used to exit 0). */
  def run(args: Array[String], platforms: Platforms = Platforms.installed): Int =
    if args.contains("--help") || args.contains("-h") then
      println(reverseHelpText)
      return 0

    val params = parseArgs(args)

    val projectArg = params.projectFile match
      case Some(p) => p
      case None =>
        println("[reverse] ERROR: project folder or file argument is required.")
        println()
        println(reverseHelpText)
        return 1

    if params.stFiles.isEmpty then
      println("[reverse] ERROR: at least one ST file (or directory) argument is required.")
      println()
      println(reverseHelpText)
      return 1

    // Folder or legacy file (M34.9). `source` is the model file inside a folder,
    // so the write-back below stays a plain file write either way.
    val opened = ProjectArg.open(Path.of(projectArg), args, "reverse") match
      case Some(o) => o
      case None    => return 1               // reason already printed
    val projectPath     = opened.source.toString
    val projectFile     = opened.source.toFile
    val originalProject = opened.project

    val cellNameOpt = params.cellName.orElse(
      if originalProject.cells.size == 1 then Some(originalProject.cells.head.name) else None
    )
    val cellName = cellNameOpt match
      case Some(c) => c
      case None =>
        val names = originalProject.cells.map(_.name).mkString(", ")
        println(s"[reverse] ERROR: project has ${originalProject.cells.size} cells — use --cell <name> to select one.")
        println(s"  Available: $names")
        return 1

    val stFilePaths = expandStFiles(params.stFiles, platforms)
    if stFilePaths.isEmpty then
      println(s"[reverse] ERROR: no generated phase files (${platforms.phaseExtensions}) found in the specified paths.")
      return 1

    // Read every file, then apply them together (SIGMA F_0130): each phase is judged against the
    // project as loaded, so one instance's unedited file cannot undo another's edit to their class.
    val files =
      stFilePaths.foldLeft[Either[String, Vector[(String, PhaseDialect)]]](Right(Vector.empty)) { (acc, stPath) =>
        acc.flatMap { read =>
          val stFile = File(stPath)
          if !stFile.exists() then Left(s"file not found: $stPath")
          else
            // M39.5 — the extension says which backend emitted it. Refusing an
            // unknown one beats guessing ST and failing with a parse error that
            // blames the file's contents rather than its type.
            platforms.dialectFor(stFile.getName)
              .left.map(err => s"$stPath: $err")
              .map(dialect => read :+ (readFile(stFile) -> dialect))
        }
      }
    val processResult = files.flatMap(StReverseGenerator.applyFiles(originalProject, cellName, _))

    val (updatedProject, allDeltas) = processResult match
      case Left(err) =>
        println(s"[reverse] ERROR: $err")
        return 1
      case Right(pair) => pair

    val totalChanges = allDeltas.map(_.changes.size).sum
    if totalChanges == 0 then
      println("[reverse] No changes detected.")
      return 0

    allDeltas.foreach { delta =>
      delta.changes.foreach { change =>
        val oldStr = change.oldState.getOrElse("(new)")
        val newStr = if change.newState.isEmpty then "(removed)" else change.newState
        println(s"[~] ${delta.phaseName}/${change.outerState}/${change.emId}: $oldStr → $newStr")
      }
    }
    println()
    println(s"[reverse] $totalChanges assignment(s) changed.")

    // Validate the updated project (flatten first so class-bound units are checked)
    val validationErrors = updatedProject.flattenAll match
      case Left(errs)  => errs
      case Right(flat) => flat.cells.flatMap(c => CoreValidate.processCell(c).left.getOrElse(Nil)).toList

    if validationErrors.nonEmpty then
      println("[reverse] ERROR: modified project fails validation:")
      validationErrors.foreach(e => println(s"  - ${Validate.formatError(e)}"))
      println("[reverse] project NOT saved — original unchanged.")
      return 1

    println("[reverse] Modified project passes validation ✓")

    if params.dryRun then
      println("[reverse] (dry-run mode — no files written)")
      return 0

    val outPath = params.outPath.getOrElse(projectPath)
    val outFile = File(outPath)

    if outPath == projectPath then
      AtomicFile.copy(projectFile.toPath, File(s"$projectPath.bak").toPath)
      println(s"[reverse] backed up original to $projectPath.bak")

    Option(outFile.toPath.getParent).foreach(Files.createDirectories(_))

    // M34.7 — the project format is JSON. Writing back to a folder's model, or
    // over a legacy .xml, produces JSON; only an explicit --out ending in .xml
    // still asks for the XML *export* format.
    val isXml = params.outPath.exists(_.endsWith(".xml"))
    val content = if isXml then SigmaProject.encodeXml(updatedProject)
                  else SigmaProject.encode(updatedProject, indent = 2)
    AtomicFile.writeString(outFile.toPath, content)
    println(s"[reverse] project saved to $outPath")
    0

  // ── Helpers ──────────────────────────────────────────────────────────────

  private def readFile(f: File): String =
    val src = Source.fromFile(f, "UTF-8")
    try src.mkString finally src.close()

  private[cli] def expandStFiles(paths: List[String], platforms: Platforms = Platforms.installed): List[String] =
    paths.flatMap { p =>
      val f = File(p)
      if f.isDirectory then
        Option(f.listFiles()).getOrElse(Array.empty[File]).toList
          // M39.5 — every installed backend's phase file, not just ST's; the dialect says which
          // names are its (SIGMA F_0125): Rockwell's one .l5x a controller by extension alone.
          .filter(f => platforms.isPhaseFile(f.getName))
          .sortBy(_.getName)
          .map(_.getPath)
      else List(p)
    }

  // ── Arg parsing ──────────────────────────────────────────────────────────

  private case class Params(
    projectFile: Option[String] = None,
    stFiles:     List[String]   = Nil,
    cellName:    Option[String] = None,
    outPath:     Option[String] = None,
    dryRun:      Boolean        = false
  )

  private def parseArgs(raw: Array[String]): Params =
    var p = Params()
    var i = 0
    while i < raw.length do
      raw(i) match
        case "--cell"    if i + 1 < raw.length => p = p.copy(cellName = Some(raw(i + 1))); i += 2
        case "--out"     if i + 1 < raw.length => p = p.copy(outPath  = Some(raw(i + 1))); i += 2
        case "--dry-run"                        => p = p.copy(dryRun   = true);              i += 1
        case "--help" | "-h"                    =>                                             i += 1
        case arg if !arg.startsWith("-") =>
          if p.projectFile.isEmpty then p = p.copy(projectFile = Some(arg))
          else p = p.copy(stFiles = p.stFiles :+ arg)
          i += 1
        case _ => i += 1
    p

  /** The help text; the phase-file extensions are the installed platforms' (SIGMA F_0165). */
  def reverseHelpText: String =
    val extensions = Platforms.installed.phaseExtensions
    s"""|Usage: sigma reverse <project-folder-or-file> <phase-file>... [options]
       |
       |Reads one or more edited generated phase files and propagates
       |device-status assignment changes back to the SIGMA project file.
       |The format is chosen by extension: $extensions.
       |
       |Arguments:
       |  <project-folder>     A SIGMA project folder — edits go to its model file
       |  <project-file>       …or a legacy .json / .xml file, read as an import
       |  <phase-file>...      One or more generated phase files ($extensions),
       |                       or a directory (all generated phase files in it)
       |
       |Options:
       |  --cell <name>        Target cell name (required when the project has > 1 cell)
       |  --out <path>         Output project file path
       |                       (default: overwrite input file, with .bak backup)
       |  --dry-run            Print delta and validate but do not write any files
       |  -h, --help           Show this help message
       |
       |Delta output format:
       |  [~] <phase>/<outerState>/<em>: <oldState> → <newState>
       |  An added line has (new) as its old state, a deleted one (removed) as its new state
       |
       |Notes:
       |  Only PhaseSlot.Flat (flat device-status) assignments are updated.
       |  PhaseSlot.Machine (inner sub-status) blocks are preserved unchanged.
       |  For class-bound units the change is written to the UnitClass (live
       |  inheritance — all instances get the update).  The modified project is
       |  always validated before writing; if validation fails the original is
       |  left untouched.
       |
       |Examples:
       |  sigma reverse project.json st/Plant/phase_fill.st
       |  sigma reverse project.json st/Plant/ --dry-run
       |  sigma reverse project.json phase_fill.st --out project_v2.json
       |  sigma reverse project.json phase_fill.st phase_drain.st --cell Reactor
       |""".stripMargin
