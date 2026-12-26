package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class CmExecutorSpec extends AnyFunSpec with Matchers:

  // ── Fixtures ──────────────────────────────────────────────────────────────

  private val heaterTag = Tag("HT-01")
  private val sensorTag = Tag("LS-01")
  private val motorTag  = Tag("M-01")
  private val tempTag   = Tag("TT-01")

  private val heaterCm = PrimitiveCM(CmType.DO, heaterTag, "Heater")
  private val sensorCm = PrimitiveCM(CmType.DI, sensorTag, "Level Switch")
  private val motorCm  = PrimitiveCM(CmType.AO, motorTag,  "Motor")
  private val tempCm   = PrimitiveCM(CmType.AI, tempTag,   "Temperature")

  private val heatingState = State("heating", Vector(
    Command(CmRef(heaterTag), "start")
  ))
  private val coolState = State("cool", Vector(
    Command(CmRef(heaterTag), "stop")
  ))
  private val runFastState = State("run_fast", Vector(
    Command(CmRef(motorTag), "start", Some(CommandValue.Param(ParamRef("speed"))))
  ))
  private val stopState = State("stopped", Vector(
    Command(CmRef(motorTag), "stop")
  ))

  private val doEM = EquipmentModule("EM-DO", "Heater EM",
    controlModules = Vector(heaterCm),
    states         = Vector(heatingState, coolState))

  private val diEM = EquipmentModule("EM-DI", "Level EM",
    controlModules = Vector(sensorCm),
    states         = Vector.empty)

  private val aoEM = EquipmentModule("EM-AO", "Motor EM",
    controlModules = Vector(motorCm),
    states         = Vector(runFastState, stopState))

  private val aiEM = EquipmentModule("EM-AI", "Temp EM",
    controlModules = Vector(tempCm),
    states         = Vector.empty)

  private val emptyConditions = ConditionCatalog(Map.empty)

  // ── composite CM fixtures (SIGMA §1.14) ─────────────────────────────────────────
  // At class level: a `val` inside a `describe` body is not allowed, since the
  // body is an expression rather than a template.

  private val compValve = CM_V2S(Tag("XV-01-cmd"), Tag("XV-01-fb"), "Feed valve")
  private val compCv    = CM_CV(Tag("FCV-01-sp"), Tag("FCV-01-pv"), "Flow valve")

  private val valveEm = EquipmentModule("EM-V", "Valve EM",
    controlModules = Vector(compValve),
    states = Vector(
      State("open",   Vector(Command(CmRef(Tag("XV-01-cmd")), "Open"))),
      State("closed", Vector(Command(CmRef(Tag("XV-01-cmd")), "Close")))
    ))

  private val cvEm = EquipmentModule("EM-CV", "Flow EM",
    controlModules = Vector(compCv),
    states = Vector(
      State("dosing", Vector(Command(CmRef(Tag("FCV-01-sp")), "Set", Some(CommandValue.Literal(42.5)))))
    ))

  private def unit(ems: EquipmentModule*): ProcessUnit =
    ProcessUnit("U-01", "Test Unit", emptyConditions, ems.toVector,
      Phases(PhaseModelKind.StateMachine, Vector.empty))

  private def active(emId: String, state: String): EmActivation =
    EmActivation.active(emId, state)

  // ── DO CM ─────────────────────────────────────────────────────────────────

  describe("DO CM"):

    it("Commands_AutoIn is TRUE when ON-action command is active"):
      val out = CmExecutor.compute(unit(doEM), Vector(active("EM-DO", "heating")), SignalMap.empty, 0L)
      out("HT-01").asInstanceOf[DoOutput].commandsAutoIn shouldBe true

    it("Commands_AutoIn is FALSE when OFF-action command is active"):
      val out = CmExecutor.compute(unit(doEM), Vector(active("EM-DO", "cool")), SignalMap.empty, 0L)
      out("HT-01").asInstanceOf[DoOutput].commandsAutoIn shouldBe false

    it("Commands_AutoIn is FALSE when EM has no active state"):
      val out = CmExecutor.compute(unit(doEM), Vector(EmActivation.idle("EM-DO")), SignalMap.empty, 0L)
      out("HT-01").asInstanceOf[DoOutput].commandsAutoIn shouldBe false

    it("Val_Act is TRUE when Commands_AutoIn is TRUE and not interlocked"):
      val out = CmExecutor.compute(unit(doEM), Vector(active("EM-DO", "heating")), SignalMap.empty, 0L)
      val do1 = out("HT-01").asInstanceOf[DoOutput]
      do1.valAct shouldBe true
      do1.valEff shouldBe true

    it("Val_Act is FALSE when Commands_AutoIn is FALSE"):
      val out = CmExecutor.compute(unit(doEM), Vector(active("EM-DO", "cool")), SignalMap.empty, 0L)
      out("HT-01").asInstanceOf[DoOutput].valAct shouldBe false

    it("Val_Interlock is FALSE for AlwaysTrue interlock"):
      val out = CmExecutor.compute(unit(doEM), Vector(active("EM-DO", "heating")), SignalMap.empty, 0L)
      out("HT-01").asInstanceOf[DoOutput].valInterlock shouldBe false

    it("Val_Act is FALSE and Val_Interlock is TRUE when interlock condition is active"):
      val condRef = ConditionRef("high_level")
      val cond    = Condition.Status(sensorTag)
      val catalog = ConditionCatalog(Map(condRef.name -> cond))
      val lockedHeater = heaterCm.copy(interlock = condRef)
      val lockedEM = EquipmentModule("EM-DO", "Heater EM",
        controlModules = Vector(lockedHeater),
        states         = Vector(heatingState))
      val lockedUnit = ProcessUnit("U-01", "Test", catalog, Vector(lockedEM),
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      // Sensor is ON → permit = TRUE → Val_Interlock = NOT TRUE = FALSE
      val signals1 = SignalMap.of("LS-01" -> 1.0)
      val out1 = CmExecutor.compute(lockedUnit, Vector(active("EM-DO", "heating")), signals1, 0L)
      out1("HT-01").asInstanceOf[DoOutput].valInterlock shouldBe false
      out1("HT-01").asInstanceOf[DoOutput].valAct shouldBe true

      // Sensor is OFF → permit = FALSE → Val_Interlock = NOT FALSE = TRUE → output locked
      val signals0 = SignalMap.of("LS-01" -> 0.0)
      val out0 = CmExecutor.compute(lockedUnit, Vector(active("EM-DO", "heating")), signals0, 0L)
      out0("HT-01").asInstanceOf[DoOutput].valInterlock shouldBe true
      out0("HT-01").asInstanceOf[DoOutput].valAct shouldBe false

  // ── DI CM ─────────────────────────────────────────────────────────────────

  describe("DI CM"):

    it("Val_Raw and Val_Eff follow the signal map (ON)"):
      val out = CmExecutor.compute(unit(diEM), Vector(EmActivation.idle("EM-DI")),
        SignalMap.of("LS-01" -> 1.0), 0L)
      val di = out("LS-01").asInstanceOf[DiOutput]
      di.valRaw shouldBe true
      di.valEff shouldBe true

    it("Val_Raw and Val_Eff follow the signal map (OFF)"):
      val out = CmExecutor.compute(unit(diEM), Vector(EmActivation.idle("EM-DI")),
        SignalMap.empty, 0L)
      val di = out("LS-01").asInstanceOf[DiOutput]
      di.valRaw shouldBe false
      di.valEff shouldBe false

  // ── AO CM ─────────────────────────────────────────────────────────────────

  describe("AO CM"):

    it("Val_AutoIn is resolved from recipe params when command has a ParamRef"):
      val out = CmExecutor.compute(unit(aoEM), Vector(active("EM-AO", "run_fast")),
        SignalMap.empty, 0L, Map("speed" -> 75.0))
      out("M-01").asInstanceOf[AoOutput].valAutoIn shouldBe 75.0

    it("Val_AutoIn defaults to 0.0 for a stop command with no value"):
      val out = CmExecutor.compute(unit(aoEM), Vector(active("EM-AO", "stopped")),
        SignalMap.empty, 0L)
      out("M-01").asInstanceOf[AoOutput].valAutoIn shouldBe 0.0

    it("Val_AutoIn is 0.0 when param is missing from the params map"):
      val out = CmExecutor.compute(unit(aoEM), Vector(active("EM-AO", "run_fast")),
        SignalMap.empty, 0L, Map.empty)
      out("M-01").asInstanceOf[AoOutput].valAutoIn shouldBe 0.0

    it("Val_Act equals Val_AutoIn when not interlocked"):
      val out = CmExecutor.compute(unit(aoEM), Vector(active("EM-AO", "run_fast")),
        SignalMap.empty, 0L, Map("speed" -> 50.0))
      val ao = out("M-01").asInstanceOf[AoOutput]
      ao.valInterlock shouldBe false
      ao.valAct shouldBe 50.0
      ao.valEff shouldBe 50.0

    it("Val_Act is 0.0 when interlocked even if Val_AutoIn is non-zero"):
      val condRef = ConditionRef("level_ok")
      val cond    = Condition.Status(sensorTag)
      val catalog = ConditionCatalog(Map(condRef.name -> cond))
      val lockedMotor = motorCm.copy(interlock = condRef)
      val lockedEM = EquipmentModule("EM-AO", "Motor EM",
        controlModules = Vector(lockedMotor),
        states         = Vector(runFastState))
      val lockedUnit = ProcessUnit("U-01", "Test", catalog, Vector(lockedEM),
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      // Sensor OFF → permit = FALSE → Val_Interlock = TRUE → locked
      val out = CmExecutor.compute(lockedUnit, Vector(active("EM-AO", "run_fast")),
        SignalMap.empty, 0L, Map("speed" -> 80.0))
      val ao = out("M-01").asInstanceOf[AoOutput]
      ao.valInterlock shouldBe true
      ao.valAct shouldBe 0.0

  // ── AI CM ─────────────────────────────────────────────────────────────────

  describe("AI CM"):

    it("Val_Raw and Val_Eff carry the engineering value from the signal map"):
      val out = CmExecutor.compute(unit(aiEM), Vector(EmActivation.idle("EM-AI")),
        SignalMap.of("TT-01" -> 85.3), 0L)
      val ai = out("TT-01").asInstanceOf[AiOutput]
      ai.valRaw shouldBe 85.3 +- 0.001
      ai.valEff shouldBe 85.3 +- 0.001

    it("Val_Raw is 0.0 when the tag is absent from the signal map"):
      val out = CmExecutor.compute(unit(aiEM), Vector(EmActivation.idle("EM-AI")),
        SignalMap.empty, 0L)
      out("TT-01").asInstanceOf[AiOutput].valRaw shouldBe 0.0

    it("alarm flags are all false when configParams is empty and value is within defaults"):
      val out = CmExecutor.compute(unit(aiEM), Vector(EmActivation.idle("EM-AI")),
        SignalMap.of("TT-01" -> 50.0), 0L)
      val ai = out("TT-01").asInstanceOf[AiOutput]
      ai.hi   shouldBe false
      ai.hiHi shouldBe false
      ai.lo   shouldBe false
      ai.loLo shouldBe false

    it("hi fires when value >= Config_H (registry default 90.0) with AlmOn enabled"):
      val out = CmExecutor.compute(unit(aiEM), Vector(EmActivation.idle("EM-AI")),
        SignalMap.of("TT-01" -> 90.0), 0L)
      out("TT-01").asInstanceOf[AiOutput].hi shouldBe true

    it("hi does not fire when value is just below Config_H default"):
      val out = CmExecutor.compute(unit(aiEM), Vector(EmActivation.idle("EM-AI")),
        SignalMap.of("TT-01" -> 89.9), 0L)
      out("TT-01").asInstanceOf[AiOutput].hi shouldBe false

    it("hiHi fires when value >= Config_HH (registry default 100.0)"):
      val out = CmExecutor.compute(unit(aiEM), Vector(EmActivation.idle("EM-AI")),
        SignalMap.of("TT-01" -> 100.0), 0L)
      out("TT-01").asInstanceOf[AiOutput].hiHi shouldBe true

    it("lo fires when value <= Config_L (registry default 10.0)"):
      val out = CmExecutor.compute(unit(aiEM), Vector(EmActivation.idle("EM-AI")),
        SignalMap.of("TT-01" -> 10.0), 0L)
      out("TT-01").asInstanceOf[AiOutput].lo shouldBe true

    it("loLo fires when value <= Config_LL (registry default 0.0)"):
      val out = CmExecutor.compute(unit(aiEM), Vector(EmActivation.idle("EM-AI")),
        SignalMap.of("TT-01" -> 0.0), 0L)
      out("TT-01").asInstanceOf[AiOutput].loLo shouldBe true

    it("uses configParams when they override registry defaults"):
      val customAi = PrimitiveCM(CmType.AI, tempTag, "Temperature",
        configParams = Map("Config_H" -> 70.0, "Config_HH" -> 80.0))
      val customEM   = EquipmentModule("EM-AI", "Temp EM", controlModules = Vector(customAi))
      val customUnit = unit(customEM)
      val out = CmExecutor.compute(customUnit, Vector(EmActivation.idle("EM-AI")),
        SignalMap.of("TT-01" -> 75.0), 0L)
      val ai = out("TT-01").asInstanceOf[AiOutput]
      ai.hi   shouldBe true   // 75 >= 70 (custom H)
      ai.hiHi shouldBe false  // 75 < 80 (custom HH)

    it("suppresses all alarms when Config_AlmOn is set to 0 (disabled)"):
      val noAlm = PrimitiveCM(CmType.AI, tempTag, "Temperature",
        configParams = Map("Config_AlmOn" -> 0.0))
      val noAlmEM   = EquipmentModule("EM-AI", "Temp EM", controlModules = Vector(noAlm))
      val out = CmExecutor.compute(unit(noAlmEM), Vector(EmActivation.idle("EM-AI")),
        SignalMap.of("TT-01" -> 150.0), 0L)
      val ai = out("TT-01").asInstanceOf[AiOutput]
      ai.hi   shouldBe false
      ai.hiHi shouldBe false

    it("suppresses hi when Config_Enable_H is 0 even if value exceeds threshold"):
      val disabledH = PrimitiveCM(CmType.AI, tempTag, "Temperature",
        configParams = Map("Config_Enable_H" -> 0.0))
      val disEM  = EquipmentModule("EM-AI", "Temp EM", controlModules = Vector(disabledH))
      val out = CmExecutor.compute(unit(disEM), Vector(EmActivation.idle("EM-AI")),
        SignalMap.of("TT-01" -> 95.0), 0L)
      out("TT-01").asInstanceOf[AiOutput].hi shouldBe false

  // ── Multi-EM unit ─────────────────────────────────────────────────────────

  describe("Multi-EM unit"):

    it("computes outputs for all EMs independently"):
      val mixedUnit = unit(doEM, aiEM)
      val out = CmExecutor.compute(mixedUnit,
        Vector(active("EM-DO", "heating"), EmActivation.idle("EM-AI")),
        SignalMap.of("TT-01" -> 42.0), 0L)
      out("HT-01").asInstanceOf[DoOutput].commandsAutoIn shouldBe true
      out("TT-01").asInstanceOf[AiOutput].valRaw shouldBe 42.0

    it("result map contains one entry per primitive CM"):
      val allUnit = unit(doEM, diEM, aoEM, aiEM)
      val activations = Vector(
        active("EM-DO", "heating"),
        EmActivation.idle("EM-DI"),
        active("EM-AO", "run_fast"),
        EmActivation.idle("EM-AI")
      )
      val out = CmExecutor.compute(allUnit, activations, SignalMap.empty, 0L)
      out.keySet shouldBe Set("HT-01", "LS-01", "M-01", "TT-01")

  // ── RuntimeSnapshot integration ────────────────────────────────────────────

  describe("RuntimeSnapshot cmOutputs field"):

    it("defaults to Map.empty when not provided"):
      val snapshot = RuntimeSnapshot.initial()
      snapshot.cmOutputs shouldBe Map.empty

    it("accepts a CmOutput map"):
      val outputs  = Map("HT-01" -> DoOutput(true, false, true, true))
      val snapshot = RuntimeSnapshot(PhaseState.Execute, Vector.empty, SignalMap.empty, 1000L, outputs)
      snapshot.cmOutputs("HT-01") shouldBe DoOutput(true, false, true, true)

  // ── Inner EM support (M26.4) ──────────────────────────────────────────────

  describe("CmExecutor.compute — inner EM (M26.4)"):

    val innerCmTag = Tag("M-INNER-01")
    val innerCm    = PrimitiveCM(CmType.DO, innerCmTag, "Inner Motor")
    val innerState = State("running", Vector(Command(CmRef(innerCmTag), "start")))
    val innerEm    = EquipmentModule("pump01", "Inner Pump",
      controlModules = Vector(innerCm),
      states         = Vector(innerState)
    )
    val outerEm = EquipmentModule("arbiter", "Arbiter",
      controlModules   = Vector.empty,
      states           = Vector(State("Lead1", Vector.empty)),
      equipmentModules = Vector(innerEm)
    )
    val nestedUnit = unit(outerEm)

    it("computes CM outputs for an inner EM when activated via slash-path"):
      val activations = Vector(
        EmActivation.active("arbiter",        "Lead1"),
        EmActivation.active("arbiter/pump01", "running")
      )
      val out = CmExecutor.compute(nestedUnit, activations, SignalMap.empty, 0L)
      out should contain key "M-INNER-01"
      out("M-INNER-01").asInstanceOf[DoOutput].commandsAutoIn shouldBe true

    it("inner EM CM is OFF when inner EM has no activation"):
      val activations = Vector(EmActivation.active("arbiter", "Lead1"))
      val out = CmExecutor.compute(nestedUnit, activations, SignalMap.empty, 0L)
      out should contain key "M-INNER-01"
      out("M-INNER-01").asInstanceOf[DoOutput].commandsAutoIn shouldBe false

    it("outer and inner CM outputs are both present"):
      val outerCmTag = Tag("ARBITER-STATUS")
      val outerWithCm = outerEm.copy(
        controlModules = Vector(PrimitiveCM(CmType.DI, outerCmTag, "Arbiter Status"))
      )
      val u           = unit(outerWithCm)
      val activations = Vector(EmActivation.active("arbiter/pump01", "running"))
      val out         = CmExecutor.compute(u, activations, SignalMap.empty, 0L)
      out.keySet should contain("ARBITER-STATUS")
      out.keySet should contain("M-INNER-01")

  // ── composite CMs (SIGMA §1.14) ─────────────────────────────────────────────────
  //
  // Composites are not `PrimitiveCM`, so the executor skipped them and
  // simulation ignored every command on one — the same drop the generators had.
  // A composite is a bare I/O point: no interlock, no config params.

  describe("composite CM"):

    it("commands a discrete composite's command channel"):
      val out = CmExecutor.compute(unit(valveEm), Vector(active("EM-V", "open")), SignalMap.empty, 0L)
      out("XV-01-cmd").asInstanceOf[DoOutput].commandsAutoIn shouldBe true
      out("XV-01-cmd").asInstanceOf[DoOutput].valEff         shouldBe true

    it("releases it on an off-action"):
      val out = CmExecutor.compute(unit(valveEm), Vector(active("EM-V", "closed")), SignalMap.empty, 0L)
      out("XV-01-cmd").asInstanceOf[DoOutput].commandsAutoIn shouldBe false

    it("commands an analog composite with its setpoint"):
      val out = CmExecutor.compute(unit(cvEm), Vector(active("EM-CV", "dosing")), SignalMap.empty, 0L)
      out("FCV-01-sp").asInstanceOf[AoOutput].valEff shouldBe 42.5

    it("reads a composite's feedback channel from the signal map"):
      val signals = SignalMap.of("XV-01-fb" -> 1.0)
      val out = CmExecutor.compute(unit(valveEm), Vector(active("EM-V", "open")), signals, 0L)
      out("XV-01-fb").asInstanceOf[DiOutput].valEff shouldBe true

    it("reads an analog feedback channel, raising no alarms"):
      val signals = SignalMap.of("FCV-01-pv" -> 37.0)
      val out = CmExecutor.compute(unit(cvEm), Vector(active("EM-CV", "dosing")), signals, 0L)
      val ai  = out("FCV-01-pv").asInstanceOf[AiOutput]
      ai.valEff shouldBe 37.0
      // A composite carries no config params, so there are no thresholds to trip.
      ai.hiHi shouldBe false
      ai.loLo shouldBe false

    // Simulation and generated code must agree about which tags exist, or the
    // HMI shows a value for something the PLC never writes (and vice versa).
    it("yields an output for both channels of every composite"):
      val out = CmExecutor.compute(unit(valveEm, cvEm), Vector.empty, SignalMap.empty, 0L)
      out.keySet should contain allOf ("XV-01-cmd", "XV-01-fb", "FCV-01-sp", "FCV-01-pv")

  // ── SIGMA F_0043 — an interlock built from references ───────────────────────────────────

  describe("an interlock built from references (SIGMA F_0043)"):

    it("resolves the reference against the unit's catalog"):
      val catalog = ConditionCatalog(Map(
        "levelOk" -> Condition.Status(sensorTag),
        "permit"  -> Condition.Ref("levelOk")))
      val lockedEM = EquipmentModule("EM-DO", "Heater EM",
        controlModules = Vector(heaterCm.copy(interlock = ConditionRef("permit"))),
        states         = Vector(heatingState))
      val lockedUnit = ProcessUnit("U-01", "Test", catalog, Vector(lockedEM),
        Phases(PhaseModelKind.StateMachine, Vector.empty))
      val on  = CmExecutor.compute(lockedUnit, Vector(active("EM-DO", "heating")), SignalMap.of("LS-01" -> 1.0), 0L)
      val off = CmExecutor.compute(lockedUnit, Vector(active("EM-DO", "heating")), SignalMap.of("LS-01" -> 0.0), 0L)
      on("HT-01").asInstanceOf[DoOutput].valInterlock  shouldBe false
      off("HT-01").asInstanceOf[DoOutput].valInterlock shouldBe true

  // ── SIGMA F_0044 — a command's guards ──────────────────────────────────────────────────

  describe("a command's guards (SIGMA F_0044)"):

    // The "while" semantics: commanded while every guard holds, de-energised otherwise.
    val catalog = ConditionCatalog(Map(
      "levelOk" -> Condition.Status(sensorTag),
      "permit"  -> Condition.Ref("levelOk")))
    val guarded = EquipmentModule("EM-G", "Guarded EM",
      controlModules = Vector(heaterCm, motorCm),
      states = Vector(State("run", Vector(
        Command(CmRef(heaterTag), "start", guards = Vector(ConditionRef("permit"))),
        Command(CmRef(motorTag), "start", Some(CommandValue.Literal(40.0)), Vector(ConditionRef("levelOk")))))))
    val guardedUnit = ProcessUnit("U-01", "Test", catalog, Vector(guarded),
      Phases(PhaseModelKind.StateMachine, Vector.empty))
    def run(level: Double) =
      CmExecutor.compute(guardedUnit, Vector(active("EM-G", "run")), SignalMap.of("LS-01" -> level), 0L)

    it("commands the CMs while the guards hold"):
      run(1.0)("HT-01").asInstanceOf[DoOutput].commandsAutoIn shouldBe true
      run(1.0)("M-01").asInstanceOf[AoOutput].valEff           shouldBe 40.0

    it("de-energises them while a guard does not"):
      run(0.0)("HT-01").asInstanceOf[DoOutput].commandsAutoIn shouldBe false
      run(0.0)("M-01").asInstanceOf[AoOutput].valEff           shouldBe 0.0
