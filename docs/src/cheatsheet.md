---
title: Cheat sheet
nav_order: 13
---

<img src="logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />

# SIGMA cheat sheet

Every DSL builder, CLI command, JSON field, control-module type and PackTags member on one page; **bold** platform names mark what works on one backend only.

---

## DSL builders

One import, `import it.grypho.scala.sigma.dsl.*`, brings every builder and model type ([The DSL](dsl.md), [API](https://lycogrypho.github.io/SIGMA-community/api/it/grypho/scala/sigma/dsl.html)).

### Hierarchy

| Builder | Builds | Arguments and defaults | Limits |
|---|---|---|---|
| `processCell(name, role)(units*)` | `ProcessCell` | units in order | — |
| `processUnit(id, role)(conditions, equipment, phases)` | standalone `ProcessUnit` | all three lists required; `conditions()`, `equipment()`, `phases(stateMachine)()` for none | — |
| `equipment(ems*)` | `Vector[EquipmentModule]` | the unit's top-level EMs | — |
| `equipmentModule(id, role)(blocks*)` | `EquipmentModule` | blocks in any order and subset: `parameters`, `controls`, `states`, `innerEms` | id must not contain `/`; nesting depth at most 2 (`Validate.MaxEmDepth`) |
| `parameters(ps*)` / `controls(cms*)` / `states(ss*)` / `innerEms(ems*)` | EM body blocks | repeated blocks are concatenated | inner EM ids unique under their parent |
| `Tag("TT-01")` | a field-signal tag | opaque string | control-module tags unique **per cell**; a module's tag, a composite's channels included, must not contain `/` |
| `Duration(ms)` | a period | milliseconds, a `Long` | `> 0` where a period is required |

### Conditions

A unit's condition catalog; combine entries by name, reference them from interlocks, guards and transitions.

| Builder | Builds | Arguments and defaults | Limits |
|---|---|---|---|
| `conditions("name" -> cond, …)` | `ConditionCatalog` | declaration order kept | a repeated name keeps the last |
| `conditionCatalog(…)` | same as `conditions` | alias | — |
| `clock(Duration(ms))` | `Clock` condition | period | — |
| `status(tag)` | true while a digital signal is on | tag | a tag another controller owns must arrive by interface |
| `overThreshold(tag, threshold)` | true above the threshold | `value(x)` or `param("…")` | only a `Real` parameter is compared |
| `belowThreshold(tag, threshold)` | true below the threshold | as above | as above |
| `squareWave(Duration(ms), dutyCycle)` | high for `dutyCycle × period` each period | duty cycle a fraction | period `> 0`; duty cycle in `[0, 1]` |
| `periodicPulse(Duration(ms))` | true for one tick per period | period | period `> 0` |
| `timerOver("timer", threshold)` | true once the phase timer reaches the threshold, in seconds | timer by name | the timer must be declared by every phase that uses it |
| `cmFault(tag, member)` | true while module `tag` raises fault `member` (`Fault_AlmHH`, `Fault_AlmDiag`, …) | the member as `CmFaults` lists it | a primitive module of the same unit, configured to raise it |
| `commLost(name)` | true while interface or device interface `name` has lost its link | by name | the unit's controller must consume it (a device interface: be its controller) |
| `value(x)` | literal `Threshold` | a `Double` | — |
| `param("EM-01.x")` | an EM's parameter `x` | inner EM by path: `SKID-01/P-01.x`; in a unit class the prefix is the slot name | — |
| `param("x")` | the running phase's parameter `x` | bare name | refused where no phase runs (interlock, command guard, reserved condition); every phase using the condition must declare `x` |
| `ref("name")` | another catalog entry, as a `Condition` operand | — | a reference cycle is a validation error, and so is an expansion over 4096 terms or 256 levels |
| `!c`, `a && b`, `a ^ b`, `a \|\| b` | `Negate`, `And`, `Xor`, `Or` | precedence `!` > `&&` > `^` > `\|\|` | — |
| `condRef("name")` | `ConditionRef` for interlocks, guards and transitions | — | must name a catalog entry or a sentinel |
| `ConditionRef.AlwaysTrue` | sentinel `__always_true__`: never blocks | default of every `interlock` | not a catalog entry |
| `ConditionRef.AlwaysFalse` | sentinel `__always_false__`: never holds | disables a transition while keeping it | not a catalog entry |
| HMI *Expression* kind | the same tree as text: `(levelLow \|\| tick) && !inletOpen`; leaves `status(TAG)`, `over(TAG, 90)`, `timer(name, 5)`, `fault(TAG, Fault_AlmHH)`, `commLost(name)` | — | HMI only; at most 256 levels — brackets and negations open at once, and the depth of the tree, an operator chain counting one level per operator (`ConditionExpr.MaxDepth`) |

### Primitive control modules

One tag each; outputs and inputs carry an optional interlock, accumulators name what feeds them.

| Builder | `cmType` | Arguments and defaults | Limits |
|---|---|---|---|
| `ai(tag, desc, interlock = ConditionRef.AlwaysTrue)` | `AI` | an interlock has no effect: `validate` notes it | read-only input |
| `dIn(tag, desc, interlock = ConditionRef.AlwaysTrue)` | `DI` | an interlock has no effect: `validate` notes it | read-only input |
| `aOut(tag, desc, interlock = ConditionRef.AlwaysTrue)` | `AO` | interlock optional | — |
| `dOut(tag, desc, interlock = ConditionRef.AlwaysTrue)` | `DO` | interlock optional | — |
| `runHour(tag, desc, trigger)` | `RunHour` | `trigger`: a state of its own EM (`Config_TriggerState`) | no channel, no address |
| `totalizer(tag, desc, source)` | `Totalizer` | `source`: an `AI` of the same unit (`Config_SourceTag`) | no channel, no address |
| `counter(tag, desc, source)` | `Counter` | `source`: a `DI` or `DO` of the same unit (`Config_SourceTag`) | no channel, no address |
| `advancedController(tag, desc, config)` | `AC` | `config`: an `AcConfig` — identity, kind, ACA, `ts`, inputs (AIs), CVs, outputs (AOs), parameters | at most 5 of each |
| `PrimitiveCM(cmType, tag, desc, interlock, configParams, configText)` | any | `configParams` and `configText` default empty | the only way to set `Config_*` values in the DSL; a value its field's PLC type cannot hold, a fraction for an integer included, fails validation |
| `command(cm(tag), "reset")` | resets an accumulator | — | the one command an accumulator takes |

### Composite control modules

A command channel and a feedback channel validated as one module; no interlock field.

| Builder | `$type` | Channels | Default |
|---|---|---|---|
| `cmV2S(openCmd, closedFb, desc)` | `CM_V2S` | DO + DI | `desc = ""` |
| `cmCV(positionCmd, positionFb, desc)` | `CM_CV` | AO + AI | `desc = ""` |
| `cmM2S(runCmd, runFb, desc)` | `CM_M2S` | DO + DI | `desc = ""` |
| `cmMFD(speedCmd, speedFb, desc)` | `CM_MFD` | AO + AI | `desc = ""` |

### Parameters

A parameter is `Real` (the default), `Bool` or `Str`.

| Builder | Builds | Arguments and defaults | Limits |
|---|---|---|---|
| `parameter(name, unit, min, max)` | `Real` | starts at `min` | — |
| `parameter(name, unit, min, max, initial)` | `Real` with a starting value | — | `initial` within `min`..`max` |
| `boolParameter(name)` | `Bool`, held as 0/1, range 0..1 | starts at 0 | — |
| `boolParameter(name, initial)` | `Bool` with a start | `true` / `false` | — |
| `textParameter(name)` | `Str` | starts empty | at most 80 characters (`ParameterKind.MaxTextLength`) |
| `textParameter(name, initial)` | `Str` with a start | — | at most 80 characters |
| `paramRef("name")` | `ParamRef` | — | must resolve |
| `cmdParam("name")` | a command's value from a parameter | — | `Real` to an AO, `Bool` to a DO |
| `cmdLiteral(x)` | a literal command value | — | — |
| `cmdAc(cm("AC-01"), "alias", otherwise)` | an AO handed to a `CM_AC`'s output | `otherwise`: a number, or a `Real` parameter's name | the `CM_AC` in the same EM, its output `alias` driving this AO |

| Parameter rule | Behaviour |
|---|---|
| Kind in logic | only a `Real` is compared or sent to an AO; a DO command may carry a `Bool` and follows it (`Commands_AutoIn := <param> AND <guards>`); a `Str` is read by no logic: retained, shown, written over OPC and exported to the SCADA |
| Declared type | `Bool`: `BOOL`; `Str`: `STRING` in **st**; each commercial dialect declares its own |
| Retention | kept until the operator or a phase changes it; a phase starting or ending does not reset it; a warm restart keeps it, a cold start or download re-applies the starting value |
| Generated variable | one **RETAIN** variable each: EM `<emPath>_<x>` (`EM_01_speed`, `SKID_01_P_01_head`), phase `<unit>_<phase>_<x>` |
| Where declared | **st** `VAR_GLOBAL RETAIN`; each commercial dialect in its own retained storage |
| Writers | an HMI or SCADA writes these; function blocks are fed from them every scan; a phase wiring writes the EM's |
| HMI **Start** column | sets the starting value; on a class-bound module it is that module's override, the class default shown as placeholder, clearing removes the override |
| Simulation OPC node | `<controller>/<cell>/<unit>/runtime/param/phase/<phase>/<x>` or `…/runtime/param/em/<emPath>/<x>`; out of range is refused and the node keeps its value; a `Bool` node is Boolean, a `Str` node String |
| `Str` starting text | belongs to the declaration (the class, for a bound module), not to an instance |
| PackML write | `Command.Parameter[i].Value` (slot `i` is `Status.Parameter[i]`'s, named `phase.x`), taken at the next accepted command, only the slots it changed and only within range; generated code and simulation alike |
| PackTags slot | a `Bool` takes a `Parameter[]` slot as 0/1, a `Str` none (a descriptor's `Value` is REAL) |

### States and commands

An EM state commands its own control modules and its direct children (SIGMA F_0074).

| Builder | Builds | Arguments and defaults | Limits |
|---|---|---|---|
| `state("name")(commands*)` | `State` | no commands is valid | — |
| `command(cm(tag), "action", guards*)` | a command with no value | guards are `condRef`s, zero or more | target a module of the same EM |
| `command(cm(tag), "action", value, guards*)` | a command with a value | `cmdParam(…)` or `cmdLiteral(…)` | value validated against the target's kind |
| `command(cm(ao), "set", cmdAc(cm(ac), "alias", otherwise))` | an AO driven by its controller in this state | `otherwise` while the controller is inactive (mode Off, Manual, a stale ACA, a refusal) | the applied value while active; the return is bumpless |
| `cm(tag)` | `CmRef` | — | — |
| `state(…)(…).commanding(device(emRef("child"), stateRef("s"), wire("P" -> "Q")))` | the states this state puts its direct children in | `wire` maps this EM's parameter `P` to the child's `Q` | direct children only; a child not named keeps its last state |

| Rule | Behaviour |
|---|---|
| State that does not command an output | the output gets its not-commanded value (DO off, AO `0.0`), in the simulation and in the generated code: command it in every state that needs it |
| Guard | the command applies only while every guard holds; otherwise the module gets its not-commanded value (DO off, AO `0.0`) until they hold again |
| Interlock vs guard | a guard belongs to one command in one state; an interlock belongs to an output module and holds it off, or at `0.0`, whatever commands it |
| Command flow | a phase commands top-level EMs only; validation refuses a phase naming an inner EM by slash path |
| First state | a generated EM is in the first state declared after a download, before any phase runs: declare the safe one first; `validate` and `generate` print a note when it turns an output on |

### Phases

A phase says what each PackML state commands; every state is a builder of its own name.

| Builder | Builds | Arguments and defaults | Limits |
|---|---|---|---|
| `phases(stateMachine)(phases*)` | `Phases` | — | — |
| `phases(petriNet)(phases*)` | `Phases` of the Petri-net kind | — | — |
| `phase("name")(elements*)` | `Phase` | any subset, any order: state blocks, `machine`, `timers`, `phaseParams` | a `machine` wins over a flat block for the same state |
| `device(emRef("EM"), stateRef("s"), params = Map.empty)` | an EM put in a state | `wire(…)` for `params` | top-level EM only |
| `emRef("EM-01")` / `stateRef("open")` | references | — | must resolve |
| `wire("phaseParam" -> "emParam", …)` | phase parameter → EM parameter | — | — |
| `phaseParams(parameter(…), …)` | the phase's own parameters | — | names unique in the phase |
| `machine("state")(machineSlot(…)(…))` | an inner state machine bound to one outer state | — | — |
| `machineSlot(subStatuses*)(transitions*)` | `PhaseSlot.Machine` | first sub-status is the entry | `execute` resumes where it was after a Hold or a Suspend; Resetting restarts it |
| `subStatus("name")(devices*)` | one step of an inner machine | — | — |
| `transition(condRef("c"), target)` | a guarded arc; the first true arc fires | — | — |
| `toSubStatus("name")` / `toOuterState("key")` | transition targets | outer-state key, lower case | key must be one of the seventeen |
| `TransitionTarget.ToPhase("name")` | hand-off to another phase of the unit | no builder: the constructor | self-reference allowed; like `toOuterState`, it acts only from a stable outer state |
| `timers(timer(…), …)` | the phase's timers | — | — |
| `timer("name", phaseDuration)` | counts while the phase runs: the ten states from `Starting` through the Hold and Suspend families | — | not in `Stopped`, `Idle`, `Complete`, `Aborted`, `Resetting` (zeroed there), `Stopping`, `Clearing` |
| `timer("name", stateDuration("held"))` | counts in the named state only | — | — |
| `timer("name", substateDuration)` | time in the current sub-status of any machine slot | — | restarts at each sub-status change and on leaving the machine; pauses while `execute` is held or suspended, unless a state between has sub-statuses |

| State builder | PackML number | Kind | Advances to |
|---|---|---|---|
| `clearing(…)` | 1 | transitional | `stopped` |
| `stopped(…)` | 2 | stable | — |
| `starting(…)` | 3 | transitional | `execute` |
| `idle(…)` | 4 | stable | — |
| `suspended(…)` | 5 | stable | — |
| `execute(…)` | 6 | stable | — |
| `stopping(…)` | 7 | transitional | `stopped` |
| `aborting(…)` | 8 | transitional | `aborted` |
| `aborted(…)` | 9 | stable | — |
| `holding(…)` | 10 | transitional | `held` |
| `held(…)` | 11 | stable | — |
| `unholding(…)` | 12 | transitional | `execute` |
| `suspending(…)` | 13 | transitional | `suspended` |
| `unsuspending(…)` | 14 | transitional | `execute` |
| `resetting(…)` | 15 | transitional | `idle` |
| `completing(…)` | 16 | transitional | `complete` |
| `complete(…)` | 17 | stable | — |

| Command | From | To |
|---|---|---|
| `Reset` | `stopped`, `complete` | `resetting` |
| `Start` | `idle` | `starting` |
| `Done` | `execute` | `completing` |
| `Hold` | `execute` | `holding` |
| `Unhold` | `held` | `unholding` (a held phase resumes into `Execute`) |
| `Suspend` | `execute` | `suspending` |
| `Unsuspend` | `suspended` | `unsuspending` |
| `Stop` | every state except `stopping`, `stopped`, `aborting`, `aborted`, `clearing` | `stopping` |
| `Abort` | every state except `aborting`, `aborted`, `clearing` | `aborting` |
| `Clear` | `aborted` | `clearing` |

### Unit modes

A mode is a named subset of the seventeen states plus optional command guards, project-wide.

| Builder | Builds | Default | Limits |
|---|---|---|---|
| `UnitMode(name, number, states, commandGuards = Map.empty)` | a mode | no guards | user-defined numbers from 4 (`UnitMode.FirstUserDefinedNumber`) |
| `UnitMode.standard` | `Producing` (1), `Maintenance` (2), `Manual` (3) | a project's modes when none are given | — |
| `UnitMode.Producing` | every state | — | — |
| `UnitMode.Maintenance` / `UnitMode.Manual` | every state but the Suspend family | — | provisional reading of OPC 30050 |
| `UnitMode.Producing.copy(commandGuards = Map("Start" -> condRef("safeToStart")))` | a guarded command: `IF Start AND (XZ_01) THEN …` | — | the guard must resolve in every unit |

| Rule | Behaviour |
|---|---|
| Missing state | an arc into a state the mode lacks picks up a mode test: `IF Suspend AND (UnitMode = MODE_PRODUCING) THEN …`; the phase logic is not forked |
| Mode name | its PLC constant is `MODE_` and the name folded like any identifier: `Clean In Place` is `MODE_CLEAN_IN_PLACE`; two names that fold to one, case aside (`Manual`, `manual`), are refused |
| Change point | a mode change takes effect only in `Stopped`, `Idle`, `Complete`, `Aborted` or `Held`, and only if the requested mode has that state |
| Elsewhere | the request is held, not refused (`Producing → Maintenance (pending)`), and applied at the first such state |
| Same mode | asking for the mode in force cancels a pending request |
| Unknown number | refused, with a reason |

### Nested EMs, classes and the project envelope

Structure belongs to a class, identity and wiring to an instance.

| Builder | Builds | Arguments and defaults | Limits |
|---|---|---|---|
| `emClass(defaultRole)(parameters, controlModules, states, innerEmSlots)` | `EmClass` | every list defaults empty | — |
| `cmShape(cmType, "$slot", desc = "", interlock = ConditionRef.AlwaysTrue)` | a module shape in an EM class | `.copy(configParams = …, configText = …)` for configuration | primitive types only |
| `emSlot(slotName, emClassName)` | an EM position in a unit or EM class | — | class must exist |
| `unitClass(emSlots, conditions, phases, interfaces)` | `UnitClass` | empty slots, conditions, `stateMachine` phases, interfaces | conditions name tags as `$slotTag` |
| `unitSlot(slotName, unitClassName)` | a unit position in a cell class | — | class must exist |
| `cellClass(unitSlots*)` | `CellClass` | — | — |
| `classCatalog(unitClasses, emClasses, cellClasses)` | `ClassCatalog` | each map defaults empty | a class name is referenced from a unit's `classRef`, `UnitClass.emSlots`, `EmClass.innerEmSlots`, `CellClass.unitSlots` |
| `boundUnit(id, role, "Class")(bindings*)` | a class-bound unit | structure comes from the class | every slot needs a binding |
| `emBinding(slot, instanceId, instanceRole, tagBindings = Map.empty, paramOverrides = Map.empty)` | one slot's wiring | `.copy(innerBindings = …)` for inner slots | every `$slotTag` needs a physical tag |
| `boundCell(name, role, "Class")(units*)` | a cell instantiated from a cell class | `classRef` is provenance only | — |
| `sigmaProject(cells, classes, platform, ioMap, scenarios, modes, controllers, interfaces)` | `SigmaProject` | empty catalog, `None`, `None`, none, `UnitMode.standard`, none, none | no `deviceInterfaces` argument: `.copy(deviceInterfaces = …)` |
| `platformConfig(plc, scada, opc)` | `PlatformConfig` | all `None` | — |
| `PlcConfig(brand, address)` | the project's PLC | — | brand matched by substring (see I/O map) |
| `ScadaConfig(brand)` / `OpcConfig(brand)` | SCADA and OPC targets | — | — |
| `generate --platform scala` | writes the project with these builders, compiling back to an equal project (SIGMA F_0071) | — | drops phase parameters, `deviceInterfaces`, a class-bound EM's own bindings, `EmBinding.innerBindings` and `IoMap.unchecked` |

### Controllers and interfaces

A controller is a PLC; an interface carries signals from one controller to others ([The model](model.md)).

| Builder | Builds | Arguments and defaults | Limits |
|---|---|---|---|
| `processCell(…)(…).on("PLC-1")` | a cell on a controller | none: the cell is its own controller, named after it | — |
| `processUnit(…)(…).on("PLC-2")` | a unit on another controller than its cell's | — | logic reads only signals its controller owns or an interface brings |
| `Controller(name, plc = None, id = None, conn = Connection())` | a PLC of the plant | `plc` `None` follows the project's, then `--platform` | `id`: 3–5 characters, `[A-Za-z][A-Za-z0-9_]{2,4}`, required of an interface's ends; `SCADA` is reserved |
| `Connection(…)` | how the generated exchange reaches it | every field optional; see the JSON `Connection` table | — |
| `Interface(name, producer, consumers, protocol = PutGet, updatePeriodMs = 1000, heartbeatS = 1, selections = Vector.empty, initiator = Consumer, wordOrder = HighFirst)` | an interface | — | name `[A-Za-z][A-Za-z0-9_]*`; protocol per the table below |
| `ofUnit(cell, unit)` / `ofEm(cell, unit, emPath)` / `ofSignal(tag)` | an interface's selections | a module selection takes everything beneath it | — |
| `classInterface(name)(members*)` | an interface a unit class declares | — | — |
| `wholeUnit` / `ofSlot("tank/valve")` / `ofSlotTag("tank", "$high")` | class-interface members | slot by slash path | — |
| `boundUnit(…)(…).wires(InterfaceBinding(name, consumers, …))` | one instance's wiring of a class interface | `InterfaceBinding(name, consumers = Vector.empty, protocol = PutGet, updatePeriodMs = 1000, heartbeatS = 1, initiator = Consumer, wordOrder = HighFirst)` | becomes interface `<name>_<unit>`; no consumers sends nothing |
| `DeviceInterface(…)` | an exchange with a device outside the project | not exported by `dsl.*`: import from `core.behavior` | see the JSON `DeviceInterface` table |

| `Protocol` | Label | Generated between | Refused |
|---|---|---|---|
| `PutGet` | PUT/GET | **Siemens** both ends | any other brand |
| `TsendTrcv` | TSEND_C/TRCV_C | **Siemens** both ends; passive end accepts on port 2000 + its block index | any other brand |
| `ProducedConsumed` | produced/consumed | **Logix** both ends, initiated by the consumer | another brand; a block over 500 bytes |
| `Msg` | MSG | **Logix** both ends | another brand |
| `ModbusTcp` | Modbus TCP | any brands | Logix as slave |
| `OpcUa` | OPC UA | any brands | Logix as client |

| Enum | Values | Default |
|---|---|---|
| `Initiator` | `Consumer` (reads, as `GET`), `Producer` (writes) | `Consumer` |
| `WordOrder` | `HighFirst`, `LowFirst`: a 32-bit value over two Modbus registers | `HighFirst` |

| Name | Spelling |
|---|---|
| Received signal | `<producer ID>_<tag>` |
| Interface block | `<SRC>_<DST>_<name>` |
| Consumer statuses | `<consumer>/interfaces/<block>/CommLost`, `…/VersionMismatch` |
| Simulation OPC root of a unit | `<controller>/<cell>/<unit>/…` |

### Scenarios

A scenario is a repeatable simulation of a whole cell on one clock, replayed by `sigma simulate`.

| Builder | Builds | Arguments and defaults | Limits |
|---|---|---|---|
| `scenario(name, cell, unit, phase, ticks = 10)(injections*)(expectations*)` | a one-unit scenario | 10 ticks | `ticks` 1 to `Scenario.MaxTicks` (86400) |
| `cellScenario(name, cell, ticks = 10)(starts*)(injections*)(expectations*)` | a multi-unit scenario | 10 ticks | the same |
| `start(unit, phase)` | a unit started in a phase | — | once per unit |
| `inject(tick, tag, value)` | set a tag at the start of a tick; reaches every unit | — | tag must be used by the cell; tick 1 to `ticks` |
| `expect(tick, outerState, subStatus = None)` | what the only started unit must be in | outer state by label (`"Execute"`) | only when one unit is started; tick 0, before the first, to `ticks` |
| `expectOn(unit, tick, outerState, subStatus = None)` | an expectation on one unit | — | tick 0 to `ticks` |

### I/O map

Tag → hardware address, one map per controller: a tag names one point per controller, so `TT-01` on two PLCs is two transmitters with two addresses. Each controller's addresses are graded against the grammar its own `PlcConfig.brand` implies, else the project's.

| Builder | Builds | Arguments and defaults | Limits |
|---|---|---|---|
| `ioMaps("PLC-1" -> ioMap(…), …)` | `IoMaps`, the project's `ioMap` | a controller is named as `ControllerLayout` names it: the unit's, else the cell's, else the cell's name | one entry per controller |
| `ioMap(address(Tag("TT-01"), "%IW0"), …)` | one controller's `IoMap` | — | every signal of the controller needs an address; no address without a signal |
| `address(tag, "addr")` | one entry | the address is a `String` | — |
| `IoMap(entries, unchecked = Set(tag))` | exempts an entry from shape checking | `unchecked` empty | never from completeness |

| Brand contains | Grammar | Example |
|---|---|---|
| `codesys`, `iec`, `61131` | IEC | `%IX0.0`, `%IW100`, `%QX1.2`, `%MD4` |
| `siemens`, `tia`, `s7` | Siemens: IEC forms (`%` optional) or DB | `%I0.0`, `%DB1.DBX0.0`, `%DB1.DBW2` |
| `rockwell`, `allen`, `studio 5000`, `logix` | Rockwell | `Local:1:I.Data[0]`, `Rack1:2:O.Ch0Data` |
| anything else | none: nothing graded | — |

### Validation

Render every finding with `ValidationError.message`, the one formatter; never match over `ValidationError` at a call site.

| Function | Checks | Returns |
|---|---|---|
| `Validate.processCell(cell)` | references inside one cell | `Either[List[ValidationError], ProcessCell]` |
| `Validate.classCatalog(classes, cells = Vector.empty)` | class-level references `processCell` cannot see | `Either[…, ClassCatalog]` |
| `Validate.ioMap(cells, maps, grammarOf = _ => None)` | per controller: unbound signals, orphan addresses, addresses malformed for that controller's grammar | `Either[…, IoMaps]` |
| `Validate.scenarios(list, cells)` | names, tags, states and ticks of every scenario | `Either[…, Vector[Scenario]]` |
| `Validate.unitModes(modes, cells)` | mode numbers, states and guards | `Either[…, …]` |
| `Validate.controllers(cells, decls, interfaces, devices)` | controller assignment, IDs, interfaces and devices | `List[ValidationError]` |
| `project.validate` | cells, class catalog, I/O map per controller, scenarios, modes, controllers (on the flattened cells): prefer this | `Either[List[ValidationError], SigmaProject]` |
| `project.flattenAll` | resolves class-bound units and their class interfaces | `Either[List[ValidationError], SigmaProject]` |
| `project.allInterfaces` | the project's interfaces plus each wired class interface | `Vector[Interface]` |
| `ProjectMutations.*` (HMI, REPL) | gate: `Validate.processCell` + `Validate.classCatalog`; a class-catalog mutation goes through `gated:` | `Either[String, SigmaProject]` |
| `ProjectMutations.validateWithScenarios` | the gate plus scenarios; needed by a mutation that can strand one | `Either[String, SigmaProject]` |

| Limit | Value |
|---|---|
| EM nesting depth | 2 (`Validate.MaxEmDepth`) |
| Cell name, unit id, EM id | no `/` |
| `Str` parameter | 80 characters |
| Controller ID | 3–5 characters, starting with a letter; `SCADA` reserved |
| Control-module tags | unique per cell |
| Condition references | no cycle |
| Class-bound EM | carries no inline structure |

---

## CLI commands

`sigma <command> [options]`; a `<project>` is a project folder, or a legacy `.json` / `.xml` file opened as an import ([Persistence](persistence.md), [Code generation](generation.md)).

### Commands

| Command | Does | Default | Limits |
|---|---|---|---|
| `sigma` | starts the interactive REPL | — | see REPL commands |
| `sigma help` | prints the usage | — | — |
| `sigma new <name>` | creates a project folder `<name>/` with `<name>.json`, `.sigma/`, `assets/`, `exports/` | in the current directory | name first; not `.` or `..`, no trailing dot, no `\ / : * ? " < > \|`; refuses a folder already holding project files |
| `sigma validate <project>` | runs `project.validate`; prints a `NOTE:` for what is allowed and has no effect | — | a folder, or a legacy `.json` / `.xml` file; a note leaves the exit status at 0 |
| `sigma generate <project>` | generates one platform's artefacts | `--platform st` | validated and class-bound units resolved first (except `scala`); an error generates nothing, but for an incomplete I/O map or a scenario's |
| `sigma simulate <project>` | replays every scenario headless | all scenarios | no scenarios is a pass |
| `sigma reverse <project> <phase-file>…` | reads edited phase files back into the project | — | flat device-status assignments only, a deleted one included; inner-machine edits are reported as not readable |
| `sigma import-pid <file.dxf>` | bootstraps a project from a P&ID drawing | — | ASCII DXF only (convert DWG first); every EM in unit `U-01`; no phases |
| `sigma smoke-check` | checks a soft PLC's connectivity | OPC UA on `127.0.0.1:4840` | no project needed |
| `sigma ui [project]` | serves the browser HMI | an empty project; `127.0.0.1:8080` | blocks until Ctrl-C |

### Flags

| Command | Flag | Default | Limits |
|---|---|---|---|
| every command | `-h`, `--help` | — | exits 0 |
| `new` | `--at <dir>` | current directory | — |
| `generate` | `--platform <p>` | `st` | an installed platform (below); another value exits 1, nothing written |
| `generate` | `--out <dir>` | the folder's `exports/<platform>/`; `.` for a legacy file | — |
| `generate` | `--force` | off | overwrites files edited since SIGMA wrote them |
| `generate` | `--cm-layout per-instance\|batched` | `per-instance` | `batched` only on a platform that offers it (**st** among the open ones), else exit 1; keeps indices in `cm_layout.txt` |
| `validate`, `generate`, `simulate`, `reverse`, `ui` | `--create` | off | the folder has no `<foldername>.json`: create an empty one |
| `validate`, `generate`, `simulate`, `reverse`, `ui` | `--from <file>` | — | adopt this file as the model (copied; XML converted) |
| `simulate` | `--scenario <name>` | all | an unknown name exits 1 |
| `reverse` | `<phase-file>…` | — | `.st` and the phase files of the other installed platforms; a directory takes `phase_*.st` and theirs; another extension is refused |
| `reverse` | `--cell <name>` | the only cell | required with several cells |
| `reverse` | `--out <path>` | overwrite the model, with a `.bak` | a path ending `.xml` writes the XML export |
| `reverse` | `--dry-run` | off | prints the delta and validates, writes nothing |
| `import-pid` | `--cell <name>` | the DXF base name, sanitised | — |
| `import-pid` | `--out <file.json>` | `<cell>.json` | an existing file exits 1, a folder always |
| `import-pid` | `--force` | off | replaces an existing output file |
| `smoke-check` | `--protocol opc-ua\|modbus` | `opc-ua` | another value exits 1 |
| `smoke-check` | `--host <addr>` | `127.0.0.1` | — |
| `smoke-check` | `--port <n>` | 4840 (OPC UA), 502 (Modbus) | 0–65535, else exit 1 |
| `smoke-check` | `--register <n>` | none: Modbus reads register 0 only | 0–65534, else exit 1; writes registers *n*, *n*+1 and puts them back |
| `ui` | `--port <n>` | 8080 | 0–65535, else exit 1 before serving |
| `ui` | `--host <addr>` | `127.0.0.1` | non-loopback needs `--insecure`, else exit 1, and always warns: plain HTTP, the token included |
| `ui` | `--insecure` | off | accepts a non-loopback `--host` |
| `ui` | `--root <dir>` | non-loopback: the folder holding the project; loopback: no limit | an existing folder that holds the project, else exit 1; a path outside it, links followed, answers 400 |
| `ui` | `--token <value>` | none | a browser opens `/?token=<value>` once and keeps a cookie; a script sends `X-Sigma-Token` |
| `ui` | `--opc-host <addr>` | `127.0.0.1` | the simulation's OPC UA bind; anonymous, `--token` does not cover it; non-loopback always warns |

| Behaviour | Rule |
|---|---|
| `generate` overwrite guard | compares each target with `.sigma/generated.json`; a file edited since SIGMA wrote it and differing from the new content stops the run, nothing written, files named; `reverse` it first or pass `--force`; a file the manifest does not know is overwritten |
| `reverse` class-bound unit | the change goes to the `UnitClass`, reaching every instance |
| `reverse` validation | `Validate.processCell` on the flattened project; a failure saves nothing |
| `smoke-check` OPC UA | connects to `opc.tcp://<host>:<port>/sigma`, browses; PASS with at least one variable outside namespace 0 and the `Server` object |
| `smoke-check` Modbus | reads holding register 0; with `--register <n>`, writes `42.0` (or `43.0`) there, reads it back and restores the original |

### Platforms

The installed providers of `generators.Platform`, listed in
`META-INF/services/it.grypho.scala.sigma.generators.Platform` and loaded by `Platforms.installed`
(SIGMA F_0125); the help texts, the HMI's selector and `GET /api/project/platforms` list the same.

| `--platform` | Output | Kind |
|---|---|---|
| `st` | IEC 61131-3 Structured Text (CODESYS, generic PLCopen) | PLC code |
| `markdown` | human-readable specification | document |
| `scala` | `scala/GeneratedProject.scala`, DSL source: a scaffold, not a source of truth | document; not flattened |

The commercial backends (SIGMA Pro) add their platforms when their JAR is on the class path: vendor
PLC dialects, SCADA tag exports and the advanced-control configuration.

### Exit codes

Every command exits 0 on success and 1 on any error (SIGMA F_0037). An option the command does not
have, an option without its value, or an argument too many is an error: nothing runs.

| Command | 0 | 1 |
|---|---|---|
| `validate` | pass | a validation error or an input error |
| `simulate` | every replayed scenario passed, or none are defined | a scenario failed or could not run, or an input error |
| `generate` | files written, or nothing to emit | the project does not open or resolve, a bad `--cm-layout`, or the overwrite guard refused |
| `reverse` | project updated, nothing to change, or `--dry-run` | any error, including an update that fails validation |
| `smoke-check` | PASS | FAIL, an unknown protocol, or a bad `--port` or `--register` |
| `new`, `import-pid`, `ui` | created / imported / served until stopped | the argument is missing or cannot be used; `import-pid`'s output exists without `--force`; `ui`'s `--port` is not a port |
| `help`, `--help` | always | — |
| unknown command | — | always |

### Project folder

| Path | Holds |
|---|---|
| `ColdStore/ColdStore.json` | the model, the only save target |
| `ColdStore/.sigma/layout.json` | overlays, fold state, view state |
| `ColdStore/.sigma/generated.json` | what the last `generate` emitted, by path and hash |
| `ColdStore/assets/` | P&ID background and other binaries |
| `ColdStore/exports/<platform>/` | generated code, per platform |
| `ColdStore/exports/ColdStore.xml` | XML exports |

### REPL commands

`sigma` with no command opens `sigma>`; each mutation goes through `ProjectMutations`, as the HMI's does.
A command that fails prints why and leaves the session as it was.

| Command | Does | Limits |
|---|---|---|
| `load <project>` | loads a project folder, or a legacy `.json` / `.xml` file | migrated to the current format version |
| `reload` | re-reads the current project | — |
| `show` / `show cells` / `show ems` / `show cms` | prints the hierarchy, or one level of it | top-level EMs only |
| `validate` | every check `sigma validate` runs | — |
| `generate <platform…> [--out <dir>] [--force] [--cm-layout <l>]` | generates one or more platforms as `sigma generate` does: flattened, an edited file not overwritten without `--force` | `--out` defaults to the folder's `exports/<platform>/`, else `.`; several platforms with `--out` share it |
| `save [<folder>]` | writes the project into a folder (a `.json` path writes that file) | a `.xml` path is refused |
| `export xml <file.xml>` | writes an XML export | — |
| `rename cell <old> <new>` | renames a cell | — |
| `rename unit <cell> <old> <new>` | renames a unit | — |
| `rename em <cell> <unit> <old> <new>` | renames an EM | — |
| `set description cell\|unit\|em\|cm … <text>` | sets a role or description | — |
| `add cell <name> <role>` / `remove cell <name>` | adds or removes a cell | the last cell cannot go |
| `add unit <cell> <id> <role>` / `remove unit <cell> <id>` | adds or removes a unit | the last unit of a cell cannot go |
| `add em <cell> <unit> <id> <role>` / `remove em <cell> <unit> <id>` | adds or removes an EM | refused while a phase references it |
| `add phase <cell> <unit> <name>` / `remove phase <cell> <unit> <name>` | adds or removes a phase | — |
| `add cm <cell> <unit> <em> <type> <tag> [desc]` / `remove cm <cell> <unit> <em> <tag>` | adds or removes a primitive CM | — |
| `add param <cell> <unit> <em> <name> <unit> <min> <max>` | adds a `Real` EM parameter | min and max numeric |
| `add param <cell> <unit> <em> <name> bool\|text` | adds a `Bool` or `Str` parameter | — |
| `update param <cell> <unit> <em> <name> <unit> <min> <max>` | updates a parameter | — |
| `remove param <cell> <unit> <em> <name>` | removes a parameter | refused while referenced |
| `undo` | reverts the last mutation | the last 1,000 are kept |
| `help` / `exit` / `quit` / Ctrl-D | help, or end the session | — |

### Editor operations (`sigma ui`)

What the HMI's structural actions do ([OPC UA and the HMI](opc-hmi.md)).

| Action | Behaviour | Limits |
|---|---|---|
| **Move CM** (⇄), **Move EM**, **Move Unit** | relocates to `cell/unit`, `cell/unit/em` or `cell/unit/em/parentEm`; promoting and demoting an inner EM are the same move | a command travels only to a state of the same name; phase assignments never cross units; a cross-unit interlock is cleared; a cross-cell tag collision is refused; the P&ID overlays follow, so the view on screen is saved to `layout.json` first |
| Unit moved to another cell | takes its scenarios | — |
| **Promote to class** | moves an EM's parameters, CMs, states, inner EMs and CM config into an `EmClass` and binds it; badge `class: <name>` | rewrites the unit's condition tags to slot references (`LT-01` → `$LT-01`); generated code byte-identical before and after |
| Inner EM promotion | by slash path, `SKID-01/P-01` | — |
| **Unbind** | copies the structure back and detaches the module | — |
| Edit a class-bound EM | adding or renaming a state or CM, config params, parameters and inner modules are routed to its `EmClass`; CMs addressed by the physical tag shown | an inner module's role is per instance |
| Edit a class-bound unit | phases, phase bodies, device statuses, the four condition mutations and EM slots are routed to its `UnitClass`, names translated to slot names | a condition on a tag no slot binds is refused; a new EM slot needs its EM class |
| Remove a class member | sweeps the orphan wiring from every instance | — |
| Add a CM to a class | other instances show the slot as outstanding until a tag is supplied | they cannot generate until then |
| Command panel / mode selector | writes `CntrlCmd` then `CmdChangeRequest`, `UnitMode` then `UnitModeChangeRequest`; shows `Status.UnitModeCurrent` live | — |
| EM screen "Child states" | what each state puts its children in (SIGMA F_0074) | — |

---

## JSON fields

The project file is one JSON object, format version **27** ([Persistence](persistence.md), [API](https://lycogrypho.github.io/SIGMA-community/api/it/grypho/scala/sigma/persistence/SigmaProject.html)).

### Conventions

| Rule | Encoding |
|---|---|
| `Tag`, `IOAddress` | plain strings |
| Enums without payload (`CmType`, `PhaseModelKind`, `Protocol`, `Initiator`, `WordOrder`, `ParameterKind`, `DeviceDirection`, `Role`) | plain strings |
| ADTs with payload | a `"$type"` discriminator |
| A field equal to its default | omitted on write, restored on read |
| Envelope | every field always written; `platform` and `ioMap` are `null` when absent |
| Newer file | `sigmaFormatVersion` above this build's is refused with an upgrade message |
| Older file | migrated in memory on open, one version at a time; rewritten only on save |

### Format versions

| Version | Added or changed |
|---|---|
| 2 | condition `Ref` |
| 3 | key `binding` renamed `ioMap` (both read) |
| 4 | `Phase.parameters`, `DeviceStatus.params` |
| 5 | `scenarios` |
| 6 | an EM's `classRef`, `tagBindings`, `paramOverrides`, `innerBindings`; `EmBinding.innerBindings` |
| 7 | a phase's slots under `slotsByState` (content rewritten) |
| 8 | `modes` |
| 9 | `CmShape.configParams` |
| 10 | a promoted class's physical condition tags rewritten to slot tags |
| 11 | `Parameter.initial`; a bare EM parameter in a condition qualified `emId.x` |
| 12 | a scenario's `unit` and `phase` become `starts` |
| 13 | `controllers`; a cell's and a unit's `controller` |
| 14 | `interfaces`; a controller's `id` and `conn` |
| 15 | an interface's `initiator`, `wordOrder`; Modbus and OPC UA fields of `conn` |
| 16 | a unit class's `interfaces`; a unit's `interfaceBindings` |
| 17 | `deviceInterfaces` |
| 18 | an EM state's `children` |
| 19 | a parameter's `kind` and `initialText` |
| 20 | a control module's and a module shape's `configText` |
| 21 | conditions `CmFault` and `CommLost` |
| 22 | a module's and a shape's `ac`; `acas` |
| 23 | a CV's `learnLimit` becomes `learnLower` or `learnUpper` (content rewritten) |
| 24 | command value `Ac` |
| 25 | `ioMap` keyed by controller, each address placed on its tag's controller (content rewritten) |
| 26 | OPC UA security fields of `conn` |
| 27 | a module's and a shape's `ac.hypothesis` |

### `SigmaProject`

| Field | Type | Default | Notes |
|---|---|---|---|
| `sigmaFormatVersion` | integer | 27 | checked before parsing |
| `sigmaVersion` | string | the writing build | informational, never gates parsing |
| `cells` | `ProcessCell[]` | — | required |
| `classes` | `ClassCatalog` | empty | absent in pre-class files |
| `platform` | `PlatformConfig` or `null` | `null` | — |
| `ioMap` | `{controller: IoMap}` or `null` | `null` | `binding` before v3; one project-wide `IoMap` before v25 |
| `scenarios` | `Scenario[]` | `[]` | v5 |
| `modes` | `UnitMode[]` | the standard three | v8 |
| `controllers` | `Controller[]` | `[]`: every cell its own controller | v13 |
| `interfaces` | `Interface[]` | `[]` | v14 |
| `deviceInterfaces` | `DeviceInterface[]` | `[]` | v17 |

### `ProcessCell` and `ProcessUnit`

| Object | Field | Type | Default |
|---|---|---|---|
| `ProcessCell` | `name`, `role` | strings | — |
| `ProcessCell` | `units` | `ProcessUnit[]` | — |
| `ProcessCell` | `classRef` | string | absent: not from a cell class |
| `ProcessCell` | `controller` | string | absent: the cell is its own controller (v13) |
| `ProcessUnit` | `id`, `role` | strings | — |
| `ProcessUnit` | `conditions` | `{"byName": {name: Condition}, "order": [names]}` | `order` absent: names sorted |
| `ProcessUnit` | `equipmentModules` | `EquipmentModule[]` | — |
| `ProcessUnit` | `phases` | `{"kind": "StateMachine" \| "PetriNet", "phases": [Phase]}` | — |
| `ProcessUnit` | `classRef` | string | absent: standalone |
| `ProcessUnit` | `emBindings` | `EmBinding[]` | `[]` |
| `ProcessUnit` | `controller` | string | the cell's (v13) |
| `ProcessUnit` | `interfaceBindings` | `InterfaceBinding[]` | `[]` (v16) |

### `EquipmentModule`, `Parameter`, `State`, `Command`

| Object | Field | Type | Default |
|---|---|---|---|
| `EquipmentModule` | `id`, `role` | strings | — |
| `EquipmentModule` | `parameters` | `Parameter[]` | `[]` |
| `EquipmentModule` | `controlModules` | `ControlModule[]` | `[]` |
| `EquipmentModule` | `states` | `State[]` | `[]` |
| `EquipmentModule` | `equipmentModules` | inner `EquipmentModule[]` | `[]` |
| `EquipmentModule` | `classRef`, `tagBindings`, `paramOverrides`, `innerBindings` | a class-bound EM's wiring | absent: standalone (v6) |
| `Parameter` | `name`, `unit` | strings | — |
| `Parameter` | `min`, `max` | numbers | — |
| `Parameter` | `initial` | number | absent: starts at `min` (v11) |
| `Parameter` | `kind` | `"Real"` \| `"Bool"` \| `"Str"` | `"Real"` (v19) |
| `Parameter` | `initialText` | string | absent: empty (v19) |
| `State` | `name` | string | — |
| `State` | `commands` | `Command[]` | — |
| `State` | `children` | `DeviceStatus[]` | `[]` (v18) |
| `Command` | `target` | `{"tag": "HT-01"}` | — |
| `Command` | `action` | string | — |
| `Command` | `value` | `{"$type": "Param", "name": "Setpoint"}` or `{"$type": "Literal", "v": 42.0}` | absent: no value; a legacy `{"name": …}` reads as `Param` |
| `Command` | `guards` | `[{"name": "Level over minimum"}]` | `[]` |

### `ControlModule`

| Shape | Fields | Notes |
|---|---|---|
| Primitive (no `$type`) | `cmType`, `tag`, `description`, `interlock` (`{"name": "__always_true__"}` for none) | always written |
| Primitive, configured | `configParams`: `{"Config_H": 90.0}` | written only when non-empty |
| Primitive, accumulator | `configText`: `{"Config_SourceTag": "FT-01"}` | written only when non-empty (v20) |
| `{"$type": "CM_V2S"}` | `openCmd`, `closedFb`, `description` | `description` optional on read |
| `{"$type": "CM_CV"}` | `positionCmd`, `positionFb`, `description` | as above |
| `{"$type": "CM_M2S"}` | `runCmd`, `runFb`, `description` | as above |
| `{"$type": "CM_MFD"}` | `speedCmd`, `speedFb`, `description` | as above |

### `Phase` and its parts

| Object | Field | Type | Default |
|---|---|---|---|
| `Phase` | `name` | string | — |
| `Phase` | `slotsByState` | `{"execute": PhaseSlot, …}`, keys from the seventeen | absent key: empty (v7; the seven pre-v7 top-level keys still read) |
| `Phase` | `timers` | `PhaseTimer[]` | `[]` |
| `Phase` | `parameters` | `Parameter[]` | `[]` (v4) |
| `PhaseSlot`, flat | — | `DeviceStatus[]`, a plain array | — |
| `PhaseSlot`, machine | `{"$type": "machine", "subStatuses": [...], "transitions": [...]}` | `SubStatus` is `{"name", "assignments"}` | — |
| `DeviceStatus` | `device`, `status`, `params` | `{"id": "EM-01"}`, `{"name": "filling"}`, `{"phaseParam": "emParam"}` | `params` `{}` (v4) |
| `Transition` | `condition`, `target` | `{"name": …}`; target below | — |
| `TransitionTarget` | `$type` | `{"$type": "subStatus", "name"}`, `{"$type": "outerState", "key"}`, `{"$type": "phase", "name"}` | — |
| `PhaseTimer` | `name`, `kind` | `{"kind": "PhaseDuration"}`, `{"kind": "StateDuration", "key": "held"}`, `{"kind": "SubstateDuration"}` | — |

### `Condition` (`$type` discriminator)

| `$type` | Fields | Example |
|---|---|---|
| `Clock` | `period` | `{"$type": "Clock", "period": {"millis": 1000}}` |
| `Status` | `tag` | `{"$type": "Status", "tag": "XV-01"}` |
| `OverThreshold` | `tag`, `threshold` | `{"$type": "OverThreshold", "tag": "LT-01", "threshold": {"$type": "Literal", "value": 0.0}}` |
| `BelowThreshold` | `tag`, `threshold` | `"threshold": {"$type": "Param", "ref": {"name": "EM-01.min"}}` |
| `SquareWave` | `period`, `dutyCycle` | `{"$type": "SquareWave", "period": {"millis": 1000}, "dutyCycle": 0.5}` |
| `PeriodicPulse` | `period` | `{"$type": "PeriodicPulse", "period": {"millis": 250}}` |
| `TimerOver` | `timerRef`, `threshold` | `{"$type": "TimerOver", "timerRef": "dwell", "threshold": {"$type": "Literal", "value": 5.0}}` |
| `Ref` | `name` | `{"$type": "Ref", "name": "levelHigh"}` (v2) |
| `CmFault` | `tag`, `member` | `{"$type": "CmFault", "tag": "LT-01", "member": "Fault_AlmHH"}` (v21) |
| `CommLost` | `interface` | `{"$type": "CommLost", "interface": "Feed"}` (v21) |
| `Negate` | `inner` | `{"$type": "Negate", "inner": {…}}` |
| `And`, `Or`, `Xor` | `left`, `right` | `{"$type": "And", "left": {…}, "right": {…}}` |

### `UnitMode` and `Scenario`

| Object | Field | Type | Default |
|---|---|---|---|
| `UnitMode` | `name`, `number` | string, integer | — |
| `UnitMode` | `states` | outer-state keys | — |
| `UnitMode` | `commandGuards` | `{"Start": {"name": "safeToStart"}}` | `{}` |
| `Scenario` | `name`, `cell` | strings | — |
| `Scenario` | `starts` | `[{"unit", "phase"}]` | — (v12; one `unit` and `phase` before) |
| `Scenario` | `ticks` | integer | 10 |
| `Scenario` | `injections` | `[{"tick", "tag", "value"}]` | `[]` |
| `Scenario` | `expectations` | `[{"tick", "outerState", "subStatus", "unit"}]` | `[]`; `unit` may be omitted when one unit is started |

### Class catalog

| Object | Field | Type | Default |
|---|---|---|---|
| `ClassCatalog` | `unitClasses`, `emClasses`, `cellClasses` | maps of name → class | `{}` |
| `UnitClass` | `emSlots` | `[{"slotName", "emClassName"}]` | `[]` |
| `UnitClass` | `conditions`, `phases` | as on a unit | empty |
| `UnitClass` | `interfaces` | `[{"name", "members": [ClassMember]}]` | `[]` (v16) |
| `ClassMember` | `$type` | `{"$type": "wholeUnit"}`, `{"$type": "slot", "path"}`, `{"$type": "slotTag", "path", "tag"}` | — |
| `EmClass` | `defaultRole` | string | — |
| `EmClass` | `parameters`, `controlModules`, `states`, `innerEmSlots` | `Parameter[]`, `CmShape[]`, `State[]`, `EmSlot[]` | `[]` |
| `CmShape` | `cmType`, `slotTag` | string, `"$level"` | — |
| `CmShape` | `description`, `interlock` | string, `ConditionRef` | `""`, always-true |
| `CmShape` | `configParams`, `configText` | maps | `{}` (v9, v20) |
| `CellClass` | `unitSlots` | `[{"slotName", "unitClassName"}]` | `[]` |
| `EmBinding` | `slotName`, `instanceId`, `instanceRole` | strings | — |
| `EmBinding` | `tagBindings` | `{"$level": "LT-01"}` | `{}` |
| `EmBinding` | `paramOverrides` | `{"setpoint": 75.0}` | `{}` |
| `EmBinding` | `innerBindings` | `EmBinding[]` | `[]` (v6) |
| `InterfaceBinding` | `name`, `consumers`, `protocol`, `updatePeriodMs`, `heartbeatS`, `initiator`, `wordOrder` | as `Interface` | `[]`, `PutGet`, 1000, 1, `Consumer`, `HighFirst` |

### `PlatformConfig`, `Controller`, `Connection`

| Object | Field | Type | Default |
|---|---|---|---|
| `PlatformConfig` | `plc` | `{"brand": "CODESYS", "address": "192.168.1.10"}` | `null` |
| `PlatformConfig` | `scada` | `{"brand": "OPC UA client"}` | `null` |
| `PlatformConfig` | `opc` | `{"brand": "Eclipse Milo"}` | `null` |
| `Controller` | `name` | string | — |
| `Controller` | `plc` | `PlcConfig` | absent: the project's |
| `Controller` | `id` | string, 3–5 characters | absent (v14) |
| `Controller` | `conn` | `Connection` | all absent (v14) |
| `Connection` | `rack`, `slot` | integers | absent |
| `Connection` | `connectionIds` | partner name → S7 connection id, or the first `TCON` id (the next interfaces with that partner take the ids after it) | `{}` |
| `Connection` | `putGetLimitBytes` | integer | 160 |
| `Connection` | `interfaceDbBase` | integer, first interface DB | absent: generation needing a DB number refuses |
| `Connection` | `modbusPort` | integer | 502 (v15) |
| `Connection` | `modbusUnitId` | integer | 1 (v15) |
| `Connection` | `registerBase` | integer | 0 (v15) |
| `Connection` | `opcUaEndpoint` | string | `opc.tcp://<address>:4840` (v15) |
| `Connection` | `opcUaNamespaceUri` | string | the brand's (Siemens' known) (v15) |
| `Connection` | `opcUaDevice` | string, a CODESYS device name | absent (v15) |
| `Connection` | `opcUaSecurityPolicy` | `None`, `Basic256Sha256`, `Aes128_Sha256_RsaOaep`, `Aes256_Sha256_RsaPss` | `Basic256Sha256` (v26) |
| `Connection` | `opcUaSecurityMode` | `None`, `Sign`, `SignAndEncrypt` | `None` under policy `None`, else `SignAndEncrypt` (v26) |
| `Connection` | `opcUaIdentity` | `anonymous`, `user`, `certificate` | `anonymous` under policy `None`, else `certificate` (v26) |
| `Connection` | `opcUaUser` | string, the user's name (`user` identity only) | absent (v26) |

### `Interface`

| Field | Type | Default |
|---|---|---|
| `name` | string | — |
| `producer` | controller name | — |
| `consumers` | controller names | — |
| `protocol` | `PutGet`, `TsendTrcv`, `ProducedConsumed`, `Msg`, `ModbusTcp`, `OpcUa` | `PutGet` |
| `updatePeriodMs` | integer | 1000 |
| `heartbeatS` | integer; a consumer seeing it unchanged for twice this declares the link lost | 1 |
| `selections` | `{"$type": "unit", "cell", "unit"}`, `{"$type": "em", "cell", "unit", "em"}`, `{"$type": "signal", "tag"}` | `[]` |
| `initiator` | `Consumer`, `Producer` | `Consumer` (v15) |
| `wordOrder` | `HighFirst`, `LowFirst` | `HighFirst` (v15) |

### `DeviceInterface`

| Object | Field | Type | Default |
|---|---|---|---|
| `DeviceInterface` | `name`, `controller` | strings | — |
| `DeviceInterface` | `device` | `DeviceEnd` | — |
| `DeviceInterface` | `direction` | `FromDevice`, `ToDevice` | `FromDevice` |
| `DeviceInterface` | `protocol` | `ModbusTcp`, `OpcUa`, `PutGet` | `ModbusTcp` |
| `DeviceInterface` | `plcRole` | `Client`, `Server` | `Client` |
| `DeviceInterface` | `updatePeriodMs` | integer | 1000 |
| `DeviceInterface` | `timeoutS` | integer: lost after this long without a successful request, or without `heartbeat` changing | 5 |
| `DeviceInterface` | `heartbeat` | a point name | absent |
| `DeviceInterface` | `wordOrder` | `HighFirst`, `LowFirst` | `HighFirst` |
| `DeviceInterface` | `points` | `[{"name", "analog", "at"}]` | `[]` |
| `DeviceEnd` | `id` | 3–5 characters, unique among controllers and devices | — |
| `DeviceEnd` | `address` | IPv4 or host name | `""` |
| `DeviceEnd` | `port`, `unitId` | Modbus | 502, 1 |
| `DeviceEnd` | `endpoint`, `namespaceUri` | OPC UA | `opc.tcp://<address>:4840`, — |
| `DeviceEnd` | `dbNumber`, `rack`, `slot`, `connectionId` | S7 PUT/GET | absent; `dbNumber` required for PUT/GET |
| `DevicePoint` | `name` | string; read as `<device ID>_<name>` when received, a controller signal when sent | — |
| `DevicePoint` | `analog` | REAL rather than BOOL | `false` |
| `DevicePoint` | `at` | holding register `R` or `R.b` (0-based), DB byte `B` or `B.b`, or an OPC UA node id | absent: SIGMA's own image, no header |

### `IoMap`

`ioMap` holds one `IoMap` per controller, under the controller's name, in name order: `{"PLC-1": {"TT-01": "%IW0"}, "PLC-2": {"TT-01": "%IW8"}}` (v25). Each controller's map takes one of two shapes:

| Shape | Example | When |
|---|---|---|
| Flat | `{"TT-01": "%IW0", "HT-01": "%QW0"}` | nothing exempt |
| Explicit | `{"entries": {"TT-01": "%IW0"}, "unchecked": ["TT-01"]}` | something exempt from shape checking |

---

## CM types

Every type says what its channel is (`CmType.io`, `CmType.analog`); specs are one page per type under [Control modules](control-modules/index.md), and adding a type follows `docs/ControlModules/_HOWTO.md` in the repository.

### Primitive CMs (`PrimitiveCM`)

| DSL builder | `cmType` | `io` | `Val_Eff` | Use | Spec |
|---|---|---|---|---|---|
| `ai(tag, desc)` | `AI` | Input | REAL | analog sensor (temperature, pressure, level) | [CM_AI](control-modules/CM_AI.md) |
| `dIn(tag, desc)` | `DI` | Input | BOOL | digital sensor (switch, contact) | [CM_DI](control-modules/CM_DI.md) |
| `aOut(tag, desc)` | `AO` | Output | REAL | analog setpoint (speed, valve position) | [CM_AO](control-modules/CM_AO.md) |
| `dOut(tag, desc)` | `DO` | Output | BOOL | digital actuator (pump, valve coil) | [CM_DO](control-modules/CM_DO.md) |
| `runHour(tag, desc, trigger)` | `RunHour` | Internal | REAL | operating hours while its EM is in `trigger`; maintenance alarm at `Config_MaintInterval` | [CM_RunHour](control-modules/CM_RunHour.md) |
| `totalizer(tag, desc, source)` | `Totalizer` | Internal | REAL | total of an AI's rate, per `Config_RateTimeBase` seconds | [CM_Totalizer](control-modules/CM_Totalizer.md) |
| `counter(tag, desc, source)` | `Counter` | Internal | REAL | rising edges of a DI or DO | [CM_Counter](control-modules/CM_Counter.md) |
| `advancedController(tag, desc, config)` | `AC` | Internal | REAL | a controller run by an ACA, reading AIs and driving AOs | [CM_AC](control-modules/CM_AC.md) |

| Rule | Behaviour |
|---|---|
| I/O variable | one per input or output module; an internal module has no channel, no variable and no address, and its `Val_Eff` is read like any module's |
| Value read | a condition, a totalizer, a controller's input and the SCADA copy read an AI's `Val_Act`, in engineering units, and any other module's `Val_Eff` |
| Scan order (`CmType.scanOrder`) | inputs, then internal modules, then outputs; digital before analog within each |
| Record spelling | only through each backend's `Records`; **st** may lay records out batched (`--cm-layout batched`) |
| Retention | CM records are retentive |

### Configuration fields (`CmFieldRegistry`)

| `cmType` | Numeric `Config_*` fields (default) | Text fields |
|---|---|---|
| `DO` | `Invert` (0), `AlmOn` (1), `DiagInterlock` (0), `AlmClass` (1) | — |
| `DI` | `Invert` (0), `AlmOn` (1), `AlmPersist` (0), `AlmInterlock` (0), `DiagInterlock` (0), `AlmClass` (1) | — |
| `AO` | `Min` (0), `Max` (100), `MinOut` (0), `MaxOut` (100), `LinearScale` (1), `AlmOn` (1), `DiagInterlock` (0), `RangeInterlock` (0), `AlmClass` (1) | — |
| `AI` | `MinRaw` (0), `MaxRaw` (100), `MinAct` (0), `MaxAct` (100), `LinearScale` (1), `AlmOn` (1), `AlmClass` (1), `LL` (0), `L` (10), `H` (90), `HH` (100), `LLDelay`…`HHDelay` (0), `LLDeadband`…`HHDeadband` (0), `Enable_LL`…`Enable_HH` (1), `LLInterlock`…`HHInterlock` (0) | — |
| `RunHour` | `MaintInterval` (0: none), `AlmOn` (1), `AlmClass` (1) | `Config_TriggerState`, required: a state of its EM |
| `Totalizer` | `RateTimeBase` (1), `LowCutoff` (0), `Preset` (0: none) | `Config_SourceTag`, required: an `AI` of the unit |
| `Counter` | `Preset` (0: none) | `Config_SourceTag`, required: a `DI` or `DO` of the unit |
| `AC` | — | —; its configuration is `PrimitiveCM.ac`, an `AcConfig` |

### Composite CMs

| DSL builder | `$type` | Channels | Typical device |
|---|---|---|---|
| `cmV2S(openCmd, closedFb, desc)` | `CM_V2S` | DO + DI | on/off valve with closed-position feedback |
| `cmCV(positionCmd, positionFb, desc)` | `CM_CV` | AO + AI | throttling control valve |
| `cmM2S(runCmd, runFb, desc)` | `CM_M2S` | DO + DI | induction motor (star-delta or DOL) |
| `cmMFD(speedCmd, speedFb, desc)` | `CM_MFD` | AO + AI | variable-frequency drive |

| Rule | Behaviour |
|---|---|
| Generated code | every PLC backend declares one variable, struct field or tag per channel, and writes a command to the command channel |
| SCADA exports | each channel's value is a `CM_<tag>` member of the SCADA block, so every SCADA export lists both |
| Classes | not available as a `CmShape`: standalone units only |

### Sentinel interlocks

| `ConditionRef` | JSON | Meaning |
|---|---|---|
| `ConditionRef.AlwaysTrue` | `{"name": "__always_true__"}` | no interlock: the device is always enabled; default of every `interlock` |
| `ConditionRef.AlwaysFalse` | `{"name": "__always_false__"}` | never satisfied: disables an arc while keeping it visible |

---

## PackTags members

Every phased unit carries PackML's `Command`, `Status` and `Admin` structures, defined once in [`PackTagRegistry`](https://lycogrypho.github.io/SIGMA-community/api/it/grypho/scala/sigma/core/behavior/PackTagRegistry$.html); a stub is declared, zeroed and labelled `SIGMA:TODO` with its reason ([Simulation](simulation.md)).

### Where they live

| Place | Spelling |
|---|---|
| Types | `PackML_Command`, `PackML_Status`, `PackML_Admin`, `PackML_Descriptor`, declared once per cell |
| **st** instances | `<unit>_Command`, `<unit>_Status`, `<unit>_Admin`, unit id normalised (`U-01` → `U_01_Command`) |
| Commercial dialects | the same names, in each dialect's own storage |
| Array base | 1 in **st**; the simulation's nodes are 1-based |
| Array extent | the largest any phased unit of the cell needs, never below 1; an unmodelled extent is 1 |
| Neutral types (**st**) | `Int` → `DINT`; `Real` → `REAL`; `Bool` → `BOOL` |
| Simulation OPC UA | `<controller>/<cell>/<unit>/packml/Command`, `…/Status`, `…/Admin`, one typed variable per member; arrays as folders (`Admin/StateCurrentTime/<mode>/<state>`), descriptors as `Status/Parameter/<i>/{ID,Name,Unit,Value}` |
| Simulation stub | present, zero and read-only, the reason in its Description |
| Older nodes | `runtime/phase_state`, `runtime/phase_mode`, `runtime/phase_cmd/<Name>` remain, as diagnostics |

### `Command` (written by the line controller or MES)

| Member | Type | Shape | Populated | Source or reason |
|---|---|---|---|---|
| `UnitMode` | Int | scalar | yes | the requested `UnitMode.number`; only a declared mode is taken |
| `UnitModeChangeRequest` | Bool | scalar | yes | latches `UnitMode`, applied where `UnitMode.acceptsChangeIn` allows; cleared once read |
| `MachSpeed` | Real | scalar | stub | no machine-speed concept; `CM_MFD` is a channel pair |
| `MaterialInterlock` | Int | scalar | stub | upstream interlock bitmask; SIGMA models only the unit's own rollup |
| `CntrlCmd` | Int | scalar | yes | `CommandRegistry.cntrlCmd` |
| `CmdChangeRequest` | Bool | scalar | yes | hands `CntrlCmd` to the active phase for one scan; cleared once read |
| `RemoteInterface` | Int | array, unmodelled | stub | SIGMA models no peer machines |
| `Parameter` | descriptor | array, phase parameters | yes | one slot per phase and numeric parameter (`phase.x`); a changed `Value` is taken at the next command, within range |

### `Status` (read by the line controller or MES)

| Member | Type | Shape | Populated | Source or reason |
|---|---|---|---|---|
| `UnitModeCurrent` | Int | scalar | yes | the mode in force |
| `UnitModeRequested` | Int | scalar | yes | the last declared mode taken from `Command.UnitMode` |
| `UnitSupportedModes` | Int | scalar | yes | bit *n* per declared mode number *n*, numbers above 30 left out (provisional) |
| `UnitModeChangeInProcess` | Bool | scalar | yes | true from a mode request until the mode is in force |
| `StateRequested` | Int | scalar | yes | where the last command's arc leads |
| `StateChangeInProcess` | Bool | scalar | yes | true while in a transitional state |
| `MachSpeed` | Real | scalar | stub | no machine-speed concept |
| `CurMachSpeed` | Real | scalar | stub | no machine-speed concept |
| `EquipmentBlocked` | Bool | scalar | yes | the unit's condition `equipmentBlocked`; FALSE without one |
| `EquipmentStarved` | Bool | scalar | yes | the unit's condition `equipmentStarved`; FALSE without one |
| `MaterialInterlocked` | Bool | scalar | yes | the unit's condition `materialInterlocked`; FALSE without one |
| `MaterialInterlock` | Int | array, unmodelled | stub | one bit per material interlock; only the rollup is modelled |
| `Parameter` | descriptor | array, phase parameters | yes | `Value` is the phase's retained variable |
| `RemoteParameter` | descriptor | array, unmodelled | stub | SIGMA models no peer machines |
| `Product` | Int | array, unmodelled | stub | no product, recipe or batch concept |

### `Admin` (read; every member optional in PackML)

| Member | Type | Shape | Populated | Source or reason |
|---|---|---|---|---|
| `Parameter` | descriptor | array, EM parameters | yes | one slot per numeric `emPath.x`; `Value` is the module's retained variable |
| `Alarm` | Int | array, unmodelled | stub | CM fault flags have no id, extent or unit rollup |
| `AlarmExtent` | Int | scalar | stub | follows from the `Alarm` rollup |
| `AlarmHistory` | Int | array, unmodelled | stub | no alarm history is retained |
| `AlarmHistoryExtent` | Int | scalar | stub | follows from `AlarmHistory` |
| `Warning` | Int | array, unmodelled | stub | no warning concept distinct from an alarm |
| `WarningExtent` | Int | scalar | stub | follows from `Warning` |
| `StopReason` | Int | scalar | stub | no reason code is modelled |
| `StopReasonExtent` | Int | scalar | stub | follows from `StopReason` |
| `ModeCurrentTime` | Int | array, modes | yes | seconds since the mode was entered |
| `ModeCumulativeTime` | Int | array, modes | yes | seconds per mode since the controller started; no external reset |
| `StateCurrentTime` | Int | array, modes × states | yes | seconds since the state was entered |
| `StateCumulativeTime` | Int | array, modes × states | yes | seconds per state per mode since the controller started; no external reset |
| `ProdConsumedCount` | Int | array, unmodelled | stub | no counter concept in the model |
| `ProdProcessedCount` | Int | array, unmodelled | stub | no counter concept in the model |
| `ProdDefectiveCount` | Int | array, unmodelled | stub | no counter concept in the model |
| `AccTimeSinceReset` | Int | scalar | yes | seconds since the last `Resetting`, which zeroes it |
| `MachDesignSpeed` | Real | scalar | stub | no machine-speed concept |

### `PackML_Descriptor`

| Member | Type | Holds |
|---|---|---|
| `ID` | Int | the slot's id |
| `Name` | Text | `phase.x` (phase parameter) or `emPath.x` (EM parameter) |
| `Unit` | Text | the parameter's unit |
| `Value` | Real | the current value; a `Bool` as 0/1, a `Str` never |

### `CntrlCmd` values

| Value | Command | Constant in the phase block |
|---|---|---|
| 0 | no command | — |
| 1 | `Reset` | `CMD_RESET` |
| 2 | `Start` | `CMD_START` |
| 3 | `Stop` | `CMD_STOP` |
| 4 | `Hold` | `CMD_HOLD` |
| 5 | `Unhold` | `CMD_UNHOLD` |
| 6 | `Suspend` | `CMD_SUSPEND` |
| 7 | `Unsuspend` | `CMD_UNSUSPEND` |
| 8 | `Abort` | `CMD_ABORT` |
| 9 | `Clear` | `CMD_CLEAR` |
| 10 | `Done` (PackML's Complete) | `CMD_DONE` |

| Rule | Behaviour |
|---|---|
| Command interface | the unit's PackTags are its whole command interface: write `<unit>_Command.CntrlCmd`, set `CmdChangeRequest` |
| Phase block | declares `CntrlCmd : INT := 0` and tests it against the constants: `IF CntrlCmd = CMD_START THEN State := 3; END_IF` |
| `State` numbers | PackML's, so `0` means no state |
| Provenance | numbers corroborated across vendor libraries, not from a normative source; the controller and the simulation share `CommandRegistry` |
| Removed | the per-unit globals `<unit>_CntrlCmd` and `<unit>_UnitMode` |

### Reserved conditions

| Condition name in the unit catalog | Drives |
|---|---|
| `equipmentBlocked` | `Status.EquipmentBlocked` |
| `equipmentStarved` | `Status.EquipmentStarved` |
| `materialInterlocked` | `Status.MaterialInterlocked` |

### SCADA blocks

Each unit's controller holds a block the SCADA reads and one it writes; any OPC UA client, and the commercial SCADA tag exports, address them on the controller's own OPC UA server as `nsu=<namespace URI>;s=<node id>`, and the simulation serves the same.

| Block | Member | Type | Present when |
|---|---|---|---|
| `<CTRL>_SCADA_<unit>` (read) | `CM_<tag>` | REAL or BOOL | every module, each composite channel |
| `<CTRL>_SCADA_<unit>` | `CM_<tag>_Enabled` | BOOL | primitive, not internal |
| `<CTRL>_SCADA_<unit>` | `CM_<tag>_Auto` | BOOL | primitive output |
| `<CTRL>_SCADA_<unit>` | `CM_<tag>_<fault>` | BOOL | per fault the module raises |
| `<CTRL>_SCADA_<unit>` | `EM_<path>_State` | Int | every EM, inner ones included |
| `<CTRL>_SCADA_<unit>` | `UnitState`, `UnitModeCurrent` | Int | the unit has phases |
| both | `PAR_<phase\|em>_<name>` | REAL, BOOL or text | every parameter, `Str` included |
| `SCADA_<CTRL>_<unit>` (written) | `UnitMode`, `UnitModeChangeRequest`, `CntrlCmd`, `CmdChangeRequest` | Int / BOOL | the unit has phases |
| `SCADA_<CTRL>_<unit>` | `CM_<tag>_EnableCmd`, `_DisableCmd`, `_AutoCmd`, `_ManCmd` | BOOL | primitive output |
| `SCADA_<CTRL>_<unit>` | `CM_<tag>_ManIn` | REAL (AO) or BOOL (DO) | primitive output |
| `SCADA_<CTRL>_<unit>` | `CM_<tag>_AlmAck`, `_AlmClr` | BOOL | primitive output raising alarms |
| `SCADA_<CTRL>_<unit>` | `CM_<tag>_Reset`, `_AlmAck` | BOOL | internal module; `_AlmAck` only if it raises alarms |
| `<CTRL>_SCADA` (read) | `<block>_CommLost`, `<block>_VersionMismatch` | BOOL | the controller has interface or device statuses |

| Rule | Behaviour |
|---|---|
| Command members | a pulse |
| Written values | applied once, when they change |
| Never written | a module's output |
| `<CTRL>` | the controller's ID, else its normalised name |
| Reserved | the ID `SCADA` |
