---
title: Persistence and formats
nav_order: 7
---

<img src="logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# Persistence and formats

The `persistence` module turns a model into files and back: the project envelope
`SigmaProject`, its JSON and XML codecs, the project-folder conventions, format-version
migration, and the small sidecar files a project folder carries. API:
[`it.grypho.scala.sigma.persistence`](https://lycogrypho.github.io/SIGMA-community/api/it/grypho/scala/sigma/persistence.html).

## Decisions to know first

- **JSON is the only save target.** XML and generated code, the Scala DSL source included,
  are *exports*: written under `exports/`, never saved to. An XML file still opens, as an
  import, and the first save writes JSON.
- **A project is a folder, and the folder name is the project name.** `SigmaProject` has no
  name field, so there is nothing to keep in sync: the model file is `<folder>/<folder>.json`.
  A new project's name is therefore one folder name inside the chosen destination: the HMI
  refuses `.`, `..`, a name ending in a dot (Windows would drop it) and the characters Windows
  forbids.
- **Decoding never throws.** Every reader returns `Either`, with a typed error on the left:
  `DecodeError` for a document, `MigrateError` for a migration, `OpenError` for a folder.
- **A newer file is refused, not half-read.** Every format change bumps the format version,
  additive ones included, so an older SIGMA says "upgrade" instead of silently dropping a
  field it does not know.
- **An older file is migrated in memory.** Opening a folder never rewrites it; the next save
  writes the current format.
- **View state is not model.** P&ID overlay positions and fold state live in a sidecar,
  `.sigma/layout.json`, because anything inside `SigmaProject` is generation input and can
  reach a PLC.

## The envelope

`SigmaProject` is everything that is saved: the cells, the class catalog, the platform
configuration, the I/O map, the scenarios, the unit modes, the controllers, the interfaces
between them and the interfaces to devices outside the project. Two version fields head
every file: `sigmaFormatVersion`, which gates reading, and `sigmaVersion`, the SIGMA build
that wrote it, which is informational only. The model's own types are described in
[The model](model.md); authoring them in Scala in [The DSL](dsl.md).

A small project to work with:

```scala mdoc:silent
import it.grypho.scala.sigma.dsl.*
import it.grypho.scala.sigma.persistence.Migration
import it.grypho.scala.sigma.generators.ScalaDslGenerator

val lt = Tag("LT-01")

val project = sigmaProject(cells = Vector(
  processCell("Line", "Bottling line")(
    processUnit("TK-01", "Buffer tank")(
      conditions("High level" -> overThreshold(lt, value(90.0))),
      equipment(
        equipmentModule("EM-LVL", "Level")(
          controls(ai(lt, "Tank level")),
          states(state("watch")())
        )
      ),
      phases(stateMachine)(
        phase("watch")(execute(device(emRef("EM-LVL"), stateRef("watch"))))
      )
    )
  )
))
```

## JSON, the project format

`SigmaProject.encode` writes JSON (`indent = 0`, the default, is compact) and
`SigmaProject.decode` reads it back:

```scala mdoc
val json = SigmaProject.encode(project, indent = 2)
json.linesIterator.take(3).foreach(println)
SigmaProject.decode(json) == Right(project)
```

The envelope's codec is hand-written so every field is always present, an absent option as
`null`; an ADT variant carries a `"$type"` discriminator; `Tag` and `IOAddress` are plain
strings; the I/O map is an object of controller name to an object of tag to address, since a
tag names one point per controller. The decoder is deliberately lenient about superseded
shapes — it still accepts the pre-version-3 `binding` key for the I/O map, and places a
pre-version-25 project-wide map on its tags' controllers as the migration does — so that a
document that never passed through `Migration` still opens.

The version this build writes, and what decoding answers for each kind of failure:

```scala mdoc
SigmaProject.CurrentFormatVersion
SigmaProject.decode("""{"sigmaFormatVersion": 99}""").left.map(_.message)
SigmaProject.decode("not json").isLeft
SigmaProject.decode("""{"sigmaFormatVersion": 1}""").left.map(_.getClass.getSimpleName)
```

`UnsupportedVersion` is checked before anything else is parsed, so a file from a newer
release produces that message rather than a schema error about a field it does not
recognise. Everything else — malformed JSON, a missing or mistyped field — is a
`ParseError` carrying the parser's message.

So is a document too deep to read. A condition may nest at most 256 levels, the expression
parser's `ConditionExpr.MaxDepth`, in JSON and XML alike. A document may nest at most 320, which
is checked on its text before it is parsed or migrated, since every later step recurses once a
level (SIGMA F_0147).

## XML and the Scala DSL, the exports

`SigmaProject.encodeXml` writes the same model as XML (`<SigmaProject
sigmaFormatVersion="…">` at the root), and `SigmaProject.decodeXml` reads it, with the same
version check and the same `Either[DecodeError, SigmaProject]`. The XML parser rejects every
`DOCTYPE` and external entity, since a project file may come from anywhere.

```scala mdoc
val xml = SigmaProject.encodeXml(project)
SigmaProject.decodeXml(xml).map(_.cells.map(_.name))
```

The Scala DSL export is a generator like the PLC backends: `--platform scala` on the command
line, `ScalaDslGenerator` in code. It emits one compilable source that rebuilds the project
through the DSL, deterministically, from the project *as authored* — class-bound units stay
bound. It is a scaffold: SIGMA never reads it back, and regenerating overwrites it.

```scala mdoc
ScalaDslGenerator.generate(project).map(_.path)
```

How generated files are written, and the other generators, are on
[Code generation](generation.md).

## The project folder

```
ColdStore/                 the folder name is the project name
  ColdStore.json           the model, and the only save target
  .sigma/
    layout.json            P&ID overlays, fold state
    generated.json         hash of every file SIGMA generated
  assets/
    pid.png                P&ID background (png, jpg, jpeg, svg or gif)
  exports/
    st/ markdown/ …        generated code, one directory per platform
    ColdStore.xml          XML is exported here, never saved to
```

`ProjectFolder` holds the conventions. `open` reads the model and its layout sidecar — a
missing sidecar is not an error, the empty layout stands in — and `save` writes both, then
adds any of `.sigma/`, `assets/` and `exports/` that is missing, so a folder written by an
older SIGMA grows them on its first save. A folder written before the folder convention,
with the model at `project.json` and `layout.json` at the root, still opens; the old files
are removed only after a successful save, never on open.

Each file is replaced whole or not at all. `AtomicFile` writes the new content to a temporary
file beside the target, forces it to the disk and moves it over the target, so a save cut short
by a full disk, a crash or a power loss leaves the previous file. The model, both sidecars, a
library entry and the CLI's `reverse`, `import-pid` and REPL `save` all write this way.
Exports do not: they are made again from the model. Generated code is written as one set, every
file of a run or none of them, and is not forced to the disk.

```scala mdoc:compile-only
import java.nio.file.Path
import it.grypho.scala.sigma.persistence.{OpenError, ProjectFolder}

val dir = Path.of("projects", "ColdStore")

ProjectFolder.createNew(dir)   // ColdStore/ColdStore.json, .sigma/, assets/, exports/

ProjectFolder.open(dir) match
  case Right((project, layout)) =>
    println(ProjectFolder.save(dir, project, layout))
  case Left(OpenError.NoProjectFile(_, expected, candidates)) =>
    println(s"no $expected; files that could be adopted: $candidates")
  case Left(other) =>
    println(other.message)
```

A folder with no `<folder>.json` is a question, not a guess. `open` answers
`OpenError.NoProjectFile` carrying the `.json` and `.xml` files the folder does hold, and the
front end offers three answers: create an empty project (`createEmptyIn`; the CLI's
`--create`), adopt one of the files (`adoptInto`; `--from <file>`), or cancel. Adopting
parses before it writes, so a bad file cannot leave a broken model behind; a `.json` is
copied under the folder's name, an `.xml` decoded and written as JSON, and the original is
left untouched either way.

`generated.json` is what lets regeneration protect commissioning edits: it records a
SHA-256 per generated file, and a generate run that finds one of its targets changed since
SIGMA wrote it writes nothing unless forced. A manifest that cannot be read counts as empty
rather than failing the build.

One store lives outside every project: the class library, reusable class entries kept as
JSON under `~/.sigma/library/<kind>/<name>.json`, or under `SIGMA_LIBRARY_PATH` when set.
The kinds are `unit`, `em`, `cm` and `cell`. The file name keeps letters, digits, `_` and `-`,
so `Tank A` and `Tank.A` would share a file: the second one saved is refused, naming the first,
rather than replacing it. A unit entry carries every EM class its slots
reach, inner EM slots included; a cell entry carries its unit classes and theirs. Taking an
entry into a project renames any class whose name is already taken (`Tank` becomes `Tank_1`)
and points every reference inside the entry at the new name.

## Format versions and migration

The format version moves whenever the JSON structure changes in a way an older reader would
mishandle, and `Migration` carries one step per adjacent pair. Opening a folder runs
`Migration.migrateJson` (or `migrateXml`) up to the current version *before* decoding, in
memory; non-adjacent upgrades compose step by step, so a version-1 file passes through every
step in order. Most steps only rewrite the version stamp, because the change they mark was
additive with a default meaning what older files meant. Seven rewrite content:

| Step | What it rewrites |
|---|---|
| 2 → 3 | the project's `binding` key becomes `ioMap` |
| 6 → 7 | a phase's seven named state slots move inside `slotsByState`, so all seventeen PackML states can carry logic |
| 9 → 10 | a unit class's conditions that name the promoting instance's physical tags are rewritten to the class's slot tags |
| 10 → 11 | a bare EM parameter in a condition is qualified with the one top-level EM that declares it |
| 11 → 12 | a scenario's unit and phase become its one start, since a scenario now runs a whole cell |
| 22 → 23 | a CV's one `learnLimit` becomes `learnLower` or `learnUpper` |
| 24 → 25 | the one project-wide I/O map becomes one per controller: each address, and each exemption, goes to every controller with a signal of its tag; one no signal names goes to the first controller, where validation reports it an orphan |

A stamp is textual and rewrites only the number; a structural step re-serialises the
document only when it actually changed something. A downgrade is refused: an older version
may have no representation for what a newer file holds. Below, a document stamped as version 2, with the `binding` key that version used,
brought forward:

```scala mdoc
val current = SigmaProject.encode(project)
val asV2 = current
  .replace(s"\"sigmaFormatVersion\":${SigmaProject.CurrentFormatVersion}", "\"sigmaFormatVersion\":2")
  .replace("\"ioMap\":", "\"binding\":")
val migrated = Migration.migrateJson(asV2).getOrElse("")
migrated.contains("\"binding\"")
SigmaProject.decode(migrated).map(_.sigmaFormatVersion)
Migration.migrateJson(current, toVersion = 1)
Migration.migrateJson("{}")
```

A legacy single file opened directly — `sigma ui legacy.xml`, a file dropped on the HMI —
is an *import*: fully editable, but with no folder to write to, so the first save asks for
one. It is migrated exactly as a folder's file is: `SigmaProject.readAnyVersion` is the one
read path, migration first and decoding second, and a version newer than the build is refused
with a message saying to upgrade. So is a document that names a thing twice where it can be there
once, leaves out a name or an id, or gives a condition the wrong number of operands: the message
says which.

```scala mdoc
SigmaProject.readAnyVersion(asV2, xml = false).map(_.sigmaFormatVersion)
```

## Further reading

- [Tutorial](tutorial.md) — saving, loading and the folder, step by step.
- [Cheat sheet](cheatsheet.md) — the CLI commands and their flags.
- [Code generation](generation.md) — what lands in `exports/`, and the overwrite guard.
- [Architecture](architecture.md) — where `persistence` sits among the modules.
- [`SigmaProject` in the API reference](https://lycogrypho.github.io/SIGMA-community/api/it/grypho/scala/sigma/persistence/SigmaProject.html).
