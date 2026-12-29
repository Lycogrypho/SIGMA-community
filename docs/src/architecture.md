---
title: Architecture
nav_order: 15
---

<img src="logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />

# Architecture

## Layering

The model is in `core`; everything else is an adapter around it. An arrow reads "depends on".

```
  front ends      cli ──────────────────────┐        hmi-frontend (Scala.js)
                   │                        │              │
  servers         hmi ──────────┬───────────┼──────────┐   │
                   │ ╲          │           │          ▼   ▼
                   │  opc       │           │        hmi-core (JVM + Scala.js)
                   │    │       ▼           │
  engines       runtime │   generators      │
                   │    │       │           ▼
  envelope         └────▶ persistence ◀──── dsl
                                │           │
  model                        core ◀───────┘
                                │
  wire                       signals ◀──── comm ◀──── hmi, opc, generators
```

`cli` depends on every JVM module below it; the diagram draws only its edge to `hmi` and `dsl`.
`comm` holds the OPC UA and Modbus TCP clients and depends on `signals` only, so a program that
reaches a controller without SIGMA's model — AIACE's controller application — takes `comm` alone.
`opc` depends on `comm` for `OpcPki`, the one layout of a PKI directory, which its server's
optional security shares with the client (SIGMA F_0094). `generators` depends on `comm` for
`OpcAddress`, the one spelling of an OPC UA address, which the ACA's configuration file uses
(SIGMA F_0098).

**Caveats, the arrows that are not purely downward.**

- `dsl` depends on `persistence`, because the project envelope, `SigmaProject`, lives there and
  the DSL re-exports it to stay a single import.
- `hmi-frontend` cannot reach `core`: the browser receives the model's decisions as data in
  `hmi-core`'s wire types, never the code that makes them.

**Invariants.** `core` depends on no library, and on no module but `signals`, whose types it
re-exports from `core.behavior`. `signals` depends on nothing; `comm` on `signals` only.
`hmi-core` depends on no other SIGMA module. `runtime` and `generators` do not depend on each other: the simulation and
the generated code agree because both read the same rules from `core`, not because one calls the
other. Nothing depends on `cli` or `hmi-frontend`.

## Artifacts

| Artifact | Contains | Extra dependencies | Licence |
|---|---|---|---|
| `sigma-signals` | the value-source port (`ValueSource`, `Tag`, the signal values) and the Modbus wire types | none | GPL-3.0 |
| `sigma-comm` | the OPC UA and Modbus TCP clients, single and grouped reads and writes, OPC UA security and its PKI directory | Eclipse Milo (client), j2mod | GPL-3.0 |
| `sigma-core` | the ISA-88 model, PackML, controllers and interfaces, validation | none | AGPL-3.0 |
| `sigma-dsl` | the authoring DSL | none | AGPL-3.0 |
| `sigma-persistence` | `SigmaProject`, JSON and XML codecs, migration | uPickle, scala-xml | AGPL-3.0 |
| `sigma-hmi-core` | the HMI's wire types, for the JVM and Scala.js | uPickle | AGPL-3.0 |
| `sigma-runtime` | the simulation | none | AGPL-3.0 |
| `sigma-generators-api` | what every backend shares: the `Generator` API, the platform registry, the CM templates' reader | `sigma-comm`'s, for its address spelling | AGPL-3.0 with the output exception |
| `sigma-generators-iec` | IEC 61131-3 Structured Text, its CM templates and its OPC tag list | none | AGPL-3.0 with the output exception |
| `sigma-generators-docs` | the Markdown specification and the Scala DSL export | none | AGPL-3.0 with the output exception |
| `sigma-opc` | the OPC UA server | Eclipse Milo (server), Netty | AGPL-3.0 |
| `sigma-hmi` | the HMI server and the embedded browser bundle | none | AGPL-3.0 |
| `sigma-cli` | the command line's classes, for one that adds platforms to it | `slf4j-nop` | AGPL-3.0 |
| `sigma-testkit`, `sigma-examples` | the shared test fixtures; the reference projects | ScalaTest, in `sigma-testkit` | AGPL-3.0 |
| `sigma.jar` | the command line, the REPL and every open module above, as one fat JAR | — | AGPL-3.0 |

The split follows what a consumer must not resolve: a project that only authors and stores
models takes the open, dependency-light set and never pulls in an OPC UA stack. The command line
is run from the JAR attached to a release. Each JAR carries
its part's licence files; the repository's `LICENSE` says which module is which. Every GPL and
AGPL module carries a permission to be conveyed with EPL-2.0 libraries such as Eclipse Milo
(`EPL-EXCEPTION`).

## The Scala.js platform

