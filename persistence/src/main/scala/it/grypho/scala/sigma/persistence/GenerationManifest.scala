package it.grypho.scala.sigma.persistence

import upickle.default.{ReadWriter, macroRW, read as upickleRead, write as upickleWrite}

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.security.MessageDigest

/** One file SIGMA emitted, and what it looked like when emitted (M39.1).
  *
  * @param path absolute, normalised path — `--out` may point anywhere, so a
  *             project-relative key would not identify the file
  * @param hash SHA-256 of the content as written, hex-encoded
  */
final case class GeneratedArtifact(path: String, hash: String) derives ReadWriter

/** What the last `generate` produced, so the next one can tell an untouched
  * file from a commissioned one (M39.1).
  *
  * **Hashes, not copies.** The only question asked of this file is "has this
  * changed since we wrote it?", which a hash answers exactly. Keeping the
  * content would double the size of every project folder and would itself rot —
  * a stale copy nobody reads is worse than no copy.
  */
final case class GenerationManifest(entries: Vector[GeneratedArtifact] = Vector.empty) derives ReadWriter:

  /** The recorded hash for `file`, if SIGMA has ever written it. */
  def hashOf(file: Path): Option[String] =
    val key = GenerationStore.key(file)
    entries.find(_.path == key).map(_.hash)

  /** Replace the entries for `written`, leaving records of other files intact —
    * generating for one platform must not forget what another platform emitted. */
  def updated(written: Vector[GeneratedArtifact]): GenerationManifest =
    val replaced = written.map(_.path).toSet
    GenerationManifest((entries.filterNot(e => replaced(e.path)) ++ written).sortBy(_.path))

/** Reads and writes `.sigma/generated.json` (M39.1).
  *
  * Sits beside [[LayoutStore]] and follows its shape deliberately: a small
  * object owning one sidecar file, never throwing on a missing or corrupt one.
  * A manifest that cannot be read must degrade to "nothing is known" rather than
  * failing the build — the guard it feeds is a safety net, and a safety net that
  * can itself break the thing it protects is not one.
  */
object GenerationStore:

  private val FileName = "generated.json"

  /** Where the manifest lives: `.sigma/generated.json`. */
  def preferredPath(folderPath: Path): Path =
    folderPath.resolve(".sigma").resolve(FileName)

  /** The manifest key for a file: absolute and normalised, so the same file
    * reached by two different relative paths is one entry. */
  def key(file: Path): String = file.toAbsolutePath.normalize.toString

  /** SHA-256 of `content`, hex-encoded — the same encoding on every platform,
    * which matters because a project folder travels between machines. */
  def hash(content: String): String =
    MessageDigest.getInstance("SHA-256")
      .digest(content.getBytes(StandardCharsets.UTF_8))
      .map(b => f"${b & 0xff}%02x")
      .mkString

  /** Read the manifest, or an empty one. Never throws: an absent manifest is the
    * normal state of a project generated before M39, and a corrupt one must not
    * be worse than an absent one. */
  def read(folderPath: Path): GenerationManifest =
    val p = preferredPath(folderPath)
    if !Files.exists(p) then GenerationManifest()
    else
      try upickleRead[GenerationManifest](Files.readString(p, StandardCharsets.UTF_8))
      catch case _: Exception => GenerationManifest()

  def write(folderPath: Path, manifest: GenerationManifest): Unit =
    val target = preferredPath(folderPath)
    Files.createDirectories(target.getParent)
    AtomicFile.writeString(target, upickleWrite(manifest, indent = 2))
