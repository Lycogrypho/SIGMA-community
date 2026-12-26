---
title: CODESYS
parent: Runbooks
nav_order: 2
---

<img src="../logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# Codesys 3.5 Deployment Runbook (M5 Soft-PLC path)

> **Scope**: manual runbook for importing SIGMA-generated Structured Text into
> Codesys 3.5, then connecting the SIGMA value-source stack (OPC UA or Modbus)
> to the running PLC.  The automated smoke-check CLI command covers connectivity
> verification; this runbook covers the physical/network setup.

See also: [the OpenPLC runbook](openplc-runbook.md) for the OpenPLC path.

---

## Prerequisites

| Component | Version | Notes |
|-----------|---------|-------|
| Codesys Development System | 3.5.19+ | `https://store.codesys.com` (free IDE) |
| Codesys Control (soft PLC runtime) | 3.5.19+ | bundled with the Development System for local targets |
| SIGMA | M5+ | `sbt run` from repo root |
| Java | 17+ | required by SIGMA |
| Network | loopback or LAN | PLC and SIGMA on same network |

---

## Step 1 — Install Codesys

1. Download the **Codesys Development System** installer from `https://store.codesys.com`.
2. Run the installer; accept defaults.  The IDE and the bundled **Codesys Control Win** soft-PLC runtime are installed together.
3. Start the Development System.  On first launch it may prompt for a license — the free "Community Edition" is sufficient for development.

---

## Step 2 — Generate SIGMA artifacts

From the SIGMA repo root, generate Structured Text:

```
sbt "cli/run generate path/to/MyProject --platform st --out build/"
```

This produces under `build/st/{controller}/`, among others:
- `globals.st` — global variable declarations, one per control module's I/O
- `em_{unit}_{path}.st` — Equipment Module function blocks
- `phase_{unit}_{name}.st` — Phase function blocks
- `configuration.st` — the configuration binding the programs to a task

---

## Step 3 — Create a Codesys project and import ST

1. In Codesys IDE: **File → New Project → Standard project**.
2. Select your target device (e.g. *Codesys Control Win V3*) and programming language *ST*.
3. For each generated `*.st` file in `build/st/{cellName}/`, import as an *External Source*:
   - Right-click the **POUs** tree node → **Add Object → POU from File**.
   - Select the `.st` file.  Import `globals.st` first, then EMs, then phases.
4. Build the project (**Build → Build**).  Fix any errors (usually missing type
   declarations — verify `globals.st` was imported before the FB files).

> **Alternative — PLCopenXML import**: If SIGMA generates a `.xml` export
> (planned for a future milestone), use **File → Import PLCopenXML** instead of
> the per-file import above.

---

## Step 4 — Start the soft PLC and download

1. In the *Devices* tree, double-click your target device → **Online → Login**.
   If using Codesys Control Win, start the runtime from the system tray first.
2. Download the project: **Online → Download** (or press F8).
3. Start execution: **Debug → Start** (or press F5).
4. Confirm the PLC status shows *Running* in the device status bar.

---

## Step 5 — Enable the built-in OPC UA server

Codesys ships with an OPC UA server as a built-in feature from 3.5.13+.

1. In the *Devices* tree, right-click the target → **Add Device**.
2. Search for **Symbol Configuration** and add it.
3. In the **Symbol Configuration** editor, enable *Support OPC UA features*.
4. Add the variables you want to expose: tick the checkboxes next to each POU
   variable or expand *Application → GVL* to include global variables.
5. Re-download and restart the PLC.

Verify connectivity with a generic OPC UA client (e.g. UaExpert) at:
```
opc.tcp://<plc-host>:4840
```

Smoke-check via SIGMA CLI:
```
sigma smoke-check --protocol opc-ua --host <plc-host> --port 4840
```

---

## Step 6 — Enable the Modbus TCP slave (alternative to OPC UA)

If you prefer Modbus over OPC UA:

1. In the *Devices* tree, right-click the target → **Add Device**.
2. Under **Fieldbuses → Modbus → Modbus TCP Slave**, add a *Modbus TCP Slave*.
3. In the slave configuration:
   - Set **Port** to `502` (or `5020` for non-root / development use).
   - Enable *Automatic address assignment* or manually assign holding registers
     to match the SIGMA `tagMapping` you intend to use.
