package it.grypho.scala.sigma.cli

import it.grypho.scala.sigma.core.behavior.{CM_CV, CM_M2S, CM_MFD, CM_V2S, ControlModule, PrimitiveCM}
import it.grypho.scala.sigma.generators.Platforms
import it.grypho.scala.sigma.hmi.project.ProjectMutations
import it.grypho.scala.sigma.persistence.{AtomicFile, SigmaProject, LayoutStore, ProjectFolder}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}
import scala.annotation.tailrec
import scala.util.control.NonFatal

/** A REPL session: the loaded project, its source path, the undo stack, and the project
  * folder when there is one.
  *
  * Each successful mutation pushes the *previous* project onto [[history]];
  * `undo` pops one entry to revert the last change; the last [[Repl.MaxUndo]] are kept (F_0033).
  * `folder` is where `generate` records
  * what it wrote, so a later run can refuse to overwrite a file edited since, and where it
  * writes by default (SIGMA F_0079): `None` for a project read from a single file, as the CLI's.
  */
case class ReplSession(
    project:  Option[SigmaProject]       = None,
    filePath: Option[String]             = None,
    history:  Vector[SigmaProject]       = Vector.empty,
    folder:   Option[Path]               = None
)

/** Interactive read–mutate–generate REPL.
  *
  * Launch with [[run]] (reads from stdin) or drive via [[processLine]] for
  * testing and scripted use.  Mutations are backed by
  * [[it.grypho.scala.sigma.hmi.project.ProjectMutations ProjectMutations]] and share identical semantics with the M10 Project
  * REST API; a failed mutation prints the error and leaves the session
  * unchanged.
  */
