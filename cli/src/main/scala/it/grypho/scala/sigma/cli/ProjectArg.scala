package it.grypho.scala.sigma.cli

import it.grypho.scala.sigma.persistence.{OpenError, ProjectFolder, SigmaProject}

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.util.{Failure, Success, Try}

/** A project the CLI has opened, and where it came from (M34.9).
  *
  * `folder` is `Some` only for a real project folder — a legacy single file is
  * an *import*, so commands that write beside the model (`generate`'s default
  * output, the layout sidecar) have nowhere to put it and must say so rather
  * than inventing a location next to the file.
  */
final case class OpenedProject(project: SigmaProject, source: Path, folder: Option[Path]):
  /** Where derived artifacts belong: `exports/<platform>/` inside the folder.
    * `None` for an import, which has no folder to export into. */
  def exportsFor(platform: String): Option[Path] = folder.map(ProjectFolder.exportsDir(_, platform))

/** Resolves a CLI path argument to a project — folder or legacy file (M34.9).
  *
  * Every command that takes a project takes the same two shapes, and each used
  * to carry its own extension branch. One implementation here means the
  * missing-model rule is stated once: a terminal cannot show the HMI's dialog,
  * but it can offer the same three choices as `--create`, `--from <file>`, and
  * doing neither — which lists the candidates and stops rather than guessing.
  */
object ProjectArg:

  /** Open `path`, or print why not and answer `None`.
    *
    * `None` rather than `sys.exit`: a command decides for itself whether a bad
    * argument ends the process, and the REPL and the tests must survive one.
    * The *diagnosis* still lives here — it is the part that must not drift
    * between commands. `tag` prefixes each line with the command's own name.
    */
  def open(path: Path, args: Array[String], tag: String): Option[OpenedProject] =
    if Files.isDirectory(path) then openFolder(path, args, tag)
    else openFile(path, tag)

  private def openFolder(dir: Path, args: Array[String], tag: String): Option[OpenedProject] =
    def opened(p: SigmaProject) =
      println(s"[$tag] loaded ${p.cells.size} cell(s) from project '${ProjectFolder.projectName(dir)}'")
      Some(OpenedProject(p, ProjectFolder.projectFile(dir), Some(dir)))

    ProjectFolder.open(dir) match
      case Right((proj, _)) => opened(proj)
      case Left(e: OpenError.NoProjectFile) =>
        val create = args.contains("--create")
        val from   = optValue(args, "--from").map(Path.of(_))
        (create, from) match
          case (true, _) =>
            ProjectFolder.createEmptyIn(dir) match
              case Right((proj, _)) =>
                println(s"[$tag] created an empty project in $dir")
                opened(proj)
              case Left(err) => fail(tag, err.message)
          case (_, Some(src)) =>
            ProjectFolder.adoptInto(dir, src) match
              case Right((proj, _)) =>
                // "copied" is wrong for an XML, which is decoded and re-written.
                val verb = if src.toString.toLowerCase.endsWith(".xml") then "converted" else "copied"
                println(s"[$tag] $verb $src to ${ProjectFolder.projectFile(dir).getFileName}")
                opened(proj)
              case Left(err) => fail(tag, err.message)
          case _ =>
            println(s"[$tag] ERROR: ${e.message}")
            println(s"[$tag] choose one:")
            println(s"[$tag]   --create            start an empty project in this folder")
            if e.candidates.nonEmpty then
              println(s"[$tag]   --from <file>       adopt an existing file; found here:")
              e.candidates.foreach(c => println(s"[$tag]                         ${c.getFileName}"))
            else
              println(s"[$tag]   --from <file>       adopt an existing project file")
            None
      case Left(err) => fail(tag, err.message)

  private def openFile(file: Path, tag: String): Option[OpenedProject] =
    if !Files.exists(file) then fail(tag, s"file not found: $file")
    else
      // F_0024: a file that is not UTF-8, or that this user may not read, is a bad argument too.
      Try(Files.readString(file, StandardCharsets.UTF_8)) match
        case Failure(e) => fail(tag, s"cannot read $file as UTF-8 text (${e.getClass.getSimpleName})")
        case Success(text) =>
          // Migrated as a folder's project is (SIGMA D_0040): decoding directly skipped every step
          // that rewrites content.
          SigmaProject.readAnyVersion(text, xml = file.toString.toLowerCase.endsWith(".xml")) match
            case Right(proj) =>
              println(s"[$tag] loaded ${proj.cells.size} cell(s) from $file (import — not a project folder)")
              Some(OpenedProject(proj, file, None))
            case Left(err) => fail(tag, err)

  private def fail(tag: String, message: String): None.type =
    println(s"[$tag] ERROR: $message")
    None

  /** Every flag of every command that takes a value. One list, so no command can take a
    * flag's value for its project argument (SIGMA D_0040). */
  val ValueFlags: Set[String] =
    Set("--port", "--host", "--opc-host", "--root", "--token", "--from", "--scenario", "--platform", "--out",
        "--cm-layout", "--at", "--cell", "--protocol", "--register")

  /** The project argument: the first argument that is neither a flag nor the value of one
    * of [[ValueFlags]]. Each command used to take the first argument not starting with `-`
    * (or, `generate`, the last), so `ui --port 9000` opened a project called "9000" and
    * `generate <folder> --from <file>` generated the file (SIGMA D_0040). */
  def positional(args: Array[String]): Option[String] =
    args.indices.find(i =>
      !args(i).startsWith("-") && !(i > 0 && ValueFlags(args(i - 1)))
    ).map(args(_))

  /** Value following `flag`, if present. */
  def optValue(args: Array[String], flag: String): Option[String] =
    val i = args.indexOf(flag)
    if i >= 0 && i + 1 < args.length then Some(args(i + 1)) else None

  /** The two flags every project-taking command accepts, for its help text. */
  val missingModelHelp: String =
    """|  --create          the folder has no <foldername>.json: create an empty one
       |  --from <file>     …or adopt this file as the project (copied; XML converted)""".stripMargin
