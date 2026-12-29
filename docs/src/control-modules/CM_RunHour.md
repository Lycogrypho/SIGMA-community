---
title: CM_RunHour
parent: Control modules
nav_order: 5
---

<img src="../logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# SIGMA Control Module Specification — CM_RunHour (Operating-Hours Meter)

---

## 0. Metadata

| Field | Value |
|---|---|
| Type code | `CM_RunHour` |
| Full name | Operating-Hours Meter |
| Category | primitive, internal (SIGMA F_0010) |
| Signal direction | none — internal |
| Physical channels | none |
| Command channels | none (an EM state resets it) |
| Feedback channels | none |
| Alarm classes present | maintenance due ✔ (only with an interval) |
| SIGMA `CmType` | `RunHour` |
| Depends on ticks | `Tick_1s` (one second of running time) |
| Wired from | `Config_TriggerState`: a state of the module's own EM → `Val_Input` |

---

## 1. Overview

Counts how long a piece of equipment runs: one second for every second its equipment module
spends in the state named by `Config_TriggerState`. It reads in hours (`Val_Eff`), keeps its
count through a warm restart, and raises a maintenance alarm when the hours reach
`Config_MaintInterval`. Place it in the EM of the pump, agitator or fan whose running state it
counts — the trigger names a state of *that* EM.

## 2. Functional description

### 2.1 How the count moves

| Influencing variable | Reset | Running | Not running |
|---|:---:|:---:|:---:|
| `Commands_Reset` | 1 | 0 | 0 |
| `Val_Input` (EM in the trigger state) | – | 1 | 0 |
| `Tick_1s` | – | 1 | – |
| **→ `Val_Seconds`** | **0** (then +1 if running) | **+1** | **unchanged** |

`Val_Eff` is `Val_Seconds / 3600.0`, in hours.

### 2.2 Maintenance alarm

| Influencing variable | Idle | Due | Acknowledged |
|---|:---:|:---:|:---:|
| `Config_MaintInterval` | 0 or not reached | > 0, reached | > 0, reached |
| `Config_AlmOn` | – | 1 | 1 |
| `Commands_AlmAck` (rising edge) | – | – | 1 |
| **→ Event** | no alarm | **`Fault_AlmMaint`, `Fault_AlmNotAckd`** | **`Fault_AlmNotAckd` cleared** |

The alarm goes when its cause does — a reset after the service — so there is no clear.

## 3. Operator / faceplate interface

- **Editable configuration:** `Config_MaintInterval`, `Config_AlmOn`, and the trigger state.
- **Operator commands:** reset (after a service), acknowledge.
- **Displayed:** `Val_Eff` (hours), `Status_MaintDue`, `Fault_AlmMaint`.
- **From EM logic:** `reset`, commanded by a state, holds the count at zero while the state lasts.

---

## 4. Data structure — UDT `CM_RunHour`

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Config_Tag` | `STRING` | project | — | SIGMA `Tag` |
| `Config_Desc` | `STRING` | project | — | SIGMA `description` |
| `Config_ChannelAddr` | `STRING` | project | `''` | none: an internal module has no channel |
| `Config_Unit` | `STRING` | project | `'h'` | |
| `Config_MaintInterval` | `DINT` | HMI | `0` | hours between services, a whole number; `0` = no alarm |
| `Config_AlmOn` | `BOOL` | HMI | `TRUE` | maintenance alarm enabled |
| `Config_AlmClass` | `INT` | HMI | `1` | |
| `Status_MaintDue` | `BOOL` | FB | `FALSE` | the interval is reached |
| `Commands_Reset` | `BOOL` | EM state / SCADA | `FALSE` | level: zeroes the count, then clears itself |
| `Commands_AlmAck` | `BOOL` | SCADA | `FALSE` | edge: acknowledges the alarm |
| `Val_Input` | `BOOL` | generated wiring | `FALSE` | `(EM.State = <trigger index>)` |
| `Val_Seconds` | `DINT` | FB | `0` | running time; 68 years before it overflows |
| `Val_Eff` | `REAL` | FB | `0.0` | hours: what conditions, the SCADA and OPC read |
| `Fault_AlmMaint` | `BOOL` | FB | `FALSE` | maintenance due |
| `Fault_AlmNotAckd` | `BOOL` | FB | `FALSE` | not yet acknowledged |
| `Prev_AlmAck` | `BOOL` | FB | `FALSE` | edge bookkeeping |

The text field `Config_TriggerState` is design-time: the generator turns it into the wiring
statement and `Validate` refuses one naming no state of the module's EM. It is not a record
member (SIGMA DesignNotes §5.63).

## 6. Processing function block `FB_CM_RunHour`

```iecst
FUNCTION_BLOCK FB_CM_RunHour
VAR_IN_OUT rec : CM_RunHour; END_VAR
VAR_INPUT  Tick_1s : BOOL; END_VAR
VAR        AckEdge : BOOL; END_VAR

AckEdge := rec.Commands_AlmAck AND NOT rec.Prev_AlmAck;
IF rec.Commands_Reset THEN rec.Val_Seconds := 0; rec.Commands_Reset := FALSE; END_IF;
IF rec.Val_Input AND Tick_1s THEN rec.Val_Seconds := rec.Val_Seconds + 1; END_IF;
rec.Val_Eff := DINT_TO_REAL(rec.Val_Seconds) / 3600.0;
rec.Status_MaintDue := (rec.Config_MaintInterval > 0) AND (rec.Val_Seconds / 3600 >= rec.Config_MaintInterval);
(* the alarm latches Fault_AlmNotAckd on its rising edge; AckEdge clears it *)
rec.Prev_AlmAck := rec.Commands_AlmAck;
```

The maintenance check compares whole hours run. IEC 61131-3 integer division truncates, so the
alarm is never early; and no interval overflows, as `Config_MaintInterval * 3600` would above
596 523 h. On a platform that rounds an integer quotient (Logix), subtract the remainder first.

## 11. Generated wiring and placement

Before the FB call, in the type's scan program:

```iecst
RH_01.Val_Input := (EM_01.State = 1);  (* Config_TriggerState 'Running' *)
FB_RH_01(rec := RH_01, Tick_1s := Tick_1s);
```

The scan runs after the input scans and before the output scans (`CmType.scanOrder`). The EM's
`State` is read as the SCADA copy reads it, the EM named with its unit `U-01` (SIGMA F_0110).
A state that commands the module `reset` writes `RH_01.Commands_Reset := TRUE;` in the EM block.

## 12. Simulation

`runtime.Accumulators` steps it once a simulated second: reset, then one second while the EM's
active state — or its first, while none is assigned — is the trigger. The value is written to the
module's signal, in hours. `cm/<tag>/reset` resets it at once.
