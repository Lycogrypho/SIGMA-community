---
title: Tutorial
nav_order: 4
---

<img src="logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# SIGMA Tutorial

A step-by-step guide from project definition to live commissioning.

---

## 1. Prerequisites

| Requirement | Version |
|-------------|---------|
| JDK | 17 or later (fat-JAR uses class format 61.0) |
| sbt | 1.12+ (build only) |

Build the self-contained fat-JAR once before starting (or after any source change):

```sh
sbt cli/assembly
```

The JAR is written to `cli/target/sigma.jar`. All commands below assume that path.

```sh
# Quick sanity check
java -jar cli/target/sigma.jar help
```

---

## 2. Defining a project with the Scala DSL

A SIGMA project follows the ISA-88 physical-model hierarchy:

```
ProcessCell
  └── ProcessUnit
        ├── ConditionCatalog   — named, reusable trigger conditions
        ├── EquipmentModule+
        │     ├── Parameter*   — engineering set-points
        │     ├── ControlModule* — I/O channels
        │     └── State*       — named device states, each with commands
        └── Phases             — process recipe (state machine or Petri net)
```

Bring the DSL into scope with a single import:

```scala mdoc
import it.grypho.scala.sigma.dsl.*
```

```scala mdoc:invisible
// SIGMA D_0017 — what the snippets below lean on but do not show: the level and
// outlet-valve tags, and the mixer and tank modules (in full in
// ReferenceProjectExtended). Compiled with the rest by `sbt mdoc`; not rendered.
val lt = Tag("LT-01-01-01")
val xo = Tag("XO-01-01-01")
val mixer = equipmentModule("EM-01-02", "Mixer")(
  parameters(), controls(), states(state("mixing low speed")()))
val tank = equipmentModule("EM-01-03", "Tank")(
  parameters(), controls(), states(state("holding")(), state("filling")(), state("draining")()))
```

### 2.1 Condition catalog

Conditions are named triggers reused across interlocks, command guards, and phase transitions:

```scala mdoc
val catalog = conditions(
  "Timer 1s"           -> clock(Duration(1000L)),
  "Outlet valve open"  -> status(xo),           // xo is a Tag
  "Level over minimum" -> overThreshold(lt, param("EM-01-03.Min level")),
  "Level below max"    -> belowThreshold(lt, param("EM-01-03.Max level")),
  "Level not null"     -> overThreshold(lt, value(0.0))
)
```

| Builder | Description |
|---------|-------------|
| `clock(Duration(ms))` | Periodic clock at `ms` milliseconds |
| `status(tag)` | True when the digital output at `tag` is ON |
| `overThreshold(tag, value(v))` | True when the analog signal at `tag` > literal `v` |
| `overThreshold(tag, param("EM.x"))` | True when analog signal > parameter `x` of equipment module `EM` |
| `overThreshold(tag, param("x"))` | True when analog signal > parameter `x` of the running phase |
| `belowThreshold(tag, ...)` | True when signal < threshold |

### 2.2 Equipment modules

Each equipment module owns its parameters, I/O channels (control modules) and named device states:

```scala mdoc
val heaterEm = "EM-01-01"
val tt = Tag("TT-01-01-01")   // temperature sensor
val ht = Tag("HT-01-01-01")   // heater element

val heater = equipmentModule(heaterEm, "Heater")(
  parameters(
    parameter("Setpoint", "°C", 0.0, 200.0)
  ),
  controls(
    ai(tt, "Fluid Temperature"),
    dOut(ht, "Heater", interlock = condRef("Level over minimum"))
  ),
  states(
    state("off")(command(cm(ht), "stop")),
    state("heating")(command(cm(ht), "start", condRef("Level over minimum")))
  )
)
```

The order of the states matters once: after a download, the generated module is in the first one
declared. So `off` comes before `heating`.

`Setpoint` is a `Real` parameter. A parameter may also be `boolParameter("name")`, an on/off
value a digital output's command can follow (`command(cm(ht), "set", cmdParam("name"))`), or
`textParameter("name")`, a text of at most 80 characters that is retained and shown but read by
no logic. `Validate` refuses a kind used where it means nothing: a threshold on a `Bool`, a
`Real` sent to a digital output, a literal value on one.

