package it.grypho.scala.sigma.persistence

import java.io.{FileOutputStream, OutputStream}
import java.nio.charset.StandardCharsets
import java.nio.file.{AccessDeniedException, AtomicMoveNotSupportedException, FileAlreadyExistsException, Files, LinkOption, Path, StandardCopyOption}
import java.nio.file.attribute.PosixFileAttributeView
import java.util.UUID
import scala.util.Try
import scala.util.control.NonFatal

/** Replaces a file's content all at once, or not at all (SIGMA F_0148).
  *
  * `Files.writeString` truncates its target before writing, so a full disk, a
  * crash or a power loss part-way through leaves a project's only copy empty or
  * cut short. Here the content goes to a temporary file beside the target, is
  * forced to the device, and is then moved over the target: a reader sees the
  * old file or the new one, never a mixture, and a failure leaves the old one.
  *
  * The temporary file has a unique name, so two writers of one target never
  * share it, and it is dotted and ends in `.tmp`, so no project-file scan offers
  * it. Only a crash between its creation and the move can leave one behind.
  *
  * Every writer of a file that is someone's only copy goes through here: the
  * project model, its sidecars and the library entries. Generated code is
  * regenerated from those; a run of it goes through [[writeAll]], so its files
  * always belong to one run (F_0031).
  */
object AtomicFile:

  /** Replace `target` with `content`, UTF-8. Throws on failure, leaving `target` as it was. */
  def writeString(target: Path, content: String): Unit =
    write(target)(_.write(content.getBytes(StandardCharsets.UTF_8)))

  /** Replace `target` with a copy of `source`. Throws on failure, leaving `target` as it was. */
  def copy(source: Path, target: Path): Unit =
    write(target)(out => Files.copy(source, out))

  /** Replace `target` with what `body` writes. `target`'s directory must exist.
    *
    * Throws what `body` or the file system throws, after removing the temporary
    * file; `target` is untouched until `body` has finished and the bytes are on
    * the device. */
  def write(target: Path)(body: OutputStream => Unit): Unit =
    val dir = target.toAbsolutePath.getParent
    // SIGMA F_0192 — not `createTempFile`, which makes its file 0600 on POSIX: a new file gets the
    // permissions any new file gets, and a replaced one keeps its own.
    val tmp = Files.createFile(beside(dir, target))
    try
      keepPermissions(target, tmp)
      val out = FileOutputStream(tmp.toFile)
      try
        body(out)
        out.flush()
        out.getChannel.force(true)
      finally out.close()
      replace(tmp, target)
    catch
      case NonFatal(e) =>
        Try(Files.deleteIfExists(tmp))
        throw e

  /** Replace every target with its content, UTF-8, or none of them (F_0031). Each target's directory
    * must exist.
    *
    * Every content is written beside its target first, so a full disk is met before any target is
    * touched. The targets are then replaced one by one, each old file set aside; when one cannot be,
    * as a file another program holds open on Windows, those done are put back and the failure is
    * thrown. Unlike [[write]], nothing is forced to the device, and a crash among the replacements
    * leaves some files new and some old, or set aside as `.<name>.<id>.tmp`. */
  def writeAll(files: Vector[(Path, String)]): Unit =
    val staged = scala.collection.mutable.ArrayBuffer.empty[(Path, Path)]           // written, its target
    val undo   = scala.collection.mutable.ArrayBuffer.empty[(Path, Option[Path])]   // target, its old file
    try
      files.foreach { (target, content) =>
        if Files.isDirectory(target) then throw FileAlreadyExistsException(s"$target is a folder")
        // A move needs no right over the file it replaces: read-only is asked about, not met.
        if Files.exists(target) && !Files.isWritable(target) then throw AccessDeniedException(s"$target is read-only")
        val tmp = Files.createFile(beside(target.toAbsolutePath.getParent, target))
        staged += tmp -> target
        keepPermissions(target, tmp)
        Files.writeString(tmp, content, StandardCharsets.UTF_8)
      }
      staged.foreach { (tmp, target) =>
        val old = Option.when(Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
          Files.move(target, beside(target.toAbsolutePath.getParent, target))
        }
        undo += target -> old
        Files.move(tmp, target)
      }
    catch
      case NonFatal(e) =>
        undo.reverseIterator.foreach { (target, old) =>
          try old match
            case Some(o) => Files.move(o, target, StandardCopyOption.REPLACE_EXISTING)
            case None    => Files.deleteIfExists(target)
          catch case NonFatal(again) => e.addSuppressed(again)
        }
        staged.foreach((tmp, _) => Try(Files.deleteIfExists(tmp)))
        throw e
    undo.foreach((_, old) => old.foreach(o => Try(Files.deleteIfExists(o))))

  /** A name of its own for a temporary file beside `target`, in its directory `dir`. */
  private def beside(dir: Path, target: Path): Path =
    dir.resolve(s".${target.getFileName}.${UUID.randomUUID()}.tmp")

  /** `target`'s POSIX permissions onto `tmp`, when `target` exists and the file system has
    * them (SIGMA F_0192). */
  private def keepPermissions(target: Path, tmp: Path): Unit =
    if Files.exists(target) && Files.getFileStore(tmp).supportsFileAttributeView(classOf[PosixFileAttributeView]) then
      Files.setPosixFilePermissions(tmp, Files.getPosixFilePermissions(target))

  /** Move `tmp` over `target` atomically where the file system can; a plain
    * replacing move where it cannot (some network shares). */
  private def replace(tmp: Path, target: Path): Unit =
    try Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    catch case _: AtomicMoveNotSupportedException =>
      Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
