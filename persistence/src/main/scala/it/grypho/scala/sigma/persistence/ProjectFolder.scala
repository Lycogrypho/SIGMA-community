package it.grypho.scala.sigma.persistence

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** Why opening a project folder failed.
  *
  * A typed failure rather than a `String` because [[ProjectFolder.open]] is used
  * by both the HMI and the CLI, and the *policy* for a missing model — ask the
  * user, offer the files that are actually there — cannot live in persistence.
  * [[it.grypho.scala.sigma.persistence.OpenError.NoProjectFile NoProjectFile]] carries the candidates so each front end can offer them:
  * the HMI as a dialog, the CLI as flags. A message string could not.
  */
enum OpenError:
  case NotADirectory(dir: Path)
  /** No `<folderName>.json`. `candidates` are the readable project files that
    * *are* in the folder, in the order they should be offered. */
  case NoProjectFile(dir: Path, expected: Path, candidates: Vector[Path])
  // `detail`, not `message`: the enum has a `message` method and a case
  // parameter of that name would silently override it.
  case Unreadable(file: Path, detail: String)

  def message: String = this match
    case NotADirectory(d)          => s"Not a directory: $d"
    case NoProjectFile(d, exp, cs) =>
      val found = if cs.isEmpty then "none found" else cs.map(_.getFileName).mkString(", ")
      s"No ${exp.getFileName} in $d (other project files: $found)"
    case Unreadable(f, m)          => s"Cannot read $f: $m"

/** Conventions for a SIGMA project folder (M34).
  *
  * A project **is** a folder. There is no second shape:
  * {{{
  *   ColdStore/                 ← the folder name is the project name
  *     ColdStore.json           ← the model, and the only save target
  *     .sigma/
  *       layout.json            ← overlays, fold state, view state (SIGMA §5.24)
  *     assets/
  *       pid.png                ← P&ID background and other binaries
  *     exports/
  *       st/ tia/ rockwell/     ← generated code, per platform
  *       ColdStore.xml          ← XML is produced here, never saved to
  * }}}
  *
  * **The folder name is the project name.** `SigmaProject` carries no name field
  * and the HMI has no project-name concept, so there is exactly one source of
  * truth and nothing to keep in sync — which is why the model file is named after
  * the folder rather than the other way round, and why a `name` field must not be
  * added to `SigmaProject` later.
  *
  * Legacy single-file `.json` / `.xml` projects still *load*, as an import: see
  * `ProjectApi`'s imported state. They are never written back to.
  */