Only `hmi-core` is cross-built, with its sources shared unchanged between the JVM and Scala.js
halves. It holds the wire types the HMI server and the browser exchange, and nothing else: the
model stays JVM-only, so the server maps a project to these types and the browser never sees a
`core` class. When the browser needs a rule the model applies — an address grammar, a list of
legal commands — the rule travels as data (a regular expression, a table) in the DTO, not as a
second implementation. `hmi-frontend` is a Laminar application linked into one JavaScript file
and embedded in the `hmi` JAR as a resource; it is never published on its own.

## Class and package diagram

Generated from `docs/structure.puml` by `sbt puml`. Drag to pan, scroll to zoom; each class
links to the page that documents it.

<div style="border:1px solid #ddd;height:640px">
  <object id="structure" type="image/svg+xml" data="structure.svg" style="width:100%;height:100%">
    <img src="structure.svg" alt="SIGMA's packages and their main classes" style="width:100%" />
  </object>
</div>
<p><a href="structure.svg" target="_blank" rel="noopener">Open the diagram in its own tab</a></p>
<script src="vendor/svg-pan-zoom/svg-pan-zoom.min.js"></script>
<script>
  document.getElementById('structure').addEventListener('load', function () {
    svgPanZoom('#structure', { zoomEnabled: true, controlIconsEnabled: true, fit: true, center: true });
  });
</script>

## Package guide

| Package | Role | Documentation |
|---|---|---|
| `it.grypho.scala.sigma.core.behavior` | the model: hierarchy, classes, phases, PackML, conditions, controllers, interfaces, validation | [The model](model.md) |
| `it.grypho.scala.sigma.dsl` | the single-import authoring surface | [The DSL](dsl.md) |
| `it.grypho.scala.sigma.persistence` | the project envelope, codecs, migration, the project folder | [Persistence and formats](persistence.md) |
| `it.grypho.scala.sigma.runtime` | the simulation: cell runs, phase runners, control-module execution | [Simulation](simulation.md) |
| `it.grypho.scala.sigma.generators` | PLC, SCADA and document backends, reverse generation | [Code generation](generation.md) |
| `it.grypho.scala.sigma.opc` | the OPC UA server and its namespaces | [OPC UA and the HMI](opc-hmi.md) |
| `it.grypho.scala.sigma.hmi`, `.hmi.project` | the HMI server, its value sources, the project REST API and its mutations | [OPC UA and the HMI](opc-hmi.md) |
| `it.grypho.scala.sigma.hmicore` | the HMI's wire types | [OPC UA and the HMI](opc-hmi.md) |
| `it.grypho.scala.sigma.hmifrontend`, `.views` | the browser application, one file per view | [Tutorial](tutorial.md) §9 |
| `it.grypho.scala.sigma.cli` | the command line and the REPL | [Cheat sheet](cheatsheet.md) |

Each row is the summary of its package's Scaladoc overview, which is the long form (SIGMA D_0090); the
Scaladoc of every library package is the [API reference](https://lycogrypho.github.io/SIGMA-community/api/).

## Key design decisions

**One model; every artefact is derived.** PLC code, SCADA exports, the specification and the
simulation are read from the same project. The reverse generator is the only path back, and it
previews before it applies.

**Multi-unit and multi-controller are requirements, not extensions.** A name, tag or node not
scoped to its unit and controller is treated as a defect. One component decides what runs on
which controller and one where every OPC UA node is; every backend and the simulation read them.

**One definition of each fact.** The tables the backends share — which mechanism carries an
interface, which members a SCADA block has, how a control-module record is spelled, whether a
control-module type has a channel — each exist once, and a new case is added there, never as a
check inside one emitter. Two copies of a rule are how a generated program and its simulation
come to disagree.

**Structure belongs to the class, identity and wiring to the instance.** A unit or equipment
module bound to a class carries only its tags, bindings and overrides; an edit to its structure
is routed to the class.

**Command flows down one level at a time.** A phase commands its unit's top-level equipment
modules; a module's state commands its own control modules and its children. One expansion of
that rule serves the simulation, and each backend generates the same chain.

**A unit is a PackML machine.** Phases run inside the seventeen-state PackML model; a unit mode
restricts which states and commands are allowed and never forks the logic.

**Refuse rather than guess.** Validation returns every error; decoding never throws; an
unsupported file version is refused with its number; a folder without its project file is not
guessed at; regeneration refuses to overwrite a file edited since the last run.

**A format change that an older reader would silently drop bumps the version**, even when it is
additive, so an older SIGMA says the file is too new instead of losing data.

**Generators are pure.** A backend is a function from a project to files; the caller reads the
previous output when a backend needs it, and writes the result. That is what lets one call
serve the command line, the HMI and the tests.
