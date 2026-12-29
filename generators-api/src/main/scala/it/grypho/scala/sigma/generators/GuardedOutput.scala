package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.persistence.{AtomicFile, GeneratedArtifact, GenerationManifest, GenerationStore}

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, InvalidPathException, LinkOption, Path}

/** A file that has changed since SIGMA wrote it (M39.2).
  *
  * @param path  where it lives, for the message
  * @param wasAt the hash SIGMA recorded — kept so a diagnostic can tell "edited"
  *              from "written by something else entirely"
  */
final case class EditedArtifact(path: Path, wasAt: String)

/** Why a generate run wrote nothing: one line per file, for a CLI or an HTTP error body. */
sealed trait WriteRefused:
  def message: String

/** Files would leave the output folder (SIGMA F_0111): a generated path is built from a cell, controller
  * or ACA name, and a name such as `../../x` or `C:` would otherwise write wherever the process
  * can. Refused before anything is written, as an edit is. */
final case class OutsideOutput(outRoot: Path, paths: Vector[String]) extends WriteRefused:
  def message: String =
    s"${paths.size} generated file(s) would be written outside $outRoot:\n${paths.map(p => s"  $p").mkString("\n")}\n" +
      "Rename the cell, controller or ACA that names the folder."

/** Two generated files would land on one path with different contents (SIGMA F_0119): two names in
  * the project build the same path, and the later file would replace the earlier. Paths are
  * compared without case, as Windows and macOS file systems do. Refused before anything is
  * written, as an edit is. */
final case class DuplicatePaths(outRoot: Path, paths: Vector[String]) extends WriteRefused:
  def message: String =
    s"${paths.size} generated file(s) under $outRoot would share a path with another:\n" +
      s"${paths.map(p => s"  $p").mkString("\n")}\nRename the cell or controller that names the folder."

/** Why a generate run wrote nothing: files edited since SIGMA wrote them. */
final case class ClobberRefused(edited: Vector[EditedArtifact]) extends WriteRefused:
  /** One line per file, for a CLI or an HTTP error body. */
  def message: String =
    val names = edited.map(e => s"  ${e.path}").mkString("\n")
    s"${edited.size} generated file(s) have been edited since SIGMA wrote them:\n$names\n" +
      "Reverse-import them first, or pass --force to overwrite."

/** Writes generated files, refusing to destroy commissioning edits (M39.2).
  *
  * The milestone's stated requirement is that **"regenerate" must never silently
  * discard commissioning edits** (SIGMA §5.5, §5.10: during commissioning the plant,
  * not the model, is the final authority). Before this, both write paths — the
  * CLI's `generate` and the HMI's `/api/project/generate` — simply looped
  * `Files.writeString`, so an edited file was overwritten without a word.
  *
  * **Shared on purpose.** Two independent loops is the shape of SIGMA §1.14's four
  * hand-written command lookups: a guard added to one and forgotten in the other
  * would be precisely the silent failure this exists to prevent. Both callers go
  * through [[write]] and neither writes generated files itself.
  *
  * **All-or-nothing.** If any target has been edited, or cannot be written, the run writes *nothing*.
  * A half-regenerated directory — some files matching the model, some the plant,
  * and nothing recording which is which — is a worse state than either extreme.
  *
  * **A file the manifest does not know is overwritten**, not refused. Before
  * M39 nothing tracked emitted files, so every pre-existing project has an empty
  * manifest; refusing on unknown files would make the first generate after
  * upgrading fail for everyone, which would teach people to pass `--force` by
  * reflex and defeat the guard entirely.
  */
