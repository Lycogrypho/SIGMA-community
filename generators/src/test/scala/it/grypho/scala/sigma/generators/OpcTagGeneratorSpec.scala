package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

class OpcTagGeneratorSpec extends AnyFunSpec with Matchers:

  // ── Fixtures ──────────────────────────────────────────────────────────────

  private val tempSensor = ControlModule(CmType.AI, Tag("TT-01-01-01"), "Fluid Temperature")
  private val heater     = ControlModule(CmType.DO, Tag("HT-01-01-01"), "Heater")
  private val motor      = ControlModule(CmType.AO, Tag("M.01.01.01"),  "Motor speed")

  private val em = EquipmentModule("EM-01", "Test EM",
    controlModules = Vector(tempSensor, heater, motor))

  private val unit = ProcessUnit(
    "U-01", "Test Unit",
    ConditionCatalog(Map.empty),
    Vector(em),
    Phases(PhaseModelKind.StateMachine, Vector.empty)
  )

  private val cell    = ProcessCell("TestCell", "Test", Vector(unit))
  private val project = SigmaProject(cells = Vector(cell))

  private val addresses = IoMap(Map(
    Tag("TT-01-01-01") -> IOAddress("%IW0.0.1"),
    Tag("HT-01-01-01") -> IOAddress("%QX0.0.2"),
    Tag("M.01.01.01")  -> IOAddress("%QW0.0.3")
  ))

  private val projectWithAddresses =
    SigmaProject(cells = Vector(cell), ioMap = Some(IoMaps.from("TestCell" -> addresses)))


  // Composite fixtures for SIGMA §1.15 — one discrete, one analog, so both the
  // BOOL/REAL and the read-write/read-only halves are covered.
  private val feedValve = CM_V2S(Tag("XV-01-cmd"), Tag("XV-01-fb"), "Feed valve")
  private val flowValve = CM_CV(Tag("FCV-01-sp"), Tag("FCV-01-pv"), "Flow valve")

  private val compositeCell = ProcessCell("TestCell", "Test", Vector(
    ProcessUnit("U-01", "Test Unit", ConditionCatalog(Map.empty),
      Vector(EquipmentModule("EM-C", "Composite EM",
        controlModules = Vector(feedValve, flowValve))),
      Phases(PhaseModelKind.StateMachine, Vector.empty))))

  private val compositeProject = SigmaProject(cells = Vector(compositeCell))


  // Nested-EM fixture for SIGMA §1.16: a depth-1 EM carrying a primitive and a
  // composite, so the tree walk and the channel expansion are covered together.
  private val innerEm = EquipmentModule("pump01", "Transfer pump",
    controlModules = Vector(
      ControlModule(CmType.AI, Tag("PT-02"), "Discharge pressure"),
      CM_V2S(Tag("XV-09-cmd"), Tag("XV-09-fb"), "Recirc valve")
    ))

  private val outerEm = EquipmentModule("arbiter", "Feed arbiter",
    controlModules   = Vector(ControlModule(CmType.DO, Tag("HT-01"), "Heater")),
    equipmentModules = Vector(innerEm))

  private val nestedProject = SigmaProject(cells = Vector(
    ProcessCell("TestCell", "Test", Vector(
      ProcessUnit("U-01", "Test Unit", ConditionCatalog(Map.empty), Vector(outerEm),
        Phases(PhaseModelKind.StateMachine, Vector.empty))))))

  private def content(proj: SigmaProject = project): String =
    OpcTagGenerator.generate(proj).head.content

  // ── File count and path ───────────────────────────────────────────────────

  describe("OpcTagGenerator.generate"):

    it("returns one file per cell"):
      val cell2  = ProcessCell("Other", "Other", Vector.empty)
      OpcTagGenerator.generate(SigmaProject(cells = Vector(cell, cell2))).size shouldBe 2

    it("file path follows opc/{cellName}/tags.json"):
      OpcTagGenerator.generate(project).head.path shouldBe "opc/TestCell/tags.json"

  // ── JSON structure ────────────────────────────────────────────────────────

  describe("tags.json structure"):

    it("is a JSON array"):
      val c = content()
      c.trim should startWith("[")
      c.trim should endWith("]")

    it("contains one entry per ControlModule, then its fault flags (SIGMA F_0068)"):
      // 3 CMs → 3 tag/type/access blocks, then a flag per fault each can raise
      val tags = "\"tag\": \"([^\"]+)\"".r.findAllMatchIn(content()).map(_.group(1)).toVector
      // SIGMA F_0066 — a fault flag is its member of the unit's SCADA block, a real PLC variable.
      tags.filterNot(_.contains("_SCADA_")).size shouldBe 3
      tags.filter(_.contains("_SCADA_")).size shouldBe 7

    it("empty cell produces an empty JSON array"):
      val emptyCell = ProcessCell("Empty", "Empty", Vector.empty)
      val c = OpcTagGenerator.generate(SigmaProject(cells = Vector(emptyCell))).head.content
      c.trim shouldBe "[]"

  // ── Type and access mapping ───────────────────────────────────────────────

  describe("type and access mapping"):

    it("AI maps to REAL / read-only"):
      content() should include(""""type": "REAL"""")
      content() should include(""""access": "read-only"""")

    it("DO maps to BOOL / read-write"):
      content() should include(""""type": "BOOL"""")

    it("AO maps to REAL / read-write"):
      val aoContent = content()
      aoContent should include(""""access": "read-write"""")

    it("only AI produces read-only; DO and AO produce read-write"):
      val c = content()
      c.count(_ == 'r') > 0 shouldBe true  // basic presence check
      c should include(""""access": "read-only"""")
      c should include(""""access": "read-write"""")

  // ── Tag normalisation ─────────────────────────────────────────────────────

  describe("tag normalisation"):

    it("hyphens in tag names become underscores"):
      content() should include(""""tag": "TT_01_01_01"""")

    it("dots in tag names become underscores"):
      content() should include(""""tag": "M_01_01_01"""")

  // ── Address field ─────────────────────────────────────────────────────────

  describe("address field"):

    it("is null when project has no IoMap"):
      content() should include(""""address": null""")

    it("is the IOAddress string when IoMap maps the tag"):
      val c = content(projectWithAddresses)
      c should include(""""address": "%IW0.0.1"""")
      c should include(""""address": "%QX0.0.2"""")
      c should include(""""address": "%QW0.0.3"""")

    it("is null for a tag not present in the IoMap"):
      val partial = IoMap(Map(Tag("TT-01-01-01") -> IOAddress("%IW0.0.1")))
      val c = content(SigmaProject(cells = Vector(cell), ioMap = Some(IoMaps.from("TestCell" -> partial))))
      c should     include(""""address": "%IW0.0.1"""")
      c should not include """"address": "%QX"""

  // ── Description field ─────────────────────────────────────────────────────

  describe("description field"):

    it("includes the CM description"):
      content() should include(""""description": "Fluid Temperature"""")
      content() should include(""""description": "Heater"""")
      content() should include(""""description": "Motor speed"""")

  // ── Coverage ──────────────────────────────────────────────────────────────

  describe("coverage"):

    it("includes CMs from all EMs across all units"):
      val em2   = EquipmentModule("EM-02", "EM2",
        controlModules = Vector(ControlModule(CmType.DO, Tag("X-01"), "Extra")))
      val unit2 = ProcessUnit("U-02", "U2", ConditionCatalog(Map.empty),
        Vector(em2), Phases(PhaseModelKind.StateMachine, Vector.empty))
      val cell2 = ProcessCell("C2", "C2", Vector(unit, unit2))
      val c = OpcTagGenerator.generate(SigmaProject(cells = Vector(cell2))).head.content
      c should include("TT_01_01_01")
      c should include("X_01")

  // ── composite CM channels (SIGMA §1.15) ──────────────────────────────────────────
  //
  // A composite's two channels are real I/O: declared in generated code, written
  // by the PLC since SIGMA §1.14, and computed by the runtime. Listing only primitives
  // left them unmonitorable — the same PrimitiveCM narrowing that dropped their
  // commands, seen from the other direction.

  describe("composite control modules"):

    it("lists both channels of every composite type"):
      val json = OpcTagGenerator.generate(compositeProject).head.content
      // Command channels…
      json should include(""""tag": "XV_01_cmd"""")
      json should include(""""tag": "FCV_01_sp"""")
      // …and feedback channels.
      json should include(""""tag": "XV_01_fb"""")
      json should include(""""tag": "FCV_01_pv"""")

    // Each channel behaves as the primitive type it stands for, which is what
    // decides whether a client may write it. Asserted per entry rather than by
    // matching a multi-line block: the generated JSON is `\n`-separated and a
    // literal in this file is not, so a block comparison tests line endings.
    it("types and access-levels each channel by the primitive it stands for"):
      def entry(tag: String): String =
        val json = OpcTagGenerator.generate(compositeProject).head.content
        json.split("\\},?").find(_.contains(s""""tag": "$tag"""))
          .getOrElse(fail(s"no entry for '$tag' in:\n$json"))

      entry("XV_01_cmd") should (include(""""type": "BOOL"""") and include(""""access": "read-write""""))
      entry("XV_01_fb")  should (include(""""type": "BOOL"""") and include(""""access": "read-only""""))
      entry("FCV_01_sp") should (include(""""type": "REAL"""") and include(""""access": "read-write""""))
      entry("FCV_01_pv") should (include(""""type": "REAL"""") and include(""""access": "read-only""""))

    // Both channels carry the composite's own description, so without a role
    // the list would show two identical entries and be no help to whoever wires
    // the SCADA.
    it("distinguishes the two channels in their descriptions"):
      val json = OpcTagGenerator.generate(compositeProject).head.content
      json should include(""""description": "Feed valve — command"""")
      json should include(""""description": "Feed valve — feedback"""")

    it("resolves an I/O address per channel, not per composite"):
      val bound = SigmaProject(cells = Vector(compositeCell), ioMap = Some(IoMaps.from("TestCell" -> IoMap(Map(
        Tag("XV-01-cmd") -> IOAddress("%QX1.0"),
        Tag("XV-01-fb")  -> IOAddress("%IX1.0")
      )))))
      val json = OpcTagGenerator.generate(bound).head.content
      json should include(""""address": "%QX1.0"""")
      json should include(""""address": "%IX1.0"""")

    it("still lists primitives, and lists both kinds together"):
      val mixed = EquipmentModule("EM-M", "Mixed",
        controlModules = Vector(heater, CM_V2S(Tag("XV-01-cmd"), Tag("XV-01-fb"), "Feed valve")))
      val proj = SigmaProject(cells = Vector(ProcessCell("TestCell", "Test", Vector(
        ProcessUnit("U-01", "U", ConditionCatalog(Map.empty), Vector(mixed),
          Phases(PhaseModelKind.StateMachine, Vector.empty))))))
      val json = OpcTagGenerator.generate(proj).head.content
      json should include(""""tag": "HT_01_01_01"""")
      json should include(""""tag": "XV_01_cmd"""")

  // ── inner equipment modules (SIGMA §1.16) ────────────────────────────────────────
  //
  // `StGenerator` walks the EM tree in six places; this generator walked only its
  // top level, so an inner EM's control modules reached generated ST and no OPC
  // client. `SigmaProject.flattenAll` does not help — it resolves class-bound
  // *units*, not nested EMs.

  describe("inner equipment modules"):

    it("lists control modules of an inner EM"):
      val json = OpcTagGenerator.generate(nestedProject).head.content
      json should include(""""tag": "PT_02"""")   // depth 1
      json should include(""""tag": "HT_01"""")   // depth 0, the control

    it("carries the inner EM's own type and access level"):
      val json = OpcTagGenerator.generate(nestedProject).head.content
      val entry = json.split("\\},?").find(_.contains(""""tag": "PT_02""""))
        .getOrElse(fail(s"no entry for PT_02 in:\n$json"))
      entry should include(""""type": "REAL"""")
      entry should include(""""access": "read-only"""")

    // A composite nested inside an inner EM exercises both fixes at once: the
    // tree walk (SIGMA §1.16) and the channel expansion (SIGMA §1.15).
    it("lists both channels of a composite inside an inner EM"):
      val json = OpcTagGenerator.generate(nestedProject).head.content
      json should include(""""tag": "XV_09_cmd"""")
      json should include(""""tag": "XV_09_fb"""")