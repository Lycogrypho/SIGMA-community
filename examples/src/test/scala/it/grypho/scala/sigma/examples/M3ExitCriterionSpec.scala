package it.grypho.scala.sigma.examples

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** M3 exit criterion: [[ReferenceProjectExtended.tank]] produces both a
  * human-readable Markdown design document and syntactically correct
  * IEC 61131-3 Structured Text via [[MarkdownGenerator]] and [[StGenerator]].
  */
class M3ExitCriterionSpec extends AnyFunSpec with Matchers:

  private val project   = SigmaProject(cells = Vector(ReferenceProjectExtended.tank))
  private val mdFiles   = MarkdownGenerator.generate(project)
  private val stFiles   = StGenerator.generate(project)

  private def mdContent(cellName: String): String =
    mdFiles.find(_.path == s"docs/$cellName.md")
      .getOrElse(fail(s"MD file not found for $cellName")).content

  private def stFile(cellName: String, filename: String): String =
    stFiles.find(_.path == s"st/$cellName/$filename")
      .getOrElse(fail(s"ST file not found: st/$cellName/$filename")).content

  // ── Markdown output ───────────────────────────────────────────────────────

  describe("MarkdownGenerator on tank_cell"):

    it("produces one MD file for tank_cell at docs/tank_cell.md"):
      mdFiles.size shouldBe 1
      mdFiles.head.path shouldBe "docs/tank_cell.md"

    it("contains H3 EM headings for all three equipment modules"):
      val md = mdContent("tank_cell")
      md should include("### EM: EM-01-01 — Heater")
      md should include("### EM: EM-01-02 — mixing")
      md should include("### EM: EM-01-03 — Tank")

    it("contains H4 phase headings for all three phases"):
      val md = mdContent("tank_cell")
      md should include("#### Phase: fill")
      md should include("#### Phase: preparation")
      md should include("#### Phase: production")

    it("contains H2 unit heading"):
      mdContent("tank_cell") should include("## Unit: TK-01")

  // ── ST globals ────────────────────────────────────────────────────────────

  describe("StGenerator globals on tank_cell"):

    it("globals.st path follows st/{cellName}/globals.st"):
      stFiles.map(_.path) should contain("st/tank_cell/globals.st")

    it("globals.st contains TT_01_01_01_I declared as REAL input glue (AI)"):
      stFile("tank_cell", "globals.st") should include("TT_01_01_01_I : REAL")

    it("globals.st contains HT_01_01_01_Q declared as BOOL output glue (DO)"):
      stFile("tank_cell", "globals.st") should include("HT_01_01_01_Q : BOOL")

    it("globals.st contains M_01_02_01_Q declared as REAL output glue (AO)"):
      stFile("tank_cell", "globals.st") should include("M_01_02_01_Q : REAL")

  // ── ST EM function blocks ─────────────────────────────────────────────────

  describe("StGenerator EM function blocks on tank_cell"):

    // SIGMA F_0110 — an EM's file and block carry its unit, TK-01.
    it("heater EM file path: st/tank_cell/em_TK_01_EM_01_01.st"):
      stFiles.map(_.path) should contain("st/tank_cell/em_TK_01_EM_01_01.st")

    it("heater EM FB is named FB_TK_01_EM_01_01"):
      stFile("tank_cell", "em_TK_01_EM_01_01.st") should include("FUNCTION_BLOCK FB_TK_01_EM_01_01")

    it("heater EM FB contains the heating state (index 0)"):
      stFile("tank_cell", "em_TK_01_EM_01_01.st") should include("0:  (* heating *)")

    it("heater EM FB contains the off state (index 1)"):
      stFile("tank_cell", "em_TK_01_EM_01_01.st") should include("1:  (* off *)")

    // SIGMA F_0044 — the command is guarded by "Level over minimum", so the heater follows the
    // guard; SIGMA F_0004 step 4 — which reads the tank's `Min level` from its RETAIN variable;
    // SIGMA F_0070 — and the level transmitter's effective value, not its record.
    it("heater EM FB commands HT_01_01_01 in the heating state through its guard"):
      stFile("tank_cell", "em_TK_01_EM_01_01.st") should include(
        "HT_01_01_01.Commands_AutoIn := (LT_01_03_01.Val_Eff > TK_01_EM_01_03_Min_level);")

  // ── ST Phase function blocks ──────────────────────────────────────────────

  describe("StGenerator Phase function blocks on tank_cell"):

    it("fill phase file path: st/tank_cell/phase_TK_01_fill.st"):
      stFiles.map(_.path) should contain("st/tank_cell/phase_TK_01_fill.st")

    it("fill phase FB is named FB_Phase_TK_01_fill"):
      stFile("tank_cell", "phase_TK_01_fill.st") should include("FUNCTION_BLOCK FB_Phase_TK_01_fill")

    it("fill phase FB contains the Execute CASE arm"):
      stFile("tank_cell", "phase_TK_01_fill.st") should include("6:  (* Execute *)")

    it("fill Execute state assigns tank EM to filling (index 0)"):
      // tank EM-01-03 states: filling=0, draining=1, holding=2
      stFile("tank_cell", "phase_TK_01_fill.st") should include("TK_01_EM_01_03.State := 0;  (* filling *)")

    it("fill Aborting state assigns tank EM to draining (index 1)"):
      stFile("tank_cell", "phase_TK_01_fill.st") should include("TK_01_EM_01_03.State := 1;  (* draining *)")

  // ── File path conventions ─────────────────────────────────────────────────

  describe("file path conventions"):

    it("all MD files follow docs/{cellName}.md"):
      all(mdFiles.map(_.path)) should (startWith("docs/") and endWith(".md"))

    it("all ST files are rooted under st/tank_cell/"):
      all(stFiles.map(_.path)) should startWith("st/tank_cell/")

    it("ST globals file is st/{cellName}/globals.st"):
      stFiles.map(_.path) should contain("st/tank_cell/globals.st")

    it("ST EM files are st/{cellName}/em_{id}.st"):
      stFiles.map(_.path).filter(_.contains("/em_")) should not be empty

    it("ST phase files are st/{cellName}/phase_{name}.st"):
      stFiles.map(_.path).filter(_.contains("/phase_")) should not be empty
