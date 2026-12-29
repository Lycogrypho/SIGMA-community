package it.grypho.scala.sigma.guards

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

/** The repository guards' single entry point (SIGMA F_0020).
  *
  * One `main` dispatching on a subcommand, rather than a `@main` per guard: a
  * `@main` named after the object it calls compiles to two class files that
  * differ only in case, and on a case-insensitive filesystem one silently
  * overwrites the other (METHODOLOGY §12.3).
  *
  * The answer is the exit code, so this always runs **forked**: `sys.exit` in
  * sbt's own JVM would end the session, and the first guard of the `checks`
  * alias would then stop the rest from running — reported as success. The build
  * also starts it in the repository root, so paths here are repository-relative.
  */
object Guards:

  private val Usage = Vector(
    "ui-literals check <bundle.js> <baseline.txt>",
    "ui-literals snapshot <bundle.js> <baseline.txt>",
    "dependency-pins <modules.txt> <organization> <version>",
    "source-rules",
    "doc-warnings",
    "doc-links [open|pro]",
    "action-pins",
    "pages-paths",
    "published-set <ivy-repo> <organization> <version> <module=licence,...> [<module with a tests JAR>,...]",
    "release-notes <version> <out.md>"
  ).mkString("usage: guards ", "\n       guards ", "")

  def main(args: Array[String]): Unit =
    run(args.toList) match
      case Right(message) => println(message)
      case Left(failure)  =>
        System.err.println(failure)
        sys.exit(1)

  /** The outcome of one guard: `Right` with the success line, or `Left` with the
    * failure report. Separate from `main` so it can be tested without exiting. */
  def run(args: List[String]): Either[String, String] = args match
    case "ui-literals" :: "check" :: js :: baseline :: Nil =>
      val b = Path.of(baseline)
      if !Files.exists(b) then Left(s"checkUiLiterals: no baseline at $b — run `sbt uiLiteralSnapshot` first")
      else
        val actual = UiLiterals.extract(Files.readString(Path.of(js))).toSet
        UiLiterals.compare(UiLiterals.readBaseline(Files.readString(b)), actual)
          .toLeft(s"checkUiLiterals: ${actual.size} literals match the baseline")

    case "ui-literals" :: "snapshot" :: js :: out :: Nil =>
      val text = UiLiterals.snapshot(Files.readString(Path.of(js)))
      Files.writeString(Path.of(out), text)
      Right(s"uiLiteralSnapshot: ${text.linesIterator.size} literals → $out")

    case "dependency-pins" :: modules :: organization :: version :: Nil =>
      DependencyPins.check(Files.readAllLines(Path.of(modules)).asScala.toSeq, organization, version)

    case "source-rules" :: Nil =>
      SourceRules.check(Path.of("").toAbsolutePath)

    case "doc-warnings" :: Nil =>
      DocWarnings.check(Path.of("").toAbsolutePath)

    // SIGMA D_0040 — the documentation's relative links and assets, letter case included.
    case "doc-links" :: Nil =>
      DocLinks.check(Path.of("").toAbsolutePath)

    // SIGMA F_0165 — the same for one site: the open one or the pro one.
    case "doc-links" :: side :: Nil =>
      DocLinks.check(Path.of("").toAbsolutePath, side)

    // SIGMA D_0081 — every workflow action pinned by commit, its tag beside it.
    case "action-pins" :: Nil =>
      ActionPins.check(Path.of("").toAbsolutePath)

    // SIGMA D_0086 — the Pages trigger names every module whose sources reach the site.
    case "pages-paths" :: Nil =>
      PagesPaths.check(Path.of("").toAbsolutePath)


    // SIGMA D_0007, SIGMA F_0163 — after `publishLocal`: exactly the library set, each POM with its metadata
    // and its pinned licence, and the tests JARs of the modules named last (D_0055).
    case "published-set" :: repo :: organization :: version :: modules :: rest if rest.sizeIs <= 1 =>
      val tests = rest.flatMap(_.split(',')).map(_.trim).filter(_.nonEmpty).toSet
      PublishedSet.parsePins(modules) match
        case Left(bad) => Left(s"checkPublishedSet: the pins do not read:\n  " + bad.mkString("\n  "))
        case Right(expected) =>
          val found = PublishedSet.problems(Path.of(repo), organization, version, expected, tests)
          if found.nonEmpty then Left(s"checkPublishedSet: ${found.size} problem(s) in $repo:\n  " + found.mkString("\n  "))
          else Right(s"checkPublishedSet: exactly the ${expected.size} libraries at $version, each POM with its " +
            s"pinned licence, SCM and URL, and the tests JAR of ${tests.size}")

    // D_0005 — the changelog section a release tag publishes as its notes; none, no release.
    case "release-notes" :: version :: out :: Nil =>
      ReleaseNotes.write(Path.of("").toAbsolutePath, version, Path.of(out))

    case _ => Left(Usage)