**Primitive control module builders** (all accept an optional `interlock` condition):

| Builder | I/O type | Description |
|---------|----------|-------------|
| `ai(tag, desc)` | Analog Input | Read-only measurement |
| `aOut(tag, desc)` | Analog Output | Setpoint command |
| `dOut(tag, desc)` | Digital Output | On/off command |

**Composite control module builders** (wrap paired signals):

| Builder | Signals | Description |
|---------|---------|-------------|
| `cmV2S(openCmd, closedFb, desc)` | DO + DI | Two-state valve |
| `cmCV(posCmd, posFb, desc)` | AO + AI | Controlled valve |
| `cmM2S(runCmd, runFb, desc)` | DO + DI | Two-state motor |
| `cmMFD(speedCmd, speedFb, desc)` | AO + AI | VFD motor |

### 2.3 Phases

Phases define the process recipe. Each phase names the ISA-88 outer states (execute, aborting, etc.) and assigns a device state to each active equipment module:

```scala mdoc
val tankProcess = phases(stateMachine)(
  phase("fill")(
    execute(
      device(emRef("EM-01-03"), stateRef("filling"))
    ),
    aborting(
      device(emRef("EM-01-03"), stateRef("draining"))
    )
  ),
  phase("heat-up")(
    execute(
      device(emRef("EM-01-01"), stateRef("heating")),
      device(emRef("EM-01-02"), stateRef("mixing low speed")),
      device(emRef("EM-01-03"), stateRef("holding"))
    ),
    aborting(
      device(emRef("EM-01-01"), stateRef("off")),
      device(emRef("EM-01-03"), stateRef("draining"))
    )
  )
)
```

Available phase-state blocks: `execute`, `aborting`, `resetting`, `starting`, `completing`, `holding`, `held`.
Use `phases(petriNet)(...)` for Petri-net behaviour (same block structure).

### 2.4 Assembling the cell

```scala mdoc
val myCell: ProcessCell = processCell("tank_cell", "Formulation Tank")(
  processUnit("TK-01", "stirred-tank")(
    catalog,
    equipment(heater, mixer, tank),
    tankProcess
  )
)
```

The complete reference project is in
`examples/src/main/scala/it/grypho/scala/sigma/examples/ReferenceProjectExtended.scala`.

---

## 3. JSON save and load

### Saving

```scala mdoc:compile-only
import it.grypho.scala.sigma.persistence.{Codecs, SigmaProject}

val project = SigmaProject(cells = Vector(myCell))
import Codecs.given
val json = SigmaProject.encode(project, indent = 2)  // indent=0 for compact
java.nio.file.Files.writeString(java.nio.file.Path.of("myproject.sigma"), json)
```

### Loading

```scala mdoc:compile-only
val json = scala.io.Source.fromFile("myproject.sigma").mkString
SigmaProject.decode(json) match
  case Right(project) => // use project
  case Left(err)      => println(s"ERROR: ${err.message}")
```

`decode` checks `sigmaFormatVersion` before deserializing and returns a typed
`DecodeError` (`UnsupportedVersion` or `ParseError`) — it never throws.

---

## 4. Validating a project file

```sh
java -jar sigma.jar validate myproject.sigma
```

Exit status 0 means all checks pass:

```
[validate] OK — 1 cell(s), no errors found.
```

Exit status 1 means at least one error was found. Each error names its location:

```
[validate] ERROR: EM-01-01/HT-01-01-01: unknown condition 'Level over minimum'
[validate] ERROR: phase 'fill': unknown equipment module 'EM-99-99'
```

**Checks performed:**
- All CM interlock `condRef` names resolve to a catalog entry
- All command `condRef` guard names resolve to a catalog entry
- All command `paramRef` names resolve to a declared parameter
- All command `cm(tag)` targets resolve to a declared control module
- All phase `emRef` device references resolve to declared equipment modules
- All phase `stateRef` status references are valid states of the target EM

See `sigma validate --help` for the full options summary.

