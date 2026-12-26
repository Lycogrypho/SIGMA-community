package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.cli.{Main, Validate}
import it.grypho.scala.sigma.persistence.{Codecs, Migration, SigmaProject}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}

/** M6 exit criterion — verifies the four deliverables that close milestone 6:
  *
  *   1. The assembled fat-JAR is present (skipped when not built).
  *   2. XML round-trip is lossless on the full reference tank project.
  *   3. The migration scaffold handles V1→V1 JSON identity.
  *   4. `sigma validate` exits 0 (no errors) on a valid project file.
  *   5. The CLI help text documents the `validate` command.
  */
class M6ExitCriterionSpec extends AnyFunSpec with Matchers:

  // Version-independent since SIGMA F_0038 (`assemblyOutputPath` in build.sbt).
  private val jarPath = Paths.get("cli", "target", "sigma.jar")

  private val project = SigmaProject(cells = Vector(ReferenceProjectExtended.tank))

  private def captureOut(body: => Unit): String =
    val baos = new ByteArrayOutputStream()
    val ps   = new PrintStream(baos, true, "UTF-8")
    Console.withOut(ps)(body)
    ps.flush()
    baos.toString("UTF-8")

  // ── 1. Fat-JAR present ────────────────────────────────────────────────────

  describe("M6 — fat-JAR"):

    it("sigma.jar is present at cli/target/sigma.jar (skipped when absent)"):
      assume(Files.exists(jarPath), "sigma.jar not built — run `sbt cli/assembly` first")
      Files.size(jarPath) should be > 0L

  // ── 2. XML round-trip on the reference project ───────────────────────────

  describe("M6 — XML round-trip on ReferenceProjectExtended.tank"):

    it("encodeXml / decodeXml is lossless"):
      SigmaProject.decodeXml(SigmaProject.encodeXml(project)) shouldBe Right(project)

    it("decoded project has the same number of cells"):
      val decoded = SigmaProject.decodeXml(SigmaProject.encodeXml(project)).toOption.get
      decoded.cells.size shouldBe project.cells.size

    it("decoded project preserves the condition catalog"):
      val origCatalog    = project.cells.head.units.head.conditions.byName.keySet
      val decodedCatalog = SigmaProject.decodeXml(SigmaProject.encodeXml(project))
                             .toOption.get.cells.head.units.head.conditions.byName.keySet
      decodedCatalog shouldBe origCatalog

  // ── 3. Migration scaffold — V1→V1 JSON identity ──────────────────────────

  describe("M6 — Migration.migrateJson on a freshly encoded project"):

    // `encode` stamps CurrentFormatVersion, so migrating to that same version is
    // the identity case. Written against the constant rather than a literal, so
    // the next bump does not silently turn this into a cross-version test.
    it("migrating to the version just written is identity"):
      import Codecs.given
      val json = SigmaProject.encode(project)
      Migration.migrateJson(json) shouldBe Right(json)
      Migration.migrateJson(json, toVersion = SigmaProject.CurrentFormatVersion) shouldBe Right(json)

    // The scaffold's real job since M35.2: an older document is brought forward.
    it("a V1 document migrates forward to the current version"):
      import Codecs.given
      // Named group, because a numbered one followed by a digit (`$11`) is read
      // as group eleven. Keeping the original spacing matters: the assertion is
      // that migration rewrites *only* the number.
      val v1 = SigmaProject.encode(project).replaceFirst(
        """(?<prefix>"sigmaFormatVersion"\s*:\s*)\d+""", "${prefix}1")
      Migration.migrateJson(v1) shouldBe Right(SigmaProject.encode(project))

  // ── 4. sigma validate exits 0 on a valid project file ───────────────────

  describe("M6 — sigma validate on ReferenceProjectExtended.tank"):

    it("Validate.run returns 0 (no errors) on the encoded project"):
      import Codecs.given
      val json = SigmaProject.encode(project, indent = 2)
      val tmp  = Files.createTempFile("m6-exit-criterion", ".sigma")
      try
        Files.writeString(tmp, json, StandardCharsets.UTF_8)
        val rc  = captureOut(Validate.run(Array(tmp.toString)))
        Validate.run(Array(tmp.toString)) shouldBe 0
      finally Files.deleteIfExists(tmp)

    it("Validate.run output contains OK and does not contain ERROR"):
      import Codecs.given
      val json = SigmaProject.encode(project, indent = 2)
      val tmp  = Files.createTempFile("m6-exit-criterion-out", ".sigma")
      try
        Files.writeString(tmp, json, StandardCharsets.UTF_8)
        val out = captureOut(Validate.run(Array(tmp.toString)))
        out should include("[validate] OK")
        out should not include "[validate] ERROR"
      finally Files.deleteIfExists(tmp)

  // ── 5. CLI help text documents the validate command ──────────────────────

  describe("M6 — CLI help text"):

    it("Main.helpText includes 'validate'"):
      Main.helpText should include("validate")

    it("Main.helpText includes 'generate'"):
      Main.helpText should include("generate")

    it("Main.helpText includes 'smoke-check'"):
      Main.helpText should include("smoke-check")
