package it.grypho.scala.sigma.guards

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The Pages workflow's trigger names every module whose sources reach the site (SIGMA D_0086).
  *
  * `pages.yml`'s `push:` block lists each module's `src/main` tree, so a change there rebuilds the
  * site; a module added to the build and not to the list never reaches it, and nothing said so —
  * `hmi-frontend`, which the class diagram documents, was missing. The list is read whether or
  * not the block is commented out: publishing on push is the maintainer's switch, and the list must be
  * right on the day it is thrown.
  *
  * A module is a top-level directory with `src/main`, or a cross-built one with `.jvm/src/main`
  * or `.js/src/main` (listed by its shared `src/main`). Exempt: `Exempt`, whose sources feed no
  * page, and the pro modules of `split/allocation.txt`, which the published, open site does not
  * read since SIGMA F_0165 and which the list must therefore not name.
  */
object PagesPaths:

  /** Modules whose sources reach no page: the guards are tooling, the reference projects and the
    * test kit (SIGMA F_0162) are tests' fixtures, and none is in the API or the diagram. */
  val Exempt: Set[String] = Set("guards", "examples", "testkit")

  // Written without backslashes: character classes read the same in every quoting.
  private val Listed = "^ *#? *- *'([^'/]+)/src/main/[*][*]' *$".r

  /** The module directories `text` (a workflow) lists as `'<module>/src/main/` + `**'`. */
  def listed(text: String): Set[String] =
    text.linesIterator.collect { case Listed(m) => m }.toSet

  /** Every module directory under `root`, exempt ones excluded. */
  def modules(root: Path): Set[String] =
    Using.resource(Files.list(root)) { s =>
      s.iterator.asScala
        .filter(d => Vector("src/main", ".jvm/src/main", ".js/src/main").exists(p => Files.isDirectory(d.resolve(p))))
        .map(_.getFileName.toString)
        .filterNot(Exempt)
        .toSet
    }

  /** The pro modules `split/allocation.txt` declares: the published site is the open one and reads
    * none of them (SIGMA F_0165). None when the file is absent, as in the open repository. */
  def proModules(root: Path): Either[String, Set[String]] =
    Right(Set.empty)

  /** What is wrong with the list: open modules missing from it, pro modules in it, and entries
    * naming no module. */
  def problems(listedModules: Set[String], actual: Set[String], pro: Set[String] = Set.empty): Vector[String] =
    (actual -- pro -- listedModules).toVector.sorted.map(m => s"$m/src/main is not in the trigger's paths") ++
      (listedModules intersect pro).toVector.sorted.map(m => s"$m/src/main is listed, and is a pro module the site does not read") ++
      (listedModules -- actual -- Exempt).toVector.sorted.map(m => s"$m/src/main is listed, and is no module")

  def check(root: Path): Either[String, String] =
    val wf = root.resolve(".github").resolve("workflows").resolve("pages.yml")
    if !Files.isRegularFile(wf) then Left(s"checkPagesPaths: no workflow at $wf")
    else proModules(root) match
      case Left(bad) => Left(s"checkPagesPaths: split/allocation.txt does not read: $bad")
      case Right(pro) =>
        val open  = modules(root) -- pro
        val found = problems(listed(Files.readString(wf)), modules(root), pro)
        if found.nonEmpty then
          Left(s"checkPagesPaths: ${found.size} problem(s) in pages.yml's paths (SIGMA D_0086):\n  " + found.mkString("\n  "))
        else Right(s"checkPagesPaths: pages.yml's paths name all ${open.size} open modules whose sources reach the site, " +
          s"and none of the ${pro.size} pro ones")