---

## 5. Generating code artifacts

```sh
java -jar sigma.jar generate ~/projects/ColdStore --platform st --out ./output
```

`--platform` selects the backend:

| Value | Output |
|-------|--------|
| `st` | IEC 61131-3 Structured Text (Codesys / PLCopen) |
| `markdown` | Human-readable Markdown specification |
| `scala` | Scala DSL source — a re-authorable scaffold (see below) |

The commercial backends (SIGMA Pro: vendor PLC dialects, SCADA tag exports and the
advanced-control configuration) add their own values. Default platform is `st`. With no `--out`, artifacts go to the project's own `exports/<platform>/` — a legacy single file has no folder, so it falls back to the current working directory.

On success:

```
[generate] wrote st/tank_cell/globals.st
[generate] wrote st/tank_cell/em_TK_01_EM_01_01.st
[generate] wrote st/tank_cell/phase_TK_01_fill.st
[generate] done — 5 file(s) written to ./output
```

### 5.1 The Scala DSL export

`--platform scala` writes the project back out as DSL source:

```sh
java -jar sigma.jar generate ~/projects/ColdStore --platform scala
# → ColdStore/exports/scala/GeneratedProject.scala
```

It is a **scaffold, not a source of truth**: read it, edit it, embed it in a
downstream Scala application — but SIGMA never reads it back, and regenerating
overwrites it. The project file stays the model.

The output is deterministic (maps in sorted key order, the condition catalog in
its declared order), so two exports of one project are byte-identical and a diff
between two exports means something.

---

## 6. Inspecting the generated output

### IEC 61131-3 Structured Text (`--platform st`)

`globals.st` — unit-scoped I/O variable declarations and a `PROGRAM` block:

```
VAR_GLOBAL
  TT_01_01_01 : REAL;   (* Fluid Temperature *)
  HT_01_01_01 : BOOL;   (* Heater *)
END_VAR
```

`em_TK_01_EM_01_01.st` — one `FUNCTION_BLOCK` per equipment module, named with its unit
(`TK-01` here) so that two units with the same EM id get one block each. Phase FBs call the EM FBs:

```
FUNCTION_BLOCK FB_TK_01_EM_01_01
VAR
  State : INT;
END_VAR
```

`phase_TK_01_fill.st` — one `FUNCTION_BLOCK` per phase of each unit, containing execute / aborting logic.

### Markdown specification (`--platform markdown`)

`docs/<cell>.md`, one per cell — human-readable functional and design specification. Suitable for review,
sign-off, and as an appendix to the engineering dossier.

---

## 7. Smoke-checking a soft PLC

`smoke-check` connects to a running PLC and checks that it answers, without needing a
project file. It leaves the device as it found it.

### OPC UA (default)

```sh
java -jar sigma.jar smoke-check --protocol opc-ua --host 192.168.1.10 --port 4840
```

Connects, browses the Variable nodes, and prints `PASS` if at least one lies outside
namespace 0 and outside the `Server` object, the server's own diagnostics, which every OPC UA
server has:

```
[smoke-check] protocol=opc-ua  endpoint=opc.tcp://192.168.1.10:4840/sigma
[smoke-check] discovered 14 variable(s) outside namespace 0
  - TT_01_01_01  (ns=2;s=tank_cell/TT_01_01_01)
  ...
PASS
```

### Modbus TCP

```sh
java -jar sigma.jar smoke-check --protocol modbus --host 192.168.1.10 --port 502
```

Reads `HoldingRegister(0)` as a REAL (IEEE 754, big-endian word order) and prints `PASS` if
it answers; nothing is written. A register on a commissioned PLC is often a setpoint or a
command word, so a write happens only on the register you name with `--register <n>`: the
check writes `42.0` (`43.0` if it already holds `42.0`) to registers *n* and *n*+1, reads it
back, and writes the original value again, passing only if both succeed:

```sh
java -jar sigma.jar smoke-check --protocol modbus --host 192.168.1.10 --register 100
```

