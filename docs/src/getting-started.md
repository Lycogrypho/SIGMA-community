---
title: Getting started
nav_order: 2
---

<img src="logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />

# Getting started

## Prerequisites

A JDK, version 17 or later — the OPC UA stack, Eclipse Milo, requires it since 1.0. sbt 1.12 or later
to build from source. Nothing else: the browser HMI is embedded in the command-line JAR.

## The artifacts

| Artifact | Contains | Choose it to |
|---|---|---|
| `sigma-dsl` | the DSL, and through it `sigma-core` and `sigma-persistence` | author and validate projects in Scala, read and write project files |
| `sigma-generators-iec` | IEC 61131-3 Structured Text and its OPC tag list | generate code from a project |
| `sigma-generators-docs` | the Markdown specification and the Scala export | document a project |
| `sigma-runtime` | the simulation | run phases and scenarios in-process |
| `sigma-opc`, `sigma-hmi` | the OPC UA server, the HMI server | serve a simulation or the browser HMI |
| `sigma-comm` | the OPC UA and Modbus TCP clients | talk to a controller |
| the `sigma` JAR | all of the above, with the command line and the browser HMI | use SIGMA without writing Scala |

All are AGPL-3.0 except `sigma-comm`, which is GPL-3.0; see [Architecture](architecture.md) for
every artifact and its licence. The libraries are on Maven Central. The `sigma` JAR is attached to
each [release](https://github.com/Lycogrypho/SIGMA-community/releases), as `sigma-@RELEASE@.jar`. To use
a build of your own, see the [developer guide](developer.md).

```scala
libraryDependencies += "it.grypho.scala.sigma" %% "sigma-dsl"            % "@RELEASE@"
libraryDependencies += "it.grypho.scala.sigma" %% "sigma-generators-iec" % "@RELEASE@"
```

## Imports

```scala mdoc:compile-only
import it.grypho.scala.sigma.dsl.*              // the model, the builders, SigmaProject: one import authors a project
import it.grypho.scala.sigma.core.behavior.*    // the model alone, without the builders
import it.grypho.scala.sigma.persistence.*      // JSON and XML codecs, Migration, DecodeError
import it.grypho.scala.sigma.generators.*       // StGenerator, MarkdownGenerator, the platform registry
import it.grypho.scala.sigma.runtime.*          // CellRun, PhaseRunner: the simulation
```

## A project

A project is a cell of units; a unit owns its conditions, its equipment modules and its phases.
Each builder takes its children in a second parameter list:

```scala mdoc:silent
import it.grypho.scala.sigma.dsl.*

val lt = Tag("LT-01-01-01")
val xv = Tag("XV-01-01-01")

val inlet = equipmentModule("EM-01-01", "Inlet")(
  parameters(parameter("High level", "%", 0.0, 100.0)),
  controls(
    ai(lt, "Tank level"),
    dOut(xv, "Inlet valve", interlock = condRef("Not full"))
  ),
  states(
    state("closed")(command(cm(xv), "close")),
    state("filling")(command(cm(xv), "open"))
  )
)

val cell = processCell("plant", "Storage")(
  processUnit("TK-01", "tank")(
    conditions("Not full" -> belowThreshold(lt, param("EM-01-01.High level"))),
    equipment(inlet),
    phases(stateMachine)(
      phase("fill")(
        execute(device(emRef("EM-01-01"), stateRef("filling"))),
        aborting(device(emRef("EM-01-01"), stateRef("closed")))
      )
    )
  )
)
val project = SigmaProject(cells = Vector(cell))
```

The inlet declares `closed` before `filling` because the first state declared is the one the
generated module is in after a download, before any phase runs. Declare the safe state first.

## Validating it

Validation returns the project, or every error found — never only the first:

```scala mdoc
project.validate.isRight
```

A reference to something that does not exist is an error, not a default. Without its
condition catalog, the valve's interlock names nothing:

```scala mdoc:silent
val broken = SigmaProject(cells = Vector(cell.copy(units = cell.units.map(_.copy(conditions = conditions())))))
```

```scala mdoc
broken.validate.left.map(_.map(_.message))
```

## Saving and loading it

JSON is the project format. Decoding never throws: a file from a newer SIGMA, or text that is
not a project, comes back as a typed error.

```scala mdoc:silent
val json = SigmaProject.encode(project, indent = 2)
```

```scala mdoc
SigmaProject.decode(json).map(_.cells.head.name)
SigmaProject.decode("""{"sigmaFormatVersion": 999, "cells": []}""")
SigmaProject.decode("not json").isLeft
```

## Generating code

A generator is a pure function from a project to files; where they are written is the caller's
choice. Structured Text, laid out as one array per control-module type:

```scala mdoc
import it.grypho.scala.sigma.generators.{StGenerator, GenerateOptions, CmLayout}

StGenerator.generate(project, GenerateOptions(cmLayout = CmLayout.Batched)).map(_.path)
```

The other backends and what each emits are in [Code generation](generation.md).

## Configuration

A generation run takes the project and a `GenerateOptions`; nothing else is configured.

| Setting | In code | On the command line | Default |
|---|---|---|---|
| Control-module layout | `GenerateOptions(cmLayout = CmLayout.Batched)` | `--cm-layout batched` | `per-instance`: one record and one block instance a module. `batched` (Structured Text, and the platforms that offer it) is one array a type, scanned in a loop |
| Output folder | the caller writes the returned files where it likes | `--out <dir>` | `<project>/exports/<platform>` |
| Backend | the generator object called (`StGenerator`, `MarkdownGenerator`, …) | `--platform st`, `markdown`, … | `st` |

A batched layout keeps every module at its index across regenerations: it reads the index file
the previous run left in the output folder (`cm_layout.txt`), which the command line passes
through `GenerateOptions.previous`. Every flag is in the [cheat sheet](cheatsheet.md).

## The command line

The `sigma` JAR does the same without code. A project on disk is a folder named after it:

```sh
java -jar sigma.jar new Storage --at ~/projects       # Storage/Storage.json
java -jar sigma.jar validate ~/projects/Storage
java -jar sigma.jar generate ~/projects/Storage --platform st    # into Storage/exports/st/
java -jar sigma.jar ui ~/projects/Storage             # the browser HMI on 127.0.0.1:8080
```

`sigma.jar` offers the platforms `st`, `markdown` and `scala`.


Every command exits 0 on success and 1 on error. Every command and flag is in the
[cheat sheet](cheatsheet.md); the [tutorial](tutorial.md) walks the whole loop, HMI included.
