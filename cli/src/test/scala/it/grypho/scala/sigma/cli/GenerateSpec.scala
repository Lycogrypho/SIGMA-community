package it.grypho.scala.sigma.cli

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import java.nio.file.Files
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.{MarkdownGenerator, ScalaDslGenerator, StGenerator}
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.testkit.GenerateFixture.*

/** The `sigma generate` command.
  */
class GenerateSpec extends AnyFunSpec with Matchers:

  // ── --platform dispatch: file system assertions ───────────────────────────

  describe("generate --platform st"):

    it("produces globals.st in st/test_cell/"):
      withTempSetup { (tmpDir, proj) =>
        val out = tmpDir.resolve("out").toString
        Main.run(Array("generate", proj.toString, "--platform", "st", "--out", out))
        Files.exists(tmpDir.resolve("out/st/test_cell/globals.st")) shouldBe true
      }

    it("produces an em_ file in st/test_cell/"):
      withTempSetup { (tmpDir, proj) =>
        val out = tmpDir.resolve("out").toString
        Main.run(Array("generate", proj.toString, "--platform", "st", "--out", out))
        val dir = tmpDir.resolve("out/st/test_cell")
        Files.list(dir).anyMatch(_.getFileName.toString.startsWith("em_")) shouldBe true
      }

    it("produces a phase_ file in st/test_cell/"):
      withTempSetup { (tmpDir, proj) =>
        val out = tmpDir.resolve("out").toString
        Main.run(Array("generate", proj.toString, "--platform", "st", "--out", out))
        val dir = tmpDir.resolve("out/st/test_cell")
        Files.list(dir).anyMatch(_.getFileName.toString.startsWith("phase_")) shouldBe true
      }

  // SIGMA F_0202 — the run's notes, printed beside the files it wrote.
  describe("generate with no AIACE contract installed"):

    def printed(project: SigmaProject): (Int, Vector[String]) =
      val dir = Files.createTempDirectory("sigma-gen-no-contract")
      val buf = java.io.ByteArrayOutputStream()
      try
        val code = AcContractPort.using(AcContractPort.Open)(Console.withOut(buf)(
          Generate.emit(project, None, "st", dir, force = false, None, "generate")))
        (code, buf.toString(java.nio.charset.StandardCharsets.UTF_8).linesIterator.toVector)
      finally deleteRecursive(dir)

    it("notes it once for a project that runs a CM_AC, and not for one that runs none"):
      val ac = AcConfig(identity = AcId(java.util.UUID.fromString("0b6f1d2e-3c4a-4e5f-8a9b-1c2d3e4f5a6b")),
        kind = "house-kind", aca = "edge-1", ts = 2,
        inputs = Vector(AcInput("L", CmRef(Tag("LT-01")), "%", range = AcRange(0, 100))),
        outputs = Vector(AcOutput("S", CmRef(Tag("SC-01")), "%", AcRange(10, 90), rate = 5.0, AcRange(40, 60), 0.5)))
      val modules = Vector(PrimitiveCM(CmType.AI, Tag("LT-01"), "level"), PrimitiveCM(CmType.AO, Tag("SC-01"), "speed"))
      def project(cms: Vector[PrimitiveCM]) = SigmaProject(cells = Vector(ProcessCell("A", "a", Vector(
        ProcessUnit("U-01", "u", ConditionCatalog(Map.empty), Vector(EquipmentModule("EM-01", "skid", controlModules = cms)),
          Phases(PhaseModelKind.StateMachine, Vector.empty))))), acas = Vector(AcaInstance("edge-1")))
      val (code, lines) = printed(project(modules :+ PrimitiveCM(CmType.AC, Tag("AC-01"), "ctl", ac = Some(ac))))
      code shouldBe 0
      lines.filter(_.contains("NOTE:")) shouldBe Vector(s"[generate] NOTE: ${AcContractPort.Absent}")
      printed(project(modules))._2.filter(_.contains("NOTE:")) shouldBe empty

  describe("generate default platform"):

    it("defaults to st and produces globals.st when --platform is omitted"):
      withTempSetup { (tmpDir, proj) =>
        val out = tmpDir.resolve("out").toString
        Main.run(Array("generate", proj.toString, "--out", out))
        Files.exists(tmpDir.resolve("out/st/test_cell/globals.st")) shouldBe true
      }

  // ── --cm-layout (SIGMA F_0011) ──────────────────────────────────────────────────

  describe("generate --cm-layout"):

    it("batched writes each type's array and the layout file beside it"):
      withTempSetup { (tmpDir, proj) =>
        val out = tmpDir.resolve("out")
        Main.run(Array("generate", proj.toString, "--platform", "st", "--out", out.toString, "--cm-layout", "batched")) shouldBe 0
        Files.readString(out.resolve("st/test_cell/cm_ai.st")) should include ("CM_AI_Recs : ARRAY[1..1] OF CM_AI")
        Files.readString(out.resolve("st/test_cell/cm_layout.txt")) should include ("AI 1 TT_01")
      }

    it("refuses an unknown layout"):
      withTempSetup { (tmpDir, proj) =>
        Main.run(Array("generate", proj.toString, "--out", tmpDir.resolve("out").toString, "--cm-layout", "arrays")) shouldBe 1
      }

  // ── Error handling ─────────────────────────────────────────────────────────

  describe("generate error handling"):

    // Through Main.run, not Main.main: since SIGMA F_0037 an error is exit code 1, and
    // Main.main would sys.exit with it — ending this (unforked) test JVM.
    it("answers exit code 1 when the project file is missing"):
      Main.run(Array("generate", "/no/such/file.sigma")) shouldBe 1

    it("answers exit code 1 when no project file argument is given"):
      Main.run(Array("generate")) shouldBe 1

    // SIGMA F_0125 — it fell back to st with a warning and exited 0, so a typo emitted the wrong code.
    it("refuses an unknown platform with exit code 1, writing nothing"):
      withTempSetup { (tmpDir, proj) =>
        val out = tmpDir.resolve("out")
        Main.run(Array("generate", proj.toString, "--platform", "mqtt", "--out", out.toString)) shouldBe 1
        Files.exists(out) shouldBe false
      }

    it("--help prints help and answers exit code 0"):
      Main.run(Array("generate", "--help")) shouldBe 0

  // ── the installed platforms (SIGMA F_0125) ─────────────────────────────────────────

  describe("the installed platforms"):

    it("give each name its backend"):
      generatorOf("st")       shouldBe Right(StGenerator)
      generatorOf("markdown") shouldBe Right(MarkdownGenerator)
      generatorOf("scala")    shouldBe Right(ScalaDslGenerator)

  // ── generateHelpText ──────────────────────────────────────────────────────

  describe("Generate.generateHelpText"):

    it("documents --platform flag"):
      Generate.generateHelpText should include("--platform")

    it("documents --out flag"):
      Generate.generateHelpText should include("--out")

    it("lists st platform"):
      Generate.generateHelpText should include("st")