```
[smoke-check] protocol=modbus  host=192.168.1.10  port=502
[smoke-check] reading HoldingRegister(100) ...
[smoke-check] read=RealSignal(12.5)
[smoke-check] writing RealSignal(42.0), then putting RealSignal(12.5) back ...
[smoke-check] read=RealSignal(42.0)
PASS
```

Soft PLC deployment runbooks are in:
- [OpenPLC](runbooks/openplc-runbook.md)
- [Codesys](runbooks/codesys-runbook.md)

---

## 8. XML round-trip

SIGMA supports XML as a parallel persistence format alongside JSON — same model,
same validation, same generators, different wire syntax.

### Saving to XML

```scala mdoc:compile-only
import it.grypho.scala.sigma.persistence.SigmaProject

val project = SigmaProject(cells = Vector(myCell))
val xml = SigmaProject.encodeXml(project, indent = 2)
java.nio.file.Files.writeString(java.nio.file.Path.of("myproject.xml"), xml)
```

### Loading from XML

```scala mdoc:compile-only
val xml = SigmaProject.encodeXml(SigmaProject(cells = Vector(myCell)), indent = 2)
SigmaProject.decodeXml(xml) match
  case Right(project) => // use project — identical to JSON decode result
  case Left(err)      => println(s"ERROR: ${err.message}")
```

The XML schema uses `<SigmaProject sigmaFormatVersion="1" sigmaVersion="...">` as the
root, with nested `<cells>`, `<cell>`, `<units>`, `<unit>`, `<conditions>`,
`<equipment>`, `<em>`, `<controlModules>`, `<phases>`, and `<binding>` sections.
The `sigmaFormatVersion` attribute gates incompatible schema changes using the same
`CurrentFormatVersion` constant as JSON.

```xml
<SigmaProject sigmaFormatVersion="1" sigmaVersion="0.0.0-M6">
  <cells>
    <cell name="tank_cell" role="Formulation Tank">
      <units>
        <unit id="TK-01" role="stirred-tank">
          <conditions>
            <condition name="Timer 1s" type="Clock" periodMs="1000"/>
            <condition name="Level over minimum" type="OverThreshold"
                       tag="LT-01-03-01" thresholdKind="param" thresholdParam="Min level"/>
          </conditions>
          <equipment>
            <em id="EM-01-01" role="Heater">
              <controlModules>
                <cm type="AI" tag="TT-01-01-01" description="Fluid Temperature"
                    interlock="__always_true__"/>
                <cm type="DO" tag="HT-01-01-01" description="Heater"
                    interlock="Level over minimum"/>
              </controlModules>
              ...
            </em>
          </equipment>
          <phases kind="StateMachine">
            <phase name="fill">
              <execute><device em="EM-01-03" state="filling"/></execute>
              <aborting><device em="EM-01-03" state="draining"/></aborting>
            </phase>
          </phases>
        </unit>
      </units>
    </cell>
  </cells>
</SigmaProject>
```

### Compact output

Use `indent = 0` for a compact single-line representation suitable for storage or
network transfer:

```scala mdoc:compile-only
val compact = SigmaProject.encodeXml(SigmaProject(cells = Vector(myCell)), indent = 0)
```

Both `indent=0` and `indent=2` outputs parse to identical models via `decodeXml`.

---

## 9. Browser-based HMI

The SIGMA HMI provides a visual environment for project editing, live monitoring, and in-process simulation — all from a browser, without installing anything beyond the fat-JAR.

### 9.1 Starting the server

A project is a **folder** named after it. Create one, then open it:

```sh
java -jar sigma.jar new ColdStore --at ~/projects
java -jar sigma.jar ui ~/projects/ColdStore
```

```
ColdStore/
  ColdStore.json           the model, and the only save target
  .sigma/layout.json       P&ID overlays, fold state, view state
  assets/pid.png           P&ID background and other binaries
  exports/st/ markdown/ …  generated code, per platform
  exports/ColdStore.xml    XML exports
```

A legacy single `.json` or `.xml` file still opens — as an **import**: fully
editable, but with nowhere to write until you save it into a folder. The HMI
shows a banner while that is the case, and `Save` asks for a destination.

