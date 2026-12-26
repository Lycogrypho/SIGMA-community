package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject

class GeneratorSpec extends AnyFunSpec with Matchers:

  // ── GeneratedFile ──────────────────────────────────────────────────────────

  describe("GeneratedFile"):

    it("holds path and content"):
      val f = GeneratedFile("docs/tank.md", "# Tank")
      f.path    shouldBe "docs/tank.md"
      f.content shouldBe "# Tank"

    it("is equal when path and content match"):
      GeneratedFile("a.st", "x") shouldBe GeneratedFile("a.st", "x")

    it("is not equal when path differs"):
      GeneratedFile("a.st", "x") should not equal GeneratedFile("b.st", "x")

    it("is not equal when content differs"):
      GeneratedFile("a.st", "x") should not equal GeneratedFile("a.st", "y")

  // ── Generator trait ────────────────────────────────────────────────────────

  private val emptyProject = SigmaProject(cells = Vector.empty)

  describe("Generator trait"):

    it("can be implemented as an anonymous class"):
      val gen: Generator = new Generator:
        def generate(project: SigmaProject): Vector[GeneratedFile] =
          Vector(GeneratedFile("hello.txt", "world"))

      val result = gen.generate(emptyProject)
      result.size         shouldBe 1
      result.head.path    shouldBe "hello.txt"
      result.head.content shouldBe "world"

    it("can produce multiple files"):
      val gen: Generator = new Generator:
        def generate(project: SigmaProject): Vector[GeneratedFile] =
          Vector(
            GeneratedFile("a.md", "# A"),
            GeneratedFile("b.st", "PROGRAM B END_PROGRAM")
          )

      gen.generate(emptyProject).size shouldBe 2

    it("can produce an empty file list"):
      val gen: Generator = new Generator:
        def generate(project: SigmaProject): Vector[GeneratedFile] = Vector.empty

      gen.generate(emptyProject) shouldBe empty

    it("receives the SigmaProject and can read its fields"):
      val proj = SigmaProject(cells = Vector.empty, sigmaVersion = "test-1.0")
      val gen: Generator = new Generator:
        def generate(project: SigmaProject): Vector[GeneratedFile] =
          Vector(GeneratedFile("version.txt", project.sigmaVersion))

      gen.generate(proj).head.content shouldBe "test-1.0"

  // ── Generator.source (SIGMA F_0095 step 5) ─────────────────────────────────────────────

  describe("Generator.source"):

    val withAc = SigmaProject(cells = Vector(ProcessCell("C", "c", Vector(ProcessUnit("U1", "u",
      ConditionCatalog(Map.empty), Vector(EquipmentModule("EM-01", "skid",
        controlModules = Vector(PrimitiveCM(CmType.AC, Tag("AC-01"), "ctl")))),
      Phases(PhaseModelKind.StateMachine, Vector.empty))))))

    // SIGMA F_0096 — SIGMA F_0095's refusal is gone: every backend emits the controller.
    it("gives a backend that emits code a project with an advanced controller, flattened"):
      Generator.source(StGenerator, withAc) shouldBe withAc.flattenAll.left.map(_.map(_.message))

    it("gives the Scala export the project as authored, controller included"):
      Generator.source(ScalaDslGenerator, withAc) shouldBe Right(withAc)

    // The class shape's configuration is not in the M35 fixture, whose round trip covers a module's.
    it("exports a class shape's advanced-controller configuration"):
      val id    = AcId.random()
      val shape = CmShape(CmType.AC, "$ac", "ctl", ac = Some(AcConfig(id, "mpc", "edge-1",
        outputs = Vector(AcOutput("P1", CmRef(Tag("$pump")))))))
      val p     = emptyProject.copy(classes = ClassCatalog(emClasses = Map("Skid" -> EmClass("skid", controlModules = Vector(shape)))))
      ScalaDslGenerator.generate(p).head.content should include(
        s""".copy(ac = Some(AcConfig(AcId(java.util.UUID.fromString("$id")), "mpc", "edge-1", 1, 1.0, Vector(), Vector(), """ +
          """Vector(AcOutput("P1", CmRef(Tag("$pump")), "", AcRange(0.0, 100.0), 0.0, AcRange(0.0, 100.0), 0.0)), Map.empty)))""")

    it("gives every other project, flattened"):
      Generator.source(StGenerator, emptyProject) shouldBe Right(emptyProject)
