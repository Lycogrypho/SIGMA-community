package it.grypho.scala.sigma.guards

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

/** What `publishLocal` left in an Ivy repository, against the library set (SIGMA D_0007;
  * SIGMA DesignNotes I.5): exactly the expected modules at the version, each POM carrying
  * `licenses`, `scm` and `url`, and the licence its pin names (SIGMA F_0163), checked by reading the
  * repository, not by eye.
  *
  * The layout is Ivy's local one: `<repo>/<organization>/<module>/<version>/poms/<module>.pom`.
  */
object PublishedSet:

  /** Each licence an artifact may be pinned to, by the code `build.sbt`'s table uses. The pin
    * restates the names the licence settings write, so a setting that drifts fails here. */
  val Licences: Map[String, String] = Map(
    "gpl"            -> "GPL-3.0-only",
    "agpl"           -> "AGPL-3.0-only",
    "agpl-exception" -> "AGPL-3.0-only WITH AdditionRef-SIGMA-output-exception",
  )

  /** The output exception's operative words, which an `agpl-exception` POM must quote. */
  val ExceptionWords: String = "As a special exception, you may use, copy, modify and distribute"

  /** The EPL-2.0 linking permission's operative words (SIGMA D_0204), which every GPL and AGPL POM must
    * quote. */
  val EplWords: String = "the licensors of this Program grant you additional permission to convey the resulting work"

  /** The codes whose licences carry the EPL-2.0 linking permission. */
  val EplCodes: Set[String] = Set("gpl", "agpl", "agpl-exception")

  /** The modules published at `version` under `organization` in `repo`. */
  def published(repo: Path, organization: String, version: String): Set[String] =
    val org = repo.resolve(organization)
    if !Files.isDirectory(org) then Set.empty
    else
      val modules = Files.list(org)
      try modules.iterator.asScala.filter(m => Files.isDirectory(m.resolve(version))).map(_.getFileName.toString).toSet
      finally modules.close()

  /** What a published module's POM lacks of the elements every one must carry. */
  def missingMetadata(pom: String): Vector[String] =
    Vector("licenses", "scm", "url").filterNot(e => pom.contains(s"<$e>"))

  private val LicenceName = """(?s)<license>.*?<name>(.*?)</name>""".r

  /** The licence names a POM declares, in order. */
  def licences(pom: String): Vector[String] = LicenceName.findAllMatchIn(pom).map(_.group(1).trim).toVector

  /** How `module`'s POM differs from its pin `code`: another licence, or an exception or
    * permission unquoted. */
  def licenceProblems(module: String, pom: String, code: String): Vector[String] =
    Licences.get(code) match
      case None =>
        Vector(s"$module is pinned to '$code', which is none of ${Licences.keys.toVector.sorted.mkString(", ")}")
      case Some(name) =>
        val found = licences(pom)
        val wrong =
          if found == Vector(name) then Vector.empty
          else Vector(s"$module's POM names ${if found.isEmpty then "no licence" else found.mkString(" and ")}, not $name")
        val text = pom.replaceAll("\\s+", " ")
        val unquoted =
          Vector(
            Option.when(code == "agpl-exception" && !text.contains(ExceptionWords))(
              s"$module's POM does not quote the output exception"),
            Option.when(EplCodes(code) && !text.contains(EplWords))(
              s"$module's POM does not quote the EPL-2.0 linking permission")).flatten
        wrong ++ unquoted

  /** The library that serves the web interface. */
  val HmiModule: String = "sigma-hmi_3"

  /** The browser bundle inside [[HmiModule]]'s JAR. Git ignores it and `sbt buildUi` writes it, so a
    * publish from a fresh checkout would leave it out, and the release could not be replaced (D_0005). */
  val UiBundle: String = "sigma-ui/main.js"

  /** What is wrong with [[HmiModule]]'s JAR in the version folder `dir`. */
  private def bundleProblems(dir: Path): Vector[String] =
    val jar = dir.resolve("jars").resolve(s"$HmiModule.jar")
    if !Files.exists(jar) then Vector(s"$HmiModule has no JAR")
    else
      val zip = new java.util.zip.ZipFile(jar.toFile)
      try
        if Option(zip.getEntry(UiBundle)).isDefined then Vector.empty
        else Vector(s"$HmiModule's JAR has no $UiBundle: run `sbt buildUi` before publishing")
      finally zip.close()

  /** How the published `modules` differ from `expected`, the ones that carry their tests' JAR too
    * (D_0055), each with its licence in it. */
  private def testsProblems(org: Path, version: String, modules: Set[String], expected: Set[String]): Vector[String] =
    (modules ++ expected).toVector.sorted.flatMap { m =>
      val jar = org.resolve(m).resolve(version).resolve("jars").resolve(s"$m-tests.jar")
      (Files.exists(jar), expected(m)) match
        case (false, true) => Vector(s"$m has no tests JAR")
        case (true, false) => Vector(s"$m publishes a tests JAR, which build.sbt does not list")
        case (true, true)  =>
          val zip = new java.util.zip.ZipFile(jar.toFile)
          try Option.when(Option(zip.getEntry("META-INF/LICENSE")).isEmpty)(s"$m's tests JAR has no META-INF/LICENSE").toVector
          finally zip.close()
        case _             => Vector.empty
    }

  /** Every difference from the expected set, every POM lacking metadata, every licence other
    * than its pin, an HMI without its browser bundle and every difference from `tests`, the modules
    * that publish their tests' JAR; empty when sound. `expected` maps each module to its licence code. */
  def problems(repo: Path, organization: String, version: String, expected: Map[String, String],
               tests: Set[String] = Set.empty): Vector[String] =
    val found = published(repo, organization, version)
    val extra = (found -- expected.keySet).toVector.sorted.map(m => s"$m is published, and is no library")
    val absent = (expected.keySet -- found).toVector.sorted.map(m => s"$m is not published")
    val metadata = (found intersect expected.keySet).toVector.sorted.flatMap { m =>
      val pom = repo.resolve(organization).resolve(m).resolve(version).resolve("poms").resolve(s"$m.pom")
      if !Files.exists(pom) then Vector(s"$m has no POM")
      else
        val text = Files.readString(pom)
        missingMetadata(text).map(e => s"$m's POM has no <$e>") ++ licenceProblems(m, text, expected(m))
    }
    val bundle =
      if (found intersect expected.keySet).contains(HmiModule) then
        bundleProblems(repo.resolve(organization).resolve(HmiModule).resolve(version))
      else Vector.empty
    extra ++ absent ++ metadata ++ bundle ++
      testsProblems(repo.resolve(organization), version, found intersect expected.keySet, tests)

  /** `module=code,module=code`, as `build.sbt` passes the pins, or each entry that does not read. */
  def parsePins(text: String): Either[Vector[String], Map[String, String]] =
    val entries = text.split(',').map(_.trim).filter(_.nonEmpty).toVector
    val parsed = entries.map { e =>
      e.split('=').map(_.trim) match
        case Array(m, l) if m.nonEmpty && l.nonEmpty => Right(m -> l)
        case _                                       => Left(s"'$e' is not <module>=<licence>")
    }
    val bad = parsed.collect { case Left(e) => e }
    if bad.nonEmpty then Left(bad) else Right(parsed.collect { case Right(p) => p }.toMap)