If the folder has no `<foldername>.json`, SIGMA asks rather than guesses. In the
terminal the three answers are flags:

| Flag | Default | Purpose |
|------|---------|---------|
| `--port <n>` | `8080` | HTTP listen port, 0-65535; another value exits 1 |
| `--host <addr>` | `127.0.0.1` | Bind address (loopback by default); a wider one needs `--insecure` |
| `--insecure` | *(off)* | Accepts that a wider `--host` sends the token and the project unencrypted |
| `--root <dir>` | the folder holding the project on a wider `--host`, else no limit | Opens and writes files only under this folder |
| `--token <value>` | `SIGMA_TOKEN`, else generated | The token every data/mutation request needs; always required |
| `--opc-host <addr>` | `127.0.0.1` | Bind address of the simulation's OPC UA server (anonymous; not covered by `--token`) |
| `--create` | *(none)* | Start an empty project in the folder |
| `--from <file>` | *(none)* | Adopt an existing file as the model (copied; XML converted) |

```
[ui] SIGMA HMI listening on http://127.0.0.1:8080/
[ui] open http://127.0.0.1:8080/?token=<token> in a browser; it keeps the token as a cookie.
```

Open the second URL in a browser. The server blocks until you press Ctrl-C.

Every data or mutation request needs a token, on loopback too: without one, another account on
the same machine could drive the HMI, which saves and exports wherever a request says. `sigma ui`
takes it from `--token`, else from the `SIGMA_TOKEN` environment variable, else generates one for
the session. Open the printed URL once: the server keeps the token in a cookie for that browser
and drops it from the address bar, and the HMI works as usual. The cookie lasts until the browser
closes, so open that URL again after a restart. A script sends the `X-Sigma-Token: <token>`
header on every data or mutation request instead; give it a fixed token through `SIGMA_TOKEN`,
which, unlike `--token`, does not show in the process list. The page shell (`/`) stays open
without a token; it carries no data.

To reach the HMI from another machine, leave it on loopback and open an SSH tunnel from there:

```sh
ssh -L 8080:127.0.0.1:8080 user@machine-running-sigma
```

Then open the printed `http://127.0.0.1:8080/?token=…` URL there. Keep the port the same at both
ends.

Without a tunnel, `sigma ui` can bind to all interfaces, for example on a lab network. The HMI is
plain HTTP, so the token and the project then cross the network unencrypted, and it starts only when
`--insecure` accepts that:

```sh
SIGMA_TOKEN=s3cret java -jar sigma.jar ui ~/projects/ColdStore --host 0.0.0.0 --insecure
```

It warns each time and prints `http://<host>:8080/?token=s3cret`. Whoever reads the token can drive
the HMI as you do. The files it opens and writes are then only those under the folder that holds the
project, `~/projects` here, or under the one `--root` names, and the class library. A path outside
that folder is refused, and a relative one is taken from it.

The simulation's OPC UA server stays on loopback: `--host` does not move it. For a SCADA on another
machine, add `--opc-host 0.0.0.0` (or the one interface it should listen on). That server is
anonymous and unencrypted, and no token covers it, so do it only on a network you trust; `sigma ui`
warns each time.

Independently of the token, the server refuses requests a browser was tricked
into sending, with **403**:

- **while bound to loopback**, a request whose `Host` is not `127.0.0.1`,
  `localhost` or `[::1]` — so a web page whose own name resolves to your machine
  (DNS rebinding) cannot reach the HMI;
- **on any bind**, a `POST`/`PUT`/`DELETE` whose `Origin` is another site — so a
  page open in another tab cannot write to the project or the PLC.

Scripts and the CLI send no `Origin` and are unaffected; use `127.0.0.1` or
`localhost` in the URL, not another name for the same machine.

### 9.2 Editing the project

When you open `http://localhost:8080` you land in **Edit mode**.

**Left panel — hierarchy tree.**
The ISA-88 tree (`ProcessCell → ProcessUnit → EquipmentModule → ControlModule`) is rendered as a collapsible list. Click a cell name to rename it inline (browser prompt). Click a unit to select it and load the detail panel on the right.

