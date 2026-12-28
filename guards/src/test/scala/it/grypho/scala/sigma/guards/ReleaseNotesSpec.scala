package it.grypho.scala.sigma.guards

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.{Files, Path}

/** D_0005 — a release's notes are its section of the changelog, and a tag without one is refused
  * before anything is published. */
class ReleaseNotesSpec extends AnyFunSpec with Matchers:

  private val changelog =
    """# Changelog
      |
      |Preamble.
      |
      |## Unreleased
      |
      |Not yet.
      |
      |## 1.0.10
      |
      |Ten.
      |
      |## 1.0.1 — 2027-02-01
      |
      |One.
      |
      |### Fixed
      |
      |- A fix.
      |
      |## 1.0.0
      |
      |## 0.9.0
      |Last.
      |""".stripMargin

  it("reads a version's section up to the next one, its own subsections included"):
    ReleaseNotes.section(changelog, "1.0.1") shouldBe Some("One.\n\n### Fixed\n\n- A fix.")

  it("does not take a longer version for the one asked"):
    ReleaseNotes.section(changelog.replace("## 1.0.1 ", "## 2.0.0 "), "1.0.1") shouldBe None

  it("reads the last section to the end, and Windows line endings"):
    ReleaseNotes.section(changelog, "0.9.0") shouldBe Some("Last.")
    ReleaseNotes.section(changelog.replace("\n", "\r\n"), "1.0.10") shouldBe Some("Ten.")

  it("finds nothing in an empty section"):
    ReleaseNotes.section(changelog, "1.0.0") shouldBe None

  it("writes the notes where the workflow reads them, creating the folder"):
    val root = Files.createTempDirectory("notes")
    Files.writeString(root.resolve("CHANGELOG.md"), changelog)
    val out = root.resolve("target").resolve("notes.md")
    ReleaseNotes.write(root, "1.0.10", out).isRight shouldBe true
    Files.readString(out) shouldBe "Ten.\n"

  it("refuses a version with no section, naming it, and a repository with no changelog"):
    val root = Files.createTempDirectory("notes")
    val out  = root.resolve("notes.md")
    ReleaseNotes.write(root, "1.0.0", out).swap.getOrElse("") should include("no CHANGELOG.md")
    Files.writeString(root.resolve("CHANGELOG.md"), changelog)
    ReleaseNotes.write(root, "3.0.0", out).swap.getOrElse("") should include("'## 3.0.0'")
    Files.exists(out) shouldBe false

  it("answers through the guards' entry point"):
    val out = Files.createTempDirectory("notes").resolve("notes.md")
    Guards.run(List("release-notes", "no-such-version", out.toString)).swap.getOrElse("") should startWith("releaseNotes:")
