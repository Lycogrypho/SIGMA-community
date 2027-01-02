package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.testkit.CmBatchedLayoutFixture.*

/** SIGMA F_0011 — the batched control-module layout: one record array and one `FOR` scan per type in
  * ST and SCL, every record spelled through one definition, and indices that hold still across
  * regenerations (SIGMA DesignNotes §5.62). */
class CmBatchedLayoutSpec extends AnyFunSpec with Matchers:

  describe("CmSlots"):

    it("starts a fresh layout in identifier order"):
      CmSlots.assign(Map.empty, Map(CmType.DO -> Vector("B", "A"))).entries(CmType.DO) shouldBe
        Vector(1 -> Some("A"), 2 -> Some("B"))

    it("keeps every module at its index, appends a new one and leaves a removed one's slot spare"):
      val before = Map(CmType.DO -> Vector(Some("A"), Some("B"), Some("C")))
      CmSlots.assign(before, Map(CmType.DO -> Vector("C", "A", "AA"))).entries(CmType.DO) shouldBe
        Vector(1 -> Some("A"), 2 -> None, 3 -> Some("C"), 4 -> Some("AA"))

    it("drops a type that has no module left"):
      CmSlots.assign(Map(CmType.AI -> Vector(Some("X"))), Map(CmType.DO -> Vector("A"))).size(CmType.AI) shouldBe 0

    it("reads back what it renders, spares included"):
      val slots = CmSlots(Map(CmType.DO -> Vector(Some("A"), None, Some("C")), CmType.AI -> Vector(Some("X"))))
      CmSlots.parse(slots.render) shouldBe slots.slots

    it("ignores malformed lines and keeps the first slot of a module named twice"):
      val parsed = CmSlots.parse("# c\nDO 1 A\nnonsense\nXX 2 B\nDO x C\nDO 2 A\nDO 3 B\n")
      CmSlots.assign(parsed, Map(CmType.DO -> Vector("A", "B"))).entries(CmType.DO) shouldBe
        Vector(1 -> Some("A"), 2 -> None, 3 -> Some("B"))

    // SIGMA F_0124 — a hand-edited index far past the file once built an array that size.
    it("ignores an index beyond the file's rows plus the modules there are now"):
      CmSlots.parse("DO 50000000 A\nDO 1 B\n") shouldBe Map(CmType.DO -> Vector(Some("B")))
      CmSlots.parse("DO 2147483647 A\n") shouldBe Map.empty
      CmSlots.parse("DO 1 A\nDO 3 C\n", Map(CmType.DO -> 1)) shouldBe
        Map(CmType.DO -> Vector(Some("A"), None, Some("C")))

  describe("CmLayout.select"):

    it("is per instance when none is asked for"):
      CmLayout.select(StGenerator, "st", None) shouldBe Right(CmLayout.PerInstance)

    it("gives ST the batched layout"):
      CmLayout.select(StGenerator, "st", Some("batched")) shouldBe Right(CmLayout.Batched)

    it("refuses an unknown layout"):
      CmLayout.select(StGenerator, "st", Some("arrays")).left.toOption.get should include ("unknown")

  describe("per instance"):

    it("emits no layout file, and the default overload is the per-instance one"):
      StGenerator.generate(project).map(_.path).exists(_.endsWith(CmSlots.FileName)) shouldBe false
      StGenerator.generate(project, GenerateOptions()) shouldBe StGenerator.generate(project)

  describe("ST, batched"):

    val files = StGenerator.generate(project, batched())

    it("declares one array per type with a named index constant per module"):
      val cm = at(files, "cm_do.st")
      cm should include ("CM_DO_Recs : ARRAY[1..2] OF CM_DO := [")
      cm should include ("IDX_XV_01 : INT := 1;")
      cm should include ("IDX_XV_02 : INT := 2;")
      cm should include ("(Config_Tag := 'XV-01', Config_Desc := 'Inlet', Config_ChannelAddr := ''),  (* 1: XV_01 *)")

    it("scans each array with one FB instance in a FOR loop, an input's with the tick"):
      at(files, "cm_do.st") should include ("FOR i := 1 TO 2 DO\n    FB_CM(rec := CM_DO_Recs[i]);\nEND_FOR;")
      at(files, "cm_ai.st") should include ("FB_CM(rec := CM_AI_Recs[i], Tick_1s := Tick_1s);")
      at(files, "cm_do.st") should not include "FB_XV_01"

    it("spells the interlock, the I/O mapping, the commands and the condition reads by index"):
      at(files, "cm_do.st") should include ("CM_DO_Recs[IDX_XV_01].Val_Interlock := NOT ((CM_AI_Recs[IDX_LT_01].Val_Act > 10.0));")
      at(files, "cm_do.st") should include ("XV_01_Q := CM_DO_Recs[IDX_XV_01].Val_Act;")
      at(files, "cm_di.st") should include ("CM_DI_Recs[IDX_LSH_01].Val_Raw := LSH_01_I;")
      val emFb = at(files, "em_U_01_EM_01.st")
      emFb should include ("CM_DO_Recs[IDX_XV_01].Commands_AutoIn")
      emFb should include ("CM_AO_Recs[IDX_SP_01].Val_AutoIn")

    it("leaves no record named the per-instance way anywhere — every site goes through one spelling"):
      val ids = Vector("LT_01", "LSH_01", "XV_01", "SP_01", "XV_02")
      files.filter(_.path.endsWith(".st")).foreach { f =>
        ids.foreach(id => withClue(s"${f.path}: ") { f.content should not include regex (s"(?<![\\w\\[])$id\\.") })
      }

    it("writes the layout beside the code"):
      at(files, s"st/Cell/${CmSlots.FileName}") should include ("DO 2 XV_02")

  describe("regeneration"):

    it("keeps a module's index when one before it is removed, leaving the slot spare"):
      val first    = StGenerator.generate(project, batched())
      val layout   = at(first, CmSlots.FileName)
      val noInlet  = project.copy(cells = project.cells.map(c => c.copy(units = c.units.map(u => u.copy(
        equipmentModules = u.equipmentModules.map(e => e.copy(
          controlModules = e.controlModules.filterNot { case p: PrimitiveCM => p.tag == xv; case _ => false },
          states = Vector.empty)))))))
      val second = StGenerator.generate(noInlet, batched(p => Option.when(p == s"st/Cell/${CmSlots.FileName}")(layout)))
      val cm     = at(second, "cm_do.st")
      cm should include ("IDX_XV_02 : INT := 2;")
      cm should include ("(Config_Tag := ''),  (* 1: spare *)")
      cm should include ("CM_DO_Recs : ARRAY[1..2] OF CM_DO")