**Right panel — unit detail.**
- **Phase selector**: one button per phase; an ISA-88 outer-state row (`Execute / Starting / Completing / Aborting / Holding / Held / Resetting`) selects which device-status slice you are editing.
- **Device-status table**: for the chosen phase + outer state, each EM row shows its assigned device state. Change it via the drop-down — the mutation is sent immediately via `PUT /api/project/status` and the table refreshes.
- **Equipment module blocks**: each EM has a rename field, a role description (saved on blur), a list of CMs with per-CM delete buttons, and an "Add CM" form (pick type AI / AO / DO, enter tag and description).

**Toolbar.**
| Action | Description |
|--------|-------------|
| `New` | Name a project and a destination; SIGMA creates the folder and the model |
| `Open` | Open a project folder by path |
| `Import` | Browse to a legacy `.json` / `.xml` file — editable, but not yet a folder |
| `Save` | Write into the project folder; on a new or imported project it asks where |
| `Save As` | Save into a different folder, which the project is then named after |
| `platform` + `Export ▾` | Generate code, or export XML, into the project's `exports/` |

The REST equivalents for scripted access. Each request carries the token as a header; start
`sigma ui` with `SIGMA_TOKEN` set and the same variable serves the script:

```sh
# Open a project folder (server-side path)
curl -H "X-Sigma-Token: $SIGMA_TOKEN" -X POST http://localhost:8080/api/project/open \
     -H 'Content-Type: application/json' \
     -d '{"dir": "/home/me/projects/ColdStore"}'

# Save into the current folder (no body), or into a new one (Save As)
curl -H "X-Sigma-Token: $SIGMA_TOKEN" -X POST http://localhost:8080/api/project/save
curl -H "X-Sigma-Token: $SIGMA_TOKEN" -X POST http://localhost:8080/api/project/save \
     -H 'Content-Type: application/json' \
     -d '{"path": "/home/me/projects/ColdStore2"}'

# Generate Structured Text — with no 'out', into <folder>/exports/st/
curl -H "X-Sigma-Token: $SIGMA_TOKEN" -X POST 'http://localhost:8080/api/project/generate?platform=st'
```

Opening a folder with no `<foldername>.json` answers `200` with
`{"ok": false, "missing": {...}}` and the candidate files, rather than an error —
the three answers are then `POST /api/project/open/empty` (create),
`POST /api/project/open/adopt` with `{"dir", "file"}` (use one of them), or
simply not calling either.

### 9.3 Running a simulation

Switch the right panel to **Simulation mode** by selecting a phase from the simulation panel that appears below the phase selector.

1. Choose the target phase from the `▶ Start Sim` selector.
2. Click **Start Sim**. SIGMA starts an in-process runtime for **every unit of the cell** — this one in the chosen phase, the others in their first — on one clock, exposes a live OPC UA server, and connects the HMI client to it. The panel changes to show `● running`; open another unit of the cell to see and command its own run. An injected signal is seen by every unit.
3. The CM table's **Live** column activates: green = signal is ON / non-zero, amber = node found but no value yet, grey = monitoring off.
4. Send ISA-88 commands from the command panel (Reset → Start → Hold → Stop / Abort) to drive the phase state machine. Each command writes to the unit's PackTags `Command` nodes. Every unit's nodes sit under its controller, `<controller>/<cell>/<unit>/…`; a cell that runs on no declared controller is its own, so `tank_cell/TK-01` is at `tank_cell/tank_cell/TK-01`.
5. Click **Stop Sim** to tear down the runtime and disconnect.

REST equivalents:

```sh
# Start the "fill" phase simulation on cell tank_cell / unit TK-01
curl -H "X-Sigma-Token: $SIGMA_TOKEN" -X POST http://localhost:8080/api/sim/start \
     -H 'Content-Type: application/json' \
     -d '{"cell":"tank_cell","unit":"TK-01","phase":"fill"}'

# Or choose a starting phase per unit
curl -H "X-Sigma-Token: $SIGMA_TOKEN" -X POST http://localhost:8080/api/sim/start -H 'Content-Type: application/json' -d '{"cell":"tank_cell","phases":{"TK-01":"fill","TK-02":"drain"}}'

# Check one unit's status (the run's first unit when ?unit is left out)
curl -H "X-Sigma-Token: $SIGMA_TOKEN" http://localhost:8080/api/sim?unit=TK-01

# Stop the simulation
curl -H "X-Sigma-Token: $SIGMA_TOKEN" -X POST http://localhost:8080/api/sim/stop
```

