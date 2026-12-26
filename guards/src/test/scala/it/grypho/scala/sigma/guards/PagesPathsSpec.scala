package it.grypho.scala.sigma.guards

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.{Files, Path}

/** SIGMA D_0086 — the Pages trigger's paths against the modules. */
class PagesPathsSpec extends AnyFunSpec with Matchers:

  private val glob = "/src/main/" + "*" * 2

  private def lines(ls: String*): String = ls.mkString(System.lineSeparator)

  private val workflow = lines(
    "on:",
    "  workflow_dispatch:",
    "#  push:",
    "#    paths:",
    "#      - 'docs/" + "*" * 2 + "'",
    s"#      - 'core$glob'",
    s"#      - 'cross$glob'")

  private def tree(dirs: String*): Path =
    val root = Files.createTempDirectory("pages")
    dirs.foreach(d => Files.createDirectories(root.resolve(d)))
    root

  it("reads the module entries, commented out or not, and nothing else"):
    PagesPaths.listed(workflow) shouldBe Set("core", "cross")
    PagesPaths.listed(lines("    paths:", s"      - 'web$glob'")) shouldBe Set("web")

  it("finds plain and cross-built modules, and leaves out the exempt ones and non-modules"):
    PagesPaths.modules(tree("core/src/main", "cross/.jvm/src/main", "guards/src/main", "docs/src")) shouldBe
      Set("core", "cross")

  it("names a module missing from the list and an entry naming no module"):
    PagesPaths.problems(Set("core", "gone"), Set("core", "web")) shouldBe
      Vector("web/src/main is not in the trigger's paths", "gone/src/main is listed, and is no module")

  it("wants no pro module in the list, the open site reading none (SIGMA F_0165)"):
    PagesPaths.problems(Set("core", "pro"), Set("core", "pro"), pro = Set("pro")) shouldBe
      Vector("pro/src/main is listed, and is a pro module the site does not read")
    PagesPaths.problems(Set("core"), Set("core", "pro"), pro = Set("pro")) shouldBe empty


  it("checks a tree end to end, and fails without the workflow"):
    val root = tree("core/src/main", "cross/.js/src/main", ".github/workflows")
    Files.writeString(root.resolve(".github/workflows/pages.yml"), workflow)
    PagesPaths.check(root).isRight shouldBe true
    Files.createDirectories(root.resolve("web/src/main"))
    PagesPaths.check(root).isLeft shouldBe true
    PagesPaths.check(tree("core/src/main")).isLeft shouldBe true