4. Map PLC variables to Modbus registers in the *Modbus Slave I/O Mapping* tab:
   - Float AI/AO signals → two consecutive holding registers (32-bit IEEE 754,
     big-endian word order — matching `ModbusValueSource`'s encoding).
   - Boolean DO signals → coil addresses.
   - Boolean DI signals → discrete-input addresses.
5. Re-download and restart.

Smoke-check via SIGMA CLI (it reads register 0; add `--register <n>` for a write round trip on a
register pair you can spare, which it puts back):
```
sigma smoke-check --protocol modbus --host <plc-host> --port 502
```

> **Note on port 502**: on Linux, binding port 502 requires root.  Use 5020 for
> development.  On Windows, Codesys Control Win can bind 502 directly.

---

## Step 7 — Build the SIGMA tag mapping

### OPC UA path — OpcValueSource

The Scala below needs the `sigma-comm` library (`"it.grypho.scala.sigma" %% "sigma-comm" % "@VERSION@"`),
which brings `sigma-signals` with it; see "Using SIGMA as a library" in the developer guide.

Use the variables `globals.st` declares (Step 2) and the OPC UA browse tree to build the mapping.
The example connects anonymously and unsecured; a runtime whose security settings refuse that
takes the `OpcSecurity` described under "Connecting securely" in
[OPC UA and the HMI](../opc-hmi.md#connecting-securely):

```scala mdoc:compile-only
import it.grypho.scala.sigma.signals.Tag
import it.grypho.scala.sigma.comm.{OpcClient, OpcValueSource, OpcSecurity}
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId

val client = OpcClient("opc.tcp://192.168.1.10:4840", OpcSecurity.anonymous)
client.connect()

val ns = client.namespaceIndex("urn:BeckhoffAutomation:Ua:PLC1")  // adjust to your Codesys namespace URI

val tagMapping: Map[Tag, NodeId] = Map(
  Tag("HT-01-01-01") -> new NodeId(ns, "Application.GVL.HT_01_01_01"),
  Tag("TT-01-01-01") -> new NodeId(ns, "Application.GVL.TT_01_01_01"),
  Tag("M.01.01.01")  -> new NodeId(ns, "Application.GVL.M_01_01_01")
)

val valueSource = OpcValueSource(client, tagMapping)
```

> **Finding NodeIds**: browse the address space with `client.browseVariables()`
> or use UaExpert's *Address Space* panel to discover exact NodeIds.

### Modbus path — ModbusValueSource

Build a `Map[Tag, ModbusRegister]` matching the register assignments from Step 6:

```scala mdoc:compile-only
import it.grypho.scala.sigma.signals.{ModbusRegister, Tag}
import it.grypho.scala.sigma.comm.ModbusValueSource

val tagMapping: Map[Tag, ModbusRegister] = Map(
  Tag("HT-01-01-01") -> ModbusRegister.Coil(0),          // DO boolean
  Tag("TT-01-01-01") -> ModbusRegister.HoldingRegister(0), // AI float (regs 0-1)
  Tag("M.01.01.01")  -> ModbusRegister.HoldingRegister(2)  // AO float (regs 2-3)
)

val valueSource = ModbusValueSource("192.168.1.10", 502, tagMapping)
```

---

## Step 8 — Wire the value source into the SIGMA OPC server

Replace `MapValueSource` / `RuntimeValueSource` with the live value source:

```scala mdoc:invisible
import it.grypho.scala.sigma.core.behavior.ValueSource
import it.grypho.scala.sigma.opc.MapValueSource
import it.grypho.scala.sigma.persistence.SigmaProject

val myProject: SigmaProject   = SigmaProject(cells = Vector.empty)
val valueSource: ValueSource  = MapValueSource()
```

```scala mdoc:compile-only
import it.grypho.scala.sigma.opc.{OpcServer, OpcServerConfig}

val server = new OpcServer(OpcServerConfig(port = 4840))
server.start()
server.loadProject(myProject, valueSource)  // bridges all HMI I/O through to Codesys
```

The server asks the value source for each unit's runtime values under that unit's name:
`<cell>/<unit>/phase/state`, `<cell>/<unit>/packml/Status/UnitModeCurrent` and so on
(`RuntimeTags.unitScope`), so one source can serve every unit of the project. Field I/O
keeps its plain tag (`TT-01`). A source that serves only some units is bound to just those:
`server.loadProject(myProject, valueSource, Set("Cell" -> "U-01"))`; the other units' nodes
are still shown, at zero, and their writes reach no source.

---

## Smoke check (CLI)

After wiring, run a quick connectivity check before starting the full system:

```
# OPC UA path
sigma smoke-check --protocol opc-ua --host <plc-host> --port 4840

# Modbus path
sigma smoke-check --protocol modbus --host <plc-host> --port 502
```

A `PASS` result confirms the network path, and that the PLC serves its application's variables
(OPC UA) or answers a register read (Modbus; with `--register <n>`, a write and read back that
is then undone).  Then verify end-to-end in the SIGMA HMI (`http://127.0.0.1:8080`).

---

## Troubleshooting

| Symptom | Check |
|---------|-------|
| `connect()` throws / smoke-check FAIL (OPC UA) | Codesys OPC UA server enabled? Symbol Configuration downloaded? Firewall port 4840 open? |
| `namespaceIndex` returns -1 | Namespace URI mismatch; browse `Server_NamespaceArray` with UaExpert to find the correct URI |
| Variables empty after browse | Symbol Configuration not ticked for those variables; re-download after enabling them |
| Write rejected (Bad_NotWritable) | Variable declared `VAR_INPUT` not `VAR`; check the generated ST or re-expose as `VAR` in Codesys |
| smoke-check FAIL (Modbus) | Modbus TCP Slave added and downloaded? Port correct? Register 0 mapped? |
| Float round-trip mismatch (`--register`) | Check big-endian word order in Codesys Modbus mapping matches `ModbusValueSource` encoding |
| No subscription notifications | Codesys scan cycle mismatch with `pollMs`; try `pollMs = 200` and scan cycle 100 ms |