object GuardedOutput:

  /** Write `files` under `outRoot`, recording them in `folder`'s manifest.
    *
    * @param folder the project folder, whose `.sigma/` holds the manifest;
    *               `None` for an imported project with nowhere to record —
    *               those write unguarded, exactly as before
    * @param force  overwrite edited files anyway, because sometimes the model
    *               really is the authority and the user knows it
    * @return the paths written, or the refusal: a file outside `outRoot` or two files on one
    *         path, which `force` does not override, or an edited file. A file listed twice with
    *         one content is written once.
    */
  def write(
      outRoot: Path,
      files:   Vector[GeneratedFile],
      folder:  Option[Path],
      force:   Boolean = false
  ): Either[WriteRefused, Vector[Path]] =
    val outside = files.map(_.path).filter(inside(outRoot, _).isEmpty)
    if outside.nonEmpty then Left(OutsideOutput(outRoot, outside))
    else
      val unique  = files.distinct
      def key(gf: GeneratedFile) = inside(outRoot, gf.path).fold(gf.path)(_.toString).toLowerCase(java.util.Locale.ROOT)
      val clashes = unique.groupBy(key).values.filter(_.size > 1).flatMap(_.map(_.path)).toVector.distinct.sorted
      if clashes.nonEmpty then Left(DuplicatePaths(outRoot, clashes))
      else writeInside(outRoot, unique, folder, force)

  /** `rel` under `root`, when it stays there once normalised and its links are followed; `None` when
    * it leaves it or is not a path at all (SIGMA F_0111). By its text alone, a linked folder under
    * `root` led anywhere (F_0031); `root` itself may be a link. */
  private[generators] def inside(root: Path, rel: String): Option[Path] =
    try
      val base = root.toAbsolutePath.normalize
      Option(base.resolve(rel).normalize)
        .filter(p => p.startsWith(base) && p != base && followed(p).startsWith(followed(base)))
    catch case _: InvalidPathException | _: IOException => None

  /** `p` with every link resolved, as far as it exists. Throws when a link leads nowhere. */
  private def followed(p: Path): Path =
    Iterator.iterate(Option(p))(_.flatMap(x => Option(x.getParent))).takeWhile(_.isDefined).flatten
      .find(Files.exists(_, LinkOption.NOFOLLOW_LINKS))
      .fold(p)(there => there.toRealPath().resolve(there.relativize(p)).normalize)

  private def writeInside(
      outRoot: Path, files: Vector[GeneratedFile], folder: Option[Path], force: Boolean
  ): Either[WriteRefused, Vector[Path]] =
    val targets  = files.map(gf => gf -> outRoot.resolve(gf.path))
    val manifest = folder.map(GenerationStore.read).getOrElse(GenerationManifest())

    // Scan every target before writing any of them: the refusal has to be known
    // before the first byte lands, or "all-or-nothing" is not true.
    val edited =
      if force then Vector.empty
      else targets.flatMap { (gf, dest) =>
        manifest.hashOf(dest).filter { recorded =>
          val onDisk = GenerationStore.hash(readOrEmpty(dest))
          // Refuse only when the edit would actually be *lost*. Writing content
          // byte-identical to what is already there destroys nothing, whatever
          // the manifest remembers — and that is the ordinary end of a
          // reconciliation: reverse-import puts the plant's version into the
          // model, so the next generate reproduces the edited file exactly.
          // Without this the round trip could never come clean, and the user
          // would be taught to reach for --force.
          Files.exists(dest) && onDisk != recorded && onDisk != GenerationStore.hash(gf.content)
        }.map(recorded => EditedArtifact(dest, recorded))
      }

    if edited.nonEmpty then Left(ClobberRefused(edited))
    else
      targets.foreach((_, dest) => Option(dest.getParent).foreach(Files.createDirectories(_)))
      AtomicFile.writeAll(targets.map((gf, dest) => dest -> gf.content))
      val written = targets.map((gf, dest) =>
        GeneratedArtifact(GenerationStore.key(dest), GenerationStore.hash(gf.content)))
      // Recorded after a successful write, and only then: a manifest claiming
      // files that were never written would refuse a later run for no reason.
      folder.foreach(f => GenerationStore.write(f, manifest.updated(written)))
      Right(targets.map(_._2))

  /** What a previous run left under `outRoot`, by relative path — what
    * [[GenerateOptions.previous]] asks (SIGMA F_0011). Absent, unreadable and outside `outRoot`
    * (SIGMA F_0111) are all `None`. */
  def previous(outRoot: Path): String => Option[String] = rel =>
    inside(outRoot, rel).filter(Files.isRegularFile(_)).map(readOrEmpty)

  /** Never throws: an unreadable target is treated as absent, which sends it
    * down the overwrite path rather than refusing on a file nobody can read. */
  private def readOrEmpty(p: Path): String =
    try Files.readString(p, StandardCharsets.UTF_8)
    catch case _: Exception => ""
