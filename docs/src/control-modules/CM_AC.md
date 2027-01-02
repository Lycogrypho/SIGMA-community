---
title: CM_AC
parent: Control modules
nav_order: 8
---

<img src="../logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# SIGMA Control Module Specification — CM_AC (Advanced Controller)

---

## 0. Metadata

| Field | Value |
|---|---|
| Type code | `CM_AC` |
| Full name | Advanced Controller |
| Category | primitive, internal (SIGMA F_0095) |
| Signal direction | none — internal |
| Physical channels | none |
| SIGMA `CmType` | `AC` |
| Reads | up to 5 analog input modules (`CM_AI`) of its unit |
| Drives | up to 5 analog output modules (`CM_AO`) of its unit |
| Runs on | an ACA: an advanced-control application, on an edge device |
| Contract | the installed `CM_AC` contract, if any (§3) |

## 1. Overview

A `CM_AC` is a controller whose algorithm (a model-predictive controller, a PID with
autotuning, …) runs outside the PLC, in an **ACA** — an advanced-control application on an edge
device. The PLC keeps the safety: it scales and range-checks the inputs,
clamps, rate-limits and dead-bands what the ACA asks for, and falls back to the EM's own commands
whenever the ACA is absent, refused or stale.

SIGMA models the controller and its ACA, generates its PLC record and logic in every backend
(§11), simulates it as that logic runs (§12), and places its record in the SCADA blocks and the
simulation panel (§13). The commercial backends also write each ACA's configuration file.

## 2. Configuration

Everything below is design time, stored in the project and edited in the HMI's inspector.

| Field | Meaning |
|---|---|
| identity | a UUID, made when the controller is created and kept by every edit, rename and move; a copy gets a new one. The ACA keys the controller's learned state by it. |
| kind | a controller kind the installed contract offers, with its schema's version; the inspector offers them. Without a contract, any name |
| ACA | the ACA instance that runs it, declared in the project |
| sample time | `ts`, in seconds; the PLC is the clock |
| inputs | alias, the AI it reads, unit, role (`measured`; `disturbance` is reserved), initial range |
| controlled variables | alias, unit, a linear combination of inputs (`dP = PT1 − PT2`), role (`setpoint`, `upper`, `lower`, `within`), initial range, and a limit's initial learning limits: an `upper` CV's upper one, a `lower` CV's lower one, a `within` CV's either or both (a side without one is unbounded) |
| outputs | alias, the AO it drives, unit, initial range, rate limit (per second, 0 for none), the band Learn's excitation stays in, dead-band |
| parameters | the kind's engineered parameters and its tuned ones' starting values (the ACA keeps a tuning across reloads), each a number or a text (a flag is 0 or 1); a member's is named for it, `gain_<output>` |
| hypothesis | the name of a file beside the ACA's configuration, for a kind that takes one (the contract says which). SIGMA names it; the file is the engineer's, placed on the ACA's host |

The ranges, rates, bands and learning limits are **initial values of PLC parameters**: once
commissioned, the PLC holds the truth.

### Class instances

A `CM_AC` of an EM class names the class's slots; each instance reads and drives its own
modules. Each instance's identity is derived from the class's and its unit-scoped name
(`<cell>/<unit>/<tag>`), so a multi-unit cell has one controller per unit and every flattening
gives the same identities. Renaming the cell, the unit or the bound tag therefore gives the
instance a new identity.

## 3. Validation

Both gates — every edit, and `sigma validate` — refuse, naming the controller:

- more than 5 inputs, CVs or outputs, or no output at all;
- an alias that is not an identifier (a letter, then letters, digits or `_`), a reserved word of
  the contract's expression language, or one used twice across the three lists;
- a hypothesis that is not a plain file name: blank, padded with spaces, `.` or `..`, or a path;
- a sample time that is not a whole number of seconds: the PLC paces a `CM_AC` on its one-second
  tick;
- what the installed contract's kinds refuse: a kind or a version it does not offer, a missing
  or unexpected hypothesis, a sample time below the kind's least, a role, a parameter or a value
  the kind does not take, and each kind's own rules, with the contract's own message;
- a CV combining no input, or one that is none of its inputs; a learning limit on a setpoint, on
  the side a one-limit CV does not bound, or a `within` CV's lower one not below its upper one;
- an input reading anything but an AI of its unit, an output driving anything but an AO of it;
- an empty range or learn band, a learn band leaving its range, a negative rate or dead-band;
- a kind left blank, a kind version below 1, a sample time not above 0;
- an ACA the project does not declare;
- an AO driven by two controllers — an output with two masters has none;
- two controllers with one identity;
- an EM state handing an AO to a controller that is not a `CM_AC` of the same EM, to an output
  the controller does not have, or to one driving another AO; handing over anything but an AO;
  a fallback that is not a literal or a `Real` parameter of the EM (§6);