object Repl:

  /** The edits `undo` can revert (F_0033). A step shares with the next whatever the edit left alone, so
    * it costs about 0.6 KB, whatever the project's size. */
  private[cli] val MaxUndo = 1000

  // ── Entry point ──────────────────────────────────────────────────────────

  def run(): Unit =
    println(replBanner)
    loop(ReplSession())

  @tailrec
  private def loop(session: ReplSession): Unit =
    Option(scala.io.StdIn.readLine("sigma> ")) match
      case None => println()                      // Ctrl-D / EOF: readLine answers null
      case Some(raw) =>
        processLine(raw.trim, session) match
          case None    => ()
          case Some(s) => loop(s)

  // ── Command dispatch ─────────────────────────────────────────────────────

  /** Process one line of input. A command that throws, on a path the platform refuses or a file
    * it cannot write, prints why and leaves the session as it was: the edits not saved yet are
    * in it (F_0024).
    *
    * @return the updated session, or `None` to signal exit
    */
  def processLine(input: String, session: ReplSession): Option[ReplSession] =
    try dispatch(input, session)
    catch
      case NonFatal(e) =>
        println(s"[repl] ERROR: ${e.getClass.getSimpleName}: ${e.getMessage}")
        Some(session)

  private def dispatch(input: String, session: ReplSession): Option[ReplSession] =
    input.split("\\s+").toList.filter(_.nonEmpty) match

      case Nil => Some(session)

      case ("exit" | "quit") :: _ =>
        println("[repl] Goodbye.")
        None

      case "help" :: _ =>
        println(replHelpText)
        Some(session)

      case "load" :: path :: _ =>
        Some(cmdLoad(path, session))

      case List("load") =>
        println("[repl] Usage: load <project>")
        Some(session)

      case "reload" :: _ =>
        val next = session.filePath.fold {
          println("[repl] No file loaded — use: load <project>"); session
        }(path => cmdLoad(path, session))
        Some(next)

      case "show" :: "cells" :: _ => cmdShowCells(session); Some(session)
      case "show" :: "ems"   :: _ => cmdShowEms(session);   Some(session)
      case "show" :: "cms"   :: _ => cmdShowCms(session);   Some(session)
      case "show" :: _            => cmdShow(session);       Some(session)

      case "validate" :: _ =>
        cmdValidate(session); Some(session)

      case "generate" :: rest =>
        cmdGenerate(rest, session); Some(session)

      case "save" :: path :: _ =>
        Some(cmdSave(path, session))

      case List("save") =>
        val next = session.filePath.fold {
          println("[repl] No file path — use: save <folder>"); session
        }(path => cmdSave(path, session))
        Some(next)

      // M34.7 — XML left the save path; asking for it explicitly is what remains.
      case "export" :: "xml" :: path :: _ =>
        Some(cmdExportXml(path, session))

      case "export" :: _ =>
        println("[repl] Usage: export xml <file.xml>")
        Some(session)

      // ── Mutation commands (M10b) ──────────────────────────────────────────

      case "rename" :: "cell" :: oldName :: newName :: _ =>
        Some(applyMutation(session)(ProjectMutations.renameCell(_, oldName, newName)))

      case "rename" :: "unit" :: cell :: oldId :: newId :: _ =>
        Some(applyMutation(session)(ProjectMutations.renameUnit(_, cell, oldId, newId)))

      case "rename" :: "em" :: cell :: unit :: oldId :: newId :: _ =>
        Some(applyMutation(session)(ProjectMutations.renameEm(_, cell, unit, oldId, newId)))

      case "rename" :: _ =>
        println("[repl] Usage: rename cell <old> <new>")
        println("[repl]        rename unit <cell> <oldId> <newId>")
        println("[repl]        rename em <cell> <unit> <oldId> <newId>")
        Some(session)

      case "set" :: "description" :: "cell" :: cell :: rest if rest.nonEmpty =>
        Some(applyMutation(session)(ProjectMutations.setCellDescription(_, cell, rest.mkString(" "))))

      case "set" :: "description" :: "unit" :: cell :: unit :: rest if rest.nonEmpty =>
        Some(applyMutation(session)(ProjectMutations.setUnitDescription(_, cell, unit, rest.mkString(" "))))

      case "set" :: "description" :: "em" :: cell :: unit :: em :: rest if rest.nonEmpty =>
        Some(applyMutation(session)(ProjectMutations.setEmDescription(_, cell, unit, em, rest.mkString(" "))))

      case "set" :: "description" :: "cm" :: cell :: unit :: em :: tag :: rest if rest.nonEmpty =>
        Some(applyMutation(session)(ProjectMutations.setCmDescription(_, cell, unit, em, tag, rest.mkString(" "))))

      case "set" :: "description" :: _ =>
        println("[repl] Usage: set description cell <cell> <text>")
        println("[repl]        set description unit <cell> <unit> <text>")
        println("[repl]        set description em <cell> <unit> <em> <text>")
        println("[repl]        set description cm <cell> <unit> <em> <tag> <text>")
        Some(session)

      case "add" :: "cm" :: cell :: unit :: em :: cmType :: tag :: rest =>
        Some(applyMutation(session)(ProjectMutations.addCm(_, cell, unit, em, cmType, tag, rest.mkString(" "))))

      case "add" :: "cm" :: _ =>
        println("[repl] Usage: add cm <cell> <unit> <em> <type> <tag> [<description>]")
        Some(session)

      case "remove" :: "cm" :: cell :: unit :: em :: tag :: _ =>
        Some(applyMutation(session)(ProjectMutations.removeCm(_, cell, unit, em, tag)))

      // ── Structural mutations: Cell / Unit / EM / Phase (M13.5) ───────────────

      case "add" :: "cell" :: name :: rest if rest.nonEmpty =>
        Some(applyMutation(session)(ProjectMutations.addCell(_, name, rest.mkString(" "))))

      case "remove" :: "cell" :: name :: _ =>
        Some(applyMutation(session)(ProjectMutations.removeCell(_, name)))

      case "add" :: "unit" :: cell :: id :: rest if rest.nonEmpty =>
        Some(applyMutation(session)(ProjectMutations.addUnit(_, cell, id, rest.mkString(" "))))

      case "remove" :: "unit" :: cell :: id :: _ =>
        Some(applyMutation(session)(ProjectMutations.removeUnit(_, cell, id)))

      case "add" :: "em" :: cell :: unit :: id :: rest if rest.nonEmpty =>
        Some(applyMutation(session)(ProjectMutations.addEm(_, cell, unit, id, rest.mkString(" "))))

      case "remove" :: "em" :: cell :: unit :: id :: _ =>
        Some(applyMutation(session)(ProjectMutations.removeEm(_, cell, unit, id)))

      case "add" :: "phase" :: cell :: unit :: name :: _ =>
        Some(applyMutation(session)(ProjectMutations.addPhase(_, cell, unit, name)))

      case "remove" :: "phase" :: cell :: unit :: name :: _ =>
        Some(applyMutation(session)(ProjectMutations.removePhase(_, cell, unit, name)))

      // ── Parameter mutations: add / update / remove (M13.5) ──────────────────

      case "add" :: "param" :: cell :: unit :: em :: name :: paramUnit :: minStr :: maxStr :: _ =>
        (minStr.toDoubleOption, maxStr.toDoubleOption) match
          case (Some(mn), Some(mx)) =>
            Some(applyMutation(session)(ProjectMutations.addParameter(_, cell, unit, em, name, paramUnit, mn, mx)))
          case _ =>
            println("[repl] min and max must be numeric"); Some(session)

      // SIGMA F_0014 — the other two kinds, which take no unit or range.
      case "add" :: "param" :: cell :: unit :: em :: name :: (kind @ ("bool" | "text")) :: Nil =>
        val k = if kind == "bool" then "Bool" else "Str"
        Some(applyMutation(session)(ProjectMutations.addParameter(_, cell, unit, em, name, "", 0.0, 0.0, kind = k)))

      case "update" :: "param" :: cell :: unit :: em :: name :: paramUnit :: minStr :: maxStr :: _ =>
        (minStr.toDoubleOption, maxStr.toDoubleOption) match
          case (Some(mn), Some(mx)) =>
            Some(applyMutation(session)(ProjectMutations.updateParameter(_, cell, unit, em, name, paramUnit, mn, mx)))
          case _ =>
            println("[repl] min and max must be numeric"); Some(session)

      case "remove" :: "param" :: cell :: unit :: em :: name :: _ =>
        Some(applyMutation(session)(ProjectMutations.removeParameter(_, cell, unit, em, name)))

      // ── Usage fallbacks ──────────────────────────────────────────────────────

      case "add" :: sub :: _ =>
        println(s"[repl] Unknown add sub-command '$sub'. Options: cell, unit, em, phase, cm, param")
        Some(session)

      case "add" :: Nil =>
        println("[repl] Usage: add <cell|unit|em|phase|cm|param> …")
        Some(session)

      case "remove" :: sub :: _ =>
        println(s"[repl] Unknown remove sub-command '$sub'. Options: cell, unit, em, phase, cm, param")
        Some(session)

      case "remove" :: Nil =>
        println("[repl] Usage: remove <cell|unit|em|phase|cm|param> …")
        Some(session)

      case "update" :: sub :: _ =>
        println(s"[repl] Unknown update sub-command '$sub'. Options: param")
        Some(session)

      case "update" :: Nil =>
        println("[repl] Usage: update param <cell> <unit> <em> <name> <unit> <min> <max>")
        Some(session)

      case "undo" :: _ =>
        if session.history.isEmpty then
          println(s"[repl] Nothing to undo: the last $MaxUndo edits are kept, and there is none left.")
          Some(session)
        else
          println("[repl] Undone.")
          Some(session.copy(project = Some(session.history.last), history = session.history.dropRight(1)))

      case cmd :: _ =>
        println(s"[repl] Unknown command: '$cmd'. Type 'help' for available commands.")
        Some(session)

  // ── Command implementations ───────────────────────────────────────────────

  /** Opened through [[ProjectArg.open]], which prints its own diagnosis. Until SIGMA D_0040 this
    * read its argument as a file, so it could not open the folder `save` writes. */
  private def cmdLoad(path: String, session: ReplSession): ReplSession =
    ProjectArg.open(Paths.get(path), Array.empty, "repl") match
      case None    => session
      case Some(opened) =>
        val p      = opened.project
        val nCells = p.cells.size
        val nUnits = p.cells.flatMap(_.units).size
        val nEms   = p.cells.flatMap(_.units).flatMap(_.equipmentModules).size
        val nCms   = p.cells.flatMap(_.units).flatMap(_.equipmentModules).flatMap(_.controlModules).size
        println(s"[repl] Loaded: $nCells cell(s), $nUnits unit(s), $nEms EM(s), $nCms CM(s) — $path")
        ReplSession(project = Some(p), filePath = Some(path), folder = opened.folder)

  private def cmdShow(session: ReplSession): Unit =
    withProject(session) { p =>
      p.cells.foreach { cell =>
        println(s"  ${cell.name}  ${cell.role}")
        cell.units.foreach { unit =>
          println(s"    ${unit.id}  ${unit.role}")
          unit.equipmentModules.foreach { em =>
            println(s"      ${em.id}  ${em.role}")
            em.controlModules.foreach(cm => println(s"        ${cmLabel(cm)}"))
          }
        }
      }
    }

  private def cmdShowCells(session: ReplSession): Unit =
    withProject(session) { p =>
      p.cells.foreach(c => println(s"  ${c.name}  ${c.role}"))
    }

  private def cmdShowEms(session: ReplSession): Unit =
    withProject(session) { p =>
      p.cells.foreach { cell =>
        cell.units.foreach { unit =>
          unit.equipmentModules.foreach { em =>
            println(s"  ${cell.name} / ${unit.id} / ${em.id}  ${em.role}")
          }
        }
      }
    }

  private def cmdShowCms(session: ReplSession): Unit =
    withProject(session) { p =>
      p.cells.foreach { cell =>
        cell.units.foreach { unit =>
          unit.equipmentModules.foreach { em =>
            em.controlModules.foreach { cm =>
              println(s"  ${cell.name} / ${unit.id} / ${em.id} / ${cmLabel(cm)}")
            }
          }
        }
      }
    }

  /** Every check `sigma validate` runs, through its own body (SIGMA F_0079): this ran
    * `processCell` alone, so scenarios, the class catalog, the I/O map, modes and
    * controllers went unchecked. */
  private def cmdValidate(session: ReplSession): Unit =
    withProject(session)(p => Validate.report(p, "repl"))

  /** `generate <platform...> [--out <dir>] [--force] [--cm-layout <layout>]`, each platform
    * through `sigma generate`'s body (SIGMA F_0079): flattened, guarded and recorded. With no
    * `--out`, a folder's `exports/<platform>/`, else the working directory, as the CLI. */
  private def cmdGenerate(args: List[String], session: ReplSession): Unit =
    withProject(session) { p =>
      val valued    = Set("--out", "--cm-layout")
      def value(flag: String) = args.sliding(2).collectFirst { case `flag` :: v :: Nil => v }
      val platforms = args.zipWithIndex.collect {
        case (a, i) if !a.startsWith("-") && !(i > 0 && valued(args(i - 1))) => a
      }
      if platforms.isEmpty then
        println("[repl] Usage: generate <platform...> [--out <dir>] [--force] [--cm-layout <layout>]")
      else
        platforms.foreach { platform =>
          val outRoot = value("--out").map(Paths.get(_))
            .orElse(session.folder.map(ProjectFolder.exportsDir(_, platform)))
            .getOrElse(Paths.get("."))
          Generate.emit(p, session.folder, platform, outRoot, args.contains("--force"), value("--cm-layout"), "repl")
        }
    }

  /** `save <folder>` — or `save <file.json>` as a scripting escape hatch.
    *
    * M34.7: XML is no longer a save target, so a `.xml` path is refused with a
    * pointer to `export xml` rather than silently writing a format that can no
    * longer be saved back to. A path with no extension is taken as a project
    * folder, which is what a project is.
    */
  private def cmdSave(path: String, session: ReplSession): ReplSession =
    session.project match
      case None    => println("[repl] No project loaded — use: load <project>"); session
      case Some(p) if path.toLowerCase.endsWith(".xml") =>
        println("[repl] ERROR: XML is an export, not a save target (M34)")
        println(s"[repl]   save <folder>          write the project")
        println(s"[repl]   export xml $path   write an XML export")
        session
      case Some(p) =>
        try
          val target = Paths.get(path)
          if path.toLowerCase.endsWith(".json") then
            Option(target.toAbsolutePath.getParent).foreach(Files.createDirectories(_))
            AtomicFile.writeString(target, SigmaProject.encode(p, indent = 2))
            println(s"[repl] Saved to $path")
            session.copy(filePath = Some(path), folder = None)
          else
            // A project is a folder: create it, and let ProjectFolder name the
            // model after it rather than inventing a file name here.
            Files.createDirectories(target)
            ProjectFolder.save(target, p, LayoutStore.read(target)) match
              case Left(err) => println(s"[repl] ERROR saving: $err"); session
              case Right(_)  =>
                println(s"[repl] Saved to ${ProjectFolder.projectFile(target)}")
                session.copy(filePath = Some(path), folder = Some(target))
        catch
          case e: Exception =>
            println(s"[repl] ERROR saving: ${e.getMessage}"); session

  private def cmdExportXml(path: String, session: ReplSession): ReplSession =
    session.project match
      case None    => println("[repl] No project loaded — use: load <project>"); session
      case Some(p) =>
        try
          val target = Paths.get(path)
          Option(target.getParent).foreach(Files.createDirectories(_))
          Files.writeString(target, SigmaProject.encodeXml(p, indent = 2), StandardCharsets.UTF_8)
          println(s"[repl] Exported XML to $path")
        catch case e: Exception => println(s"[repl] ERROR exporting: ${e.getMessage}")
        session

  // ── Helpers ───────────────────────────────────────────────────────────────

  /** Apply `f` to the current project.  On success: update the project and
    * push the previous state onto the undo stack.  On failure: print the
    * error and return the session unchanged. */
  private def applyMutation(session: ReplSession)(f: SigmaProject => Either[String, SigmaProject]): ReplSession =
    session.project match
      case None =>
        println("[repl] No project loaded — use: load <project>")
        session
      case Some(p) =>
        f(p) match
          case Left(err)   => println(s"[repl] ERROR: $err"); session
          case Right(newP) => println("[repl] OK"); session.copy(project = Some(newP), history = (session.history :+ p).takeRight(MaxUndo))

  private def withProject(session: ReplSession)(f: SigmaProject => Unit): Unit =
    session.project match
      case None    => println("[repl] No project loaded — use: load <project>")
      case Some(p) => f(p)

  private def cmLabel(cm: ControlModule): String = cm match
    case p: PrimitiveCM => s"[${p.cmType}] ${p.tag.value}  ${p.description}"
    case v: CM_V2S      => s"[V2S] cmd:${v.openCmd.value}  fb:${v.closedFb.value}  ${v.description}"
    case v: CM_CV       => s"[CV]  cmd:${v.positionCmd.value}  fb:${v.positionFb.value}  ${v.description}"
    case v: CM_M2S      => s"[M2S] cmd:${v.runCmd.value}  fb:${v.runFb.value}  ${v.description}"
    case v: CM_MFD      => s"[MFD] cmd:${v.speedCmd.value}  fb:${v.speedFb.value}  ${v.description}"

  val replBanner: String =
    "Interactive session (read-generate). Type 'help' for available commands, Ctrl-D to quit."

  /** The REPL's help; the platforms are the installed ones (SIGMA F_0125). */
  def replHelpText: String =
    s"""|Commands:
       |  load <project>                             Load a project folder, or a JSON / XML file
       |  reload                                     Re-read the current project from disk
       |  export xml <file.xml>                      Write an XML export (not a save target)
       |  show                                       Pretty-print the full project hierarchy
       |  show cells                                 List cells
       |  show ems                                   List all equipment modules (cell/unit/EM)
       |  show cms                                   List all control modules (cell/unit/EM/CM)
       |  validate                                   Validate the loaded project
       |  generate <platform...> [--out <dir>]       Generate as `sigma generate` does; --out defaults to
       |           [--force] [--cm-layout <l>]          the folder's exports/<platform>/, else .
       |  save [<folder>]                            Save the project into its folder (JSON)
       |
       |  rename cell <old> <new>                    Rename a process cell
       |  rename unit <cell> <oldId> <newId>         Rename a process unit
       |  rename em <cell> <unit> <oldId> <newId>    Rename an equipment module
       |  set description cell <cell> <text>         Set the role/description of a cell
       |  set description unit <cell> <unit> <text>  Set the role/description of a unit
       |  set description em <cell> <unit> <em> <t>  Set the role/description of an EM
       |  set description cm <cell> <u> <em> <tag> <t>  Set the description of a CM
       |
       |  add cell <name> <role>                     Add a new process cell
       |  remove cell <name>                         Remove a process cell (fails if last)
       |  add unit <cell> <id> <role>                Add an empty unit to a cell
       |  remove unit <cell> <id>                    Remove a unit (fails if last in cell)
       |  add em <cell> <unit> <id> <role>           Add an empty equipment module to a unit
       |  remove em <cell> <unit> <id>               Remove an EM (fails if referenced in phases)
       |  add phase <cell> <unit> <name>             Add an empty phase to a unit
       |  remove phase <cell> <unit> <name>          Remove a phase by name
       |
       |  add cm <cell> <unit> <em> <type> <tag> [desc]  Add a primitive CM (AI/AO/DI/DO…)
       |  remove cm <cell> <unit> <em> <tag>         Remove a CM by tag
       |
       |  add param <cell> <unit> <em> <name> <unit> <min> <max>    Add a parameter to an EM
       |  add param <cell> <unit> <em> <name> bool|text             Add an on/off or a text parameter
       |  update param <cell> <unit> <em> <name> <unit> <min> <max> Update a parameter
       |  remove param <cell> <unit> <em> <name>     Remove a parameter (fails if referenced)
       |
       |  undo                                       Revert the last mutation; the last $MaxUndo are kept
       |
       |  help                                       Show this message
       |  exit / quit / Ctrl-D                       End the session
       |
       |Platforms: ${Platforms.installed.names.mkString("  ")}""".stripMargin
