package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

class MarkdownGeneratorSpec extends AnyFunSpec with Matchers:

  // ── Test fixtures ──────────────────────────────────────────────────────────

  private val tempSensor   = ControlModule(CmType.AI, Tag("TT-01"), "Temperature Sensor")
  private val heater       = ControlModule(CmType.DO, Tag("HT-01"), "Heater", ConditionRef("HighLevel"))
  private val heatCmd      = Command(CmRef(Tag("HT-01")), "start", guards = Vector(ConditionRef("HighLevel")))
  private val idleState    = State("idle", Vector.empty)
  private val heatingState = State("heating", Vector(heatCmd))
  private val catalog      = ConditionCatalog(Map("HighLevel" -> Condition.OverThreshold(Tag("LT-01"), Threshold.Literal(100.0))))
  private val param        = Parameter("Setpoint", "°C", 0.0, 100.0)
  private val heaterEM     = EquipmentModule("EM-01", "Heater", Vector(param), Vector(tempSensor, heater), Vector(idleState, heatingState))
  private val fillPhase    = Phase("fill", execute = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("heating")))), aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("idle")))))
  private val unit         = ProcessUnit("U-01", "Test Unit", catalog, Vector(heaterEM), Phases(PhaseModelKind.StateMachine, Vector(fillPhase)))
  private val cell         = ProcessCell("TestCell", "Test Cell", Vector(unit))
  private val platform     = PlatformConfig(plc = Some(PlcConfig("Siemens TIA", "192.168.0.1")), scada = Some(ScadaConfig("Ignition")))

  private val project            = SigmaProject(cells = Vector(cell))
  private val projectWithPlat    = SigmaProject(cells = Vector(cell), platform = Some(platform))

  // ── File count and path ────────────────────────────────────────────────────

  describe("MarkdownGenerator.generate"):

    it("returns one file per cell"):
      val cell2 = ProcessCell("OtherCell", "Other", Vector.empty)
      val result = MarkdownGenerator.generate(SigmaProject(cells = Vector(cell, cell2)))
      result.size shouldBe 2

    it("file path follows docs/{cellName}.md convention"):
      val files = MarkdownGenerator.generate(project)
      files.head.path shouldBe "docs/TestCell.md"

  // ── Cell heading ──────────────────────────────────────────────────────────

  describe("cell heading"):

    it("H1 contains cell name and role"):
      val content = MarkdownGenerator.generate(project).head.content
      content should include("# TestCell — Test Cell")

  // ── Platform section ──────────────────────────────────────────────────────

  describe("platform section"):

    it("is absent when project has no PlatformConfig"):
      val content = MarkdownGenerator.generate(project).head.content
      content should not include "## Platform"

    it("is present when project has a PlatformConfig"):
      val content = MarkdownGenerator.generate(projectWithPlat).head.content
      content should include("## Platform")

    it("shows PLC brand and address when PlcConfig is set"):
      val content = MarkdownGenerator.generate(projectWithPlat).head.content
      content should include("| PLC | Siemens TIA | 192.168.0.1 |")

    it("shows SCADA brand when ScadaConfig is set"):
      val content = MarkdownGenerator.generate(projectWithPlat).head.content
      content should include("| SCADA | Ignition | — |")

    it("shows dashes for OPC when OpcConfig is absent"):
      val content = MarkdownGenerator.generate(projectWithPlat).head.content
      content should include("| OPC | — | — |")

  // ── Unit section ──────────────────────────────────────────────────────────

  describe("unit section"):

    it("H2 unit heading contains unit id and role"):
      val content = MarkdownGenerator.generate(project).head.content
      content should include("## Unit: U-01 — Test Unit")

  // ── Condition catalog ─────────────────────────────────────────────────────

  describe("condition catalog"):

    it("renders condition name, kind, tag and threshold"):
      val content = MarkdownGenerator.generate(project).head.content
      content should include("| HighLevel | OverThreshold | LT-01 | 100.0 |")

    it("renders empty-catalog placeholder when no conditions"):
      val emptyUnit  = ProcessUnit("U-02", "Empty", ConditionCatalog(Map.empty), Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty))
      val emptyCell  = ProcessCell("Empty", "Empty", Vector(emptyUnit))
      val content = MarkdownGenerator.generate(SigmaProject(cells = Vector(emptyCell))).head.content
      content should include("_No conditions defined._")

    // F_0019 — without its brackets the row described another interlock: a || (b && c).
    it("keeps the brackets a compound condition needs"):
      import Condition.*
      val (a, b, c) = (Status(Tag("A")), Status(Tag("B")), OverThreshold(Tag("C"), Threshold.Literal(5.0)))
      val conditions = Map("and" -> And(Or(a, b), c), "or" -> Or(And(a, b), c), "xor" -> Xor(a, Or(b, c)), "not" -> Negate(And(a, b)))
      val content = MarkdownGenerator.generate(SigmaProject(cells = Vector(cell.copy(units =
        Vector(unit.copy(conditions = ConditionCatalog(conditions))))))).head.content
      content should include("| and | And | — | (status(A) \\|\\| status(B)) && over(C, 5.0) |")
      content should include("| or | Or | — | status(A) && status(B) \\|\\| over(C, 5.0) |")
      content should include("| xor | Xor | — | status(A) ^ (status(B) \\|\\| over(C, 5.0)) |")
      content should include("| not | Negate | — | !(status(A) && status(B)) |")

  // ── The user's text (F_0019) ──────────────────────────────────────────────

  describe("a name holding '|' or a line break"):

    it("adds no column to a table and no line to the document"):
      val bad = "a|b\n# injected"
      val t   = Tag(bad)
      val ref = ConditionRef(bad)
      val em  = EquipmentModule(bad, bad, Vector(Parameter(bad, bad, 0.0, 1.0)),
        Vector(PrimitiveCM(CmType.DO, t, bad, ref), CM_V2S(t, t, bad)),
        Vector(State(bad, Vector(Command(CmRef(t), bad, guards = Vector(ref))))))
      val conditions = Vector(Condition.Status(t), Condition.OverThreshold(t, Threshold.Param(ParamRef(bad))),
        Condition.BelowThreshold(t, Threshold.Literal(1.0)), Condition.TimerOver(bad, Threshold.Literal(1.0)),
        Condition.Ref(bad), Condition.CmFault(t, bad), Condition.CommLost(bad),
        Condition.And(Condition.Status(t), Condition.Ref(bad)))
      val catalog = ConditionCatalog(conditions.zipWithIndex.map((c, i) => s"$bad$i" -> c).toMap)
      val ph   = Phase(bad, execute = PhaseSlot.Flat(Vector(DeviceStatus(EmRef(bad), StateRef(bad)))), aborting = PhaseSlot.Flat())
      val u    = ProcessUnit(bad, bad, catalog, Vector(em), Phases(PhaseModelKind.StateMachine, Vector(ph)))
      val plat = PlatformConfig(plc = Some(PlcConfig(bad, bad)), scada = Some(ScadaConfig(bad)))
      val content = MarkdownGenerator.generate(SigmaProject(cells = Vector(ProcessCell(bad, bad, Vector(u))),
        platform = Some(plat), sigmaVersion = bad)).head.content
      val lines = content.linesIterator.toVector
      lines.filter(_.startsWith("# ")) should have size 1
      def columns(l: String) = """(?<!\\)\|""".r.findAllIn(l).size
      val tables = lines.foldLeft(Vector(Vector.empty[String]))((acc, l) =>
        if l.startsWith("|") then acc.init :+ (acc.last :+ l) else acc :+ Vector.empty).filter(_.nonEmpty)
      tables.size shouldBe 6
      for table <- tables; row <- table do withClue(s"$row: ")(columns(row) shouldBe columns(table.head))

  // ── Equipment module ──────────────────────────────────────────────────────

  describe("equipment module"):

    it("H3 EM heading contains EM id and role"):
      val content = MarkdownGenerator.generate(project).head.content
      content should include("### EM: EM-01 — Heater")

    it("parameters table includes parameter name and unit"):
      val content = MarkdownGenerator.generate(project).head.content
      content should include("| Setpoint | °C | 0.0 | 100.0 |")

    it("CM table: AlwaysTrue interlock renders as em dash"):
      val content = MarkdownGenerator.generate(project).head.content
      content should include("| Temperature Sensor | AI | TT-01 | — |")

    it("CM table: named interlock renders by name"):
      val content = MarkdownGenerator.generate(project).head.content
      content should include("| Heater | DO | HT-01 | HighLevel |")

    it("states table shows commands with guards"):
      val content = MarkdownGenerator.generate(project).head.content
      content should include("| heating | HT-01: start [guard: HighLevel] |")

  // ── Phases ────────────────────────────────────────────────────────────────

  describe("phases"):

    it("H3 phases heading contains PhaseModelKind"):
      val content = MarkdownGenerator.generate(project).head.content
      content should include("### Phases (StateMachine)")

    it("phase heading is H4 with phase name"):
      val content = MarkdownGenerator.generate(project).head.content
      content should include("#### Phase: fill")

    it("Execute row shows EM id and state"):
      val content = MarkdownGenerator.generate(project).head.content
      content should include("| Execute | EM-01 → heating |")

    it("Aborting row shows EM id and state"):
      val content = MarkdownGenerator.generate(project).head.content
      content should include("| Aborting | EM-01 → idle |")

    it("renders empty-phases placeholder when no phases"):
      val emptyUnit = ProcessUnit("U-03", "Empty", ConditionCatalog(Map.empty), Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty))
      val emptyCell = ProcessCell("Empty2", "Empty", Vector(emptyUnit))
      val content   = MarkdownGenerator.generate(SigmaProject(cells = Vector(emptyCell))).head.content
      content should include("_No phases defined._")
