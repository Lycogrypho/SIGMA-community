package it.grypho.scala.sigma.cli

import it.grypho.scala.sigma.persistence.ProjectFolder

import java.nio.file.{Files, Path}

/** `sigma new <name> [--at <dir>]` — create a project folder (M34.9).
  *
  * A project is a folder, so creating one is a first-class command rather than a
  * side effect of saving. The folder is named after the project and the model
  * inside is named after the folder: one identity, one place.
  */
object NewProject:

  /** Returns the process exit code. The error paths used to call `sys.exit(1)`
    * from inside the command, which also ended any test JVM that drove them;
    * the code now goes back through `Main.run` (SIGMA F_0037). */
  def run(args: Array[String]): Int =
    if args.contains("--help") || args.contains("-h") then
      println(helpText)
      return 0
    if args.isEmpty then
      println("[new] ERROR: a project name is required")
      println(helpText)
      return 1

    val name = args.head
    if name.startsWith("-") then
      println("[new] ERROR: the project name must come first")
      println(helpText)
      return 1

    // Rejected here rather than left to the filesystem, which reports these as
    // opaque I/O errors on some platforms and silently accepts them on others.
    val illegal = """[\\/:*?"<>|]""".r
    if illegal.findFirstIn(name).isDefined then
      println(s"[new] ERROR: '$name' cannot be a folder name — avoid \\ / : * ? \" < > |")
      return 1

    val at  = optValue(args, "--at").map(Path.of(_)).getOrElse(Path.of("."))
    val dir = at.resolve(name).toAbsolutePath.normalize

    if Files.exists(dir) && ProjectFolder.candidates(dir).nonEmpty then
      println(s"[new] ERROR: $dir already contains project files:")
      ProjectFolder.candidates(dir).foreach(c => println(s"[new]   ${c.getFileName}"))
      println("[new] refusing to overwrite — choose another name or destination")
      return 1

    ProjectFolder.createEmptyIn(dir) match
      case Left(err) =>
        println(s"[new] ERROR: ${err.message}")
        1
      case Right(_) =>
        println(s"[new] created project '$name'")
        println(s"[new]   ${ProjectFolder.projectFile(dir)}")
        println(s"[new]   ${ProjectFolder.sigmaDir(dir).getFileName}/   view state")
        println(s"[new]   ${ProjectFolder.assetsDir(dir).getFileName}/   P&ID and other binaries")
        println(s"[new]   ${ProjectFolder.exportsDir(dir).getFileName}/  generated code")
        println(s"[new] open it with: sigma ui ${dir}")
        0

  private def optValue(args: Array[String], flag: String): Option[String] =
    val i = args.indexOf(flag)
    if i >= 0 && i + 1 < args.length then Some(args(i + 1)) else None

  val helpText: String =
    """|Usage: sigma new <name> [--at <dir>]
       |
       |Creates a SIGMA project folder. A project is a folder: the folder is named
       |after the project, and the model file inside is named after the folder.
       |
       |  <name>          project name, and the folder's name
       |  --at <dir>      where to create it (default: current directory)
       |
       |Layout:
       |  <name>/
       |    <name>.json     the model — the only save target
       |    .sigma/         view state (fold, overlays)
       |    assets/         P&ID image and other binaries
       |    exports/        generated code, and XML exports
       |
       |Example:
       |  sigma new ColdStore --at ~/projects
       |""".stripMargin
