package it.grypho.scala.sigma.guards

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** METHODOLOGY §12.6 as a failing check: Scaladoc builds warning-free (SIGMA D_0042).
  *
  * Scaladoc 3 skips `-Werror` ("Skipping unused scalacOptions: -Werror"), so its
  * content warnings never fail the build — and with nothing failing they grew
  * from zero to about seventy unnoticed, most of them `[[Name]]` links to a type
  * the documented module could not resolve. sbt persists each module's `doc` log
  * under `target/streams/compile/doc/_global/streams/out`; this reads those, so
  * the task that calls it must run every module's `doc` first.
  */
object DocWarnings:

  /** One warning: where, and Scaladoc's first line about it. */
  final case class Warning(site: String, message: String):
    override def toString: String = if message.isEmpty then site else s"$site — $message"

  private val Header  = """-- Warning: (\S+?:\d+):\d+""".r.unanchored
  private val Message = """^\[warn\]\s+\|\s*(\S.*)$""".r

  /** The warnings in one `doc` log, in order, each paired with the first message
    * line after its header. Deduplicated: a cross-built module logs each twice. */
  def warnings(log: String): Vector[Warning] =
    val lines = log.linesIterator.toVector
    lines.indices.collect { case i if Header.findFirstMatchIn(lines(i)).isDefined =>
      val site = Header.findFirstMatchIn(lines(i)).map(_.group(1)).getOrElse("")
      val msg  = lines.slice(i + 1, i + 7).collectFirst { case Message(m) if m.head.isUpper => m.trim }
      Warning(site.replace('\\', '/'), msg.getOrElse(""))
    }.toVector.distinct

  /** Every module's persisted `doc` log under `root`: the root project, each
    * top-level module, and a cross-built module's `.jvm` / `.js` halves. */
  def logs(root: Path): Vector[Path] =
    val rel = Path.of("target", "streams", "compile", "doc", "_global", "streams", "out")
    def dirs(p: Path): Vector[Path] =
      if !Files.isDirectory(p) then Vector.empty
      else Using.resource(Files.list(p))(_.iterator.asScala.filter(Files.isDirectory(_)).toVector)
    // SIGMA-community: the export rehearsal's scratch folder (SIGMA F_0166), whose modules are its own build's.
    val modules = dirs(root).filterNot(d =>
      Set("target", "node_modules", ".git", ".idea", "SIGMA-community")(d.getFileName.toString))
    (root +: (modules ++ modules.flatMap(dirs))).map(_.resolve(rel)).filter(Files.isRegularFile(_)).sorted

  /** `Right` with the success line, or `Left` with the report. No log at all is
    * a failure, not a pass: a guard that found nothing to read must not say the
    * build is clean. */
  def check(root: Path): Either[String, String] =
    val found = logs(root)
    if found.isEmpty then Left("checkDocWarnings: no doc logs under */target/streams — run `sbt doc` first")
    else
      val all = found.flatMap(p => warnings(Files.readString(p))).distinct
      if all.nonEmpty then
        Left(s"checkDocWarnings: ${all.size} Scaladoc warning(s) (METHODOLOGY §12.6):\n  " + all.mkString("\n  "))
      else Right(s"checkDocWarnings: Scaladoc is warning-free across ${found.size} module log(s)")
