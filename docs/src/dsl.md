---
title: The DSL
nav_order: 6
---

<img src="logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# The DSL

The `dsl` module is SIGMA's authoring surface in Scala. One import brings in every model type,
the project envelope from `persistence`, and a builder for each part of a plant
([API](https://lycogrypho.github.io/SIGMA-community/api/it/grypho/scala/sigma/dsl.html)). Each builder is a
thin layer over a model constructor, so a project written here is the same immutable data the
HMI edits, the project file stores and the generators read.

This page builds one unit end to end, then the envelope, classes and controllers around it. What
the parts mean is [The model](model.md); the guided walk from the DSL to a running HMI is the
[tutorial](tutorial.md); every builder with its arguments is in the [cheat sheet](cheatsheet.md).

## Decisions to know first

- **The compiler checks shape; `Validate` checks references.** An equipment module's body and a
  phase's body are made of distinct block types, so a misplaced child does not compile, and the
  blocks may come in any order and any subset. Cross-links are names — `condRef("…")`,
  `cm(tag)`, `emRef("…")`, `stateRef("…")`, `cmdParam("…")` — so a misspelt one compiles
  and is reported by validation, with every other finding, when you ask for it.
- **`ref` and `condRef` are different types.** `ref("x")` is a `Condition`, an operand of `&&`,
  `||`, `^` and `!` inside the catalog; `condRef("x")` is a `ConditionRef`, the handle an
  interlock, a guard or a transition holds. Swapping them is a type error.
- **The model's rules hold here unchanged.** The phase blocks are named after the PackML states
  (`execute`, `aborting`, `held`, … all seventeen), because a unit is a PackML machine. A phase's
  `device(…)` names a top-level EM; an inner one is commanded from its parent's state with
  `.commanding(…)`. `param("EM.x")` is an EM's parameter, `param("x")` the running phase's.
- **A state written both as a flat block and as `machine(…)` keeps the machine.** The two are
  never merged.
- **`sigmaProject` takes every envelope field**, interfaces to devices outside the project
  (`deviceInterfaces`, built from `DeviceInterface`, `DeviceEnd` and `DevicePoint`) included.

## One import

```scala mdoc:silent
import it.grypho.scala.sigma.dsl.*
```

## A unit, end to end

A dosing tank: a level transmitter, an inlet valve, a transfer pump nested under the feed module,
and a counter of how often the inlet opened. One phase fills the tank to a target the operator
sets.

### Signals and conditions

A `Tag` is a plant signal. Conditions are named once, in the unit's catalog, and used by name.

```scala mdoc:silent
val level   = Tag("LT-10")   // tank level: analog input
val inlet   = Tag("XV-10")   // inlet valve: digital output
val pumpRun = Tag("P-10")    // transfer pump: digital output
val fills   = Tag("FQ-10")   // inlet openings: internal counter

val tankConditions = conditions(
  "Not full"       -> belowThreshold(level, param("FEED.Max level")),
  "Full"           -> !ref("Not full"),
  "Reached target" -> overThreshold(level, param("Target"))
)
```

`"Not full"` is used as an interlock and as a guard, which are evaluated where no phase runs, so
its threshold names the feed module's parameter. `"Reached target"` is read only by a phase
transition, so it may name the phase's own parameter `Target`.

### Equipment modules

```scala mdoc:silent
val pump = equipmentModule("PUMP", "Transfer pump")(
  controls(dOut(pumpRun, "Pump run")),
  states(
    state("off")(command(cm(pumpRun), "stop")),
    state("run")(command(cm(pumpRun), "start"))
  )
)

val feed = equipmentModule("FEED", "Feed")(
  parameters(
    parameter("Max level", "%", 0.0, 100.0, 80.0),
    boolParameter("Flush", false),
    textParameter("Batch", "B-0001")
  ),
  controls(
    ai(level, "Tank level"),
    dOut(inlet, "Inlet valve", interlock = condRef("Not full")),
    counter(fills, "Inlet openings", inlet)
  ),
  states(
    state("idle")(command(cm(inlet), "close"))
      .commanding(device(emRef("PUMP"), stateRef("off"))),
    state("filling")(command(cm(inlet), "open", condRef("Not full")))
      .commanding(device(emRef("PUMP"), stateRef("run"))),
    state("flush")(command(cm(inlet), "set", cmdParam("Flush")))
  ),
  innerEms(pump)
)
```

The interlock blocks the inlet whatever commands it; the guard on `"open"` applies to that one
command. The `"flush"` state names no state for the pump, so the pump keeps whichever it was in.
The counter is an internal module: it has no address, and its source is the inlet valve.

### A phase

```scala mdoc:silent
val fill = phase("fill")(
  phaseParams(parameter("Target", "%", 0.0, 100.0, 60.0)),
  machine("execute")(
    machineSlot(
      subStatus("Filling")(device(emRef("FEED"), stateRef("filling"), wire("Target" -> "Max level")))
    )(
      transition(condRef("Reached target"), toOuterState("completing"))
    )
  ),
  completing(device(emRef("FEED"), stateRef("idle"))),
  aborting(device(emRef("FEED"), stateRef("idle")))
)
```

`execute` is an inner state machine: one sub-status puts the feed in `filling` and wires the
phase's `Target` into the feed's `Max level`; a transition leaves for `completing` once the target
is reached. `completing` and `aborting` are flat blocks. Any of the seventeen states may be
either; `timers(…)` adds phase timers that `timerOver` conditions read. `cmFault(tag, member)`
and `commLost(name)` read a module's fault and an interface's lost link, so a unit can react to
the same alarms its SCADA shows.

### The unit and the cell

```scala mdoc:silent
val tank = processUnit("TK-10", "Dosing tank")(
  tankConditions,
  equipment(feed),
  phases(stateMachine)(fill)
)

val dosing = processCell("dosing", "Dosing line")(tank)
```

## Parameters of each kind

`parameter` builds a `Real` with a unit and a range, and optionally a starting value.
`boolParameter` builds a `Bool`, range 0..1, starting `false` unless told otherwise.
`textParameter` builds a `Str`, starting from a text of at most 80 characters.

```scala mdoc
feed.parameters.map(p => (p.name, p.kind, p.initial, p.initialText))
```

The `Bool` is held as 0 or 1, which is why a digital output can follow it
(`command(cm(inlet), "set", cmdParam("Flush"))`) as an analog output follows a `Real`. The `Str`
is retained, shown and exported, but no builder that reads a parameter accepts it: a threshold or
a command naming it is a validation error.

## The project envelope

`sigmaProject` assembles what is saved: cells, the class catalog, the platform, the I/O map,
scenarios, modes, controllers and interfaces. Everything but `cells` has a default — no classes,
no platform, the three standard modes, no controllers. The I/O map is one `ioMap` per controller,
under `ioMaps`, since a tag names one point per controller; a cell with no controller of its own
is its own, named after it.

```scala mdoc:silent
val project = sigmaProject(
  cells = Vector(dosing),
  ioMap = Some(ioMaps("dosing" -> ioMap(
    address(level, "%IW10"),
    address(inlet, "%QX10.0"),
    address(pumpRun, "%QX10.1")
  ))),
  scenarios = Vector(
    scenario("fills", "dosing", "TK-10", "fill", ticks = 5)(inject(1, level, 10.0))(expect(2, "Execute"))
  ),
  modes = UnitMode.standard :+
    UnitMode("Cleaning", UnitMode.FirstUserDefinedNumber, UnitMode.Manual.states, Map("Start" -> condRef("Not full")))
)
```

The counter needs no address: an internal module has no channel. The `Cleaning` mode allows what
`Manual` allows and accepts `Start` only while the tank is not full. A scenario is validated with
the project; running it is [Simulation](simulation.md). A platform
(`platform = Some(platformConfig(plc = Some(PlcConfig("Siemens S7-1500", "10.0.0.1"))))`) makes
validation check every address against that brand's notation.

## Validating in-process

`SigmaProject.validate` runs every check SIGMA has and returns `Right(project)` or
`Left(errors)`, never throwing.

```scala mdoc
project.validate.isRight
```

A cell can be checked on its own with `Validate.processCell`. Here the phase misspells the feed's
state and its parameter; both are reported:

```scala mdoc:silent
val misspelt = phase("fill")(
  phaseParams(parameter("Target", "%", 0.0, 100.0, 60.0)),
  execute(device(emRef("FEED"), stateRef("filing"), wire("Target" -> "Max levl")))
)
```

```scala mdoc
Validate.processCell(processCell("dosing", "Dosing line")(tank.copy(phases = phases(stateMachine)(misspelt))))
  .left.map(_.map(_.message))
```

Which checks each gate runs is in [The model](model.md#validation-two-gates).

## Classes and instances

A class holds structure; an instance holds identity and wiring. An `emClass` declares its
control modules as shapes with `$`-prefixed slot tags; a `unitClass` declares EM slots,
conditions over slot tags and phases over slot names. A `boundUnit` names its class and binds
each slot: the EM's instance id and role, a physical tag per slot tag, and parameter overrides.

```scala mdoc:silent
val feedClass = emClass("Feed")(
  parameters     = Vector(parameter("Max level", "%", 0.0, 100.0, 80.0)),
  controlModules = Vector(
    cmShape(CmType.AI, "$level", "Tank level"),
    cmShape(CmType.DO, "$valve", "Inlet valve")
  ),
  states = Vector(
    state("idle")(command(cm(Tag("$valve")), "close")),
    state("filling")(command(cm(Tag("$valve")), "open"))
  )
)

val tankClass = unitClass(
  emSlots    = Vector(emSlot("feed", "Feed")),
  conditions = conditions("Full" -> overThreshold(Tag("$level"), value(90.0))),
  phases     = phases(stateMachine)(
    phase("fill")(
      execute(device(emRef("feed"), stateRef("filling"))),
      aborting(device(emRef("feed"), stateRef("idle")))
    )
  ),
  interfaces = Vector(classInterface("Level")(ofSlotTag("feed", "$level")))
)

val classes = classCatalog(
  unitClasses = Map("DosingTank" -> tankClass),
  emClasses   = Map("Feed" -> feedClass)
)

val tankA = boundUnit("TK-21", "Tank A", "DosingTank")(
  emBinding("feed", "FEED-21", "Feed A", tagBindings = Map("$level" -> "LT-21", "$valve" -> "XV-21"))
)

val tankB = boundUnit("TK-22", "Tank B", "DosingTank")(
  emBinding("feed", "FEED-22", "Feed B",
    tagBindings    = Map("$level" -> "LT-22", "$valve" -> "XV-22"),
    paramOverrides = Map("Max level" -> 70.0))
)

val classProject = sigmaProject(
  cells   = Vector(processCell("line", "Two tanks")(tankA, tankB)),
  classes = classes
)
```

`flattenAll` resolves each instance into the standalone unit the generators and the simulation
read — the EM under its instance id, the class's condition on the instance's tag:

```scala mdoc
classProject.validate.isRight
classProject.flattenAll.map(_.cells.flatMap(_.units).map(u => u.id -> u.equipmentModules.map(_.id)))
classProject.flattenAll.map(_.cells.flatMap(_.units).map(u => u.id -> u.conditions.byName("Full")))
```

`equipmentModule`, `processUnit` and `processCell` build the standalone kind; a cell built from a
`cellClass` is written with `boundCell`, whose class reference is provenance only.

## Controllers and interfaces

`.on("…")` puts a cell, or one unit of it, on a controller. A unit reading a signal another
controller owns needs an interface to bring it across; the consumer then reads it as
`<producer ID>_<tag>`.

```scala mdoc:silent
val plcs = Vector(
  Controller("PLC-1", Some(PlcConfig("Siemens S7-1500", "10.0.0.1")), Some("PL1")),
  Controller("PLC-2", Some(PlcConfig("Siemens S7-1500", "10.0.0.2")), Some("PL2"))
)

val twoPlcs = sigmaProject(
  cells       = Vector(processCell("line", "Two tanks")(tankA, tankB.on("PLC-2")).on("PLC-1")),
  classes     = classes,
  controllers = plcs,
  interfaces  = Vector(
    Interface("Levels", "PLC-1", Vector("PLC-2"), selections = Vector(ofSignal(Tag("LT-21"))))
  )
)
```

```scala mdoc
twoPlcs.validate.isRight
```

The interface defaults to PUT/GET, which is generated between Siemens controllers; the
controllers' IDs name its blocks. Members may also be a whole unit (`ofUnit`) or an EM with
everything beneath it (`ofEm`).

The class above also declares an interface, `Level`. An instance that wires it with consumers
offers it under its own name, with the members resolved to its own tags:

```scala mdoc:silent
val wired = twoPlcs.copy(
  cells = Vector(processCell("line", "Two tanks")(
    tankA.wires(InterfaceBinding("Level", Vector("PLC-2"))),
    tankB.on("PLC-2")
  ).on("PLC-1")),
  interfaces = Vector.empty
)
```

```scala mdoc
wired.validate.isRight
wired.allInterfaces.map(i => (i.name, i.producer, i.consumers))
```

`InterfaceBinding` also takes the protocol, timing, initiator and Modbus word order; which
combinations are generated is the model's `Mechanisms` table.

## Advanced controllers

An advanced controller (`CM_AC`) runs its algorithm in an ACA, AIACE's application on an edge
device, and is configured here: the kind, the ACA, what it reads from AIs, the controlled
variables those combine into, and the AOs it drives. The project declares its ACAs.

```scala mdoc:silent
val speed = Tag("SC-10")

val levelControl = advancedController(Tag("AC-10"), "Level control", AcConfig(
  identity = AcId.random(), kind = "my-kind", aca = "edge-1",
  inputs   = Vector(AcInput("L", CmRef(level), "%")),
  cvs      = Vector(AcCv("Lv", "%", Map("L" -> 1.0), AcCvRole.Upper, learnUpper = Some(0.5))),
  outputs  = Vector(AcOutput("S", CmRef(speed), "%")),
  parameters = Map("design" -> AcValue.Text("b"))))

val controlled = sigmaProject(
  cells = Vector(processCell("dosing", "Dosing line")(processUnit("TK-10", "Dosing tank")(
    conditions(),
    equipment(equipmentModule("FEED", "Feed")(
      controls(ai(level, "Tank level"), aOut(speed, "Feed speed"), levelControl))),
    phases(stateMachine)()))),
  acas  = Vector(AcaInstance("edge-1", "Dosing edge PC")))
```

The identity is made once and kept: the ACA keys what the controller learnt by it. Validation
checks the lists against the contract, the kind, its sample time, roles and parameters against
AIACE's published kinds (`AcKinds.all`), the modules against the unit, and the ACA against the
project's:

```scala mdoc
controlled.validate.isRight
controlled.copy(acas = Vector.empty).validate.left.map(_.map(_.message))
```

The controller's PLC side is not generated yet, so code generation and the simulation refuse a
project holding one; [CM_AC](control-modules/CM_AC.md) says what is checked and what is to come.

## Where next

- [Persistence and formats](persistence.md) — saving the project, and the DSL as an export format.
- [Simulation](simulation.md) — running the phase and its scenarios.
- [Code generation](generation.md) — the project as controller code.
- `examples/src/main/scala/it/grypho/scala/sigma/examples/M35Fixture.scala` in the repository
  exercises every builder, including timers, nested conditions and scenarios over several units.
