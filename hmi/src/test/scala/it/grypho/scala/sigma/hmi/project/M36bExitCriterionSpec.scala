package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.persistence.{PlatformConfig, PlcConfig, SigmaProject}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M36b exit criterion — the addressing job can be done from the HMI.
  *
  * Four claims, one per risk the milestone actually carried:
  *
  *   - **The regex and the predicate agree.** Shipping the grammar as data is
  *     the one genuinely new idea here, and its failure mode is silent: the
  *     screen would accept what `Validate` rejects, and the disagreement would
  *     surface in generated PLC code rather than on screen.
  *   - **The screen lists exactly what validation demands**, so no project can
  *     report an unbound tag the table offers no row for.
  *   - **A CSV round trip is the identity** on a fully addressed project.
  *   - **A preview mutates nothing**, and the apply then performs it.
  */
class M36bExitCriterionSpec extends AnyFunSpec with Matchers:

  // Deliberately awkward: an inner EM, a composite, and a condition-only tag —
  // the three shapes that have each produced a bug when a consumer walked the
  // model carelessly (SIGMA §1.14, §1.15, §1.16).
  private val level    = Tag("LT-01")
  private val valveCmd = Tag("XV-01-cmd")
  private val valveFb  = Tag("XV-01-fb")
  private val innerTag = Tag("PT-02")
  private val condOnly = Tag("PS-99")

  private val project: SigmaProject =
    val inner = EquipmentModule("pump01", "pump",
      controlModules = Vector(PrimitiveCM(CmType.AI, innerTag, "Inner")))
    val outer = EquipmentModule("arbiter", "arbiter",
      controlModules = Vector(
        PrimitiveCM(CmType.AI, level, "Level"),
        CM_V2S(valveCmd, valveFb, "Inlet valve")
      ),
      equipmentModules = Vector(inner))
    SigmaProject(
      cells    = Vector(ProcessCell("cell1", "Primary", Vector(ProcessUnit(
        "U-01", "Mix tank",
        ConditionCatalog(Map("guard" -> Condition.Status(condOnly))),
        Vector(outer),
        Phases(PhaseModelKind.StateMachine, Vector.empty)
      )))),
      platform = Some(PlatformConfig(plc = Some(PlcConfig("Siemens TIA", ""))))
    )

  private def addressed: SigmaProject =
    ProjectDto.toIoMap(project).rows.zipWithIndex.foldLeft(project) { case (p, (r, i)) =>
      ProjectMutations.setIoAddress(p, r.tag, s"%IW$i").getOrElse(fail(s"could not bind ${r.tag}"))
    }

  describe("M36b — the shipped grammar"):

    // The whole risk of SIGMA DesignNotes §5.26, asserted directly: one address set,
    // graded both ways, compared. If these ever diverge the screen becomes a
    // liar, and nothing else in the suite would notice.
    it("grades an address identically through the DTO pattern and through Validate"):
      val pattern = ProjectDto.toIoMap(project).pattern.getOrElse(fail("expected a pattern"))
      val grammar = project.addressGrammar.getOrElse(fail("expected a grammar"))
      val samples = Seq(
        "%IW100", "%I0.0", "%DB1.DBX0.0", "%DB7.DBW2", "%QX1.2",
        "Local:1:I.Data[0]", "", "nonsense", "%%IW1", "%IW", "IW100"
      )
      for s <- samples do
        withClue(s"'$s': "):
          s.matches(pattern) shouldBe grammar.isValid(IOAddress(s))

    it("offers no pattern for an unrecognised brand, so nothing is graded rather than everything rejected"):
      val unknown = project.copy(platform = Some(PlatformConfig(plc = Some(PlcConfig("in-house", "")))))
      ProjectDto.toIoMap(unknown).pattern shouldBe None
      ProjectMutations.setIoAddress(unknown, level.value, "anything at all") shouldBe a[Right[?, ?]]

  describe("M36b — the screen covers the job"):

    // If this fails, a project can be invalid in a way the UI cannot fix.
    it("lists exactly the tags Validate demands an address for"):
      val listed  = ProjectDto.toIoMap(project).rows.map(_.tag).toSet
      val unbound = Validate.ioMap(project.cells, IoMaps())
        .left.getOrElse(Nil).collect { case ValidationError.UnboundTag(t, _) => t }.toSet
      listed shouldBe unbound

    it("includes the inner EM's tag, both composite channels and the condition tag"):
      val listed = ProjectDto.toIoMap(project).rows.map(_.tag)
      listed should contain allOf (innerTag.value, valveCmd.value, valveFb.value, condOnly.value)

    it("reaches a fully addressed project that validates"):
      addressed.validate shouldBe a[Right[?, ?]]

  describe("M36b — CSV exchange"):

    it("round-trips a fully addressed project unchanged"):
      val before = ProjectDto.toIoMap(addressed).rows
      val reread = IoImport.apply(project, IoCsv.parse(IoCsv.render(before)).getOrElse(fail()))
        .getOrElse(fail("import should apply"))
      ProjectDto.toIoMap(reread).rows shouldBe before

    it("exports every tag, so the sheet is a work list rather than a summary"):
      val rows = ProjectDto.toIoMap(project).rows
      IoCsv.render(rows).linesIterator.size shouldBe rows.size + 1

    // M34: an export is a project artefact and lives under exports/. The CSV is
    // no exception just because its destination is someone's inbox — a sheet
    // that cannot be found beside the model cannot be diffed against the next
    // revision of itself either.
    it("writes the sheet into the project, creating exports/ if needed"):
      val dir = java.nio.file.Files.createTempDirectory("sigma-m36b")
      try
        val target = dir.resolve("exports").resolve("Plant-iomap.csv")
        ProjectMutations.exportIoCsv(addressed, target) shouldBe Right(target)
        java.nio.file.Files.exists(target) shouldBe true
        val text = java.nio.file.Files.readString(target)
        text.linesIterator.next() shouldBe IoCsv.Header
        IoCsv.parse(text).getOrElse(fail()).map(_.tag) shouldBe
          ProjectDto.toIoMap(addressed).rows.map(_.tag)
      finally
        java.nio.file.Files.walk(dir).sorted(java.util.Comparator.reverseOrder())
          .forEach(p => java.nio.file.Files.deleteIfExists(p))

  describe("M36b — import previews before it applies"):

    it("reports a conflict without mutating, and the apply then performs it"):
      val bound = ProjectMutations.setIoAddress(project, level.value, "%IW100").getOrElse(fail())
      val sheet = Vector(IoImportRowNode(level.value, "%IW200"))

      val preview = IoImport.preview(bound, sheet)
      preview.rows.head.verdict shouldBe IoImportVerdict.Overwrite
      preview.rows.head.current shouldBe "%IW100"
      withClue("preview must not touch the project: "):
        bound.ioMap.flatMap(_.get("cell1", level)).map(_.value) shouldBe Some("%IW100")

      val applied = IoImport.apply(bound, sheet).getOrElse(fail())
      applied.ioMap.flatMap(_.get("cell1", level)).map(_.value) shouldBe Some("%IW200")

    it("never invents a tag the project does not have"):
      val applied = IoImport.apply(project, Vector(IoImportRowNode("GHOST-01", "%IW1"))).getOrElse(fail())
      applied.ioMap.getOrElse(IoMaps()).entries shouldBe empty
