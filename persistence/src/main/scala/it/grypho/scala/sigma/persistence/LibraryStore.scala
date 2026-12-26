package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.persistence.LibraryEntry.given
import upickle.default.*

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** File-based global library of reusable class entries.
  *
  * Entries are stored as JSON files under `~/.sigma/library/<kind>/<name>.json`
  * (override the root with the `SIGMA_LIBRARY_PATH` env var).  Every file is
  * self-contained and human-readable.  Directories are created on first write.
  *
  * A file name keeps letters, digits, `_` and `-`, so `Tank A`, `Tank.A` and `Tank_A` share one
  * file, and on Windows so do `Tank` and `tank`. The file holds the name it was saved under, and
  * it is the one name that reaches it: another is refused on save and missing on read and delete
  * (SIGMA F_0124). Saving one silently replaced the other.
  */
object LibraryStore:

  private def libraryRoot: Path =
    Option(System.getenv("SIGMA_LIBRARY_PATH"))
      .map(Paths.get(_))
      .getOrElse(Paths.get(System.getProperty("user.home"), ".sigma", "library"))

  private def kindDir(kind: LibraryKind): Path = libraryRoot.resolve(kind.slug)

  private def entryPath(kind: LibraryKind, name: String): Path =
    kindDir(kind).resolve(s"${safeName(name)}.json")

  private def safeName(name: String): String =
    name.replaceAll("[^a-zA-Z0-9_\\-]", "_")

  private def ensureDir(kind: LibraryKind): Path =
    val d = kindDir(kind)
    Files.createDirectories(d)
    d

  /** The name the entry file `p` was saved under; the file's own name for one that lacks it. */
  private def storedName(p: Path): Option[String] =
    Try(ujson.read(Files.readString(p, StandardCharsets.UTF_8)).obj
      .get("name").map(_.str).getOrElse(p.getFileName.toString.dropRight(5))).toOption

  /** The file of entry `name`, when it exists and holds `name`, not another name stored there. */
  private def stored(kind: LibraryKind, name: String): Option[Path] =
    Some(entryPath(kind, name)).filter(p => Files.exists(p) && storedName(p).contains(name))

  private def writeJson(kind: LibraryKind, name: String, json: String): Either[String, Unit] =
    val p = entryPath(kind, name)
    Option.when(Files.exists(p))(storedName(p)).flatten.filter(_ != name) match
      case Some(other) =>
        Left(s"library entry '$name' would replace '$other': both are stored as ${p.getFileName}; choose another name")
      case None =>
        ensureDir(kind)
        AtomicFile.writeString(p, json)
        Right(())

  // ── listing ───────────────────────────────────────────────────────────────

  /** List metadata for all library entries, sorted by kind then name. */
  def list(): Vector[LibraryEntryMeta] =
    LibraryKind.values.toVector.flatMap { kind =>
      val dir = kindDir(kind)
      if !Files.isDirectory(dir) then Vector.empty
      else
        val ds = Files.newDirectoryStream(dir, "*.json")
        try
          ds.asScala.toVector.flatMap { p =>
            Try {
              val obj = ujson.read(Files.readString(p, StandardCharsets.UTF_8)).obj
              LibraryEntryMeta(
                kind        = kind,
                name        = obj.get("name").map(_.str).getOrElse(p.getFileName.toString.dropRight(5)),
                description = obj.get("description").map(_.str).getOrElse(""),
                version     = obj.get("version").map(_.str).getOrElse("1.0"),
                updatedAt   = obj.get("updatedAt").map(_.num.toLong).getOrElse(0L)
              )
            }.toOption
          }.sortBy(_.name)
        finally ds.close()
    }

  // ── reads ─────────────────────────────────────────────────────────────────

  private def readEntry[A: Reader](kind: LibraryKind, name: String): Option[A] =
    stored(kind, name).flatMap(p => Try(read[A](Files.readString(p, StandardCharsets.UTF_8))).toOption)

  def getUnit(name: String): Option[UnitLibraryEntry] = readEntry[UnitLibraryEntry](LibraryKind.Unit, name)

  def getEm(name: String): Option[EmLibraryEntry] = readEntry[EmLibraryEntry](LibraryKind.Em, name)

  def getCm(name: String): Option[CmLibraryEntry] = readEntry[CmLibraryEntry](LibraryKind.Cm, name)

  def getCell(name: String): Option[CellLibraryEntry] = readEntry[CellLibraryEntry](LibraryKind.Cell, name)

  // ── writes ────────────────────────────────────────────────────────────────

  // Each save refuses a name whose file holds another entry's name (SIGMA F_0124).

  def saveUnit(entry: UnitLibraryEntry): Either[String, Unit] =
    writeJson(LibraryKind.Unit, entry.meta.name, write(entry, indent = 2))

  def saveEm(entry: EmLibraryEntry): Either[String, Unit] =
    writeJson(LibraryKind.Em, entry.meta.name, write(entry, indent = 2))

  def saveCm(entry: CmLibraryEntry): Either[String, Unit] =
    writeJson(LibraryKind.Cm, entry.meta.name, write(entry, indent = 2))

  def saveCell(entry: CellLibraryEntry): Either[String, Unit] =
    writeJson(LibraryKind.Cell, entry.meta.name, write(entry, indent = 2))

  // ── delete ────────────────────────────────────────────────────────────────

  /** Delete the entry.  Returns `true` if deleted, `false` if not found, another name's file
    * included. */
  def delete(kind: LibraryKind, name: String): Boolean =
    stored(kind, name).fold(false) { p => Files.delete(p); true }