object ProjectFolder:

  private val PidExtensions    = List("png", "jpg", "jpeg", "svg", "gif")
  private val ProjectFileExts  = List(".json", ".xml")

  /** Pre-M34 fixed name, still read so existing folders keep opening. */
  private[persistence] val LegacyProjectFileName = "project.json"

  /** Characters Windows forbids in a file name. Checked here rather than left to
    * the filesystem so the message names the problem instead of surfacing an
    * `InvalidPathException` from three layers down. */
  private val IllegalNameChars = Vector("/", "\\", ":", "*", "?", "\"", "<", ">", "|")

  /** Why a trimmed `name` cannot name a new project's folder, if it cannot. Beside the characters
    * Windows forbids: `.` and `..` name a folder that already exists, and Windows drops a trailing
    * dot, so `Tank.` would be created as `Tank` (SIGMA F_0122). With these refused the name is one path
    * element, so the folder is always a child of the destination. One rule for the web interface and
    * `sigma new`, which accepted the last three (F_0032). */
  private[sigma] def nameProblem(name: String): Option[String] =
    if name.isEmpty then Some("project name is required")
    else if IllegalNameChars.exists(name.contains) then
      Some(s"'$name' cannot be a folder name (avoid ${IllegalNameChars.mkString(" ")})")
    else if name == "." || name == ".." then
      Some(s"'$name' cannot be a folder name: it names a folder that already exists")
    else if name.endsWith(".") then
      Some(s"'$name' cannot be a folder name: Windows drops a trailing dot")
    else None

  /** The project's name — i.e. its folder's name. */
  def projectName(dir: Path): String = dir.toAbsolutePath.normalize.getFileName.toString

  /** Path of the model file inside `dir`: `<folderName>.json`. */
  def projectFile(dir: Path): Path = dir.resolve(s"${projectName(dir)}.json")

  /** Hidden folder for view state — dotted so it reads as "not hand-authored". */
  def sigmaDir(dir: Path): Path   = dir.resolve(".sigma")
  def assetsDir(dir: Path): Path  = dir.resolve("assets")
  def exportsDir(dir: Path): Path = dir.resolve("exports")

  /** Export directory for one generator platform. */
  def exportsDir(dir: Path, platform: String): Path = exportsDir(dir).resolve(platform)

  /** Path of the layout sidecar. Pre-M34 folders keep it at the root; see
    * [[LayoutStore]], which reads either location and writes only the new one. */
  def layoutFile(dir: Path): Path = LayoutStore.preferredPath(dir)

  /** First P&ID image found, preferring `assets/` and falling back to the
    * pre-M34 root location so existing folders keep working. */
  def pidImageFile(dir: Path): Option[Path] = pidImageFiles(dir).headOption

  /** Every P&ID image present, in [[pidImageFile]]'s order of preference: what an upload
    * removes once its own image is in place (SIGMA F_0182). */
  def pidImageFiles(dir: Path): List[Path] =
    val places = PidExtensions.map(ext => assetsDir(dir).resolve(s"pid.$ext")) ++
                 PidExtensions.map(ext => dir.resolve(s"pid.$ext"))
    places.filter(Files.exists(_))

  /** Where a newly uploaded P&ID image goes. */
  def pidTargetFile(dir: Path, ext: String): Path = assetsDir(dir).resolve(s"pid.$ext")

  /** MIME type for a P&ID image path (by extension). */
  def pidMimeType(p: Path): String =
    p.getFileName.toString.toLowerCase match
      case n if n.endsWith(".svg")          => "image/svg+xml"
      case n if n.endsWith(".jpg") || n.endsWith(".jpeg") => "image/jpeg"
      case n if n.endsWith(".gif")          => "image/gif"
      case _                                => "image/png"

  /** The model file to read: `<folderName>.json`, or the pre-M34 `project.json`.
    *
    * The legacy name is accepted silently because a folder written by an earlier
    * SIGMA is not an ambiguous case — it is a known one. */
  private def existingProjectFile(dir: Path): Option[Path] =
    val named  = projectFile(dir)
    val legacy = dir.resolve(LegacyProjectFileName)
    if Files.exists(named) then Some(named)
    else if Files.exists(legacy) then Some(legacy)
    else None

  /** Project files at the folder root that could be adopted, `.json` before
    * `.xml` and alphabetical within each — a stable order, since it becomes the
    * order the user is offered. */
  def candidates(dir: Path): Vector[Path] =
    if !Files.isDirectory(dir) then Vector.empty
    else
      Using(Files.list(dir)) { s =>
        s.iterator.asScala
          .filter(Files.isRegularFile(_))
          .filter(p => ProjectFileExts.exists(p.getFileName.toString.toLowerCase.endsWith))
          .toVector
      }.getOrElse(Vector.empty)
        .sortBy(p => (if p.getFileName.toString.toLowerCase.endsWith(".json") then 0 else 1,
                      p.getFileName.toString))

  private def Using[A <: AutoCloseable, B](a: A)(f: A => B): Try[B] =
    Try { try f(a) finally a.close() }

  /** Open a project folder.
    *
    * A missing `layout.json` is not an error — [[LayoutSidecar.empty]] stands in.
    * A missing *model* is [[OpenError.NoProjectFile]], carrying the candidates so
    * the caller can offer them rather than guess between them.
    */
  def open(dir: Path): Either[OpenError, (SigmaProject, LayoutSidecar)] =
    if !Files.isDirectory(dir) then Left(OpenError.NotADirectory(dir))
    else
      existingProjectFile(dir) match
        case None =>
          Left(OpenError.NoProjectFile(dir, projectFile(dir), candidates(dir)))
        case Some(pf) =>
          readProject(pf).map(p => (p, LayoutStore.read(dir)))

  /** Decode a project file by extension — `.xml` is an *import* format (M34.7) —
    * **migrating it to the current format version first** (SIGMA §1.26).
    *
    * Until this, [[Migration]] was called from nothing but its own tests: every
    * format bump since M35 declared a migration step that never ran, and a document
    * at an older version was decoded as-is. That mostly worked, because the codecs
    * are deliberately tolerant of superseded shapes, which is exactly what let it go
    * unnoticed — the project simply came back still claiming the old version, and any
    * step needing a real rewrite (V6→V7's `slotsByState`) depended on that tolerance
    * rather than on the migration written for it.
    *
    * The migration is **in memory**. The file on disk is untouched until the project
    * is saved, so opening a folder to look at it never rewrites it; the next save
    * writes the current shape. */
  private def readProject(file: Path): Either[OpenError, SigmaProject] =
    try
      val text = Files.readString(file, StandardCharsets.UTF_8)
      SigmaProject.readAnyVersion(text, xml = file.getFileName.toString.toLowerCase.endsWith(".xml"))
        .left.map(OpenError.Unreadable(file, _))
    catch case e: Exception => Left(OpenError.Unreadable(file, e.getMessage))

  /** Adopt `chosen` as this folder's model (M34.1b).
    *
    * **Parses before writing, always.** Copying first and validating after would
    * leave a broken `<folderName>.json` behind on failure, turning a recoverable
    * mistake into a corrupted folder — this is the one place in M34 where data
    * can be lost.
    *
    * The original is left untouched: a `.json` is *copied*, an `.xml` is
    * *converted* (decoded, then written as JSON, since JSON is the only save
    * target). Callers should say which of the two is happening.
    */
  def adoptInto(dir: Path, chosen: Path): Either[OpenError, (SigmaProject, LayoutSidecar)] =
    if !Files.isDirectory(dir) then Left(OpenError.NotADirectory(dir))
    else
      readProject(chosen).flatMap { project =>
        val target = projectFile(dir)
        Try {
          Files.createDirectories(dir)
          val isXml = chosen.getFileName.toString.toLowerCase.endsWith(".xml")
          if isXml || chosen.toAbsolutePath.normalize != target.toAbsolutePath.normalize then
            if isXml then AtomicFile.writeString(target, SigmaProject.encode(project, indent = 2))
            else AtomicFile.copy(chosen, target)
          scaffold(dir)
          (project, LayoutStore.read(dir))
        }.toEither.left.map(e => OpenError.Unreadable(target, e.getMessage))
      }

  /** Create an empty project in an **existing** folder, keeping its name (M34.1b). */
  def createEmptyIn(dir: Path): Either[OpenError, (SigmaProject, LayoutSidecar)] =
    if Files.exists(dir) && !Files.isDirectory(dir) then Left(OpenError.NotADirectory(dir))
    else
      Try {
        Files.createDirectories(dir)
        val project = skeletonProject(projectName(dir))
        AtomicFile.writeString(projectFile(dir), SigmaProject.encode(project, indent = 2))
        scaffold(dir)
        // An empty sidecar is written rather than left absent, so a new folder is
        // complete on disk and not merely complete-by-default when read back.
        LayoutStore.write(dir, LayoutSidecar.empty)
        (project, LayoutSidecar.empty)
      }.toEither.left.map(e => OpenError.Unreadable(projectFile(dir), e.getMessage))

  /** Save `project` and `layout` into `dir`. The directory must already exist.
    *
    * Each file is replaced whole or not at all ([[AtomicFile]], SIGMA F_0148): a save
    * that fails, from a full disk to a power loss, leaves the previous model. */
  def save(dir: Path, project: SigmaProject, layout: LayoutSidecar): Either[String, Unit] =
    Try {
      AtomicFile.writeString(projectFile(dir), SigmaProject.encode(project, indent = 2))
      scaffold(dir)
      LayoutStore.write(dir, layout)
      // Retire the pre-M34 locations, but only now that the new files are safely
      // written: a failed save must never destroy the only copy.
      LayoutStore.removeLegacy(dir)
      val legacy = dir.resolve(LegacyProjectFileName)
      if Files.exists(legacy) && legacy.toAbsolutePath.normalize != projectFile(dir).toAbsolutePath.normalize then
        Files.deleteIfExists(legacy)
    }.toEither.left.map(_.getMessage)

  /** Create a new project folder at `dir`, named after it. */
  def createNew(dir: Path): Either[String, SigmaProject] =
    createEmptyIn(dir).map(_._1).left.map(_.message)

  /** The subfolders every project folder has. Idempotent, and called on every
    * write so a folder that predates M34 grows them on first save. */
  private def scaffold(dir: Path): Unit =
    Files.createDirectories(sigmaDir(dir))
    Files.createDirectories(assetsDir(dir))
    Files.createDirectories(exportsDir(dir))

  private def skeletonProject(name: String): SigmaProject =
    import it.grypho.scala.sigma.core.behavior.*
    val unit = ProcessUnit(
      id               = "U-01",
      role             = "Unit",
      conditions       = ConditionCatalog(Map.empty),
      equipmentModules = Vector.empty,
      phases           = Phases(PhaseModelKind.StateMachine, Vector.empty)
    )
    SigmaProject(cells = Vector(ProcessCell("cell_01", name, Vector(unit))))
