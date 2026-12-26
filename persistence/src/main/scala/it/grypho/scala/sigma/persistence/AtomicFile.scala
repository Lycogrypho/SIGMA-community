package it.grypho.scala.sigma.persistence

import java.io.{FileOutputStream, OutputStream}
import java.nio.charset.StandardCharsets
import java.nio.file.{AtomicMoveNotSupportedException, Files, Path, StandardCopyOption}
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
  * project model, its sidecars and the library entries. Generated code and
  * exports are regenerated from those, and do not need it.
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
    val tmp = Files.createFile(dir.resolve(s".${target.getFileName}.${UUID.randomUUID()}.tmp"))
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
