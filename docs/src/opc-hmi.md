---
title: OPC UA and the HMI
nav_order: 10
---

<img src="logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# OPC UA and the HMI

Four modules put a project in front of people and SCADA systems. `opc` is SIGMA's embedded OPC
UA server (Eclipse Milo), serving a project's address space from whatever supplies the values.
`hmi` is the browser HMI's server: the Project REST API, the simulation controller, and the
bridges to a real soft PLC. `hmi-core` holds the wire types the server and the browser share,
and `hmi-frontend` is the browser application itself, in Scala.js. API:
[`it.grypho.scala.sigma.opc`](https://lycogrypho.github.io/SIGMA-community/api/it/grypho/scala/sigma/opc.html),
[`it.grypho.scala.sigma.hmi`](https://lycogrypho.github.io/SIGMA-community/api/it/grypho/scala/sigma/hmi.html).

A guided session in the HMI is the [tutorial](tutorial.md), SIGMA §9; the `sigma ui` flags are in the
[cheat sheet](cheatsheet.md); connecting to OpenPLC or CODESYS is the
[OpenPLC](runbooks/openplc-runbook.md) and [CODESYS](runbooks/codesys-runbook.md) runbooks.

## Decisions to know first

- **The simulation serves the node ids the real controllers serve.** Beside its own tree, the
  server publishes every controller's SCADA blocks in the namespace that controller publishes,
  under the node id its brand spells. A SCADA configured from SIGMA's exports therefore reads
  and writes the simulation and the plant alike: point the connection at the other endpoint and
  nothing else changes. Addresses name the namespace by URI, so the index each server assigns
  does not matter.
- **The server holds no process values.** Every node reads and writes a `ValueSource`: the
  simulation's run, an in-memory map, or a soft PLC reached over OPC UA or Modbus TCP. The
  address space is the same whichever source stands behind it.
- **Two address spaces, two audiences.** `urn:sigma:address-space` (`SigmaNamespace`) is
  SIGMA's own tree, one node per module and runtime value, addressed by path; it is what the
  HMI streams. The SCADA namespaces (`ScadaNamespace`) hold only the SCADA blocks, as the
  controllers would.
- **What the simulation does not compute reads as a healthy plant.** A module reads enabled and
  no interface link is lost; a SCADA write the simulation has no use for — a module's enable, an
  alarm acknowledge — is accepted and changes nothing. A module's fault reads the run, which
  raises it from its cause (an analog limit, an output out of range, a meter due for maintenance)
  or while it is forced under `fault/<tag>/<member>`.
- **A `CM_AC`'s record is served at the SCADA blocks' addresses.** Its members read and write
  the run's record, which the controller's scan then takes as the PLC would: the ACA's
  heartbeat, cycle and targets, the operator's staged edit and its apply, the acknowledge. An
  ACA therefore runs against the simulation at the plant's addresses; see
  [CM_AC](control-modules/CM_AC.md) section 13.
- **A unit's values are bound only where a source serves it.** Every unit of the project gets
  its nodes; one the source does not serve stays at zero, says so in its folder's description,
  and routes no write anywhere — so one unit's nodes can never show or command another.
- **The HMI binds to loopback, and always requires a token.** `sigma ui` listens on `127.0.0.1`
  unless `--host` widens it, and takes its token from `--token`, else `SIGMA_TOKEN`, else
  generates one for the session, printing the URL that carries it (SIGMA F_0173): on loopback too,
  since another account on the machine could otherwise save and export wherever a request says.
  `HmiApi` refuses a non-loopback `host` without a token. A token is never empty: `sigma ui`
  refuses a blank `--token` or `SIGMA_TOKEN` with exit 1, `HmiApi` refuses a blank one at
  construction, and an empty token in a request is never admitted (SIGMA F_0133). The HMI is plain
  HTTP: on a widened bind the token and the project cross the network unencrypted, so `sigma ui`
  refuses one with exit 1 unless `--insecure` accepts it, and warns each time. An SSH tunnel to
  a loopback HMI is the way to reach it from another machine ([tutorial](tutorial.md)).
- **A widened HMI opens and writes files only under one folder**: `--root <dir>`, else the folder
  that holds the project (the project folder itself when only the file system's root holds it).
  With neither, it does not start. The folder a request names, the file it exports to and the
  project's own `exports/` are checked with their links followed, and a path outside answers 400.
  The class library, in `~/.sigma/library`, is still read and written. On loopback there is no
  limit unless `--root` sets one.
- **Other sites are refused.** Independently of the token, a request from another
  site, or one that reached a loopback-bound server under a foreign host name, is refused with
  403.
- **The OPC UA server is anonymous and unencrypted, so it binds to loopback by default.**
  `OpcServerConfig.host` is `127.0.0.1` unless set; the simulation the HMI starts binds
  `sigma ui --opc-host`, a flag of its own because `--token` cannot protect it, and widening it
  warns every time. Each endpoint advertises the address it binds; a wildcard bind advertises
  `127.0.0.1` and the machine's name. `OpcServerConfig.security` replaces that endpoint with
  secured ones when a program asks for it; `sigma ui` does not.
- **SIGMA's OPC UA client connects only as it is told.** `OpcClient` takes an `OpcSecurity`
  with no default: `OpcSecurity.anonymous` appears in the source wherever a connection is
  meant to be unsecured. See [Connecting securely](#connecting-securely). A second `connect`
  replaces the session, closing the first and its subscriptions, and a subscription the server
  refuses to monitor is deleted before the error is thrown.
- **The browser never holds the model.** Every edit is a request; the server applies it as a
  pure function of the project, validates the result, and answers with the new project or an
  error, leaving the old one in place. The browser re-reads after every successful edit.
  A request that never reaches the server is reported in the error banner as
  `Server unreachable`, like any refusal; the simulation panel marks a status its poll could
  not renew as stale; and the toolbar shows *Monitoring* only once the event stream is open,
  saying so when the server refuses or closes it for good.

## Where every node is

`NodePaths` (in `core`) is the one definition of SIGMA's own tree, and `ScadaAddresses` (in
`core`) of the SCADA node ids; the server, the SCADA exports and the HMI all read them.

```scala mdoc:silent
import it.grypho.scala.sigma.dsl.*
import it.grypho.scala.sigma.core.behavior.{NodePaths, PlcBrand, RealSignal, ScadaAddresses, ScadaBlocks}
import it.grypho.scala.sigma.opc.{MapValueSource, OpcServer, OpcServerConfig, SigmaNamespace}
import it.grypho.scala.sigma.hmi.HmiServer
import it.grypho.scala.sigma.hmi.project.ProjectMutations
```

In SIGMA's namespace a unit sits under its controller, and a module under its equipment
module's path:

```scala mdoc
SigmaNamespace.NAMESPACE_URI
val unitPath = NodePaths.unit("PLC-1", "tank_cell", "TK-01")
NodePaths.cm(unitPath, "EM-01", "TT-01")
NodePaths.phaseParam(unitPath, "heat", "Setpoint")
```

When a value source stands behind the server, each unit also has `runtime/` — the PackML
state, the mode, one write-only command node per PackML command, each EM's state and every
parameter's value — and, when it has phases, its PackTags under `packml/Command`,
`packml/Status` and `packml/Admin`. Each interface's statuses sit under
`<controller>/interfaces/<block>/`.

A module's node is writable when the module is an output, except in a unit the value source
serves: there the node shows what the source computes and is read-only. A manual value, and the
switch between auto and manual, go through the module's SCADA block commands (`Val_ManIn`,
`Commands_ManIn`, `Commands_EnableManCmd`, `Commands_EnableAutoCmd`), as on a controller.

A SCADA block member gets the node id its controller's brand would give it:

```scala mdoc
val block = ScadaBlocks.toScadaName("PL1", "TK-01")
ScadaAddresses.nodeId(Some(PlcBrand.Siemens), "", "", block, "CM_TT_01")
ScadaAddresses.nodeId(Some(PlcBrand.Iec61131), "Device", ScadaAddresses.IecScadaGvl, block, "CM_TT_01")
ScadaAddresses.nodeId(Some(PlcBrand.Rockwell), "", "", block, "CM_TT_01")
```

The namespace is the one a controller's connection data names; failing that, Siemens's
`http://www.siemens.com/simatic-s7-opcua` for a Siemens controller, and a stated placeholder,
`urn:sigma:scada:<ID>`, for any other. What each block
contains is described under SCADA exports in [Code generation](generation.md).

## Value sources

`ValueSource` (in `signals`, re-exported by `core.behavior`) is the port the server reads and
writes through: `read`, `write`, and `subscribe`, which returns a handle to cancel; `readAll` and
`writeAll` take a set, the latter answering a `WriteResult` per tag. Each `subscribe` is a
subscription of its own. A cancelled one is given no further value, except one that another thread
is handing to its listener at the moment of the `cancel`. The server subscribes to every
bound node's value and routes every OPC UA write on a writable node to `write` — a
write of the node's value that the server accepted, and only that: a value of the wrong type is
answered `Bad_TypeMismatch` and never reaches the source, as a controller would refuse it too.

| Source | Module | Behind it |
|---|---|---|
| `MapValueSource` | `opc` | an in-memory map: tests, scripted scenarios |
| the simulation's run | `runtime` | every phased unit of a cell on one clock; see [Simulation](simulation.md) |
| `OpcValueSource` | `comm` | a controller's own OPC UA server, through an `OpcClient` and a tag-to-`NodeId` map; a set in one request |
| `ModbusValueSource` | `comm` | a Modbus TCP slave, a tag-to-register map in a chosen word order, polled for subscriptions, each given the current value first and then each change, a failing listener not stopping the poll; consecutive registers in one request |

A value is a `BoolSignal`, a `RealSignal` (a REAL), an `IntSignal` (a signed 32-bit DINT) or a
`TextSignal` (a `Str` parameter). `OpcValueSource` reads an Int32 node as an `IntSignal` and
writes one as an Int32. A pair of Modbus holding registers does not say what it holds, so the
register map does: `ModbusRegister.HoldingRegister` is a REAL, `ModbusRegister.HoldingDint` a
DINT, both two registers in the source's word order, and the two kinds at consecutive addresses
travel in one request.

`comm` (`sigma-comm`) depends on nothing but `signals`: a program that talks to a controller
without SIGMA's model takes it alone.

An address has one text form, the one AIACE's `CM_AC` contract gives an ACA's
configuration, with one renderer and one parser for each protocol. A Modbus address is
`<register>:<address>`, zero-based (`HoldingDint:102`): `ModbusRegister.render` and
`ModbusRegister.parse`, in `signals`. A `HoldingRegister` or `HoldingDint` value takes two
registers, so its address is at most 65534; a coil's or a discrete input's, 65535. An OPC UA address is a `NodeId`'s text without its
namespace index (`s=Cell1.UF1.AC01.Input1_Value`, or `i=`, `g=`, `b=`): `OpcAddress.render` and
`OpcAddress.parse`, in `comm`. The parser takes the index the PLC's namespace URI resolves to
on its server, and refuses `ns=` and `nsu=`; after `s=` the identifier is taken verbatim. Each
parser refuses a malformed text, quoting it.

```scala mdoc
val values = new MapValueSource()
val watch = values.subscribe(Tag("TT-01"), v => println(s"TT-01 is now $v"))
values.write(Tag("TT-01"), RealSignal(21.5f))
values.read(Tag("TT-01"))
watch.cancel()
```

Runtime values are named per unit, `<cell>/<unit>/<name>`, so one source can serve every unit;
field tags keep their plain name. A soft PLC's source maps only the tags it is given: a tag
absent from its map reads nothing and writes nowhere. Building that map from a running
OpenPLC or CODESYS is the runbooks' Step 5 and Step 7.

## Connecting securely

A controller's server usually wants a signed or encrypted channel, a trusted client
certificate and a user. `OpcSecurity` says all of it: a security policy (`None`,
`Basic256Sha256`, `Aes128_Sha256_RsaOaep` or `Aes256_Sha256_RsaPss`), a mode (`Sign` or
`SignAndEncrypt`), an identity (anonymous, a user name, or an X.509 certificate) and the PKI
directory the client keeps its certificates in.

```scala mdoc:compile-only
import it.grypho.scala.sigma.comm.{OpcClient, OpcIdentity, OpcPki, OpcSecurity}
import org.eclipse.milo.opcua.stack.core.security.SecurityPolicy
import org.eclipse.milo.opcua.stack.core.types.enumerated.MessageSecurityMode
import java.nio.file.Paths

val pki = new OpcPki(Paths.get("pki"), "key store password".toCharArray)
val security = OpcSecurity(
  SecurityPolicy.Basic256Sha256, MessageSecurityMode.SignAndEncrypt,
  OpcIdentity.UserName("operator", "password".toCharArray), Some(pki)
)
// Made on first use, kept after: the thumbprint to trust on the PLC.
security.ownCertificate.foreach(c => println(s"trust ${c.thumbprint} on the PLC"))
val client = new OpcClient("opc.tcp://plc-01:4840", security)
```

- **The client's certificate** is made the first time it is needed, in `pki/own/client.pfx`,
  with `pki/own/client.der` beside it to load into the PLC's trust list. It is kept: trusting
  it once is enough. On Linux and macOS only the account that made `client.pfx` can read it.
- **A server the client does not trust is refused**, never retried: `connect` throws
  `ServerCertificateRefused` with the certificate's subject and SHA-1 thumbprint, and the
  certificate lands in `pki/rejected/`. Compare the thumbprint with the PLC's and call
  `pki.trustRejected(thumbprint)`; the next `connect` succeeds.
- **An endpoint the server does not offer** throws `EndpointNotOffered`, listing every
  policy, mode and token type it does offer. A refused user or certificate throws
  `IdentityRefused`.
- **The secrets are the caller's.** The key store password and the user's password are handed
  in; `comm` writes neither down. A user name or certificate is sent only over a secured
  channel, and the deprecated `Basic128Rsa15` and `Basic256` policies are refused.

`OpcServer` takes the same PKI directory for its own optional security
(`OpcServerConfig(security = Some(ServerSecurity(...)))`): secured endpoints, users and
accepted user certificates, a client accepted only once its certificate is in the trust list.
It is a bench for clients like the ACA; the simulation `sigma ui` starts stays anonymous on
loopback.

## Serving a project

A project with one heater, to serve:

```scala mdoc:silent
val tt = Tag("TT-01")
val ht = Tag("HT-01")

val project = sigmaProject(cells = Vector(
  processCell("tank_cell", "Hot-water tank")(
    processUnit("TK-01", "Tank")(
      conditions(),
      equipment(equipmentModule("EM-01", "Heater")(
        controls(ai(tt, "Water temperature"), dOut(ht, "Heater element")),
        states(state("off")(command(cm(ht), "stop")), state("heating")(command(cm(ht), "start")))
      )),
      phases(stateMachine)(phase("heat")(execute(device(emRef("EM-01"), stateRef("heating")))))
    )
  )
))
```

The server's life is `start`, `loadProject`, `stop`. Port `0` asks the operating system for a
free one, read back from `boundPort` or `endpointUrl`:

```scala mdoc:compile-only
val source = new MapValueSource()
val server = new OpcServer(OpcServerConfig(host = "127.0.0.1", port = 0))
server.start()
try
  server.loadProject(project, source)
  println(s"serving ${server.endpointUrl}")
finally server.stop()
```

`loadProject(project)` without a source publishes the tree with no runtime values;
`loadProject(project, source, units)` binds only the `(cell, unit)` pairs given. Every form
flattens the project first, builds SIGMA's namespace, and starts one SCADA namespace per
namespace URI the project's controllers publish in. A second `loadProject` replaces the first:
the namespaces it started are shut down before the new ones start, so a reloaded simulation's
nodes read and write the new run only. `stop` waits, for up to three seconds,
until the port is free again, so a stop and a start on one port are safe.

## The browser HMI

`sigma ui <project-folder>` serves the HMI on `http://127.0.0.1:8080`. In a program the same
server is `HmiServer`:

```scala mdoc:compile-only
val hmi = new HmiServer(project, port = 0)
hmi.start()
println(s"HMI at ${hmi.url}")
hmi.stop()
```

**Binding and security.** The HTTP server binds `--host` (default `127.0.0.1`; a wider one needs
`--insecure`). In a program, `HmiServer` takes the same limit as `root`: a wider `host` with no
project and no `root` is refused at construction, and so is one without an `authToken`. The data and
mutation contexts — `/api/project`, `/api/sim`, `/api/events`, `/api/write`, `/api/library`,
`/api/layout`, `/api/pid` — pass two filters; the page shell (`/`, `/sigma-ui/…`) passes
neither, carrying no data.

- The origin check runs on every bind, before the token. On a loopback bind a request whose
  `Host` is not `127.0.0.1`, `localhost` or `[::1]` is refused, which stops DNS rebinding. On any
  bind a `POST`, `PUT` or `DELETE` whose `Origin` is another site is refused. Both answer 403.
  Scripts and the CLI send no `Origin`, so only the `Host` rule applies to them: address the
  server as `127.0.0.1` or `localhost`.
- The token (`--token <value>`, else `SIGMA_TOKEN`, else generated) is compared in constant
  time; a missing or wrong one answers 401. A script sends it as the `X-Sigma-Token` header. A
  browser opens `/?token=<value>` once (`sigma ui` prints that URL): the shell sets it as an `HttpOnly`,
  `SameSite=Strict` cookie named `sigma_token_<port>` and redirects to `/`, and the HMI's own
  calls, its live stream included, carry it. A wrong `?token=` answers 401.
- A request body over 32 MiB — 64 MiB for the P&ID image upload — answers 413, naming the
  limit; a declared `Content-Length` over it is refused before the body is read. A project of
  some 14,000 control modules fits the first. A refused or interrupted image upload keeps the
  current image; a complete one replaces it, whatever its type.
- `sigma ui` drops a request that has not fully arrived, headers and body, within 120 s. The
  64 MiB image upload needs some 4.5 Mbit/s for that; on a slower link, start the JVM with
  `-Dsun.net.httpserver.maxReqTime=<seconds>`. The live stream is not affected, as a request
  with no body is complete when its headers are. Requests are handled on at most 64 threads,
  16 of them for the live streams. A request beyond them waits, so a slow client can no
  longer take a thread for as long as it likes. At most 256 connections stay open, idle ones
  included; another is closed at once (`-Djdk.httpserver.maxConnections=<n>` changes it). The JDK
  reads both properties once for every server in the JVM, so `HmiApi` sets neither by itself: an
  embedding application calls `HmiApi.limitRequests()` before its first server, or sets its own.
- A request that fails inside the server is logged with its path and never its query, which can
  carry the token.
- Every response, the shell's included, forbids framing (`X-Frame-Options: DENY`,
  `frame-ancestors 'none'`), so another site cannot frame the HMI and click through it. Its
  `Content-Security-Policy` admits only this server's own scripts; inline styles are allowed.
  The P&ID image is served sandboxed: opened directly, an uploaded SVG's script does not run.

**What it edits.** The whole project: cells, units and equipment modules, inner EMs, control
modules and their configuration, parameters, the condition catalog, states and their commands
and child states, each phase's device statuses, unit, EM and cell classes and their bindings,
the library, controllers and their connection data, interfaces and device interfaces, the I/O
map (with CSV import and export), the P&ID layout, and scenarios. The I/O map has a row per
controller and tag, since a tag names one point per controller, each graded in its own
controller's PLC notation; its sheet's columns are `controller,tag,address,unchecked`, and a
sheet without the controller column is still read, each tag going to the one controller it is a
signal of (a tag on several controllers must be named). Renaming a controller, or a cell that
is its own, and running a cell or unit on another controller take its addresses along. It
opens, saves and exports
project folders, generates any platform into `exports/`, and reads an edited phase file back
with a preview of what it would change.

**Watching values.** `/api/events` is a server-sent event stream of every readable node in
SIGMA's namespace, through one OPC UA subscription. Starting, stopping or reloading a
simulation, a reload that fails included, ends every open stream; the browser reconnects and
subscribes to the nodes the run has now. With nothing connected, no simulation running and no
external endpoint, it answers 204: the browser stops asking, and the page says that live values
stopped. A page opened while a simulation runs starts watching it by itself. At most 16 streams are open at once, each holding a thread and a subscription; another
answers 503. A stream holds at most 4096 unsent frames: a client that stops reading (a suspended
laptop, a stuck proxy) has its stream ended and its connection closed rather than the server's
memory filled and a thread held, and reconnects when it reads again. `POST /api/write` with
`nodeId=ns=<n>;s=<path>&value=<v>` writes one node, the value coerced to the node's type; with nothing connected it answers 409. The
browser treats any answer but success as a refusal and shows its reason: a refused parameter
keeps what was typed, a refused force is not marked, and a PackML command or mode whose first
write is refused does not send its change request.
`HmiServer` can watch an external endpoint given as `opcEndpointUrl`; `sigma ui` does not pass
one, so from the command line the live view shows the HMI's own simulation. An HMI that watches
an external endpoint refuses `POST /api/sim/start`, naming the endpoint: its one OPC UA client
would read and write that endpoint, not the simulation (SIGMA F_0134).

## Running a simulation and injecting signals

`POST /api/sim/start` with a cell and a starting phase per unit builds a run of every phased
unit of the cell, starts an OPC UA server on the HMI's simulation endpoint
(`opc.tcp://127.0.0.1:4840/sigma`, the host `--opc-host` when given) bound to those units, connects the HMI to it, and starts the
clock. Only one run exists at a time. When that endpoint's port is taken, the start answers 400,
naming the address and the system's reason.

| Route | Does |
|---|---|
| `GET /api/sim[?unit=U]` | one unit's status: phase, PackML state, mode, EM states, condition truths, timeline, parameters |
| `POST /api/sim/start`, `/stop` | build and start the run, or tear it down |
| `POST /api/sim/inject` | `{"tag", "value"}`: a field signal, seen by every unit of the run |
| `POST /api/sim/pause`, `/resume`, `/step` | stop the clock, restart it, or advance exactly one tick |
| `POST /api/sim/reload` | rebuild from the edited project, keeping signals, states and parameters; a reload that fails leaves the old run going, paused or running as it was |
| `POST /api/sim/record` | turn the injections made so far into a scenario, returned rather than saved; refused after more than 10,000, or once the run was reloaded |

A reload is offered, never applied by itself: the status reports `modelChanged` when the
project has been edited since the run started. A signal received from a controller in another
cell, or from a device, has no producer in the run; the status lists it under its received
name, to be injected by hand.

## The Project REST API

Every mutation goes through `ProjectMutations`, the one mutation layer the REST API and the REPL
share: a pure function from a project to `Either[String, SigmaProject]`, whose result has passed
validation. On `Right` the API answers 200 with the new project; on `Left`, 400 with
`{"error": …}`, and the project in memory is untouched. A body that does not decode is a 400 too,
saying what is missing and where. A 500 is a failure of the server's own: it changes nothing
either, and its detail is in the server's log, not in the answer.

```scala mdoc
val fresh = ProjectMutations.newProject()
val withEm = ProjectMutations.addEm(fresh, "cell_01", "U-01", "EM-01", "Heater")
val withCm = withEm.flatMap(ProjectMutations.addCm(_, "cell_01", "U-01", "EM-01", "DO", "HT-01", "Heater element"))
withCm.isRight
withCm.flatMap(ProjectMutations.addCm(_, "cell_01", "U-01", "EM-01", "AI", "HT-01", "Again")).swap.toOption
withCm.flatMap(ProjectMutations.addCm(_, "cell_01", "U-01", "EM-01", "XY", "TT-01", "Unknown")).swap.toOption
```

The gate every mutation passes runs the cell, class-catalog, override and controller checks.
Scenarios are checked only by the mutations that can strand one: renaming a cell or a unit
repoints the scenarios and interface members that name it, renaming a phase the scenarios that
start in it, and each then checks the scenarios. An edit
addressed to a class-bound unit's structure is routed to its class rather than refused, so
every instance changes with it.

## `hmi-core` and `hmi-frontend`

`hmi-core` is cross-built for the JVM and Scala.js. It holds the request and response types of
every route, so the server and the browser cannot disagree about a field, and pure helpers
the browser runs itself, such as what each device is commanded to do in a selected phase
state. It cannot see `core`, which is JVM-only, so the PackML state and command lists are
copied there — the only copies — and a JVM test pins them to the registries.

`hmi-frontend` is a Laminar application compiled to one JavaScript bundle, which the server
hands out under `/sigma-ui/`. Its views edit through the REST API and read every list — a
controller's signals, an interface's resolved members — from the server, never by walking the
model a second time in the browser. Its tests render the views under jsdom (`sbt uiTest`), and
a guard pins the bundle's string literals (`checkUiLiterals`); see the
[developer guide](developer.md).

## See also

- [Simulation](simulation.md) — the run behind the simulation's server.
- [Code generation](generation.md) — the SCADA blocks and the exports that address them.
- [Runbooks](runbooks/index.md) — the generated code on a soft PLC, and its value source.
- [Architecture](architecture.md) — where these modules sit.
