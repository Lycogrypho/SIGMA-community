package it.grypho.scala.sigma

/** Single-import entry point for the SIGMA DSL.
  *
  * {{{
  *   import it.grypho.scala.sigma.dsl.*
  * }}}
  *
  * gives access to the full model type surface and all DSL builder functions.
  */
package object dsl:

  // Model types
  export it.grypho.scala.sigma.core.behavior.{
    Tag, IOAddress, Duration,
    ConditionRef, ParamRef, CmRef, EmRef, StateRef,
    Threshold, Condition, ConditionCatalog,
    CommandValue,
    Parameter, ParameterKind, CmType, CmIo, ControlModule, PrimitiveCM,
    CM_V2S, CM_CV, CM_M2S, CM_MFD,
    Command, State,
    EquipmentModule, DeviceStatus,
    TransitionTarget, Transition, SubStatus, PhaseSlot,
    Phase, PhaseModelKind, Phases, PhaseTimer, TimerKind,
    ProcessUnit, ProcessCell,
    // Class/instance model (M18 / M26 / M27). Absent until M35.6, so
    // `import dsl.*` did not even give you `UnitClass` as a *type* — the class
    // model was unreachable from the DSL in both directions.
    CmShape, EmClass, EmSlot, UnitClass, UnitSlot, CellClass, EmBinding, ClassCatalog,
    IoMap, IoMaps, ValidationError, Validate,
    Scenario, ScenarioStart, ScenarioInjection, ScenarioExpectation,
    // SIGMA F_0071 — modes, and what crosses controllers (SIGMA F_0056, SIGMA F_0061, SIGMA F_0062).
    UnitMode, Interface, MemberSelection, Protocol, Initiator, WordOrder,
    ClassInterface, ClassMember, InterfaceBinding,
    // SIGMA F_0063 — devices outside the project; exported since SIGMA D_0040, which found
    // `sigmaProject` unable to take them.
    DeviceInterface, DeviceEnd, DevicePoint, DeviceDirection,
    // SIGMA F_0077 — a device interface's `plcRole`, without which one could not be written.
    Role,
    // SIGMA F_0095 — an advanced controller's configuration, and the ACAs that run them.
    AcConfig, AcId, AcInput, AcCv, AcOutput, AcRange, AcValue, AcInputRole, AcCvRole, AcContract, AcaInstance
  }

  // Project envelope — lives in `persistence`, re-exported so that authoring a
  // complete project needs one import rather than two.
  export it.grypho.scala.sigma.persistence.{
    SigmaProject, PlatformConfig, PlcConfig, ScadaConfig, OpcConfig, Controller, Connection,
    // SIGMA F_0109 — a controller's OPC UA identity.
    OpcUaIdentity
  }

  // DSL builders — selective export so we can re-declare the CM builders below
  // with their default arguments (Scala 3 `export` drops default values).
  private val _dsl = it.grypho.scala.sigma.core.behavior.dsl
  export _dsl.{
    conditions, conditionCatalog,
    clock, status, overThreshold, belowThreshold, value, param,
    condRef, paramRef, cmdParam, cmdLiteral, cmdAc, cm, emRef, stateRef,
    EmElement, ParametersBlock, ControlsBlock, StatesBlock,
    parameters, controls, states, equipmentModule, parameter,
    // SIGMA F_0014 — the other two parameter kinds.
    boolParameter, textParameter,
    // SIGMA F_0010 — the accumulators; no defaults, so exported as they are.
    runHour, totalizer, counter,
    // SIGMA F_0095 — an advanced controller.
    advancedController,
    state, command,
    // SIGMA F_0074 — a state's children.
    commanding,
    stateMachine, petriNet,
    PhaseBlock,
    execute, aborting, resetting, starting, completing, holding, held,
    // The ten states a phase could not author before M42.2 (M42.9).
    clearing, stopped, idle, suspended, stopping, aborted,
    unholding, suspending, unsuspending, complete,
    device, phase, phases,
    subStatus, machineSlot, transition, toSubStatus, toOuterState,
    ioMap, ioMaps, address, equipment, processUnit, processCell,
    // M35.6 additions
    squareWave, periodicPulse, timerOver, ref,
    InnerEmsBlock, innerEms,
    PhaseElement, MachineSlotBlock, TimersBlock,
    machine, timers, timer, phaseDuration, substateDuration, stateDuration,
    // M37 additions — phase parameters and their wiring into EM parameters.
    PhaseParamsBlock, phaseParams, wire,
    // M38.6 additions — scenarios; SIGMA F_0047's over several units.
    scenario, inject, expect, cellScenario, start, expectOn,
    // SIGMA F_0071 — controllers and interfaces (SIGMA F_0048, SIGMA F_0056, SIGMA F_0062).
    on, wires, classInterface, wholeUnit, ofSlot, ofSlotTag, ofUnit, ofEm, ofSignal,
    boundCell, boundUnit, emBinding, emSlot, unitSlot,
    cmShape, emClass, unitClass, cellClass, classCatalog
  }

  // --- project envelope (M35.6) ------------------------------------------------

  /** Assemble a complete project. The last builder the DSL was missing: a DSL
    * file could describe cells but not the thing that gets saved. Takes every field
    * of the envelope (SIGMA F_0071): one it did not take could be neither written nor exported. */
  def sigmaProject(
      cells: Vector[it.grypho.scala.sigma.core.behavior.ProcessCell],
      classes: it.grypho.scala.sigma.core.behavior.ClassCatalog =
        it.grypho.scala.sigma.core.behavior.ClassCatalog.empty,
      platform: Option[it.grypho.scala.sigma.persistence.PlatformConfig] = None,
      ioMap: Option[it.grypho.scala.sigma.core.behavior.IoMaps] = None,
      scenarios: Vector[it.grypho.scala.sigma.core.behavior.Scenario] = Vector.empty,
      modes: Vector[it.grypho.scala.sigma.core.behavior.UnitMode] =
        it.grypho.scala.sigma.core.behavior.UnitMode.standard,
      controllers: Vector[it.grypho.scala.sigma.persistence.Controller] = Vector.empty,
      interfaces: Vector[it.grypho.scala.sigma.core.behavior.Interface] = Vector.empty,
      deviceInterfaces: Vector[it.grypho.scala.sigma.core.behavior.DeviceInterface] = Vector.empty,
      acas: Vector[it.grypho.scala.sigma.core.behavior.AcaInstance] = Vector.empty
  ): it.grypho.scala.sigma.persistence.SigmaProject =
    it.grypho.scala.sigma.persistence.SigmaProject(
      cells = cells, classes = classes, platform = platform, ioMap = ioMap,
      scenarios = scenarios, modes = modes, controllers = controllers, interfaces = interfaces,
      deviceInterfaces = deviceInterfaces, acas = acas
    )

  def platformConfig(
      plc: Option[it.grypho.scala.sigma.persistence.PlcConfig] = None,
      scada: Option[it.grypho.scala.sigma.persistence.ScadaConfig] = None,
      opc: Option[it.grypho.scala.sigma.persistence.OpcConfig] = None
  ): it.grypho.scala.sigma.persistence.PlatformConfig =
    it.grypho.scala.sigma.persistence.PlatformConfig(plc, scada, opc)

  // Re-declared with explicit defaults (export strips them)
  def ai(tag: Tag, description: String, interlock: ConditionRef = ConditionRef.AlwaysTrue): ControlModule =
    _dsl.ai(tag, description, interlock)
  def dIn(tag: Tag, description: String, interlock: ConditionRef = ConditionRef.AlwaysTrue): ControlModule =
    _dsl.dIn(tag, description, interlock)
  def aOut(tag: Tag, description: String, interlock: ConditionRef = ConditionRef.AlwaysTrue): ControlModule =
    _dsl.aOut(tag, description, interlock)
  def dOut(tag: Tag, description: String, interlock: ConditionRef = ConditionRef.AlwaysTrue): ControlModule =
    _dsl.dOut(tag, description, interlock)

  def cmV2S(openCmd: Tag, closedFb: Tag, description: String = ""): CM_V2S =
    _dsl.cmV2S(openCmd, closedFb, description)
  def cmCV(positionCmd: Tag, positionFb: Tag, description: String = ""): CM_CV =
    _dsl.cmCV(positionCmd, positionFb, description)
  def cmM2S(runCmd: Tag, runFb: Tag, description: String = ""): CM_M2S =
    _dsl.cmM2S(runCmd, runFb, description)
  def cmMFD(speedCmd: Tag, speedFb: Tag, description: String = ""): CM_MFD =
    _dsl.cmMFD(speedCmd, speedFb, description)