- a command to the controller whose action is no member path of the contract, names a CV it does
  not have or a member the CV's role does not read, or carries a value the path does not take (§7).

The kinds, their parameters, the roles and the reserved words are read from the installed
contract, never restated by SIGMA. A parameter the contract gives no default is optional, and is
written only when it is set.

An installation without a contract checks none of this: a `CM_AC` validates with its kind
and parameters as written, and its PLC record carries contract major 0, which an ACA refuses.
While a project runs a `CM_AC`, every `generate` run says so in one line beside the files it
writes (`NOTE: No AIACE contract is installed: …`), and the HMI shows the same line in a banner
above the workspace.

## 4. ACAs

The project declares its ACA instances (`acas`), each a name and a description. The navigator's
**ACAs** region lists them with the controllers each runs; renaming one repoints them, and
removing one is refused while any names it.

## 5. In the DSL

```scala
advancedController(Tag("AC-01"), "Level control", AcConfig(
  identity = AcId.random(), kind = "my-kind", aca = "edge-1",
  inputs  = Vector(AcInput("L", CmRef(Tag("LT-01")), "%")),
  cvs     = Vector(AcCv("Lv", "%", Map("L" -> 1.0), AcCvRole.Upper, learnUpper = Some(0.5))),
  outputs = Vector(AcOutput("S", CmRef(Tag("SC-01")), "%"))))
```

with `acas = Vector(AcaInstance("edge-1", "Formulation edge PC"))` on the project.

## 6. Handing an AO to the controller

An EM state hands an AO to one of the controller's outputs, naming what the AO takes while the
controller is inactive: a literal or a `Real` parameter of the EM. The controller is a module of
the same EM, and the output the one that drives this AO.

```scala
state("auto")(command(cm(Tag("SC-01")), "set", cmdAc(cm(Tag("AC-01")), "S", 0.0)))
state("hold")(command(cm(Tag("SC-01")), "set", cmdAc(cm(Tag("AC-01")), "S", "holdSpeed")))
```

In the state matrix the cell reads `set=AC-01.S else 0`. While the controller is active, the AO
takes the output's applied value. While it is not (mode Off, station Manual, a stale or refused
ACA, a checksum or contract mismatch, a download not yet answered), the AO takes the fallback;
the applied value tracks the AO meanwhile, so the return is bumpless. A guard on the command
still wins: while it fails, the AO is commanded 0, as any guarded AO. A state that does not hand
the AO over commands it as ever.

## 7. Commanding the controller

An EM state commands its controller by the contract's member path; the value is a literal or a
parameter of the EM.

| Action | Value | Writes |
|---|---|---|
| `mode` | a contract code: 0 off, 1 learn, 2 control, 3 hybrid; or a `Real` parameter | `Mode` |
| `station` | 0 auto, 1 manual; or a `Real` parameter | `Station` |
| `excitation.allowed`, `adaptation.allowed` | 0 or 1, or a `Bool` parameter | the permission |
| `autotune.request` | none | one request on entering the state |
| `restore.request` | the version to restore, 0 the best; or a `Real` parameter | the version, then one request |
| `cv.<alias>.setpoint`, `.limit`, `.lower`, `.upper` | a number or a `Real` parameter | the member the CV's role reads: a setpoint CV's `setpoint`, an upper or lower CV's `limit`, a within CV's `lower` and `upper` |

```scala
state("auto")(
  command(cm(Tag("AC-01")), "mode", cmdLiteral(2)),
  command(cm(Tag("AC-01")), "station", cmdLiteral(0)),
  command(cm(Tag("AC-01")), "cv.Lv.limit", cmdParam("levelMax")),
  command(cm(Tag("SC-01")), "set", cmdAc(cm(Tag("AC-01")), "S", 0.0)))
```

In the state matrix: `mode=2`, `autotune.request`, `cv.Lv.limit=levelMax`. A request is held
while its state lasts and cleared in the EM's other states, so entering the state again is a new
request. A mode, a station, a version or a CV's value stays as written when the state ends, until
another state writes it. A command's guards gate it: while one fails, a permission and a request
are withdrawn, and a value is kept.

## 11. Generation

