package it.grypho.scala.sigma.guards

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.{Files, Path}

class DocLinksSpec extends AnyFunSpec with Matchers:

  /** A repository with `docs/src/` holding `files` (relative path → content). */
  private def repo(files: (String, String)*): Path =
    val root = Files.createTempDirectory("doc-links")
    Files.createDirectories(root.resolve("docs/src"))
    files.foreach { (rel, content) =>
      val p = root.resolve(rel)
      Files.createDirectories(p.getParent)
      Files.writeString(p, content)
    }
    root

  private def targets(md: String) = DocLinks.targets(md).map(_._2)

  describe("DocLinks.targets"):

    it("finds markdown links, images and the src, href and data of inline HTML, with their lines"):
      DocLinks.targets("see [a](a.md)\n![l](logo.svg)\n<img src=\"b.png\" />\n<object data=\"c.svg\">") shouldBe
        Vector(1 -> "a.md", 2 -> "logo.svg", 3 -> "b.png", 4 -> "c.svg")

    it("ignores a code span and a fenced block, which are text"):
      targets("`[x](gone.md)` and [y](here.md)\n```\n[z](gone.md)\n```\n~~~\n<img src=\"gone.png\">\n~~~") shouldBe
        Vector("here.md")

    it("keeps a title out of the target"):
      targets("""[a](a.md "A page")""") shouldBe Vector("a.md")

  describe("DocLinks.localPath"):

    it("has nothing to check for an absolute URL, a protocol-relative one or an anchor"):
      Seq("https://x.org/a.md", "mailto:a@b.c", "//cdn/x.js", "#top").map(DocLinks.localPath) shouldBe
        Seq(None, None, None, None)

    it("drops a fragment and a query"):
      DocLinks.localPath("model.md#classes") shouldBe Some("model.md")
      DocLinks.localPath("a.svg?v=2") shouldBe Some("a.svg")

  describe("DocLinks.isPath"):

    // Decided by the text, not by the platform's parser: Linux accepts each of these as a file name.
    it("refuses the characters no Windows checkout can hold, on every platform"):
      Seq("(https://x.org/a", "a|b.md", "a*.md", "<a.md", "a>.md", "a\"b.md", "a\u0000.md")
        .filter(DocLinks.isPath) shouldBe empty

    it("accepts ordinary relative and site-absolute targets"):
      Seq("a.md", "../sub/a-b_c.md", "/Banner.svg", "a(1).md", "perché.md")
        .filterNot(DocLinks.isPath) shouldBe empty

  describe("DocLinks.scan"):

    it("passes links that resolve, relative and from a subdirectory"):
      val r = repo("docs/src/index.md" -> "[m](sub/m.md) ![b](Banner.svg)",
                   "docs/src/Banner.svg" -> "<svg/>",
                   "docs/src/sub/m.md" -> "[home](../index.md)")
      DocLinks.scan(r) shouldBe empty

    it("reports a missing file with its page and line"):
      val r = repo("docs/src/index.md" -> "line one\n[gone](gone.md)")
      DocLinks.scan(r) shouldBe Vector(DocLinks.Broken("docs/src/index.md", 2, "gone.md", "no such file"))

    // The reason the guard exists: Windows and macOS find the file, the Linux runner does not.
    it("reports a link whose letter case differs from the file's"):
      val r = repo("docs/src/index.md" -> "![b](banner.svg)", "docs/src/Banner.svg" -> "<svg/>")
      DocLinks.scan(r).map(_.target) shouldBe Vector("banner.svg")

    it("reports a case mismatch in a directory segment too"):
      val r = repo("docs/src/index.md" -> "[c](Control-Modules/a.md)", "docs/src/control-modules/a.md" -> "x")
      DocLinks.scan(r).map(_.target) shouldBe Vector("Control-Modules/a.md")

    it("reports a target that is not a path, rather than stopping"):
      val r = repo("docs/src/index.md" -> "([Wikipedia]((https://x.org/a)))")
      DocLinks.scan(r).map(_.why) shouldBe Vector("not a path")

    it("reports a page link that leaves the site"):
      val r = repo("docs/src/index.md" -> "[readme](../../README.md)", "README.md" -> "x")
      DocLinks.scan(r).map(_.why) shouldBe Vector("leaves the site")

    it("resolves _config.yml's site-absolute logo and image"):
      val r = repo("docs/src/index.md" -> "x", "docs/src/Banner.svg" -> "<svg/>",
                   "docs/src/_config.yml" -> "logo: \"/Banner.svg\"\n    image: \"/logo2.png\"")
      DocLinks.scan(r).map(b => (b.line, b.target)) shouldBe Vector(2 -> "/logo2.png")

    it("maps the diagram's page.html links to their page.md"):
      val r = repo("docs/src/model.md" -> "x",
                   "docs/structure.puml" -> "class A [[model.html]]\nclass B [[gone.html]]")
      DocLinks.scan(r).map(_.target) shouldBe Vector("gone.html")

    it("checks the README's relative links against the repository"):
      val r = repo("docs/src/index.md" -> "x", "LICENSE" -> "x",
                   "README.md" -> "[l](LICENSE) [n](NOTICE) [site](https://x.org)")
      DocLinks.scan(r).map(_.target) shouldBe Vector("NOTICE")

  describe("DocLinks.check"):

    it("fails when there are no pages to read, rather than passing"):
      DocLinks.check(repo()) shouldBe a[Left[?, ?]]

    it("passes a site whose links all resolve"):
      DocLinks.check(repo("docs/src/index.md" -> "[i](index.md)")) shouldBe a[Right[?, ?]]


    it("refuses a site it does not know, and a pro site with no pages"):
      DocLinks.check(repo("docs/src/index.md" -> "x"), "pro") shouldBe a[Left[?, ?]]
      DocLinks.check(repo("docs/src/index.md" -> "x"), "elsewhere") shouldBe a[Left[?, ?]]
