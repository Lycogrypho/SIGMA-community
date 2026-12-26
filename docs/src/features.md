---
title: Features
nav_order: 3
---

<img src="logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />

# Features

Everything SIGMA does, by domain. The README's list is a summary of this page; each domain
page has the detail and worked examples.

## Design principles

- **One model, every artefact derived from it.** The PLC code, the SCADA exports, the
  specification and the simulation are all read from the same project; none is edited by hand
  and fed back, except through the reverse generator, which shows what it would change first.
- **Declines rather than guesses.** Validation reports every error at once; decoding a file never
  throws; a folder without its project file is not guessed at; generation refuses to overwrite
  files edited since the last run; a reference to a parameter, state or condition that does not
  exist is an error, never a default.
- **Multi-unit and multi-controller by construction.** Every runtime name, tag and OPC UA node is
  scoped to its unit and its controller, so a cell of several units on several PLCs generates and
  simulates like a cell of one.
- **Pure core.** The model is immutable data and a generator is a function from a project to
  files; I/O happens at the edges, in the CLI and the HMI.

## The model

[The model](model.md)

- The ISA-88 physical hierarchy: process cell → unit → equipment module (nested two levels) →
  control module.
- **Classes and instances.** A unit, equipment-module or cell class holds the structure; an
  instance holds its identity and wiring. An inline module can be promoted to a class, and an
  edit to a class-bound element is routed to its class.
- **PackML.** A unit is a PackML machine: all seventeen states with PackML numbering, unit modes
  that restrict which states and commands are allowed, and the PackTags interface.
- **Phases** as a state machine or a Petri net, with optional inner sub-status machines, timers,
  a unit-level sequencer, and phase parameters wired into equipment-module parameters.
- **Command flows down one level at a time**: a phase commands its unit's top-level equipment
  modules; a module's state commands its control modules and its children's states.
- **Parameters** of three kinds — real, boolean, text — each validated against what it is used for.
- **Conditions** from a unit-scoped catalog: thresholds against literals or parameters, digital
  status, clocks, square waves and pulses, timers, a control module's fault and an interface's
  lost link, and their negation, conjunction, disjunction and exclusive or.
- **Controllers and interfaces.** Units are assigned to controllers; a signal that crosses
  controllers is an interface carried by PUT/GET, Modbus TCP or OPC UA; devices outside the
  project are described by their points.
- **Scenarios**: repeatable simulation runs with expected results, stored with the design.

## Control modules

[Control modules](control-modules/index.md)

- Digital and analog inputs and outputs with scaling, alarm limits, delays, simulation and
  manual override; run-hour meters, totalizers and event counters wired to the module they read.
- One record type and one function block per type and backend, generated once per controller
  from the published specification; the records are retentive.
- Configuration fields, numeric and text, validated per type.

## Authoring

- **[The DSL](dsl.md)**: one import authors a whole project in Scala, checked by the compiler.
- **The browser HMI** edits every part of the model, with a navigator, an inspector, a P&ID
  background with animated overlays, and an I/O addressing screen with CSV import and export.
- **An interactive REPL** (`sigma` with no command) to inspect, edit, validate and generate.
- **A Scala DSL export** turns any project, including one built in the HMI, back into editable
  DSL source.
- **P&ID import** from an ASCII DXF drawing bootstraps a unit's structure.
- **A library** of reusable elements across projects.

## Persistence

[Persistence and formats](persistence.md)

- A project is a folder: one JSON file, the only save target, beside its layout, assets and
  exports.
- A versioned format (version 21 today): every earlier version still opens, a file from a newer
  SIGMA is refused with a clear error rather than read wrongly.
- XML as an export and a legacy import.

## Validation

- Two gates: the one every edit passes through (cells, classes) and the whole-project one
  (scenarios, the I/O map, unit modes, controllers and interfaces).
- I/O addresses checked against the grammar of the controller's brand.

## Simulation

[Simulation](simulation.md)

- Every unit of a cell on one clock, phases through the PackML state model, equipment-module
  hierarchies expanded exactly as the generated code does.
- Control-module behaviour executed as the function blocks do: alarms, delays, accumulators.
- Runs that can be observed, stepped, reloaded without losing state, and scripted as scenarios
  (`sigma simulate` exits 1 when a scenario fails).
- Interfaces between controllers of one cell exchanged inside the run.

## Code generation

[Code generation](generation.md)

- **PLC**: IEC 61131-3 Structured Text, one program per controller, each bound to its task so
  that it actually runs.
- **Control-module layout**: per instance, or one array per type scanned in a loop, with indices
  kept stable across regenerations.
- **Interfaces**: the blocks and copy programs each mechanism needs, on both ends.
- **SCADA**: each controller's SCADA blocks, readable by any OPC UA client; an OPC tag list.
- **Documents**: a Markdown functional specification.
- **Reverse generation**: edits made in the PLC to phase logic are parsed back, previewed and
  applied to the project.
- **Commercial backends** (SIGMA Pro): vendor PLC dialects, SCADA tag exports and the
  advanced-control configuration, on the same platform registry.
- A generation manifest, so regeneration refuses to overwrite a file edited since.

## OPC UA and the HMI

[OPC UA and the HMI](opc-hmi.md)

- An embedded OPC UA server backed by the simulation, exposing PackTags and the SCADA blocks under
  the node ids the controllers' own servers use: one SCADA configuration works against both.
- A soft PLC wired in through OPC UA or Modbus TCP in place of the simulation
  ([runbooks](runbooks/index.md)); `sigma smoke-check` checks that it answers, and with
  `--register` does a Modbus round trip, putting the register back.
- The HMI drives a unit through its PackML states, forces and injects signals, and shows live
  values over server-sent events.
- Loopback by default; a wider bind needs a token, and cross-site writes are refused.

## Command line

`new`, `validate`, `generate`, `simulate`, `reverse`, `import-pid`, `smoke-check`, `ui`, and the
REPL. Every command exits 0 on success and 1 on error. The [cheat sheet](cheatsheet.md) lists
every flag.

## Not yet

Planned work is a list of candidates, not commitments: a PID control module, the behaviour of
the composite control modules, material-flow connectivity between units, several cells in one
simulation, deeper equipment-module nesting, PackTags alarm roll-up, generated communication
security, Proficy and ABB 800xA exports.