Every backend writes the controller, Structured Text and the commercial dialects alike: one flat record per controller,
scalar members per input, CV and output slot (five each); its initial values and the
configuration's checksum set at download; its inputs, CVs and AO values wired before its call, on
the one-second tick; the EM states' commands to it (§7) and their hand-overs of an AO (§6). The
checksum is the one the ACA's configuration carries, the controller named `<cell>/<unit>/<tag>` on
the PLC its unit runs on, whatever controller the backend lays the unit out under. Its SCADA rows are copied to and from the record as every module's are
(§13).

## 12. Simulation

A cell's run scans each controller as the generated logic does, once a tick, after its EM's
state has written it: the commands' edges, pacing on the run's one-second clock, the range checks,
the ACA's freshness and contract, the outputs clamped, dead-banded and rate-limited while active
and tracking their AOs while not, the staged edit. An AO handed to the controller takes its
applied value while it is active and the fallback while not. Its faults are the record's own, and
can be forced as any module's.

The record starts as a download leaves it, its checksum the generated one, and is read and
written through the run under `<cell>/<unit>/ac/<tag>/<member>`, each member typed as the record
types it (a DINT an integer, a BOOL a flag): there an ACA, or a test standing in for one, writes
its targets, heartbeat and answers. With no ACA the controller goes stale after
`Config_StaleCycles` × `ts` seconds, and its AOs take their fallback. The simulation's OPC server
serves the same record at the SCADA blocks' addresses (§13).

## 13. SCADA and the faceplate

The controller's record is in its unit's SCADA blocks, under the names `CM_<tag>_<member>`, typed
as the record types each member (a DINT an `Int`, a BOOL a `Bool`, a REAL a `Real`), for the
input, CV and output slots its configuration uses. These are the addresses the ACA reaches too:
one place for the SCADA, the ACA and the simulation.

| Block | Members |
|---|---|
| the one the SCADA reads (`<CTRL>_SCADA_<unit>`) | `CM_<tag>`, which is `Status_Active`; its faults; every member with a contract address the PLC writes — the configuration's checksum, the parameter set and its revision, the heartbeat and cycle, the mode, station, permissions and requests, the inputs, the CVs' setpoints and limits, the outputs' applied values |
| the one the SCADA writes (`SCADA_<CTRL>_<unit>`) | the members the ACA writes — its heartbeat, cycle and contract, its status, versions, answers and events, the outputs' targets; the staged edit `Edit_*` of each parameter in use, and `ParamApply`; `AlmAck` |

The mode, the station, the permissions and the requests are its EM states' (§7), never the
SCADA's. A change to the staged edit or its apply is an authorised operator's, signed with an
audit-trail record: every SCADA tag export marks those members with `SIGMA:SIGNED`, and how the
product enforces the signature is the integrator's.

## 14. How the ACA reaches the controller

The ACA reads and writes the record at the SCADA blocks' OPC UA addresses (§13), on the
controller's own server or, pointed at its endpoint, on the simulation's server, which serves
every address. The commercial backends write the ACA's configuration file from what follows; it
holds no secret, since a credential is a keystore reference.

Each controller's connection data says how the ACA reaches it (project format 26): an OPC UA
security policy (`None`, `Basic256Sha256`, `Aes128_Sha256_RsaOaep`, `Aes256_Sha256_RsaPss`), a
mode (`None`, `Sign`, `SignAndEncrypt`) and an identity (`anonymous`, `user` with its name,
`certificate`). Unset, they are `Basic256Sha256`, `SignAndEncrypt` and a certificate; under policy
`None`, mode `None` and anonymous. Validation refuses an unknown name, mode `None` with any policy
but `None` (or the reverse), a user or a certificate over policy `None`, a user without a name and
a name under another identity, each naming the controller. A controller with
neither an OPC UA endpoint nor an address is refused, by name. The PLC entries are OPC UA only:
the SCADA blocks have no Modbus addresses.

In a simulation, the SCADA blocks' members read and write the run's record (§12), so an ACA, or a
test standing in for one, can run against the simulation's OPC server at the plant's addresses.

The simulation panel shows a faceplate for each controller of the viewed unit: whether the ACA
drives the outputs, the mode and station commanded and those the ACA reports, its phase, refusal
and readiness, the model and best versions with their fitness, the autotune and restore requests
with their answers, the last event, and the faults. An action taken from the ACA's own page
(event 18) is called out until it is acknowledged. Every code is shown by its name in the
contract.

The fault `ModelUnasked` says that the model changed with nothing from the PLC to explain it, and
stays until it is acknowledged. A change is explained by an autotune or a restore answered, by learn
or hybrid mode, by the PLC's own parameter edit (event 19), and by a tuning (event 12) while
adaptation is allowed.
