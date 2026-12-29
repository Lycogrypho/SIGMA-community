package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.persistence.GenerationStore
import it.grypho.scala.sigma.testkit.Links
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.Comparator

/** `generate` must never silently discard a commissioning edit (M39.1, M39.2).
  *
  * The milestone's whole point, so the *silent* failure is what is tested: a run
  * that overwrites an edited file without a word has to fail this suite, which
  * is why the assertions check the file's content on disk rather than only the
  * return value.
  */
class GuardedOutputSpec extends AnyFunSpec with Matchers:

  private def withTempFolder[A](body: Path => A): A =
    val dir = Files.createTempDirectory("sigma-m39")
    try body(dir)
    finally
      Files.walk(dir).sorted(Comparator.reverseOrder()).forEach(p => Files.deleteIfExists(p))

  private def files(content: String = "ORIGINAL") =
    Vector(GeneratedFile("st/cell1/phase_Fill.st", content))

  private def contentOf(p: Path): String = Files.readString(p, StandardCharsets.UTF_8)

  describe("a run that fails"):

    // F_0031 — the files before the one that failed were already the new run's.
    it("leaves every file as it was, and the manifest too"):
      withTempFolder { dir =>
        val out = dir.resolve("exports")
        GuardedOutput.write(out, Vector(GeneratedFile("st/a.st", "A1")), Some(dir))
        Files.createDirectories(out.resolve("st/b.st"))
        val before = GenerationStore.read(dir)
        an[java.io.IOException] should be thrownBy
          GuardedOutput.write(out, Vector(GeneratedFile("st/a.st", "A2"), GeneratedFile("st/b.st", "B2")), Some(dir))
        contentOf(out.resolve("st/a.st")) shouldBe "A1"
        GenerationStore.read(dir) shouldBe before
      }

  describe("first generate"):

    it("writes the files and records them"):
      withTempFolder { dir =>
        val out = dir.resolve("exports")
        GuardedOutput.write(out, files(), Some(dir)) shouldBe a[Right[?, ?]]
        contentOf(out.resolve("st/cell1/phase_Fill.st")) shouldBe "ORIGINAL"
        GenerationStore.read(dir).entries should have size 1
      }

    // Every project that existed before M39 has no manifest. Refusing on unknown
    // files would make the first post-upgrade run fail for everyone.
    it("overwrites a file the manifest does not know, rather than refusing"):
      withTempFolder { dir =>
        val out  = dir.resolve("exports")
        val dest = out.resolve("st/cell1/phase_Fill.st")
        Files.createDirectories(dest.getParent)
        Files.writeString(dest, "PRE-EXISTING", StandardCharsets.UTF_8)

        GuardedOutput.write(out, files(), Some(dir)) shouldBe a[Right[?, ?]]
        contentOf(dest) shouldBe "ORIGINAL"
      }

  describe("regenerating"):

    it("overwrites silently when the file is untouched since SIGMA wrote it"):
      withTempFolder { dir =>
        val out = dir.resolve("exports")
        GuardedOutput.write(out, files("V1"), Some(dir))
        GuardedOutput.write(out, files("V2"), Some(dir)) shouldBe a[Right[?, ?]]
        contentOf(out.resolve("st/cell1/phase_Fill.st")) shouldBe "V2"
      }

    // The milestone in one test.
    it("refuses, and leaves the edit on disk, when the file has been changed"):
      withTempFolder { dir =>
        val out  = dir.resolve("exports")
        val dest = out.resolve("st/cell1/phase_Fill.st")
        GuardedOutput.write(out, files("V1"), Some(dir))
        Files.writeString(dest, "COMMISSIONED BY HAND", StandardCharsets.UTF_8)

        val result = GuardedOutput.write(out, files("V2"), Some(dir))
        result shouldBe a[Left[?, ?]]
        withClue("the commissioning edit must survive a refused run: "):
          contentOf(dest) shouldBe "COMMISSIONED BY HAND"
      }

    it("names every edited file in the refusal"):
      withTempFolder { dir =>
        val out = dir.resolve("exports")
        val two = Vector(
          GeneratedFile("st/a.st", "A1"),
          GeneratedFile("st/b.st", "B1")
        )
        GuardedOutput.write(out, two, Some(dir))
        Files.writeString(out.resolve("st/a.st"), "EDITED-A", StandardCharsets.UTF_8)
        Files.writeString(out.resolve("st/b.st"), "EDITED-B", StandardCharsets.UTF_8)

        val refusal = GuardedOutput.write(out, two, Some(dir)).left.toOption.collect { case c: ClobberRefused => c }
          .getOrElse(fail("should refuse on the edits"))
        refusal.edited.map(_.path.getFileName.toString) should contain allOf ("a.st", "b.st")
        refusal.message should include("a.st")
        refusal.message should include("b.st")
      }

    // All-or-nothing: a half-regenerated directory is worse than either extreme.
    it("writes nothing at all when only one of several files was edited"):
      withTempFolder { dir =>
        val out = dir.resolve("exports")
        val two = Vector(GeneratedFile("st/a.st", "A1"), GeneratedFile("st/b.st", "B1"))
        GuardedOutput.write(out, two, Some(dir))
        Files.writeString(out.resolve("st/a.st"), "EDITED-A", StandardCharsets.UTF_8)

        GuardedOutput.write(out, Vector(GeneratedFile("st/a.st", "A2"),
                                        GeneratedFile("st/b.st", "B2")), Some(dir)) shouldBe a[Left[?, ?]]
        withClue("the untouched file must not have been regenerated either: "):
          contentOf(out.resolve("st/b.st")) shouldBe "B1"
      }

    // The rule that lets a reconciliation come clean: after reverse-import the
    // model reproduces the edit, so the next generate writes exactly what is
    // already there. Refusing then would make the round trip impossible to
    // finish without --force, which would teach people to always pass it.
    it("does not refuse when the new content matches the edit exactly"):
      withTempFolder { dir =>
        val out  = dir.resolve("exports")
        val dest = out.resolve("st/cell1/phase_Fill.st")
        GuardedOutput.write(out, files("V1"), Some(dir))
        Files.writeString(dest, "RECONCILED", StandardCharsets.UTF_8)

        withClue("writing byte-identical content destroys nothing: "):
          GuardedOutput.write(out, files("RECONCILED"), Some(dir)) shouldBe a[Right[?, ?]]
        contentOf(dest) shouldBe "RECONCILED"
      }

    it("overwrites an edited file when forced"):
      withTempFolder { dir =>
        val out  = dir.resolve("exports")
        val dest = out.resolve("st/cell1/phase_Fill.st")
        GuardedOutput.write(out, files("V1"), Some(dir))
        Files.writeString(dest, "EDITED", StandardCharsets.UTF_8)

        GuardedOutput.write(out, files("V2"), Some(dir), force = true) shouldBe a[Right[?, ?]]
        contentOf(dest) shouldBe "V2"
      }

    // After a forced overwrite the manifest must match what is now on disk, or
    // the next run would refuse against a hash that no longer means anything.
    it("re-records after a forced overwrite, so the next run is clean"):
      withTempFolder { dir =>
        val out = dir.resolve("exports")
        GuardedOutput.write(out, files("V1"), Some(dir))
        Files.writeString(out.resolve("st/cell1/phase_Fill.st"), "EDITED", StandardCharsets.UTF_8)
        GuardedOutput.write(out, files("V2"), Some(dir), force = true)

        GuardedOutput.write(out, files("V3"), Some(dir)) shouldBe a[Right[?, ?]]
      }

  describe("generating for a second platform"):

    // One platform's run must not forget what another emitted, or generating
    // ST then TIA would leave the ST files unguarded.
    it("keeps the entries of files it did not write this time"):
      withTempFolder { dir =>
        val out = dir.resolve("exports")
        GuardedOutput.write(out, Vector(GeneratedFile("st/a.st", "A")), Some(dir))
        GuardedOutput.write(out, Vector(GeneratedFile("tia/b.scl", "B")), Some(dir))

        GenerationStore.read(dir).entries.map(_.path.split("[\\\\/]").last) should
          contain allOf ("a.st", "b.scl")
      }

  describe("a project with nowhere to record"):

    // An imported project has no folder, so it has no `.sigma/`. It writes
    // unguarded, exactly as before M39 — the alternative is refusing to generate.
    it("writes unguarded when there is no project folder"):
      withTempFolder { dir =>
        val out = dir.resolve("exports")
        GuardedOutput.write(out, files("V1"), None) shouldBe a[Right[?, ?]]
        GuardedOutput.write(out, files("V2"), None) shouldBe a[Right[?, ?]]
        contentOf(out.resolve("st/cell1/phase_Fill.st")) shouldBe "V2"
      }

  // SIGMA F_0119 — two names can build one path: a controller named like an alarm folder, an empty
  // cell named like a controller. The later file used to replace the earlier without a word.
  describe("two files with one path"):

    it("is refused before anything is written, even forced, naming the path"):
      withTempFolder { dir =>
        val out   = dir.resolve("exports")
        val files = Vector(GeneratedFile("st/ok/a.st", "OK"),
          GeneratedFile("kepware/alarms/tags.csv", "TAGS"), GeneratedFile("kepware/alarms/tags.csv", "ALARMS"))
        val refusal = GuardedOutput.write(out, files, Some(dir), force = true).left.getOrElse(fail("should refuse"))
        refusal shouldBe a[DuplicatePaths]
        refusal.message should include("kepware/alarms/tags.csv")
        Files.exists(out.resolve("st/ok/a.st")) shouldBe false
      }

    it("compares paths as a case-insensitive file system does"):
      withTempFolder { dir =>
        val files = Vector(GeneratedFile("st/Cell/globals.st", "A"), GeneratedFile("st/cell/globals.st", "B"))
        GuardedOutput.write(dir.resolve("exports"), files, None).left.toOption.get shouldBe a[DuplicatePaths]
      }

    it("writes a file listed twice with one content once"):
      withTempFolder { dir =>
        val out   = dir.resolve("exports")
        val files = Vector(GeneratedFile("st/c/a.st", "SAME"), GeneratedFile("st/c/a.st", "SAME"))
        GuardedOutput.write(out, files, Some(dir)).map(_.size) shouldBe Right(1)
        contentOf(out.resolve("st/c/a.st")) shouldBe "SAME"
      }

  // SIGMA F_0111 — a generated path is built from a cell, controller or ACA name.
  describe("a file outside the output folder"):

    it("is refused before anything is written, even forced, and named"):
      withTempFolder { dir =>
        val out   = dir.resolve("exports")
        val files = Vector(GeneratedFile("st/ok/globals.st", "OK"), GeneratedFile("st/../../escaped.st", "X"))
        val refusal = GuardedOutput.write(out, files, Some(dir), force = true).left.getOrElse(fail("should refuse"))
        refusal shouldBe a[OutsideOutput]
        refusal.message should include("st/../../escaped.st")
        Files.exists(dir.resolve("escaped.st")) shouldBe false
        Files.exists(out.resolve("st/ok/globals.st")) shouldBe false
      }

    it("refuses an absolute path and the folder itself"):
      withTempFolder { dir =>
        val out = dir.resolve("exports")
        val abs = dir.resolve("elsewhere.st").toAbsolutePath.toString
        GuardedOutput.write(out, Vector(GeneratedFile(abs, "X")), None) shouldBe a[Left[?, ?]]
        GuardedOutput.write(out, Vector(GeneratedFile("st/..", "X")), None) shouldBe a[Left[?, ?]]
        Files.exists(Path.of(abs)) shouldBe false
      }

    it("allows a name that only looks like a climb"):
      withTempFolder { dir =>
        val out = dir.resolve("exports")
        GuardedOutput.write(out, Vector(GeneratedFile("st/..cell/a.st", "A")), None) shouldBe a[Right[?, ?]]
      }

    // F_0031 — the check was on the path's text, which a link does not change.
    it("is refused when a linked folder leads out, and accepted when the output folder is the link"):
      withTempFolder { dir =>
        val out   = Files.createDirectories(dir.resolve("exports"))
        val other = Files.createDirectories(dir.resolve("other"))
        Links.folder(out.resolve("st"), other)
        GuardedOutput.write(out, Vector(GeneratedFile("st/cell/a.st", "X")), Some(dir)).left.toOption
          .getOrElse(fail("should refuse")) shouldBe a[OutsideOutput]
        Files.exists(other.resolve("cell")) shouldBe false
        Files.writeString(other.resolve("b.st"), "S", StandardCharsets.UTF_8)
        GuardedOutput.previous(out)("st/b.st") shouldBe None

        Links.folder(dir.resolve("linked"), other)
        GuardedOutput.write(dir.resolve("linked"), Vector(GeneratedFile("st/a.st", "OK")), None) shouldBe a[Right[?, ?]]
        contentOf(other.resolve("st/a.st")) shouldBe "OK"
      }

    it("is never read back as a previous run's file"):
      withTempFolder { dir =>
        Files.writeString(dir.resolve("secret.txt"), "S", StandardCharsets.UTF_8)
        GuardedOutput.previous(dir.resolve("exports"))("../secret.txt") shouldBe None
      }

  describe("a corrupt manifest"):

    // A safety net that can itself break the build is not one.
    it("degrades to 'nothing is known' rather than failing"):
      withTempFolder { dir =>
        val manifest = GenerationStore.preferredPath(dir)
        Files.createDirectories(manifest.getParent)
        Files.writeString(manifest, "{ this is not json", StandardCharsets.UTF_8)

        GuardedOutput.write(dir.resolve("exports"), files(), Some(dir)) shouldBe a[Right[?, ?]]
      }
