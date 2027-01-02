<p align="center"><img src="docs/src/Banner.svg" alt="SIGMA — Scala Industrial Generator for Modeling and Automation" width="880" /></p>

[![CI](https://github.com/Lycogrypho/SIGMA-community/actions/workflows/scala.yml/badge.svg)](https://github.com/Lycogrypho/SIGMA-community/actions/workflows/scala.yml)
[![Docs](https://github.com/Lycogrypho/SIGMA-community/actions/workflows/pages.yml/badge.svg)](https://lycogrypho.github.io/SIGMA-community/)
[![Licence: AGPL-3.0 / GPL-3.0](https://img.shields.io/badge/licence-AGPL--3.0%20%2F%20GPL--3.0-blue)](LICENSE)
[![Scala 3.9.0](https://img.shields.io/badge/scala-3.9.0-red)](https://www.scala-lang.org/)
[![API: Scaladoc](https://img.shields.io/badge/api-scaladoc-green)](https://lycogrypho.github.io/SIGMA-community/api/)

**SIGMA** — *Scala Industrial Generator for Modeling and Automation* — describes a process plant
once, as an ISA-88 model, and derives a controls project from it: IEC 61131-3 Structured Text
for each controller, the blocks a SCADA reads over OPC UA, a functional specification, and a
simulation of the same model served over OPC UA, so a phase can be
exercised before any of it reaches a PLC.

**Where it fits.** Controller logic is usually written by hand in each vendor's engineering tool,
or generated from templates by that vendor's own tooling, one vendor at a time; simulation is
usually a further product with a model of its own. SIGMA keeps one vendor-neutral model, built
on ISA-88 and the PackML state model, and generates IEC 61131-3 code, the SCADA's view of each
controller and its own simulation from it, as a Scala library with a command line and a browser
editor. Its vocabulary is that of the ANSI/ISA-88 and ISA-95 standards and of OMAC's PackML.

The libraries are on Maven Central, and the command line comes with each
[release](https://github.com/Lycogrypho/SIGMA-community/releases) (see [Installation](#installation)).

## A first look

A project is a folder; the command line creates, validates and generates it:

```
$ java -jar sigma.jar new ColdStore --at .
[new] created project 'ColdStore'
[new]   ./ColdStore/ColdStore.json
[new]   .sigma/   view state
[new]   assets/   P&ID and other binaries
[new]   exports/  generated code
$ java -jar sigma.jar validate ColdStore
[validate] loaded 1 cell(s) from project 'ColdStore'
[validate] OK — 1 cell(s), no errors found.
$ java -jar sigma.jar generate ColdStore --platform st
[generate] loaded 1 cell(s) from project 'ColdStore'
[generate] no --out given; writing to ColdStore/exports/st
[generate] wrote st/cell_01/globals.st
[generate] done — 1 file(s) written to ColdStore/exports/st
```

`sigma.jar` is the open command line: Structured Text, Markdown and the Scala DSL.

The same in Scala: one unit with a heater, validated, then generated as Structured Text — every
control-module type it uses gets its record and function block once, every equipment module and
phase its own block, and the programs are bound to a task so that they run:

```scala
val project = SigmaProject(cells = Vector(cell))
project.validate.isRight
// res0: Boolean = true
StGenerator.generate(project).map(_.path)
// res1: Vector[String] = Vector(
//   "st/demo/globals.st",
//   "st/demo/em_TK_01_EM_01_01.st",
//   "st/demo/phase_TK_01_heat.st",
//   "st/demo/phase_sequencer_TK_01.st",
//   "st/demo/em_scan_TK_01.st",
//   "st/demo/configuration.st",
//   "st/demo/cm_ai_library.st",
//   "st/demo/cm_ai.st",
//   "st/demo/cm_ai_iolist.md",
//   "st/demo/cm_do_library.st",
//   "st/demo/cm_do.st",
//   "st/demo/cm_do_iolist.md",
//   "st/demo/scada.st"
// )
```

The model refuses what a controller could not do, and says what to do instead. Command flows
down the equipment-module tree one level at a time, so a phase may not reach past a module to
its child:

```scala
Validate.processCell(reactorCell(
  phase("charge")(execute(device(emRef("REACT/AGIT"), stateRef("on"))))
)).left.map(_.map(_.message))
// res1: Either[List[String], ProcessCell] = Left(
//   List(
//     "phase 'charge': a phase commands top-level equipment modules only — command 'REACT/AGIT' from a state of its parent 'REACT'"
//   )
// )
```

Several controllers are a first-class case. A unit reading a signal another controller owns is
an error until an interface carries it, by PUT/GET, Modbus TCP, OPC UA or the vendors' own
mechanisms:

```scala
Validate.controllers(unlinked.cells, unlinked.controllerDecls, unlinked.interfaces).map(_.message)
// res5: List[String] = List(
//   "plant/PU-01: reads 'LT-01', which controller 'PLC-1' owns, not 'PLC-2'; add it to an interface from 'PLC-1' to 'PLC-2'"
// )
```

The outputs are copied from a real run — the transcript with its scratch paths shortened, the
Scala from the executed pages of the documentation site, where the full examples are.

## Main characteristics

- **One model, every artefact derived.** PLC code, SCADA exports, the specification and the
  simulation read the same project; the reverse generator is the only path back, and it
  previews before it applies. [More](https://lycogrypho.github.io/SIGMA-community/features.html#design-principles)
- **Declines rather than guesses.** Validation reports every error at once, decoding never
  throws, regeneration refuses to overwrite a file edited since, and a reference to something
  that does not exist is an error rather than a default.
  [More](https://lycogrypho.github.io/SIGMA-community/features.html#design-principles)
- **Multi-unit and multi-controller by construction.** Every name, tag and OPC UA node is scoped
  to its unit and controller; signals cross controllers only through declared interfaces.
  [More](https://lycogrypho.github.io/SIGMA-community/features.html#design-principles)
- **PackML.** A unit is a PackML machine: seventeen states, unit modes, the PackTags interface.
  [More](https://lycogrypho.github.io/SIGMA-community/features.html#the-model)
- **The simulation is the model.** Every unit of a cell runs on one clock, through the same
  rules the generated code applies, behind the node ids the controllers' own servers use — so
  one SCADA configuration works against the simulation and the plant.
  [More](https://lycogrypho.github.io/SIGMA-community/features.html#simulation)

By domain ([features](https://lycogrypho.github.io/SIGMA-community/features.html) has the long form):

- [the model](https://lycogrypho.github.io/SIGMA-community/model.html) — cells, units, equipment and
  control modules, classes and instances, phases, conditions, controllers and interfaces;
- [the DSL](https://lycogrypho.github.io/SIGMA-community/dsl.html) — one import to author a project;
- [persistence](https://lycogrypho.github.io/SIGMA-community/persistence.html) — the project folder,
  versioned JSON, XML and Scala exports;
- [simulation](https://lycogrypho.github.io/SIGMA-community/simulation.html);
- [code generation](https://lycogrypho.github.io/SIGMA-community/generation.html) — Structured Text; the
  SCADA blocks; Markdown; the Scala DSL; a registry of platform providers, so a backend is added
  without touching the CLI or the HMI;
- [OPC UA and the HMI](https://lycogrypho.github.io/SIGMA-community/opc-hmi.html).

## Installation

SIGMA needs **JDK 17 or later**. The command line, with the browser HMI embedded, is the JAR attached to each
[release](https://github.com/Lycogrypho/SIGMA-community/releases):

```sh
java -jar sigma-<version>.jar help                   # the open platforms
```

From a checkout, `sbt dist` builds the same as `cli/target/sigma.jar`.

As a library, from Maven Central:

```scala
// Authoring, validating and storing projects: the open part, no OPC UA stack.
libraryDependencies += "it.grypho.scala.sigma" %% "sigma-dsl"            % "<version>"
// Generating code; add sigma-runtime to simulate, sigma-hmi to serve, sigma-comm to drive a PLC.
libraryDependencies += "it.grypho.scala.sigma" %% "sigma-generators-iec" % "<version>"
```

`sigma-dsl` brings `sigma-core` and `sigma-persistence` with it. The
[developer guide](https://lycogrypho.github.io/SIGMA-community/developer.html#using-sigma-as-a-library)
lists every artifact with its licence, and says how to use a build of your own.

## First steps in code

```scala
import it.grypho.scala.sigma.dsl.*

val cell = processCell("plant", "Storage")(
  processUnit("TK-01", "tank")(
    conditions(),
    equipment(equipmentModule("EM-01", "Inlet")(
      parameters(), controls(dOut(Tag("XV-01"), "Inlet valve")),
      states(state("closed")(command(cm(Tag("XV-01")), "close")), state("open")(command(cm(Tag("XV-01")), "open")))
    )),
    phases(stateMachine)(phase("fill")(execute(device(emRef("EM-01"), stateRef("open")))))
  )
)
SigmaProject(cells = Vector(cell)).validate   // Right(project), or every error found
```

The central abstraction is the **process cell**: immutable ISA-88 data that a validator checks,
a generator turns into files and a simulation runs.

## Documentation

The site is [lycogrypho.github.io/SIGMA-community](https://lycogrypho.github.io/SIGMA-community/); its examples are
executed when it is built, so they are read there rather than in `docs/src`.

- [Getting started](https://lycogrypho.github.io/SIGMA-community/getting-started.html) — prerequisites, artifacts, the first project.
- [Tutorial](https://lycogrypho.github.io/SIGMA-community/tutorial.html) — from the DSL to a running HMI.
- [Cheat sheet](https://lycogrypho.github.io/SIGMA-community/cheatsheet.html) — every builder, command, JSON field and PackTags member.
- [Control modules](https://lycogrypho.github.io/SIGMA-community/control-modules/) — one specification per type.
- [Runbooks](https://lycogrypho.github.io/SIGMA-community/runbooks/) — deploying to OpenPLC and CODESYS.
- [Architecture](https://lycogrypho.github.io/SIGMA-community/architecture.html) — modules, artifacts, the class diagram, key decisions.
- [Developer guide](https://lycogrypho.github.io/SIGMA-community/developer.html) — building, testing, contributing.
- [API reference](https://lycogrypho.github.io/SIGMA-community/api/).

In the repository, [docs/README.md](docs/README.md) says how the site is built.


## Command line

```
$ java -jar sigma.jar help
Commands:
  new <name> [--at <dir>]                               Create a project folder
  validate [project]                                    Validate a SIGMA project
  generate <project> [--platform <p>] [--out <d>]       Generate code artifacts
             --platform <p>                                (default: st) one of
                         st|markdown|scala
             --out <dir>                                   output root
                                                           (default: <project>/exports/<p>/)
             --cm-layout per-instance|batched              control modules per instance, or one
                                                           array per type on st (SIGMA F_0011)
  simulate <project> [--scenario <name>]                Replay the project's scenarios
                                                          (exits 1 if any fails)
  reverse <project> <phase.st>... [--cell <n>]          Reverse-generate: propagate
             [--out <path>] [--dry-run]                   PLC edits back to the project
  import-pid <file.dxf> [--cell <n>] [--out <f>]        Import P&ID drawing (ASCII DXF)
  smoke-check [--host <addr>] [--port <n>]              Check that a soft PLC answers;
              [--protocol opc-ua|modbus] [--register <n>] leaves it unchanged
  ui [project] [--port <n>]                             Launch the browser-based
                                                          Graphical HMI (edit/monitor/simulate)
  help                                                  Show this help message
```

With no command, `sigma` starts an interactive REPL over the same operations.

What a user must know:

- A project is a folder named after it, holding `<name>.json`, the only save target, beside
  `.sigma/`, `assets/` and `exports/`. A legacy single `.json` or `.xml` file opens as an
  import; a folder without its project file is not guessed at (`--create`, `--from <file>`).
- Generated code goes to the project's `exports/<platform>/` unless `--out` says otherwise, and
  a file edited since SIGMA wrote it is not overwritten without `--force`.
- Every command exits 0 on success and 1 on error, so it can sit in a pipeline.
- `sigma ui` binds to `127.0.0.1`. A wider `--host` needs `--insecure`, since the HMI is plain HTTP,
  and then files are opened and written only under the folder holding the project (`--root`). Its
  simulation's OPC UA server, anonymous, stays on `127.0.0.1` unless `--opc-host` moves it.

## Planned features

Candidates, not commitments, roughly by value for the effort:

1. A PID control module that delegates to each platform's own block.
2. A Proficy HMI/SCADA tag export.
3. The behaviour of the composite control modules (two-state valves and motors, control
   valves, drives): travel-time supervision, discrepancy and drive-fault alarms.
4. Material-flow connectivity between units, and its simulation.
5. Unit-level PackTags alarms rolled up from the modules.
6. Generated communication security (OPC UA certificates, CPU protection).
7. An ABB 800xA export; several cells in one simulation; deeper equipment-module nesting.

## Licence

SIGMA is licensed in two parts; [LICENSE](LICENSE) says which module is which.

- **The open modules** (`sigma-core`, `sigma-dsl`, `sigma-persistence`, `sigma-runtime`,
  `sigma-opc`, `sigma-hmi-core`, `sigma-hmi`, the command line, the open generators
  `sigma-generators-api`, `-iec` and `-docs`, `sigma-testkit` and `sigma-examples`) — GNU Affero General Public
  License, version 3 only:

  ```
  SIGMA is free software: you can redistribute it and/or modify it under the terms of the
  GNU Affero General Public License, version 3, as published by the Free Software Foundation.
  It is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even
  the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
  Affero General Public License (COPYING.AGPL) for more details.
  ```

  The open generators carry an **output exception** ([OUTPUT-EXCEPTION](OUTPUT-EXCEPTION)): the
  code SIGMA generates, including the parts of its templates the code contains, is yours to use
  and distribute under terms of your choice.

- **`sigma-signals` and `sigma-comm`**, the libraries that talk to a controller without the
  model — GNU General Public License, version 3 only ([COPYING](COPYING)).

  Every GPL and AGPL module also carries an **EPL-2.0 linking permission**
  ([EPL-EXCEPTION](EPL-EXCEPTION)): it may be combined and conveyed with libraries under the
  Eclipse Public License 2.0, such as Eclipse Milo, the OPC UA stack SIGMA uses.


Third-party material carried in the repository is listed in [NOTICE](NOTICE).

## Credits

The banner, the monochrome logo and the social-preview image are derived from the SIGMA emblem
([docs/src/Logo_SIGMA.svg](docs/src/Logo_SIGMA.svg)). Its lettering is **Fredoka One** by
Milena Brandão, under the SIL Open Font License 1.1, converted to outlines; the banner's
subtitle is set in the reader's Verdana or DejaVu Sans, and `logo2.png` was rendered with
Verdana. The documentation site uses the Just the Docs theme (MIT) and, on the architecture
page, svg-pan-zoom (BSD 2-Clause).
