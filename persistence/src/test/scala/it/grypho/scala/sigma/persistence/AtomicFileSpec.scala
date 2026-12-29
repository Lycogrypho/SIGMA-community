package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.nio.file.attribute.{PosixFileAttributeView, PosixFilePermissions}
import scala.jdk.CollectionConverters.*

class AtomicFileSpec extends AnyFunSpec with Matchers:

  private def withDir(f: Path => Unit): Unit =
    val dir = Files.createTempDirectory("sigma-atomic-file")
    try f(dir)
    finally Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists(_))

  private def names(dir: Path): Set[String] =
    val s = Files.list(dir)
    try s.iterator.asScala.map(_.getFileName.toString).toSet finally s.close()

  private def read(p: Path): String = Files.readString(p, StandardCharsets.UTF_8)

  describe("AtomicFile.writeString"):

    it("creates the file and leaves nothing beside it"):
      withDir { dir =>
        val target = dir.resolve("Plant.json")
        AtomicFile.writeString(target, "{\"a\":1}")
        read(target) shouldBe "{\"a\":1}"
        names(dir) shouldBe Set("Plant.json")
      }

    it("replaces an existing file's content"):
      withDir { dir =>
        val target = dir.resolve("Plant.json")
        Files.writeString(target, "old content, longer than the new", StandardCharsets.UTF_8)
        AtomicFile.writeString(target, "new")
        read(target) shouldBe "new"
        names(dir) shouldBe Set("Plant.json")
      }

    it("writes non-ASCII text as UTF-8"):
      withDir { dir =>
        val target = dir.resolve("Plant.json")
        AtomicFile.writeString(target, "Kühlhaus → 5 °C")
        read(target) shouldBe "Kühlhaus → 5 °C"
      }

    // SIGMA F_0192 — `createTempFile` makes its file 0600 on POSIX. A replaced file keeps its own
    // permissions and a new one gets what any new file gets. A file system with no POSIX view
    // (Windows) has none to keep, so there only the write itself is checked.
    it("keeps a replaced file's POSIX permissions and gives a new file the default ones"):
      withDir { dir =>
        val target = dir.resolve("Plant.json")
        if Files.getFileStore(dir).supportsFileAttributeView(classOf[PosixFileAttributeView]) then
          val plain = dir.resolve("plain.txt")
          Files.writeString(plain, "x", StandardCharsets.UTF_8)
          AtomicFile.writeString(target, "new")
          Files.getPosixFilePermissions(target) shouldBe Files.getPosixFilePermissions(plain)
          val shared = PosixFilePermissions.fromString("rw-rw-r--")
          Files.setPosixFilePermissions(target, shared)
          AtomicFile.writeString(target, "newer")
          Files.getPosixFilePermissions(target) shouldBe shared
        else AtomicFile.writeString(target, "newer")
        read(target) shouldBe "newer"
      }

  describe("AtomicFile.write, when writing fails part-way"):

    it("leaves the original untouched and removes its temporary file"):
      withDir { dir =>
        val target = dir.resolve("Plant.json")
        Files.writeString(target, "the only copy", StandardCharsets.UTF_8)
        val thrown = intercept[IOException] {
          AtomicFile.write(target) { out =>
            out.write("half a docu".getBytes(StandardCharsets.UTF_8))
            throw IOException("No space left on device")
          }
        }
        thrown.getMessage shouldBe "No space left on device"
        read(target) shouldBe "the only copy"
        names(dir) shouldBe Set("Plant.json")
      }

    it("does not create the target when there was none"):
      withDir { dir =>
        val target = dir.resolve("Plant.json")
        intercept[IOException](AtomicFile.write(target)(_ => throw IOException("disk full")))
        names(dir) shouldBe empty
      }

    it("leaves nothing behind when the target cannot be replaced"):
      withDir { dir =>
        val target = dir.resolve("Plant.json")
        Files.createDirectories(target.resolve("occupied"))
        an[IOException] should be thrownBy AtomicFile.writeString(target, "new")
        Files.isDirectory(target.resolve("occupied")) shouldBe true
        names(dir) shouldBe Set("Plant.json")
      }

  // F_0031 — a generate run wrote file by file, so a failure left some files new and some old.
  describe("AtomicFile.writeAll"):

    it("replaces and creates every file, and leaves nothing beside them"):
      withDir { dir =>
        val (a, b) = (dir.resolve("a.st"), dir.resolve("b.st"))
        Files.writeString(a, "A1", StandardCharsets.UTF_8)
        AtomicFile.writeAll(Vector(a -> "A2", b -> "B2"))
        (read(a), read(b)) shouldBe ("A2", "B2")
        names(dir) shouldBe Set("a.st", "b.st")
      }

    it("changes nothing when one target cannot be a file"):
      withDir { dir =>
        val (a, b, c) = (dir.resolve("a.st"), dir.resolve("b.st"), dir.resolve("c.st"))
        Files.writeString(a, "A1", StandardCharsets.UTF_8)
        Files.createDirectory(c)
        an[IOException] should be thrownBy AtomicFile.writeAll(Vector(a -> "A2", b -> "B2", c -> "C2"))
        read(a) shouldBe "A1"
        names(dir) shouldBe Set("a.st", "c.st")
      }

    it("changes nothing when one target is read-only"):
      withDir { dir =>
        val (a, b) = (dir.resolve("a.st"), dir.resolve("b.st"))
        Vector(a, b).foreach(Files.writeString(_, "old", StandardCharsets.UTF_8))
        b.toFile.setReadOnly() shouldBe true
        val result = scala.util.Try(AtomicFile.writeAll(Vector(a -> "A2", b -> "B2")))
        b.toFile.setWritable(true)
        result.failed.toOption.getOrElse(fail("should refuse")) shouldBe an[IOException]
        (read(a), read(b)) shouldBe ("old", "old")
        names(dir) shouldBe Set("a.st", "b.st")
      }

    // Windows refuses to move a file another program has open: the replacements already made are
    // undone. Elsewhere the move succeeds, and so does the run.
    it("puts back what it replaced when a later file cannot be"):
      withDir { dir =>
        val (a, b, c) = (dir.resolve("a.st"), dir.resolve("b.st"), dir.resolve("c.st"))
        Files.writeString(a, "A1", StandardCharsets.UTF_8)
        Files.writeString(c, "C1", StandardCharsets.UTF_8)
        val held   = java.io.FileInputStream(c.toFile)
        val result = try scala.util.Try(AtomicFile.writeAll(Vector(a -> "A2", b -> "B2", c -> "C2"))) finally held.close()
        if result.isFailure then
          (read(a), read(c)) shouldBe ("A1", "C1")
          names(dir) shouldBe Set("a.st", "c.st")
        else (read(a), read(b), read(c)) shouldBe ("A2", "B2", "C2")
        result.isFailure shouldBe System.getProperty("os.name").startsWith("Windows")
      }

  describe("AtomicFile.copy"):

    it("replaces the target with the source's bytes and keeps the source"):
      withDir { dir =>
        val source = dir.resolve("import.json")
        val target = dir.resolve("Plant.json")
        Files.writeString(source, "imported", StandardCharsets.UTF_8)
        Files.writeString(target, "before", StandardCharsets.UTF_8)
        AtomicFile.copy(source, target)
        read(target) shouldBe "imported"
        read(source) shouldBe "imported"
        names(dir) shouldBe Set("import.json", "Plant.json")
      }

  describe("the writers that hold a project's only copy"):

    it("ProjectFolder.save replaces the model and both sidecars and leaves no temporary file"):
      withDir { root =>
        val dir = root.resolve("Plant")
        val Right(project) = ProjectFolder.createNew(dir): @unchecked
        GenerationStore.write(dir, GenerationManifest(Vector(GeneratedArtifact("x", "h"))))
        ProjectFolder.save(dir, project, LayoutSidecar(folds = Map("cells" -> true))) shouldBe Right(())
        names(dir) shouldBe Set("Plant.json", ".sigma", "assets", "exports")
        names(dir.resolve(".sigma")) shouldBe Set("layout.json", "generated.json")
        LayoutStore.read(dir).folds shouldBe Map("cells" -> true)
        GenerationStore.read(dir).entries.map(_.path) shouldBe Vector("x")
      }

    it("ProjectFolder.save reports a model it cannot replace and keeps the old layout"):
      withDir { root =>
        val dir = root.resolve("Plant")
        val Right(project) = ProjectFolder.createNew(dir): @unchecked
        ProjectFolder.save(dir, project, LayoutSidecar(folds = Map("cells" -> true))) shouldBe Right(())
        // A directory where the model file should be: the move over it fails.
        Files.delete(ProjectFolder.projectFile(dir))
        Files.createDirectories(ProjectFolder.projectFile(dir).resolve("occupied"))
        ProjectFolder.save(dir, project, LayoutSidecar.empty) shouldBe a[Left[?, ?]]
        LayoutStore.read(dir).folds shouldBe Map("cells" -> true)
        names(dir).filter(_.endsWith(".tmp")) shouldBe empty
      }
