package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

class StGeneratorSpec extends AnyFunSpec with Matchers:

  // ── Fixtures: globals tests ───────────────────────────────────────────────

  private val tempSensor = ControlModule(CmType.AI, Tag("TT-01-01-01"), "Temperature Sensor")
  private val heater     = ControlModule(CmType.DO, Tag("HT-01-01-01"), "Heater")
  private val pump       = ControlModule(CmType.AO, Tag("PMP.01.01.01"), "Pump speed")

  private val globalsHeaterEM = EquipmentModule("EM-01", "Heater", controlModules = Vector(tempSensor, heater))
  private val globalsPumpEM   = EquipmentModule("EM-02", "Pump",   controlModules = Vector(pump))

  private val globalsUnit = ProcessUnit(
    "U-01", "Test Unit",
    ConditionCatalog(Map.empty),
    Vector(globalsHeaterEM, globalsPumpEM),
    Phases(PhaseModelKind.StateMachine, Vector.empty)
  )

  private val globalsCell    = ProcessCell("TestCell", "Test Cell", Vector(globalsUnit))
  private val project        = SigmaProject(cells = Vector(globalsCell))

  private val addresses = IoMap(Map(
    Tag("TT-01-01-01")  -> IOAddress("%IW0.0.1"),
    Tag("HT-01-01-01")  -> IOAddress("%QX0.0.2"),
    Tag("PMP.01.01.01") -> IOAddress("%QW0.0.3")
  ))

  private val projectWithAddresses =
    SigmaProject(cells = Vector(globalsCell), ioMap = Some(IoMaps.from("TestCell" -> addresses)))

  // ── Fixtures: EM function block tests ─────────────────────────────────────

  private val heaterCm   = ControlModule(CmType.DO, Tag("HT-01"), "Heater")
  private val sensorCm   = ControlModule(CmType.AI, Tag("TT-01"), "Temp Sensor")
  private val motorCm    = ControlModule(CmType.AO, Tag("M-01"),  "Motor")

  private val heatingState = State("heating", Vector(
    Command(CmRef(Tag("HT-01")), "start"),
    Command(CmRef(Tag("TT-01")), "read")  // AI — must be ignored
  ))
  private val closeState  = State("close",   Vector(Command(CmRef(Tag("HT-01")), "Close")))
  private val offDoState  = State("off",     Vector(Command(CmRef(Tag("HT-01")), "stop")))
  private val fastState   = State("fast",    Vector(Command(CmRef(Tag("M-01")), "start", Some(CommandValue.Param(ParamRef("High speed"))))))
  private val slowState   = State("slow",    Vector(Command(CmRef(Tag("M-01")), "start", Some(CommandValue.Param(ParamRef("Slow speed"))))))
  private val offAoState  = State("off",     Vector(Command(CmRef(Tag("M-01")), "stop")))

  private val doEM = EquipmentModule("EM-DO", "DO Test",
    controlModules = Vector(heaterCm, sensorCm),
    states = Vector(heatingState, closeState, offDoState))

  private val aoEM = EquipmentModule("EM-AO", "AO Test",
    controlModules = Vector(motorCm),
    states = Vector(fastState, slowState, offAoState))

  private val emUnit = ProcessUnit(
    "U-02", "EM Test Unit",
    ConditionCatalog(Map.empty),
    Vector(doEM, aoEM),
    Phases(PhaseModelKind.StateMachine, Vector.empty)
  )

  private val emCell    = ProcessCell("EmCell", "EM Cell", Vector(emUnit))
  private val emProject = SigmaProject(cells = Vector(emCell))

  // ── Fixtures: Phase function block tests ──────────────────────────────────

  // doEM states: heating=0, close=1, off=2  (reused from EM fixtures above)
  private val fillPhase = Phase(
    name     = "fill",
    execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-DO"), StateRef("heating")))),
    aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-DO"), StateRef("off"))))
  )

  private val phaseUnit = ProcessUnit(
    "U-PH", "Phase Test Unit",
    ConditionCatalog(Map.empty),
    Vector(doEM),
    Phases(PhaseModelKind.StateMachine, Vector(fillPhase))
  )

  private val phaseCell    = ProcessCell("PhaseCell", "Phase Cell", Vector(phaseUnit))
  private val phaseProject = SigmaProject(cells = Vector(phaseCell))

  // ── Fixtures: composite CM tests ─────────────────────────────────────────

  private val valve     = CM_V2S(Tag("V01-cmd"), Tag("V01-fb"), "Feed Valve")
  private val ctrlValve = CM_CV(Tag("CV01-cmd"), Tag("CV01-fb"), "Flow Ctrl")
  private val motor     = CM_M2S(Tag("M01-cmd"), Tag("M01-fb"), "Pump Motor")
  private val vfd       = CM_MFD(Tag("VFD01-cmd"), Tag("VFD01-fb"), "VFD Drive")

  private val compositeEM = EquipmentModule("EM-COMP", "Composite Test",
    controlModules = Vector(valve, ctrlValve, motor, vfd))
  private val compositeUnit = ProcessUnit(
    "U-COMP", "Composite Unit", ConditionCatalog(Map.empty),
    Vector(compositeEM), Phases(PhaseModelKind.StateMachine, Vector.empty))
  private val compositeCell    = ProcessCell("CompCell", "Composite Cell", Vector(compositeUnit))
  private val compositeProject = SigmaProject(cells = Vector(compositeCell))

  // ── Helpers ───────────────────────────────────────────────────────────────

  private def filesFor(proj: SigmaProject): Vector[GeneratedFile] = StGenerator.generate(proj)
  private def globalsFile(proj: SigmaProject = project): String   = filesFor(proj).find(_.path.endsWith("globals.st")).get.content
  // SIGMA F_0110 — an EM's and a phase's file carries its unit: `em_<unit>_<em>.st`, `phase_<unit>_<phase>.st`.
  private def unitOf(proj: SigmaProject, cell: String, has: ProcessUnit => Boolean): String =
    proj.cells.find(_.name == cell).flatMap(_.units.find(has)).map(_.id)
      .getOrElse(fail(s"no unit in $cell for the lookup"))
  private def emFile(cell: String, emId: String, proj: SigmaProject = emProject): String =
    val unit = unitOf(proj, cell, _.equipmentModules.exists(_.id == emId))
    val path = s"st/$cell/em_${PlcIdentifiers.ident(unit)}_${PlcIdentifiers.ident(emId)}.st"
    filesFor(proj).find(_.path == path).getOrElse(fail(s"file not found: $path")).content
  private def phaseFile(cell: String, phaseName: String, proj: SigmaProject = phaseProject): String =
    val unit = unitOf(proj, cell, _.phases.phases.exists(_.name == phaseName))
    val path = s"st/$cell/phase_${PlcIdentifiers.ident(unit)}_${PlcIdentifiers.ident(phaseName)}.st"
    filesFor(proj).find(_.path == path).getOrElse(fail(s"file not found: $path")).content

  // ── File count and paths ──────────────────────────────────────────────────

  describe("StGenerator.generate"):

    it("produces globals, one file per EM and phase, a sequencer, the scans and a configuration"):
      // phaseCell: 1 globals + 1 EM (doEM) + 1 phase (fill) + 1 phase sequencer (M28.4)
      //          + 1 em_scan (SIGMA §1.22) + 1 configuration (M42.14c3)
      //          + 3 CM_DO files + 3 CM_AI files + 1 scada (SIGMA F_0066)
      filesFor(phaseProject).size shouldBe 13

    it("globals.st path follows st/{cellName}/globals.st"):
      filesFor(project).map(_.path) should contain("st/TestCell/globals.st")

    it("EM file path follows st/{cellName}/em_{normalizedUnit}_{normalizedId}.st"):
      filesFor(project).map(_.path) should contain("st/TestCell/em_U_01_EM_01.st")

    it("produces files for every cell in the project"):
      val cell2   = ProcessCell("OtherCell", "Other", Vector.empty)
      val result  = StGenerator.generate(SigmaProject(cells = Vector(globalsCell, cell2)))
      result.map(_.path) should contain("st/TestCell/globals.st")
      result.map(_.path) should contain("st/OtherCell/globals.st")

  // ── configuration.st — the invocation root (M42.14c3) ─────────────────────

  /** A `PROGRAM` that no `CONFIGURATION` schedules does not run. ST emitted five
    * of them and no configuration at all, so the export was a library that looked
    * like a controller — the same gap TIA and Rockwell have, and which the first
    * survey wrongly reported ST as not having. */
  private def configFile(proj: SigmaProject): String =
    filesFor(proj).find(_.path.endsWith("configuration.st"))
      .getOrElse(fail("no configuration.st")).content

  describe("configuration.st"):

    it("is emitted for a cell that has something to schedule"):
      filesFor(phaseProject).map(_.path) should contain("st/PhaseCell/configuration.st")

    it("declares a configuration, a resource and a cyclic task"):
      val cfg = configFile(phaseProject)
      cfg should include("CONFIGURATION PhaseCell_Config")
      cfg should include("RESOURCE")
      cfg should include("TASK Main")
      cfg should include("END_CONFIGURATION")

    it("schedules the unit sequencer"):
      configFile(phaseProject) should include("WITH Main : U_PH_PhaseSequencer")

    it("schedules the CM scan programs the cell actually has"):
      val cfg = configFile(phaseProject)
      // doEM carries a DO and an AI, so those two scans exist and the other two
      // do not — scheduling a program that was never emitted would not import.
      cfg should include("WITH Main : CM_DO_Scan")
      cfg should include("WITH Main : CM_AI_Scan")
      cfg should not include "CM_AO_Scan"

    // The emitted scan programs already carry the comment "Call once per scan
    // from the platform task, before the EM/phase scan", so the configuration
    // honours the contract the generator documents rather than inventing one.
    it("runs the CM scans before the unit logic"):
      val cfg   = configFile(phaseProject)
      val scan  = cfg.indexOf("CM_DO_Scan")
      val unit  = cfg.indexOf("U_PH_PhaseSequencer")
      scan should be < unit

    // SIGMA F_0003 16c — command and mode arrive through the unit's PackTags.
    it("wires the unit's tick from globals, and no command register"):
      val cfg = configFile(phaseProject)
      cfg should include("U_PH_PhaseSequencer(Tick_1s := Tick_1s);")
      cfg should not include "CntrlCmd"

    it("emits nothing to schedule for a cell with no programs"):
      val bare = SigmaProject(cells = Vector(ProcessCell("Bare", "Bare", Vector.empty)))
      filesFor(bare).map(_.path) should not contain "st/Bare/configuration.st"

  describe("globals.st — what the scheduled programs read"):

    // Referenced bare by the CM scan programs and declared nowhere until
    // M42.14c3: the same defect as the EM instances, one layer up.
    it("declares the project-wide 1 s tick"):
      globalsFile(phaseProject) should include("Tick_1s : BOOL;")

    it("declares each unit's PackTags as its command interface, not a register"):
      val g = globalsFile(phaseProject)
      g should include("U_PH_Command : PackML_Command;")
      g should not include "U_PH_CntrlCmd"

  // ── em_scan_{unit}.st — the EM layer finally executes (SIGMA §1.22) ─────────────

  /** A phase sets `EM_01.State` and, until SIGMA §1.22, nothing ever *called* the EM
    * block — its `CASE` never ran, so no control module was commanded. The chain
    * phase → EM → CM was broken at the middle link. A per-unit scan program
    * closes it, chosen over folding the calls into the sequencer because a unit
    * with no phases has no sequencer yet its EMs still need calling to hold
    * their default state. */
  describe("em_scan_{unit}.st"):

    it("is emitted for every unit that has equipment modules"):
      filesFor(phaseProject).map(_.path) should contain("st/PhaseCell/em_scan_U_PH.st")

    it("calls each top-level EM instance"):
      val scan = filesFor(phaseProject).find(_.path.endsWith("em_scan_U_PH.st")).get.content
      scan should include("PROGRAM U_PH_EmScan")
      scan should include("U_PH_EM_DO();")

    // The unit with EMs and no phases: no sequencer exists, but its EMs must
    // still run — which is why this is not the sequencer's job.
    it("is emitted for a unit with no phases"):
      filesFor(emProject).map(_.path) should contain("st/EmCell/em_scan_U_02.st")

    it("is scheduled after the unit logic that sets the EM states"):
      val cfg  = configFile(phaseProject)
      cfg should include("WITH Main : U_PH_EmScan")
      cfg.indexOf("U_PH_PhaseSequencer") should be < cfg.indexOf("U_PH_EmScan")

    it("gives a phase-less cell a configuration too, so its EMs run"):
      configFile(emProject) should include("WITH Main : U_02_EmScan")

  // ── globals.st block structure ────────────────────────────────────────────

  describe("globals.st structure"):

    it("opens with VAR_GLOBAL"):
      globalsFile() should startWith("VAR_GLOBAL\n")

    it("closes with END_VAR"):
      globalsFile().trim should endWith("END_VAR")

  // ── Type mapping (globals) ────────────────────────────────────────────────

  describe("IEC 61131-3 type mapping"):

    it("AI control module maps to REAL input glue variable (_I suffix)"):
      globalsFile() should include("TT_01_01_01_I : REAL")

    it("DO control module maps to BOOL output glue variable (_Q suffix)"):
      globalsFile() should include("HT_01_01_01_Q : BOOL")

    it("AO control module maps to REAL output glue variable (_Q suffix)"):
      globalsFile() should include("PMP_01_01_01_Q : REAL")

  // ── Tag normalisation ─────────────────────────────────────────────────────

  describe("tag normalisation"):

    it("replaces hyphens with underscores"):
      PlcIdentifiers.ident("TT-01-01-01") shouldBe "TT_01_01_01"

    it("replaces dots with underscores"):
      PlcIdentifiers.ident("PMP.01.01.01") shouldBe "PMP_01_01_01"

    it("replaces spaces with underscores"):
      PlcIdentifiers.ident("Slow speed") shouldBe "Slow_speed"

    it("leaves already-valid identifiers unchanged"):
      PlcIdentifiers.ident("MY_VAR") shouldBe "MY_VAR"

  // ── IoMap / AT clause ───────────────────────────────────────────────────

  describe("AT address clause"):

    it("is absent when project has no IoMap"):
      globalsFile() should not include "AT %"

    it("is present for AI tag when IoMap maps it"):
      globalsFile(projectWithAddresses) should include("TT_01_01_01_I : REAL AT %IW0.0.1;")

    it("is present for DO tag when IoMap maps it"):
      globalsFile(projectWithAddresses) should include("HT_01_01_01_Q : BOOL AT %QX0.0.2;")

    it("is present for AO tag when IoMap maps it"):
      globalsFile(projectWithAddresses) should include("PMP_01_01_01_Q : REAL AT %QW0.0.3;")

    it("is absent for a tag not in the IoMap"):
      val partial = IoMap(Map(Tag("TT-01-01-01") -> IOAddress("%IW0.0.1")))
      val proj    = SigmaProject(cells = Vector(globalsCell), ioMap = Some(IoMaps.from("TestCell" -> partial)))
      globalsFile(proj) should     include("TT_01_01_01_I : REAL AT %IW0.0.1;")
      globalsFile(proj) should not include "HT_01_01_01_Q : BOOL AT"

    // SIGMA F_0143 — a tag names one point per controller: two transmitters, two addresses.
    it("gives a tag on two controllers each controller's own address"):
      val a    = globalsCell.copy(name = "CellA", controller = Some("PLC1"))
      val b    = globalsCell.copy(name = "CellB", controller = Some("PLC2"))
      val proj = SigmaProject(cells = Vector(a, b), ioMap = Some(IoMaps.from(
        "PLC1" -> IoMap(Map(Tag("TT-01-01-01") -> IOAddress("%IW0.0.1"))),
        "PLC2" -> IoMap(Map(Tag("TT-01-01-01") -> IOAddress("%IW8")))
      )))
      // One program per controller, under the controller's name.
      def globalsOf(ctrl: String) = filesFor(proj).find(_.path == s"st/$ctrl/globals.st")
        .getOrElse(fail(s"no globals for $ctrl in ${filesFor(proj).map(_.path).filter(_.endsWith("globals.st"))}")).content
      globalsOf("PLC1") should include("TT_01_01_01_I : REAL AT %IW0.0.1;")
      globalsOf("PLC2") should include("TT_01_01_01_I : REAL AT %IW8;")
      globalsOf("PLC2") should not include "%IW0.0.1"

  // ── globals coverage ──────────────────────────────────────────────────────

  describe("globals coverage"):

    it("includes CMs from all EMs in the cell"):
      globalsFile() should include("TT_01_01_01")
      globalsFile() should include("HT_01_01_01")
      globalsFile() should include("PMP_01_01_01")

    it("includes CM description as a comment"):
      globalsFile() should include("(* Temperature Sensor *)")
      globalsFile() should include("(* Heater *)")

  // ── Composite CM globals ──────────────────────────────────────────────────

  describe("composite CMs — globals.st"):

    it("CM_V2S emits two BOOL variables (open command + closed feedback)"):
      val out = globalsFile(compositeProject)
      out should include("V01_cmd : BOOL")
      out should include("V01_fb : BOOL")

    it("CM_CV emits two REAL variables (position command + position feedback)"):
      val out = globalsFile(compositeProject)
      out should include("CV01_cmd : REAL")
      out should include("CV01_fb : REAL")

    it("CM_M2S emits two BOOL variables (run command + run feedback)"):
      val out = globalsFile(compositeProject)
      out should include("M01_cmd : BOOL")
      out should include("M01_fb : BOOL")

    it("CM_MFD emits two REAL variables (speed command + speed feedback)"):
      val out = globalsFile(compositeProject)
      out should include("VFD01_cmd : REAL")
      out should include("VFD01_fb : REAL")

    it("no SIGMA:TODO placeholders remain for composite CMs"):
      globalsFile(compositeProject) should not include "SIGMA:TODO"

    it("role suffix is present in the inline comment"):
      val out = globalsFile(compositeProject)
      out should include("open command")
      out should include("closed feedback")
      out should include("run command")
      out should include("speed command")

  // ── EM function block: structure ──────────────────────────────────────────

  describe("EM function block structure"):

    it("FUNCTION_BLOCK name contains normalised EM id"):
      emFile("EmCell", "EM-DO") should include("FUNCTION_BLOCK FB_U_02_EM_DO")

    it("VAR block contains State : INT"):
      emFile("EmCell", "EM-DO") should include("State : INT;")

    it("VAR block contains one INT constant per state, 0-based"):
      val content = emFile("EmCell", "EM-DO")
      content should include("STATE_HEATING : INT := 0;")
      content should include("STATE_CLOSE : INT := 1;")
      content should include("STATE_OFF : INT := 2;")

    it("CASE state index matches constant value (case 0 is first state)"):
      val content = emFile("EmCell", "EM-DO")
      content should include("0:  (* heating *)")
      content should include("1:  (* close *)")
      content should include("2:  (* off *)")

    it("closes with END_FUNCTION_BLOCK"):
      emFile("EmCell", "EM-DO") should include("END_FUNCTION_BLOCK")

  // ── EM function block: DO command assignment ──────────────────────────────

  describe("DO command assignment"):

    it("'start' action writes Commands_AutoIn := TRUE to the CM record"):
      emFile("EmCell", "EM-DO") should include("HT_01.Commands_AutoIn := TRUE;")

    it("'Close' action writes Commands_AutoIn := FALSE to the CM record"):
      emFile("EmCell", "EM-DO") should include("HT_01.Commands_AutoIn := FALSE;")

    it("'stop' action writes Commands_AutoIn := FALSE to the CM record"):
      val content = emFile("EmCell", "EM-DO")
      content should include("HT_01.Commands_AutoIn := FALSE;")

    it("AI command target is silently skipped"):
      // heatingState also has a read command on TT-01 (AI) — must not appear as assignment
      val content = emFile("EmCell", "EM-DO")
      content should not include "TT_01 :="

  // ── EM function block: AO command assignment ──────────────────────────────

  describe("AO command assignment"):

    it("'start' with ParamRef writes Val_AutoIn := param to the CM record"):
      val content = emFile("EmCell", "EM-AO")
      content should include("M_01.Val_AutoIn := High_speed;")
      content should include("M_01.Val_AutoIn := Slow_speed;")

    it("'stop' without value writes Val_AutoIn := 0.0 to the CM record"):
      emFile("EmCell", "EM-AO") should include("M_01.Val_AutoIn := 0.0;")

    it("VAR_INPUT block contains each AO param once"):
      val content = emFile("EmCell", "EM-AO")
      content should include("VAR_INPUT")
      content should include("High_speed : REAL;")
      content should include("Slow_speed : REAL;")

    it("VAR_INPUT block is absent when no AO params are used"):
      emFile("EmCell", "EM-DO") should not include "VAR_INPUT"

  // ── Phase function block: structure ───────────────────────────────────────

  describe("Phase function block structure"):

    it("file path follows st/{cellName}/phase_{normalizedUnit}_{normalizedName}.st"):
      filesFor(phaseProject).map(_.path) should contain("st/PhaseCell/phase_U_PH_fill.st")

    it("FUNCTION_BLOCK name is FB_Phase_{normalizedUnit}_{normalizedName}"):
      phaseFile("PhaseCell", "fill") should include("FUNCTION_BLOCK FB_Phase_U_PH_fill")

    // M42.15 — the nine booleans became PackML's numeric register. This is the
    // interface change an integrator notices first, so it is asserted from both
    // sides: the register is there, and no command boolean survives.
    it("VAR_INPUT takes the numeric command register, not one BOOL per command"):
      val content = phaseFile("PhaseCell", "fill")
      content should include regex """CntrlCmd\s+: INT := 0;"""
      CommandRegistry.commands.foreach: cmd =>
        withClue(s"$cmd: ") { content should not include regex (s"$cmd\\s+: BOOL;") }

    it("names every command number, from the registry"):
      val content = phaseFile("PhaseCell", "fill")
      CommandRegistry.commands.foreach: cmd =>
        withClue(s"$cmd: ") {
          content should include regex
            s"CMD_${cmd.toUpperCase}\\s+: INT := ${CommandRegistry.cntrlCmd(cmd)};"
        }

    it("VAR_INPUT contains Tick_1s : BOOL for the phase duration counter"):
      phaseFile("PhaseCell", "fill") should include regex "Tick_1s\\s+: BOOL;"

    // F_0101 — 0 is no state: a phase that starts there runs no branch, and no command moves it.
    it("starts in Stopped, as the simulation does"):
      val stopped = OuterStateRegistry.index("stopped")
      phaseFile("PhaseCell", "fill") should include(s"    State            : INT := $stopped;")
      phaseFile("PhaseCell", "fill") should include(s"\n    $stopped:  (* Stopped *)\n")

    it("VAR block contains PhaseTimer : DINT initialized to 0"):
      phaseFile("PhaseCell", "fill") should include("PhaseTimer       : DINT := 0;")

    it("VAR block contains all 17 PackML state constants, with PackML's numbers"):
      val content = phaseFile("PhaseCell", "fill")
      Seq("CLEARING" -> 1, "STOPPED" -> 2, "STARTING" -> 3, "IDLE" -> 4,
          "SUSPENDED" -> 5, "EXECUTE" -> 6, "STOPPING" -> 7, "ABORTING" -> 8,
          "ABORTED" -> 9, "HOLDING" -> 10, "HELD" -> 11, "UNHOLDING" -> 12,
          "SUSPENDING" -> 13, "UNSUSPENDING" -> 14, "RESETTING" -> 15,
          "COMPLETING" -> 16, "COMPLETE" -> 17).foreach: (name, n) =>
        withClue(s"STATE_$name: ") { content should include regex s"STATE_$name\\s+: INT := $n;" }

    it("closes with END_FUNCTION_BLOCK"):
      phaseFile("PhaseCell", "fill") should include("END_FUNCTION_BLOCK")

  // ── Phase function block: PackML state machine transitions (M42) ──────────
  //
  // Numbers are PackML's, verified against OPC 30050. They are written out here
  // rather than read from OuterStateRegistry on purpose: a test that derives its
  // expectation from the same table the generator uses would pass whatever that
  // table said, including a renumber nobody intended.

  describe("Phase PackML state machine"):

    it("emits a branch for every one of the seventeen states"):
      val content = phaseFile("PhaseCell", "fill")
      Seq(1 -> "Clearing", 2 -> "Stopped", 3 -> "Starting", 4 -> "Idle",
          5 -> "Suspended", 6 -> "Execute", 7 -> "Stopping", 8 -> "Aborting",
          9 -> "Aborted", 10 -> "Holding", 11 -> "Held", 12 -> "Unholding",
          13 -> "Suspending", 14 -> "Unsuspending", 15 -> "Resetting",
          16 -> "Completing", 17 -> "Complete").foreach: (n, label) =>
        withClue(s"$n $label: ") { content should include(s"$n:  (* $label *)") }

    it("declares the state constants with the same numbers the CASE uses"):
      val content = phaseFile("PhaseCell", "fill")
      content should include("STATE_STOPPED")
      content should include regex "STATE_EXECUTE\\s+: INT := 6;"
      content should include regex "STATE_ABORTED\\s+: INT := 9;"
      content should include regex "STATE_COMPLETE\\s+: INT := 17;"

    it("Clearing: auto-advances to Stopped"):
      phaseFile("PhaseCell", "fill") should include("1:  (* Clearing *)\n        State := 2;")

    it("Stopped: Reset triggers Resetting, Abort triggers Aborting"):
      val content = phaseFile("PhaseCell", "fill")
      content should include("IF CntrlCmd = CMD_RESET THEN State := 15; END_IF")
      content should include("IF CntrlCmd = CMD_ABORT THEN State := 8; END_IF")

    it("Resetting: resets PhaseTimer to 0 before advancing to Idle"):
      val content = phaseFile("PhaseCell", "fill")
      content should include("PhaseTimer := 0;")
      content should include("15:  (* Resetting *)")

    it("Idle: Start triggers Starting"):
      phaseFile("PhaseCell", "fill") should include("IF CntrlCmd = CMD_START THEN State := 3; END_IF")

    it("Execute: increments PhaseTimer on each Tick_1s pulse"):
      phaseFile("PhaseCell", "fill") should include("IF Tick_1s THEN PhaseTimer := PhaseTimer + 1; END_IF")

    // The arcs come from CommandRegistry since M42.12, so the columns no longer
    // line up by hand — and Suspend carries a mode test, because the two standard
    // modes that are not Producing have no Suspending state to reach.
    it("Execute: Stop goes through Stopping, and Suspend is offered alongside Hold"):
      val content = phaseFile("PhaseCell", "fill")
      content should include("IF CntrlCmd = CMD_STOP THEN State := 7; END_IF")
      content should include("IF CntrlCmd = CMD_HOLD THEN State := 10; END_IF")
      content should include("IF CntrlCmd = CMD_SUSPEND AND (UnitMode = MODE_PRODUCING) THEN State := 13; END_IF")
      content should include("IF CntrlCmd = CMD_ABORT THEN State := 8; END_IF")

    it("Stopping: auto-advances to Stopped"):
      phaseFile("PhaseCell", "fill") should include("7:  (* Stopping *)\n        State := 2;")

    it("Completing: auto-advances to Complete"):
      phaseFile("PhaseCell", "fill") should include("16:  (* Completing *)")

    it("Aborting: auto-advances to Aborted"):
      phaseFile("PhaseCell", "fill") should include("8:  (* Aborting *)")

    it("Aborted: Clear goes through Clearing, not straight to Stopped"):
      val content = phaseFile("PhaseCell", "fill")
      content should include("9:  (* Aborted *)")
      content should include("IF CntrlCmd = CMD_CLEAR THEN State := 1; END_IF")

    it("Holding: auto-advances to Held"):
      phaseFile("PhaseCell", "fill") should include("10:  (* Holding *)")

    // The behaviour change conformance imposes: a held phase resumes into
    // Execute through Unholding rather than restarting through Starting.
    it("Held: Unhold resumes through Unholding into Execute"):
      val content = phaseFile("PhaseCell", "fill")
      content should include("11:  (* Held *)")
      content should include("IF CntrlCmd = CMD_UNHOLD THEN State := 12; END_IF")
      content should include("12:  (* Unholding *)\n        State := 6;")

    it("Suspended: Unsuspend resumes through Unsuspending into Execute"):
      val content = phaseFile("PhaseCell", "fill")
      content should include("5:  (* Suspended *)")
      content should include("IF CntrlCmd = CMD_UNSUSPEND AND (UnitMode = MODE_PRODUCING) THEN State := 14; END_IF")
      content should include("14:  (* Unsuspending *)\n        State := 6;")

  // ── Unit modes (M42.12) ───────────────────────────────────────────────────

  // A mode guard names a condition, and conditions live in the unit's catalog.
  private val guardedProject = phaseProject.copy(cells = Vector(
    phaseCell.copy(units = Vector(phaseUnit.copy(
      conditions = ConditionCatalog(Map("safeToStart" -> Condition.Status(Tag("XZ-01"))),
                                    Vector("safeToStart")))))))

  describe("Phase FB — the mode in force"):

    it("takes the mode as an input, since the unit owns it"):
      phaseFile("PhaseCell", "fill") should include("UnitMode   : INT := 1;")

    it("names the mode numbers rather than writing them into the tests"):
      val content = phaseFile("PhaseCell", "fill")
      content should include("MODE_PRODUCING   : INT := 1;")
      content should include("MODE_MAINTENANCE : INT := 2;")
      content should include("MODE_MANUAL      : INT := 3;")

    it("leaves an arc every mode keeps free of a mode test"):
      phaseFile("PhaseCell", "fill") should include("IF CntrlCmd = CMD_START THEN State := 3; END_IF")

    it("groups the modes that share an arc into one test"):
      val trimmed = UnitMode("Trim", 4, UnitMode.allStates -- Set("suspending", "suspended", "unsuspending"))
      val proj    = phaseProject.copy(modes = UnitMode.standard :+ trimmed)
      // Producing is the only mode left with the Suspend family, so the test
      // stays a single comparison rather than an OR of three.
      phaseFile("PhaseCell", "fill", proj) should
        include("IF CntrlCmd = CMD_SUSPEND AND (UnitMode = MODE_PRODUCING) THEN State := 13; END_IF")

    it("emits nothing at all for an arc no mode keeps"):
      val proj = phaseProject.copy(modes = Vector(UnitMode.Maintenance))
      phaseFile("PhaseCell", "fill", proj) should not include "State := 13;"

    // What the user asked for: the transition still fires on the command variable,
    // but only while the condition the author chose holds.
    it("puts the mode's command guard in front of the command"):
      val gated = UnitMode.Producing.copy(commandGuards = Map("Start" -> ConditionRef("safeToStart")))
      phaseFile("PhaseCell", "fill", guardedProject.copy(modes = Vector(gated))) should
        include("IF CntrlCmd = CMD_START AND (XZ_01) THEN State := 3; END_IF")

    it("flags an unresolvable guard in the emitted code rather than dropping it"):
      val gated = UnitMode.Producing.copy(commandGuards = Map("Start" -> ConditionRef("nonesuch")))
      phaseFile("PhaseCell", "fill", guardedProject.copy(modes = Vector(gated))) should
        include("SIGMA:TODO unresolved mode guard 'nonesuch'")

    it("emits one line per distinct guard when modes gate a command differently"):
      val producing   = UnitMode.Producing.copy(commandGuards = Map("Start" -> ConditionRef("safeToStart")))
      val maintenance = UnitMode.Maintenance
      val out = phaseFile("PhaseCell", "fill",
        guardedProject.copy(modes = Vector(producing, maintenance)))
      out should include("IF CntrlCmd = CMD_START AND (UnitMode = MODE_PRODUCING) AND (XZ_01) THEN State := 3; END_IF")
      out should include("IF CntrlCmd = CMD_START AND (UnitMode = MODE_MAINTENANCE) THEN State := 3; END_IF")

    // The gap the registry closed: Complete accepted no command at all before
    // M42.12, so a completed phase could only be reset by cycling power.
    it("gives Complete the arcs the state machine has always had"):
      val content = phaseFile("PhaseCell", "fill")
      content should include("17:  (* Complete *)")
      content should include("IF CntrlCmd = CMD_RESET THEN State := 15; END_IF")
      content should include("IF CntrlCmd = CMD_STOP THEN State := 7; END_IF")

    // A transitional state may be aborted out of; the command is emitted after the
    // auto-advance so it wins.
    it("lets a command override an auto-advance, by emitting it afterwards"):
      phaseFile("PhaseCell", "fill") should
        include("3:  (* Starting *)\n        State := 6;\n        IF CntrlCmd = CMD_STOP THEN State := 7; END_IF")

    // The unit owns the mode and every phase reads it, so the sequencer has to
    // carry it down — a phase FB whose UnitMode input is never connected sits in
    // mode 1 forever, which is the whole feature not working through that path.
    it("the sequencer takes the mode and passes it to every phase it calls"):
      val seq = filesFor(phaseProject).find(_.path.endsWith("phase_sequencer_U_PH.st"))
        .getOrElse(fail("sequencer not generated")).content
      seq should include("UnitMode := U_PH_Status.UnitModeCurrent")

  // ── Phase function block: EM state assignments ────────────────────────────

  describe("Phase EM state assignments"):

    it("Execute state assigns EM FB State using state index"):
      // fillPhase.execute: EM-DO → heating (index 0)
      phaseFile("PhaseCell", "fill") should include("U_PH_EM_DO.State := 0;  (* heating *)")

    it("Aborting state assigns EM FB State using state index"):
      // fillPhase.aborting: EM-DO → off (index 2)
      phaseFile("PhaseCell", "fill") should include("U_PH_EM_DO.State := 2;  (* off *)")

    it("auto-advance states with no DeviceStatus emit no EM assignments"):
      val content = phaseFile("PhaseCell", "fill")
      // Resetting, Starting, Completing, Holding have no assignments in fillPhase
      content should not include "15:  (* Resetting *)\n        FB_"
      content should not include "3:  (* Starting *)\n        FB_"

  // ── Phase function block: Machine slot inner CASE ─────────────────────────

  describe("Phase Machine slot — inner CASE"):

    val sensor = Condition.Status(Tag("TT-01"))
    val machinePhase = Phase(
      name    = "machine-phase",
      execute = PhaseSlot.Machine(
        subStatuses = Vector(
          SubStatus("heat-up",  Vector(DeviceStatus(EmRef("EM-DO"), StateRef("heating")))),
          SubStatus("hold",     Vector(DeviceStatus(EmRef("EM-DO"), StateRef("close"))))
        ),
        transitions = Vector(
          Transition(ConditionRef("ready"), TransitionTarget.ToSubStatus("hold")),
          Transition(ConditionRef("done"),  TransitionTarget.ToOuterState("completing"))
        )
      ),
      aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-DO"), StateRef("off"))))
    )
    val catalog = ConditionCatalog(Map("ready" -> sensor, "done" -> sensor))
    val machineUnit = ProcessUnit(
      "U-MCH", "Machine Unit", catalog,
      Vector(doEM),
      Phases(PhaseModelKind.StateMachine, Vector(machinePhase))
    )
    val machineProject = SigmaProject(cells = Vector(ProcessCell("MachineCell", "MC", Vector(machineUnit))))

    def machineFile: String = phaseFile("MachineCell", "machine-phase", machineProject)

    it("VAR block contains SubState_Execute : INT := 0 for a Machine execute slot"):
      machineFile should include("SubState_Execute : INT := 0;")

    it("no SubState variable emitted for Flat slots"):
      machineFile should not include "SubState_Aborting"

    // F_0068 — ten of the seventeen got the CASE and no declaration, so the phase did not compile.
    it("declares the sub-status of a machine in any state, and resets it with the phase"):
      OuterStateRegistry.all.foreach { s =>
        val phase = Phase.empty("machine-phase").withSlot(s.key, machinePhase.execute)
        val unit  = machineUnit.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(phase)))
        val file  = phaseFile("MachineCell", "machine-phase",
          SigmaProject(cells = Vector(ProcessCell("MachineCell", "MC", Vector(unit)))))
        val v     = s"SubState_${s.label}"
        withClue(s"${s.key}: ") {
          file should include(s"CASE $v OF")
          file should include(s"    $v : INT := 0;\n")
          file.substring(0, file.indexOf("CASE State OF")) should include(s"    $v := 0;\n")
        }
      }

    it("inner CASE opens on SubState_Execute inside outer case 4"):
      machineFile should include("CASE SubState_Execute OF")

    it("each sub-status gets its own numbered case with EM assignments"):
      val content = machineFile
      content should include("0:  (* heat-up *)")
      content should include("U_MCH_EM_DO.State := 0;  (* heating *)")
      content should include("1:  (* hold *)")
      content should include("U_MCH_EM_DO.State := 1;  (* close *)")

    // F_0069 — one IF each let the last arc that held win, where the simulation takes the first.
    it("writes the transitions as one IF, in their order, so the first that holds wins"):
      // "completing" is 16 under PackML numbering (M42.1)
      machineFile should include(
        """                IF TT_01.Val_Act THEN SubState_Execute := 1;  (* → hold *)
          |                ELSIF TT_01.Val_Act THEN State := 16; SubState_Execute := 0;  (* → completing *)
          |                END_IF
          |""".stripMargin.replace("\r", ""))

    // F_0069 — PhaseRunner acts on an exit only in a stable state. A hand-off raised RequestedPhase
    // from the others too, and the unit's program obeyed it.
    it("acts on an exit in the stable states only; elsewhere it restarts the sub-statuses"):
      val exits = Vector(TransitionTarget.ToPhase("other"), TransitionTarget.ToOuterState("held"))
      for s <- OuterStateRegistry.all; exit <- exits do
        val slot  = PhaseSlot.Machine(Vector(SubStatus("a"), SubStatus("b")), Vector(Transition(ConditionRef("ready"), exit)))
        val phase = Phase.empty("machine-phase").withSlot(s.key, slot)
        val unit  = machineUnit.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(phase, Phase.empty("other"))))
        val file  = phaseFile("MachineCell", "machine-phase",
          SigmaProject(cells = Vector(ProcessCell("MachineCell", "MC", Vector(unit)))))
        val moves = if s.isTransitional then "" else exit match
          case TransitionTarget.ToPhase(_) => "RequestedPhase := 2; State := 17; "
          case _                           => "State := 11; "
        withClue(s"${s.key}, $exit: ") {
          file should include(s"                IF TT_01.Val_Act THEN ${moves}SubState_${s.label} := 0;  (* ")
        }

    // F_0074 — a command wrote State alone, so a phase aborted in the middle of its sequence started
    // again from there.
    describe("entering a state (F_0074)"):
      val sequence = machinePhase.execute
      def source(phase: Phase): String =
        val unit = machineUnit.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(phase)))
        phaseFile("MachineCell", "machine-phase",
          SigmaProject(cells = Vector(ProcessCell("MachineCell", "MC", Vector(unit)))))
      def branch(file: String, label: String): String =
        val from = file.indexOf(s"(* $label *)\n")
        file.slice(from, file.indexOf("\n\n", from))
      lazy val out = source(machinePhase.withSlot("held", sequence).withSlot("aborting", sequence)
        .copy(timers = Vector(PhaseTimer("step", TimerKind.SubstateDuration), PhaseTimer("run", TimerKind.PhaseDuration))))

      it("clears its sub-status and the sub-status timers, by a command and by the automatic advance"):
        branch(out, "Execute") should include(
          "THEN State := 8; SubState_Aborting := 0; timer_step := 0; END_IF  (* → Aborting *)")
        branch(out, "Holding") should include("        State := 11; SubState_Held := 0; timer_step := 0;\n")

      it("does not clear Execute's, which resumes after a Hold: Resetting clears it"):
        out should not include "State := 6; SubState_Execute"
        branch(out, "Unholding") should include("        State := 6;\n")
        branch(out, "Resetting") should include("        SubState_Execute := 0;\n")

      it("clears the timers when a state that used them is left, so Execute does not resume with its count"):
        branch(out, "Held") should include("THEN State := 12; timer_step := 0; END_IF  (* → Unholding *)")
        branch(out, "Held") should include("THEN State := 8; SubState_Aborting := 0; timer_step := 0; END_IF")
        branch(out, "Aborting") should endWith("        State := 9; timer_step := 0;")

      it("leaves the timers alone when Execute is left for a state without sub-statuses"):
        branch(out, "Execute") should include("THEN State := 10; END_IF")

      it("clears the sub-status a transition leads to"):
        val toHeld = PhaseSlot.Machine(Vector(SubStatus("a")),
          Vector(Transition(ConditionRef("ready"), TransitionTarget.ToOuterState("held"))))
        source(machinePhase.withSlot("execute", toHeld).withSlot("held", sequence)) should include(
          "THEN State := 11; SubState_Held := 0; SubState_Execute := 0;  (* → held *)")

    it("inner CASE closes with END_CASE"):
      machineFile should include("END_CASE")

    it("unresolved condition emits FALSE with TODO comment"):
      val unknownCatalog = ConditionCatalog(Map.empty)
      val unknownUnit = machineUnit.copy(conditions = unknownCatalog)
      val unknownProject = SigmaProject(cells = Vector(ProcessCell("MachineCell", "MC", Vector(unknownUnit))))
      phaseFile("MachineCell", "machine-phase", unknownProject) should include("FALSE (* TODO: unresolved condition 'ready' *)")

  // ── Nested EM support (M26.5) ────────────────────────────────────────────

  describe("StGenerator — nested EM (M26.5)"):

    val innerDo  = PrimitiveCM(CmType.DO, Tag("M-INNER-01"), "Inner Motor")
    val innerState = State("running", Vector(Command(CmRef(Tag("M-INNER-01")), "start")))
    val innerEm  = EquipmentModule("pump01", "Inner Pump",
      controlModules = Vector(innerDo),
      states         = Vector(innerState)
    )
    val outerEm  = EquipmentModule("arbiter", "Arbiter",
      states           = Vector(State("Lead1", Vector.empty)),
      equipmentModules = Vector(innerEm)
    )
    val nestedUnit    = ProcessUnit("U-01", "U", ConditionCatalog(Map.empty), Vector(outerEm),
      Phases(PhaseModelKind.StateMachine, Vector.empty))
    val nestedCell    = ProcessCell("NC", "Nested Cell", Vector(nestedUnit))
    val nestedProject = SigmaProject(cells = Vector(nestedCell))
    val nestedFiles   = StGenerator.generate(nestedProject)

    it("PlcIdentifiers.ident replaces slash with underscore"):
      PlcIdentifiers.ident("arbiter/pump01") shouldBe "arbiter_pump01"

    it("generates a separate em file for each inner EM using full path"):
      nestedFiles.map(_.path) should contain("st/NC/em_U_01_arbiter.st")
      nestedFiles.map(_.path) should contain("st/NC/em_U_01_arbiter_pump01.st")

    it("outer EM FB declares inner EM FB instance in VAR block"):
      val outerFb = nestedFiles.find(_.path == "st/NC/em_U_01_arbiter.st").get.content
      outerFb should include("pump01 : FB_U_01_arbiter_pump01;")

    it("outer EM FB calls inner EM FB before CASE statement"):
      val outerFb = nestedFiles.find(_.path == "st/NC/em_U_01_arbiter.st").get.content
      val callIdx  = outerFb.indexOf("pump01();")
      val caseIdx  = outerFb.indexOf("CASE State OF")
      callIdx should be >= 0
      callIdx should be < caseIdx

    it("inner EM FB is a standalone function block"):
      val innerFb = nestedFiles.find(_.path == "st/NC/em_U_01_arbiter_pump01.st").get.content
      innerFb should startWith("FUNCTION_BLOCK FB_U_01_arbiter_pump01")


    it("globals block includes inner EM CM tags"):
      val globals = nestedFiles.find(_.path == "st/NC/globals.st").get.content
      globals should include("M_INNER_01_Q")

    it("phase using slash-path EmRef generates member-access FB reference"):
      val innerDs    = DeviceStatus(EmRef("arbiter/pump01"), StateRef("running"))
      val phase      = Phase("fill",
        execute  = PhaseSlot.Flat(Vector(innerDs)),
        aborting = PhaseSlot.Flat()
      )
      val phUnit     = nestedUnit.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(phase)))
      val phProject  = SigmaProject(cells = Vector(ProcessCell("PC", "PC", Vector(phUnit))))
      val content    = StGenerator.generate(phProject).find(_.path == "st/PC/phase_U_01_fill.st").get.content
      content should include("U_01_arbiter.pump01.State")

    it("phase using top-level EmRef still generates direct FB reference"):
      val outerDs    = DeviceStatus(EmRef("arbiter"), StateRef("Lead1"))
      val phase      = Phase("fill",
        execute  = PhaseSlot.Flat(Vector(outerDs)),
        aborting = PhaseSlot.Flat()
      )
      val phUnit     = nestedUnit.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(phase)))
      val phProject  = SigmaProject(cells = Vector(ProcessCell("PC", "PC", Vector(phUnit))))
      val content    = StGenerator.generate(phProject).find(_.path == "st/PC/phase_U_01_fill.st").get.content
      content should include("U_01_arbiter.State")

  // ── Unit-level phase sequencer (M28.4) ────────────────────────────────────

  describe("Phase sequencer dispatch (M28.4)"):

    // Two phases: "fill" hands off to "drain" from its execute slot.
    val levelHigh = Condition.Status(Tag("LT-01"))
    val seqCatalog = ConditionCatalog(Map("levelHigh" -> levelHigh), Vector("levelHigh"))

    def ph(name: String, execute: PhaseSlot = PhaseSlot.Flat()) =
      Phase(name, execute = execute, aborting = PhaseSlot.Flat())

    val handoffSlot = PhaseSlot.Machine(
      Vector(SubStatus("step1", Vector(DeviceStatus(EmRef("EM-DO"), StateRef("off"))))),
      Vector(Transition(ConditionRef("levelHigh"), TransitionTarget.ToPhase("drain")))
    )

    val seqUnit = ProcessUnit("U-SEQ", "Sequenced Unit", seqCatalog, Vector(doEM),
      Phases(PhaseModelKind.StateMachine, Vector(ph("fill", handoffSlot), ph("drain"))))
    val seqProject = SigmaProject(cells = Vector(ProcessCell("SeqCell", "Seq", Vector(seqUnit))))
    val seqFiles   = StGenerator.generate(seqProject)

    def seqProgram: String =
      seqFiles.find(_.path == "st/SeqCell/phase_sequencer_U_SEQ.st")
        .getOrElse(fail("sequencer file not generated")).content

    it("emits one sequencer PROGRAM per unit that has phases"):
      seqFiles.map(_.path) should contain("st/SeqCell/phase_sequencer_U_SEQ.st")

    it("does not emit a sequencer for a unit with no phases"):
      // emUnit has Phases(..., Vector.empty)
      filesFor(emProject).map(_.path).exists(_.contains("phase_sequencer")) shouldBe false

    it("PROGRAM name is {unitId}_PhaseSequencer"):
      seqProgram should include("PROGRAM U_SEQ_PhaseSequencer")

    it("declares one FB instance per phase"):
      seqProgram should include("fb_fill : FB_Phase_U_SEQ_fill;")
      seqProgram should include("fb_drain : FB_Phase_U_SEQ_drain;")

    it("dispatches on ActivePhase so exactly one phase FB runs per scan"):
      seqProgram should include("CASE ActivePhase OF")
      seqProgram should include("1:  (* fill *)")
      seqProgram should include("2:  (* drain *)")

    it("switches ActivePhase when the running FB raises RequestedPhase"):
      seqProgram should include("IF fb_fill.RequestedPhase <> 0 THEN")
      seqProgram should include("ActivePhase  := fb_fill.RequestedPhase;")

    it("arms ResetPending on hand-off and passes it to the incoming phase"):
      seqProgram should include("ResetPending := TRUE;")
      seqProgram should include("ResetPhase := ResetPending)")

    it("phase FB exposes RequestedPhase as an output"):
      val fill = seqFiles.find(_.path == "st/SeqCell/phase_U_SEQ_fill.st").get.content
      fill should include("VAR_OUTPUT")
      fill should include("RequestedPhase : INT := 0;")

    it("phase FB accepts a ResetPhase input and clears its state on it"):
      val fill = seqFiles.find(_.path == "st/SeqCell/phase_U_SEQ_fill.st").get.content
      fill should include("ResetPhase : BOOL;")
      fill should include("IF ResetPhase THEN")
      // Stopped is 2 under PackML numbering; 0 now means no state at all.
      fill should include("State := 2;")

    it("ToPhase arc sets RequestedPhase to the 1-based target index and settles to Complete"):
      val fill = seqFiles.find(_.path == "st/SeqCell/phase_U_SEQ_fill.st").get.content
      // "drain" is the 2nd phase → index 2; Complete is 17 under PackML numbering
      fill should include("RequestedPhase := 2; State := 17;")
      fill should include("(* → phase 'drain' *)")

    it("no longer emits the M28.4 TODO placeholder"):
      seqFiles.find(_.path == "st/SeqCell/phase_U_SEQ_fill.st").get.content should not include "TODO M28.4"

  // ── AlwaysTrue transition guard (1.9) ─────────────────────────────────────

  describe("AlwaysTrue transition guard (1.9)"):

    // An unguarded arc: ConditionRef.AlwaysTrue is a sentinel and is deliberately
    // absent from the catalog, so the emitted guard must not be the dead-code
    // "unresolved condition" placeholder.
    val alwaysPhase = Phase("always",
      execute  = PhaseSlot.Machine(
        Vector(SubStatus("s1", Vector.empty), SubStatus("s2", Vector.empty)),
        Vector(Transition(ConditionRef.AlwaysTrue, TransitionTarget.ToSubStatus("s2")))),
      aborting = PhaseSlot.Flat())
    val alwaysUnit = ProcessUnit("U-AT", "Always", ConditionCatalog(Map.empty), Vector(doEM),
      Phases(PhaseModelKind.StateMachine, Vector(alwaysPhase)))
    val alwaysProject = SigmaProject(cells = Vector(ProcessCell("AtCell", "At", Vector(alwaysUnit))))

    def alwaysSt: String =
      StGenerator.generate(alwaysProject)
        .find(_.path == "st/AtCell/phase_U_AT_always.st").get.content

    it("emits TRUE for an AlwaysTrue guard"):
      alwaysSt should include("IF TRUE THEN")

    it("does not emit the unresolved-condition placeholder for the sentinel"):
      alwaysSt should not include "__always_true__"
      alwaysSt should not include "TODO: unresolved condition"
