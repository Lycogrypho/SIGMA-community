---
title: Home
nav_order: 1
---

<p style="text-align:center"><img src="Banner.svg" alt="SIGMA — Scala Industrial Generator for Modeling and Automation" style="width:100%;max-width:880px;height:auto" /></p>

# SIGMA @VERSION@

SIGMA describes a process plant once, as an ISA-88 model — cells, units, equipment modules,
control modules, phases — and derives everything a controls project needs from it: IEC 61131-3
Structured Text for several controllers, the blocks a SCADA reads over OPC UA, a
functional specification, and a simulation of the same model served over OPC UA, so a phase can
be exercised before any of it reaches a PLC. It is a Scala 3 library with a command-line tool and
a browser-based editor.

## Quick start

One unit with a heater, defined in the DSL, validated, and generated as Structured Text:

```scala mdoc:silent
import it.grypho.scala.sigma.dsl.*
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.generators.StGenerator

val tt = Tag("TT-01-01-01")
val ht = Tag("HT-01-01-01")

val heater = equipmentModule("EM-01-01", "Heater")(
  parameters(parameter("Setpoint", "°C", 0.0, 200.0)),
  controls(
    ai(tt, "Fluid temperature"),
    dOut(ht, "Heater element", interlock = condRef("Below setpoint"))
  ),
  states(
    state("off")(command(cm(ht), "stop")),
    state("heating")(command(cm(ht), "start"))
  )
)

val cell = processCell("demo", "Demo cell")(
  processUnit("TK-01", "tank")(
    conditions("Below setpoint" -> belowThreshold(tt, param("EM-01-01.Setpoint"))),
    equipment(heater),
    phases(stateMachine)(
      phase("heat")(
        execute(device(emRef("EM-01-01"), stateRef("heating"))),
        aborting(device(emRef("EM-01-01"), stateRef("off")))
      )
    )
  )
)
```

```scala mdoc:silent
val project = SigmaProject(cells = Vector(cell))
```

```scala mdoc
project.validate.isRight
StGenerator.generate(project).map(_.path)
```

The model is plain immutable data; validation returns every error at once rather than the first;
a generator is a pure function from a project to files, and the caller decides where they go.
[Getting started](getting-started.md) takes the same project further.

## What SIGMA covers

| Domain | Capability |
|---|---|
| [The model](model.md) | ISA-88 cells, units, equipment and control modules; unit classes and instances; PackML states, modes and PackTags; controllers and the interfaces between them; two validation gates |
| [The DSL](dsl.md) | One import to author a whole project in Scala, checked by the compiler |
| [Persistence and formats](persistence.md) | A project is a folder holding one JSON file; format versions migrate forward; XML and Scala DSL are exports |
| [Simulation](simulation.md) | Every unit of a cell on one clock, phases through the PackML state model, signals forced or injected |
| [Code generation](generation.md) | Structured Text per controller; the SCADA blocks; a Markdown specification; a registry the commercial backends plug into |
| [OPC UA and the HMI](opc-hmi.md) | An embedded OPC UA server backed by the simulation, under the controllers' own node ids; a browser editor and operator view |
| [Control modules](control-modules/index.md) | Digital and analog I/O, run-hour meters, totalizers and counters, one specification each |

The long form is [Features](features.md).

## Pages

- [Getting started](getting-started.md) — prerequisites, the artifacts, the first project in code.
- [Features](features.md) — everything SIGMA does, by domain.
- [Tutorial](tutorial.md) — a guided walk from the DSL to a running HMI.
- [The model](model.md) — cells, units, equipment and control modules, classes, controllers.
- [The DSL](dsl.md) — one import to author a project.
- [Persistence and formats](persistence.md) — the project folder, JSON, XML, the Scala export.
- [Simulation](simulation.md) — running a cell, scenarios, PackTags.
- [Code generation](generation.md) — Structured Text, the SCADA blocks, the specification.
- [OPC UA and the HMI](opc-hmi.md) — the address space and the browser editor.
- [Control modules](control-modules/index.md) — the specification of each control-module type.
- [Runbooks](runbooks/index.md) — deploying generated code to OpenPLC and CODESYS.
- [Cheat sheet](cheatsheet.md) — every builder, command, field and PackTags member, in tables.
- [Thesaurus](thesaurus.md) — the ISA-88, ISA-95 and PackML vocabulary.
- [Architecture](architecture.md) — modules, layering, the class diagram, the key decisions.
- [Developer guide](developer.md) — building, testing and contributing.
- [API reference](https://lycogrypho.github.io/SIGMA-community/api/) — the Scaladoc of every library module.

## Licence

SIGMA is free software, licensed in two parts. `sigma-signals` and `sigma-comm`, the libraries that
talk to a controller without the model, are under the GNU General Public License, version 3 only.
Everything else is under the GNU Affero General Public License, version 3 only. The code SIGMA
generates is yours, under terms of your choice: the generators carry an exception for it. The
repository's `LICENSE` says which module is which.
