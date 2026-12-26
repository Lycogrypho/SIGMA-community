package it.grypho.scala.sigma.hmi

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

/** M29.3 — every CSS class a view uses must have a rule (and vice versa).
  *
  * Written because the sweep that produced it found **55 of 141 classes with no
  * rule at all**, including eight of the eleven tables and every in-table input:
  * the parameter and grammar fields were rendering as white boxes on a dark page.
  * The cause is structural rather than careless — styling was added per feature,
  * so each new table started from the browser default and only the ones someone
  * happened to look at ever got fixed. Nothing failed; it just looked wrong, and
  * only in views no one had opened lately.
  *
  * A JVM test rather than a jsdom one: jsdom applies no stylesheet, so the
  * frontend tests cannot see this at all. A browser test could, but would have to
  * visit every view to do it, whereas the whole question is answerable from two
  * files. It reads the frontend *sources*, which is unusual for a test in `hmi` —
  * justified because the two artifacts it compares live in different modules and
  * nothing else sees both.
  *
  * The reverse direction is checked too: a rule for a class no view uses is dead
  * weight, and after six milestones of UI churn some of it is real.
  */
class CssCoverageSpec extends AnyFunSpec with Matchers:

  /** Tests fork with the module directory as the working directory. */
  private val repoRoot = Path.of("..").toAbsolutePath.normalize
  private val indexHtml = repoRoot.resolve("hmi/src/main/resources/hmi/index.html")
  private val viewsDir  = repoRoot.resolve("hmi-frontend/src/main/scala")

  private lazy val styleBlock: String =
    val html = Files.readString(indexHtml)
    "(?s)<style>(.*?)</style>".r.findFirstMatchIn(html)
      .map(_.group(1)).getOrElse(fail(s"no <style> block in $indexHtml"))

  /** Every class token appearing anywhere in a selector — comma lists, compound
    * selectors (`.unit-detail.template`) and descendants all counted.
    *
    * Comments are stripped first: this file's own prose contains "…except", and
    * a naive scan duly reported a missing rule for `.except`. */
  private lazy val styled: Set[String] =
    val withoutComments = "(?s)/\\*.*?\\*/".r.replaceAllIn(styleBlock, " ")
    "\\.([a-zA-Z][a-zA-Z0-9_-]*)".r.findAllMatchIn(withoutComments).map(_.group(1)).toSet

  /** Every token of every string literal in the frontend sources.
    *
    * Deliberately permissive, and used only to decide whether a *rule* is dead: a
    * class name that appears in no literal at all cannot be reached, whichever way
    * the string was built. Being over-inclusive here only makes the dead-rule
    * check more conservative, which is the right direction for it. */
  private lazy val anyLiteralToken: Set[String] =
    sources.flatMap(s => "\"([^\"\\n]*)\"".r.findAllMatchIn(s).map(_.group(1)))
      .flatMap(_.split("[ ]+")).filter(_.nonEmpty).toSet

  private lazy val sources: Vector[String] =
    Files.walk(viewsDir).iterator.asScala
      .filter(p => p.toString.endsWith(".scala"))
      .map(Files.readString)
      .toVector

  /** Every class a view asks for, including the multi-class `cls := "a b"` form.
    *
    * The `s"…"` alternative matters: `Fold.region` builds `s"nav-region ${…}"`,
    * so a scan for `cls := "` alone reports `.nav-region` as a dead rule. */
  private lazy val used: Set[String] =
    val direct = sources
      .flatMap(s => "cls := s?\"([a-z][a-zA-Z0-9- ]*)".r.findAllMatchIn(s).map(_.group(1)))
      .flatMap(_.split(" ")).filter(_.nonEmpty).toSet

    // Views also build class strings reactively — `if sel then "tree-unit selected"
    // else "tree-unit"` — and those bases must be covered too. Recognising them by
    // shape needs care: a plain "multi-word lowercase literal" also matches ordinary
    // prose, and the first attempt duly demanded CSS rules for "a", "the" and
    // "period ms". A class string's first token is always either hyphenated or a
    // class already used directly, which prose's rarely is.
    val dynamic = sources
      .flatMap(s => "\"([a-z][a-zA-Z0-9-]*(?: [a-z][a-zA-Z0-9-]*)+)\"".r.findAllMatchIn(s).map(_.group(1)))
      .filter { lit =>
        val head = lit.split(" ").head
        head.contains('-') || direct.contains(head)
      }
      .flatMap(_.split(" ")).filter(_.nonEmpty).toSet

    direct ++ dynamic

  describe("CSS coverage"):

    it("finds both artifacts"):
      Files.exists(indexHtml) shouldBe true
      Files.isDirectory(viewsDir) shouldBe true

    it("has a rule for every class the views use"):
      val missing = (used -- styled).toVector.sorted
      withClue(
        s"${missing.size} class(es) used by a view with no CSS rule — they render " +
        s"as browser defaults on a dark page:\n  ${missing.mkString("\n  ")}\n"
      ):
        missing shouldBe empty

    // The other direction. Not an error in principle — a rule can legitimately
    // target markup built outside a `cls :=` — so this reports rather than
    // fails on anything it cannot attribute, and only fails on classes that look
    // like view classes and are not used anywhere.
    it("has no rule for a class no view uses"):
      // Element-level and shell selectors that exist for markup the views do not
      // label: index.html's own placeholder, and states applied by other rules.
      val shellOnly = Set("loading", "hidden-file", "folded", "selected", "active",
                          "class-bound", "is-class", "forced", "cm-row-selected",
                          "config-modified", "btn-config-active", "template", "bound")
      val orphans = (styled -- used -- anyLiteralToken -- shellOnly).toVector.sorted
      withClue(s"${orphans.size} CSS rule(s) for classes no view uses:\n  ${orphans.mkString("\n  ")}\n"):
        orphans shouldBe empty
