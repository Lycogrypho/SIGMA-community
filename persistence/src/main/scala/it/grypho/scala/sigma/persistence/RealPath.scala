package it.grypho.scala.sigma.persistence

import java.io.IOException
import java.nio.file.{Files, LinkOption, Path}

/** Where a path leads once its links are followed, for the checks that keep a write inside a folder
  * (F_0031, F_0054). Compared as text, a linked folder led anywhere. */
object RealPath:

  /** `path`, absolute and normalised, with every link resolved as far as it exists. Throws when a
    * link leads nowhere. */
  def of(path: Path): Path =
    val p = path.toAbsolutePath.normalize
    Iterator.iterate(Option(p))(_.flatMap(x => Option(x.getParent))).takeWhile(_.isDefined).flatten
      .find(Files.exists(_, LinkOption.NOFOLLOW_LINKS))
      .fold(p)(there => there.toRealPath().resolve(there.relativize(p)).normalize)

  /** Whether `path` is `root` or something under it, links followed; false when a link leads nowhere.
    *
    * A Windows share other than `root`'s is answered without being contacted: looking at it would
    * send this account's credentials to whatever machine the path names. */
  def isUnder(path: Path, root: Path): Boolean =
    val p = path.toAbsolutePath.normalize
    val r = root.toAbsolutePath.normalize
    val foreignShare = p.getRoot != r.getRoot && p.getRoot.toString.startsWith("\\\\")
    try !foreignShare && of(p).startsWith(of(r))
    catch case _: IOException => false