### 9.4 Injecting signals

While a simulation is running you can push synthetic sensor readings to exercise conditions and transitions without a real PLC.

In the browser, use the **Inject** controls: enter the instrument tag (e.g. `LT-01-03-01`) and the engineering value (e.g. `1.5`), then click **Inject**. The value is written into the live `RuntimeValueSource` and immediately visible in the Live column.

REST equivalent:

```sh
# Drive the level transmitter to 1.5 m
curl -H "X-Sigma-Token: $SIGMA_TOKEN" -X POST http://localhost:8080/api/sim/inject \
     -H 'Content-Type: application/json' \
     -d '{"tag":"LT-01-03-01","value":1.5}'
```

Inject `1.0` into a digital tag to assert ON; `0.0` to assert OFF. Inject the threshold value (plus a margin) to trigger `OverThreshold` conditions.

A signal the cell receives through an interface from a controller in **another cell** has no producer in the run. The panel lists it under **Received from other cells**, by its received name (`<producer ID>_<tag>`, e.g. `PL1_LS-01`); set it there, and it holds until set again. An interface between two controllers of the **same** cell needs nothing: the run copies it at the end of each tick, so the consumer sees the producer's value one tick later, as the PLCs would. An interface declared on a unit class behaves the same way: each instance given consumers is an interface of its own, `<interface>_<unit>`, wired in the unit's view. A point received from a device outside the project (the navigator's **Devices**) has no producer in any run either: it is listed with the others, as `<device ID>_<point>`, and set there.

Parameters are set the same way an operator would set them. The simulation panel's
**Parameters** table lists every phase and equipment-module parameter of the unit with its
current value and range; type a value and click **Set**. A value outside the range is refused
before it is sent. The table writes through each parameter's OPC UA node,
`<cell>/<unit>/runtime/param/phase/<phase>/<name>` or `…/runtime/param/em/<module>/<name>`,
which any OPC UA client can write too. A value persists until it is changed again; a phase
ending or starting does not reset it.

### 9.5 Saving the project and exporting artifacts

**Save** writes the project as JSON into its folder, `<folder>/<folder>.json`; an imported project asks for a folder first. XML is an export, never a save target. The folder can be reopened in any future session or given to the `sigma validate` and `sigma generate` CLI commands.

**Generate** produces the full artifact set for one backend in one click. Use it iteratively as you refine the project:

| Platform | Artifacts produced |
|----------|--------------------|
| `st` | IEC 61131-3 ST — globals, EM FBs, phase FBs, CM UDTs + scan programs, I/O lists |
| `markdown` | Functional/design specification — one Markdown file, suitable for review or dossier |
| `scala` | The project as Scala DSL source |

With the commercial backends installed, the selector offers their platforms too.

The output directory defaults to the project folder's `exports/<platform>/`; an imported, unsaved project has no folder and falls back to the server's working directory. Override it with the `?out=<path>` query parameter (absolute or relative, no path traversal):

```sh
# Export Structured Text to an absolute path
curl -H "X-Sigma-Token: $SIGMA_TOKEN" -X POST 'http://localhost:8080/api/project/generate?platform=st&out=C:/Projects/ST_export'

# Export the Markdown specification to a relative folder
curl -H "X-Sigma-Token: $SIGMA_TOKEN" -X POST 'http://localhost:8080/api/project/generate?platform=markdown&out=output'
```

The response lists every file written:

```json
{"platform":"st","outDir":"C:/Projects/ST_export","files":["globals.st","em_EM_01_01.st",...]}
```

For a batch export of all platforms in one step, call `generate` once per platform — the project state is shared across calls so no reload is needed.
