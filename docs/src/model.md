---
title: The model
nav_order: 5
---

<img src="logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# The model

The `core` module is SIGMA's model: immutable case classes describing a plant, its behaviour
and the controllers it runs on, and the validation that resolves every reference between them.
It depends on nothing else in SIGMA; persistence, the generators, the simulation, the OPC UA
server and the HMI are adapters around it. The types live in `it.grypho.scala.sigma.core.behavior`
([API](https://lycogrypho.github.io/SIGMA-community/api/it/grypho/scala/sigma/core/behavior.html)).

This page explains how the model represents a plant. How to write one is [The DSL](dsl.md);
every builder and field is in the [cheat sheet](cheatsheet.md); the ISA-88 and PackML terms are
defined in the [thesaurus](thesaurus.md).

## Decisions to know first

None of these is visible in a type signature, and each changes how a result reads.

- **A unit is a PackML machine.** Its phases run inside the PackML state model: one phase is in
  control of the unit at a time, and a phase is a table of what each of the seventeen PackML
  states commands. The current state, the mode in force and the PackTags belong to the unit —
  not to a phase, not to an equipment module.
- **A mode restricts which states are allowed; it does not fork the logic.** A unit mode is a set
  of states plus optional command guards. There is one set of phases; a mode that omits
  `suspended` simply cannot reach it.
- **Command flows down the equipment hierarchy one level at a time.** A phase commands only its
  unit's top-level equipment modules. An EM's state commands the EM's own control modules and
  puts its direct children in states, passing its parameters into theirs. A child its parent's
  state does not name keeps its last state. A phase naming an inner EM by slash path is refused.
- **An EM starts in the first state it declares.** After a download the generated module is in that
  state, before any phase runs, and its outputs follow it as soon as an operator enables them. So
  declare the safe state first, or name one in the `stopped` state of the unit's first phase.
  `sigma validate` and `sigma generate` print a note for an EM that would start with an output on.
  The simulation does not show this: there an EM has no state until it is commanded.
- **A parameter has a kind: `Real`, `Bool` or `Str`.** A `Bool` is 0 or 1 on every numeric path.
  A `Str` travels beside the numbers — retained, shown, written over OPC UA, exported to the
  SCADA — and is read by no logic: no condition and no command takes text.
- **Runtime names are unit-scoped.** What the simulation publishes about a unit is named under
  `<cell>/<unit>/`, and every OPC UA node sits under `<controller>/<cell>/<unit>/`, so several
  units and several controllers live side by side. Field tags are not runtime names: a
  control-module tag is a plant signal, unscoped, and must be unique across its cell.
- **`param("EM.x")` and `param("x")` name different parameters.** A qualified name is a parameter
  of that equipment module and always has a value. A bare name is a parameter of the phase
  running when the condition is evaluated, so it is refused in an interlock or a command guard,
  which are evaluated where no phase runs.
- **Structure belongs to the class; identity and wiring to the instance.** A class-bound unit
  carries only its id, role, controller and bindings; its equipment, conditions and phases come
  from its class when the project is flattened.
- **Every cell is a controller until told otherwise.** A unit runs on the controller it names,
  else on its cell's; a cell naming none is its own implicit controller, named after the cell.
- **An outer state left out and one authored empty are the same thing.** A phase stores only the
  states it commands; asking for any other returns an empty slot.

```scala mdoc:silent
import it.grypho.scala.sigma.dsl.*
import it.grypho.scala.sigma.core.behavior.{
  CommandRegistry, ControllerLayout, Mechanisms, NodePaths, OuterStateRegistry, PlcBrand, Role, RuntimeTags
}
```

## The hierarchy

```
ProcessCell
  └── ProcessUnit            condition catalog, equipment modules, phases
        ├── EquipmentModule  parameters, control modules, states, inner EMs (two levels at most)
        │     └── ControlModule  a PrimitiveCM, or a composite: CM_V2S, CM_CV, CM_M2S, CM_MFD
        └── Phases           a state machine or a Petri net of Phase
```

References between parts are typed handles, never objects: `ConditionRef`, `ParamRef`, `CmRef`
(a control module by its tag), `EmRef` (an EM by id, or by slash path for an inner one) and
`StateRef`. They are resolved by `Validate`, which collects every one it cannot resolve.

A control-module type says what its channel is: `CmType.io` is `Input`, `Output` or `Internal`,
`CmType.analog` whether the value is a REAL, and `CmType.scanOrder` the order every backend and
the simulation scan them in — inputs, then the internal modules that read them, then outputs.
An internal module (run-hour meter, totalizer, counter) has no address; it reads a state of its
EM or another module of its unit, named in its text configuration. Each type has a page under
[Control modules](control-modules/index.md).

An advanced controller (`CM_AC`) is an internal module too, but its algorithm runs outside the
PLC, in an ACA — an instance of AIACE's Advanced Controller Application on an edge device. It
carries its configuration (`PrimitiveCM.ac`): a kind, the ACA that runs it, a sample time, up to
five inputs read from AIs, controlled variables combining them, outputs driving AOs, and the
kind's parameters. It has an identity, a UUID kept by every edit and made anew on a copy; a
class's instances derive theirs from the class's and their unit-scoped name. The project
declares its ACAs (`SigmaProject.acas`). Generation and simulation refuse a project holding one
until its PLC side exists; see [CM_AC](control-modules/CM_AC.md).

## Classes and instances

A `ProcessUnit` or `EquipmentModule` is either standalone, holding its structure inline, or
class-bound (`classRef = Some(name)`). The `ClassCatalog` holds `UnitClass`, `EmClass` and
`CellClass` blueprints. A class's control modules are `CmShape`s with `$`-prefixed slot tags;
its phases name EM slots. An instance supplies one `EmBinding` per slot: the EM's instance id
and role, the physical tag for each slot tag, and parameter overrides. A class-bound EM holding
inline structure is refused, since flattening would discard it.

`Flatten.unit` (and `SigmaProject.flattenAll` for a whole project) rewrites a class-bound unit
into the standalone form that generators and the simulation consume: slot tags become physical
tags, slot names become instance ids. A structural edit to an instance is routed to its class.
The worked example is on [The DSL](dsl.md#classes-and-instances).

## States, commands and the EM hierarchy

An equipment module's `State` holds `Command`s — an action on one of the EM's control modules,
an optional value (a literal or one of the EM's parameters) and optional guards — and
`children`: the state each direct child EM is put in, with a wiring from the parent's
parameters to the child's. A guard belongs to one command in one state; an interlock belongs to
the control module and blocks it whatever commands it.

Here a reactor commands its agitator from its own states; the phase sees only the reactor.

```scala mdoc:silent
val agitator = equipmentModule("AGIT", "Agitator")(
  controls(dOut(Tag("M-40"), "Agitator motor")),
  states(
    state("off")(command(cm(Tag("M-40")), "stop")),
    state("on")(command(cm(Tag("M-40")), "start"))
  )
)

val reactor = equipmentModule("REACT", "Reactor")(
  controls(dOut(Tag("XV-40"), "Feed valve")),
  states(
    state("idle")(command(cm(Tag("XV-40")), "close"))
      .commanding(device(emRef("AGIT"), stateRef("off"))),
    state("charge")(command(cm(Tag("XV-40")), "open"))
      .commanding(device(emRef("AGIT"), stateRef("on")))
  ),
  innerEms(agitator)
)

def reactorCell(p: Phase): ProcessCell =
  processCell("plant", "Plant")(
    processUnit("R-40", "Reactor")(conditions(), equipment(reactor), phases(stateMachine)(p))
  )
```

Commanding the reactor is valid; reaching past it to the agitator is not:

```scala mdoc
Validate.processCell(reactorCell(
  phase("charge")(execute(device(emRef("REACT"), stateRef("charge"))))
)).isRight

Validate.processCell(reactorCell(
  phase("charge")(execute(device(emRef("REACT/AGIT"), stateRef("on"))))
)).left.map(_.map(_.message))
```

The simulation applies the rule in one place, `runtime.EmHierarchy.expand`; the generated code
applies it from the parent's `CASE` branch.

## Phases and the PackML state model

A `Phase` maps outer-state keys to `PhaseSlot`s. A slot is either `Flat` — a list of EMs and the
states to put them in — or `Machine`, an inner state machine of sub-statuses whose transitions
move to a sibling sub-status, to an outer state, or hand control to another phase of the unit.
The transitions are tried in their order, and the first whose condition holds is taken.
A phase also owns its timers (time in the phase, in one state, or in the current sub-status)
and its own parameters, which `DeviceStatus.params` wires into EM parameters per state. A unit's
`Phases` is marked `stateMachine` or `petriNet`; the phases are written the same way in both.

The outer states are PackML's, numbered as OPC 30050 numbers them, so a generated controller's
`State` means the same to SIGMA and to any PackML client. `0` is left free to mean *no state*:

```scala mdoc
OuterStateRegistry.all.map(s => s"${s.plcIndex}:${s.key}").mkString(" ")
```

Transitional states (`starting`, `aborting`, …) run their slot and advance on their own; stable
ones wait for a command. A transition of an inner state machine to an outer state or to another
phase therefore acts only in a stable state; in a transitional one it restarts the sub-statuses.
Such a transition is allowed, and `sigma validate` and `sigma generate` print a note for it.
A state starts from its first sub-status each time it is entered, except `execute`: after a Hold or
a Suspend it resumes where it was, and it starts again after a Reset.
Which command leaves which state is `CommandRegistry`:

```scala mdoc
CommandRegistry.from("execute").map(a => s"${a.command} -> ${a.to}")
```

Three condition names are reserved: `equipmentBlocked`, `equipmentStarved` and
`materialInterlocked` in a unit's catalog drive the matching PackTags `Status` members, and a
near-miss spelling is reported.

## Parameters and their kinds

A `Parameter` has a name, a unit, a range, an optional starting value and a kind. The starting
value must lie in the range; once running, the value is retained and changed only by the
operator or a phase. A `Bool`'s range is 0..1. A `Str` keeps the numeric fields unused, starts
from `initialText`, and holds at most `ParameterKind.MaxTextLength` (80) characters.

The kinds are checked where they are used. A threshold compares a number, so it takes a `Real`;
an analog output follows a `Real` parameter or a literal; a digital output follows a `Bool`
parameter or none; nothing reads a `Str`.

```scala mdoc:silent
val mixer = equipmentModule("MIX", "Mixer")(
  parameters(
    parameter("Speed", "rpm", 0.0, 1500.0, 900.0),
    boolParameter("Fast", false),
    textParameter("Recipe", "Lager")
  ),
  controls(
    ai(Tag("ST-30"), "Measured speed"),
    aOut(Tag("SC-30"), "Speed setpoint"),
    dOut(Tag("M-30"), "Motor")
  ),
  states(
    state("off")(command(cm(Tag("M-30")), "stop")),
    state("run")(command(cm(Tag("M-30")), "start"), command(cm(Tag("SC-30")), "set", cmdParam("Speed"))),
    state("boost")(command(cm(Tag("SC-30")), "set", cmdParam("Fast")))
  )
)

val mixingCell = processCell("plant", "Plant")(
  processUnit("U-30", "Mixing")(
    conditions("Overspeed" -> overThreshold(Tag("ST-30"), param("MIX.Fast"))),
    equipment(mixer),
    phases(stateMachine)(phase("mix")(execute(device(emRef("MIX"), stateRef("run")))))
  )
)
```

```scala mdoc
mixer.parameters.map(p => (p.name, p.kind, p.isNumeric))

Validate.processCell(mixingCell).left.map(_.map(_.message))
```

## Conditions

A unit's `ConditionCatalog` names its conditions, and everything that evaluates one — an
interlock, a command guard, an inner-machine transition, a mode's guard — refers to it by name
through a `ConditionRef`. The kinds are `Clock`, `Status` (a digital signal is on),
`OverThreshold` and `BelowThreshold` (an analog signal against a literal or a parameter),
`SquareWave`, `PeriodicPulse` and `TimerOver` (a phase timer), `CmFault` (a fault a control module
of the unit raises, such as an analog input's `Fault_AlmHH`) and `CommLost` (an interface's or a
device interface's watchdog has fired), combined with `&&`, `||`, `^` and `!`. Validation refuses a
fault the module cannot raise as configured, and a `CommLost` naming an interface the unit's
controller does not consume. `Condition.Ref` names another catalog entry, so editing it updates every user; validation
refuses an unknown name, a reference cycle, and a condition of more than 4096 terms or 256 levels
once the ones it refers to are written out in place, as generated code has them. `ConditionRef.AlwaysTrue` and `AlwaysFalse` are
sentinels, not catalog entries: no interlock, and a transition deliberately disabled.

## Modes

A `UnitMode` has a name, the number a controller reports as `UnitModeCurrent`, the states it
allows, and optional extra conditions per command. Modes are project-wide and default to the
three the standard fixes; a user-defined one is numbered from 4. A mode change is accepted only
in a resting state the new mode has.

```scala mdoc
UnitMode.standard.map(m => m.name -> m.number)
UnitMode.Maintenance.allows("suspended")
```

A mode must be closed under the states' automatic advance, or a machine would stall:

```scala mdoc
Validate.unitModes(
  Vector(UnitMode("Cleaning", UnitMode.FirstUserDefinedNumber, Set("idle", "starting"))),
  Vector.empty
).left.map(_.map(_.message))
```

The Maintenance and Manual state sets are SIGMA's reading of OPC 30050, which names only
`Suspended` as absent from Maintenance; a project can redefine them.

## Controllers, interfaces and devices

`ControllerLayout` is the one definition of which controller runs each unit, and `NodePaths` of
where each OPC UA node is; `RuntimeTags.unitScope` scopes the simulation's names.

```scala mdoc:silent
val filler = processUnit("U-1", "Filler")(conditions(), equipment(), phases(stateMachine)())
val capper = processUnit("U-2", "Capper")(conditions(), equipment(), phases(stateMachine)()).on("PLC-2")
val packing = processCell("line", "Packing line")(filler, capper).on("PLC-1")
```

```scala mdoc
packing.units.map(u => ControllerLayout.of(packing, u))
packing.units.map(u => NodePaths.unit(packing, u))
packing.units.map(u => RuntimeTags.unitScope(packing.name, u.id) + RuntimeTags.phaseState)
ControllerLayout.of(processCell("solo", "Standalone")(filler), filler)
```

A signal belongs to the controller of the unit whose control module declares it. Logic on
another controller may read it only if an `Interface` carries it: one producer, any number of
consumers, a protocol, timing, and members chosen as a whole unit, an EM with everything
beneath it, or one signal. A consumer reads a received signal under `<producer ID>_<tag>`;
`Interfaces.consumerView` is the one rewrite through which both the generators and the
simulation read conditions. A unit class may declare interfaces too (`ClassInterface`); each
bound instance that wires one with consumers becomes an ordinary interface when the project is
flattened, which is why consumers read `SigmaProject.allInterfaces`, never `interfaces`.

`Mechanisms` is the one table of what is generated, by PLC family, protocol and role:

```scala mdoc
Mechanisms.refusal(PlcBrand.Siemens, Protocol.PutGet, Role.Client)
Mechanisms.refusal(PlcBrand.Rockwell, Protocol.ModbusTcp, Role.Server)
```

A `DeviceInterface` exchanges points with equipment outside the project — a drive, a skid, a
third-party PLC — over Modbus TCP, OPC UA or PUT/GET; `Devices.resolved` settles every point's
address, and the backends only spell it.

## Validation: two gates

`Validate` returns `Either[List[ValidationError], A]`, every finding at once, each rendered by
`ValidationError.message`. Its checks are grouped into two gates that check different things:

| Gate | Runs | Used by |
|---|---|---|
| `SigmaProject.validate` | `processCell` on every cell, `classCatalog`, `ioMap` per controller (when there is an I/O map), `scenarios`, `unitModes`, `controllers` (with interfaces and devices) | `sigma validate`, and any caller holding a whole project |
| `ProjectMutations.validate` | `processCell`, `classCatalog`, `paramOverrides`, `controllers` (with interfaces and devices) | every edit made in the HMI editor or the REPL |

`processCell`, `classCatalog` and `scenarios` each refuse a number that is NaN or infinite, and so
do the JSON and XML decoders: no comparison with NaN holds, so an interlock against it would never
trip.

The edit gate does not check scenarios, the I/O map or modes, so an edit that renames something
a scenario stores has to ask for the scenario check explicitly. `Validate.processCell` does not
resolve class-bound structure — that is `Flatten`'s job — and `controllers` is run on the
flattened cells, so a class-bound unit's conditions name physical tags there.

## Where next

- [The DSL](dsl.md) — writing a project, with a unit built end to end.
- [Simulation](simulation.md) — the same model run on a clock.
- [Code generation](generation.md) — the same model as Structured Text and its SCADA blocks.
- [Architecture](architecture.md) — where `core` sits among the modules.
