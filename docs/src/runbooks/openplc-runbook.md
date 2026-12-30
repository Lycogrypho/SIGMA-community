---
title: OpenPLC
parent: Runbooks
nav_order: 1
---

<img src="../logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# OpenPLC Deployment Runbook (M4 Soft-PLC path)

> **Scope**: manual runbook for importing SIGMA-generated Structured Text into
> OpenPLC, enabling the runtime-backed SIGMA OPC UA server to talk to a real
> soft PLC.  The automated (in-process) path is covered by the integration test
> in 3.4.8; this runbook covers the physical/network path.

---

## Prerequisites

| Component | Version | Notes |
|-----------|---------|-------|
| OpenPLC Runtime | 3.x | `https://openplcproject.com` |
| SIGMA | M4+ | `sbt run` from repo root |
| Java | 17+ | required by SIGMA |
| Network | loopback or LAN | PLC and SIGMA on same network |

---

## Step 1 — Install OpenPLC Runtime

```bash
# Ubuntu / Debian
git clone https://github.com/thiagoralves/OpenPLC_v3.git
cd OpenPLC_v3
./install.sh linux     # or: raspbian, docker
```

Start the runtime and open its web dashboard at `http://localhost:8080`.
Default credentials: `openplc` / `openplc`.

---

## Step 2 — Generate SIGMA artifacts

From the SIGMA repo root, generate Structured Text for your project:

```
sbt "cli/run generate path/to/MyProject --platform st --out build/"
```

This produces under `build/st/{controller}/`, among others:
- `globals.st` — global variable declarations, one per control module's I/O (used to build
  the `tagMapping` below)
- `em_{unit}_{path}.st` — Equipment Module function blocks
- `phase_{unit}_{name}.st` — Phase function blocks
- `configuration.st` — the configuration binding the programs to a task

---

## Step 3 — Import ST into OpenPLC

1. In the OpenPLC web dashboard, click **Programs → Upload Program**.
2. Select the generated `*.st` files (globals first, then EMs, then phases).
3. Set the **Scan Cycle** to `100 ms` (or match the subscription interval in `OpcClient`).
4. Click **Compile Program**.  Fix any reported errors (usually missing data type
   declarations — check that `globals.st` was uploaded first).
5. Click **Start PLC**.  The status indicator turns green.

---

## Step 4 — Enable OpenPLC's OPC UA server

OpenPLC 3 ships with a built-in OPC UA server.

1. In the dashboard, go to **Settings → Slave Devices**.
2. Scroll to **OPC-UA Server** and enable it on port `4840`.
3. Save and restart the runtime.

Verify with a generic OPC UA client (e.g. UaExpert) that the runtime variables
are browseable at `opc.tcp://<plc-host>:4840`.

---

## Step 5 — Build the tag mapping

`OpcValueSource` needs a `Map[Tag, NodeId]` from SIGMA logical tags to OPC
UA NodeIds on the PLC.  Use the variables `globals.st` declares (Step 2) and the browse
tree from Step 4 to build the mapping.

Example (Scala, in your integration entry point). It needs the `sigma-comm` library
(`"it.grypho.scala.sigma" %% "sigma-comm" % "@RELEASE@"`), which brings `sigma-signals` with it;
see "Using SIGMA as a library" in the developer guide:

```scala mdoc:compile-only
import it.grypho.scala.sigma.signals.Tag
import it.grypho.scala.sigma.comm.{OpcClient, OpcValueSource, OpcSecurity}
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId

val client = OpcClient("opc.tcp://192.168.1.100:4840", OpcSecurity.anonymous)
client.connect()

val ns = client.namespaceIndex("urn:openplc:runtime")

val tagMapping: Map[Tag, NodeId] = Map(
  Tag("HT-01-01-01") -> new NodeId(ns, "HT_01_01_01"),
  Tag("TT-01-01-01") -> new NodeId(ns, "TT_01_01_01"),
  Tag("M.01.01.01")  -> new NodeId(ns, "M_01_01_01")
  // add one entry per control module declared in globals.st
)

val valueSource = OpcValueSource(client, tagMapping)
```

> **Node IDs**: browse the PLC's address space with `client.browseVariables()`
> to discover the exact NodeIds for each program variable.

---

## Step 6 — Wire OpcValueSource into the SIGMA OPC server (3.4.8)

Once the end-to-end demo (3.4.8) wires the `ValueSource` backing into
`SigmaNamespace`, replace `MapValueSource` / `RuntimeValueSource` with
`valueSource` from Step 5.  SIGMA's OPC UA server will then bridge all
HMI reads/writes through to the OpenPLC runtime.

---

## Smoke check

After wiring, verify the round trip:

1. Open the SIGMA HMI in a browser (`http://127.0.0.1:8080`).
2. Confirm that live tag values appear in the tag table.
3. Toggle the heater DO from the write form.
4. In the OpenPLC dashboard (or UaExpert), confirm the variable changed.
5. Trigger a phase command and observe the EM state advancing in the HMI.

---

## Troubleshooting

| Symptom | Check |
|---------|-------|
| `connect()` throws | PLC OPC UA server running? Firewall port 4840 open? |
| `namespaceIndex` returns -1 | Namespace URI mismatch; browse the server's NamespaceArray |
| Tags not found in browse | Variable names normalised differently; check `globals.st` vs PLC browse tree |
| Write rejected (Bad_NotWritable) | Variable declared `VAR_INPUT` not `VAR`; check the generated ST |
| No subscription notifications | Scan cycle mismatch; try increasing `OpcClient` publish interval |
