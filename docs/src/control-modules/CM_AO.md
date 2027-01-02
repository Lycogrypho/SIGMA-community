---
title: CM_AO
parent: Control modules
nav_order: 4
---

<img src="../logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# SIGMA Control Module Specification — CM_AO (Generic ISA-88 Analog Output Control Module)

> Re-cast onto `_TEMPLATE.md` (M11a). Architecture: one `CM_AO` UDT per module (the single source of
> truth), processed once per scan by the reusable `FB_CM_AO`. See SIGMA §5.6 of `SIGMA DesignNotes.md` for the design
> rationale.

---

## 0. Metadata

| Field | Value |
|---|---|
| Type code | `CM_AO` |
| Full name | Generic ISA-88 Analog Output Control Module |
| Category | primitive |
| Signal direction | output |
| Physical channels | 1 × REAL output (`Val_Act → %Q`) |
| Command channels | auto setpoint (phase logic) + manual setpoint (faceplate) |
| Feedback channels | none |
| Alarm classes present | Range alarm ✔ · Diagnostic alarm ✔ |
| SIGMA `CmType` | `AO` |
| Depends on ticks | none (no timer) |

---

## 1. Overview  *(narrative — documentation)*

An Analog Output control module drives a single real-valued actuator — a control valve, a
variable-speed drive, a proportional solenoid, a 4–20 mA loop — from either an **automatic**
setpoint (written by the phase logic) or a **manual** setpoint (entered by the operator on the
faceplate). It adds enable/disable, configurable linear or logarithmic scaling from engineering
units to raw output range, a range alarm when the commanded value exceeds its engineering limits,
and a diagnostic alarm driven by an external hardware signal. It has **no alarm delay** — both
alarms latch immediately on trigger.

Two modes serve different commissioning needs. In **simulation mode** the phase logic continues to
run and write automatic setpoints, but the physical output receives a user-set `Val_Sim` (in
engineering units, scaled as normal) instead of the commanded value — the actuator is frozen at
`Val_Sim` while the sequence can be fully exercised. In **manual mode** the operator directly sets
the output through `Val_ManIn`, bypassing the phase logic and observing the actuator's real
response.

## 2. Functional description  *(narrative — documentation)*

### 2.1 How `Val_Act` is produced

| Influencing variable | Disabled | Interlocked | Simulation | Auto | Manual |
|---|:---:|:---:|:---:|:---:|:---:|
| `Status_Enabled` | 0 | 1 | 1 | 1 | 1 |
| `Val_Interlock` | – | 1 | 0 | 0 | 0 |
| `Status_SimEnabled` | – | – | 1 | 0 | 0 |
| `Status_Auto` | – | – | – | 1 | 0 |
| **→ `Val_Eff`** | **0.0** | **0.0** | **`Val_Sim`** | **`Val_AutoIn`** | **`Val_ManIn`** |
| **→ `Val_Act`** | **0.0** | **0.0** | **`scale(Val_Eff)`** | **`scale(Val_Eff)`** | **`scale(Val_Eff)`** |

> _`scale()` maps `Val_Eff` from engineering range [`Config_Min`, `Config_Max`] to raw output range
> [`Config_MinOut`, `Config_MaxOut`]. `Config_LinearScale = TRUE` selects linear interpolation;
> `FALSE` selects logarithmic, which gives `Config_MinOut` when `Val_Eff` or `Config_Min` is 0 or
> less. Disabled or interlocked, `Val_Act` is `0.0` directly, bypassing scaling._

### 2.2 Range alarm

| Influencing variable | Idle | Trigger | Held | Auto-reset | Disabled |
|---|:---:|:---:|:---:|:---:|:---:|
| `Status_Enabled` | 1 | 1 | 1 | 1 | 0 |
| `Config_AlmOn` | – | 1 | – | – | – |
| `Fault_AlmRangeCond` (the value asked for outside `[Min, Max]`) | 0 | 1 (rising) | 0 | 0 | – |
| `Config_RangeInterlock` | – | – | 1 | 0 | – |
| **→ Event** | no alarm | **alarm latches** | **stays active** | **alarm clears** | **bypassed** |

> _`Commands_AlmAck` (rising edge) clears `Fault_AlmNotAckd` at any point in Active state — never
> resets the alarm. `Commands_AlmClr` (rising edge) additionally clears `Fault_AlmNotClr` and
> `Fault_AlmRangeLatched` only while the range condition is absent. An interlock does not change the
> alarm, which is of the value asked for, before the interlock forces it to 0._

### 2.3 Diagnostic alarm

| Influencing variable | Idle | Trigger | Held | Auto-reset | Disabled |
|---|:---:|:---:|:---:|:---:|:---:|
| `Status_Enabled` | 1 | 1 | 1 | 1 | 0 |
| `Config_AlmOn` | – | 1 | – | – | – |
| `Fault_AlmDiagCond` | 0 | 1 (rising) | 0 | 0 | – |
| `Config_DiagInterlock` | – | – | 1 | 0 | – |
| **→ Event** | no alarm | **alarm latches** | **stays active** | **alarm clears** | **bypassed** |

> _`Commands_AlmAck` and `Commands_AlmClr` semantics are the same as for the range alarm above.
> `Fault_AlmNotAckd` and `Fault_AlmNotClr` are shared across both alarm classes._

When disabled the output is forced `0.0` and both alarms are bypassed.

## 3. Operator / faceplate interface  *(narrative — documentation)*

- **Editable configuration:** `Config_Min`, `Config_Max`, `Config_MinOut`, `Config_MaxOut`,
  `Config_LinearScale`, `Config_AlmOn`, `Config_DiagInterlock`, `Config_RangeInterlock`,
  `Config_AlmClass` (plus read-only `Config_Tag` / `Config_Desc` / `Config_ChannelAddr` /
  `Config_Unit`).
- **Operator commands:** Enable / Disable, EnableAuto / EnableMan, EnableSim / DisableSim,
  `Val_ManIn` (manual setpoint), `Val_Sim` (simulation setpoint), AlmAck, AlmClr.
- **Displayed status & alarms:** `Status_Enabled`, `Status_Auto`, `Status_SimEnabled`, `Val_Eff`,
  `Val_Act`, `Fault_Alm`, `Fault_AlmDiag`, `Fault_AlmRange`, `Fault_AlmNotAckd`,
  `Fault_AlmNotClr`, `Fault_AlmDiagLatched`, `Fault_AlmRangeLatched`.
- **Coming from phase logic / parameters (not the faceplate):** `Val_AutoIn` (automatic setpoint) and
  `Val_Interlock` (evaluated from the module's interlock condition, see §16).

---

## 4. Data structure — UDT `CM_AO`  *(single source of truth)*

### 4.1 Configuration (`Config_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Config_Tag` | `STRING` | project | — | SIGMA `Tag` |
| `Config_Desc` | `STRING` | project | — | SIGMA `description` |
| `Config_ChannelAddr` | `STRING` | project | — | physical output channel (informational; `map_io` uses the `Binding`) |
| `Config_Unit` | `STRING` | HMI | `''` | engineering unit / label |
| `Config_Min` | `REAL` | HMI | `0.0` | engineering range minimum |
| `Config_Max` | `REAL` | HMI | `100.0` | engineering range maximum |
| `Config_MinOut` | `REAL` | HMI | `0.0` | raw output minimum (e.g. `0.0` for 0 mA, `4.0` for 4 mA) |
| `Config_MaxOut` | `REAL` | HMI | `100.0` | raw output maximum (e.g. `20.0` for 20 mA) |
| `Config_LinearScale` | `BOOL` | HMI | `TRUE` | `TRUE` = linear; `FALSE` = logarithmic |
| `Config_AlmOn` | `BOOL` | HMI | `TRUE` | enable alarming (both classes) |
| `Config_DiagInterlock` | `BOOL` | HMI | `FALSE` | keep diagnostic alarm latched until its condition clears |
| `Config_RangeInterlock` | `BOOL` | HMI | `FALSE` | keep range alarm latched until its condition clears |
| `Config_AlmClass` | `INT` | HMI | `1` | alarm class / priority |

### 4.2 Status (`Status_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Status_Enabled` | `BOOL` | FB (via cmd) | `FALSE` | module enabled |
| `Status_Auto` | `BOOL` | FB (via cmd) | `FALSE` | `TRUE` = auto, `FALSE` = manual |
| `Status_SimEnabled` | `BOOL` | FB (via cmd) | `FALSE` | simulation active |

### 4.3 Commands (`Commands_*`)  — all edge-triggered

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Commands_EnableCmd` | `BOOL` | faceplate | `FALSE` | enable |
| `Commands_DisableCmd` | `BOOL` | faceplate | `FALSE` | disable |
| `Commands_EnableAutoCmd` | `BOOL` | faceplate | `FALSE` | select auto mode |
| `Commands_EnableManCmd` | `BOOL` | faceplate | `FALSE` | select manual mode |
| `Commands_EnableSimCmd` | `BOOL` | faceplate | `FALSE` | enable simulation |
| `Commands_DisableSimCmd` | `BOOL` | faceplate | `FALSE` | disable simulation |
| `Commands_AlmAck` | `BOOL` | faceplate | `FALSE` | acknowledge alarm |
| `Commands_AlmClr` | `BOOL` | faceplate | `FALSE` | clear alarm |

### 4.4 Values (`Val_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Val_AutoIn` | `REAL` | phase logic | `0.0` | automatic setpoint in engineering units |
| `Val_ManIn` | `REAL` | HMI | `0.0` | manual setpoint in engineering units |
| `Val_Sim` | `REAL` | HMI | `0.0` | simulation setpoint in engineering units |
| `Val_Interlock` | `BOOL` | generated interlock eval | `FALSE` | **safety interlock — forces the output to `0.0` when `TRUE`** (see §16) |
| `Val_Eff` | `REAL` | FB | `0.0` | effective setpoint before scaling |
| `Val_Act` | `REAL` | FB → `map_io` | `0.0` | actual physical output (scaled, raw output units) |

### 4.5 Faults (`Fault_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Fault_AlmDiagCond` | `BOOL` | map_io | `FALSE` | external diagnostic condition (from hardware) |
| `Fault_AlmRangeCond` | `BOOL` | FB | `FALSE` | the value asked for outside `[Config_Min, Config_Max]` (computed) |
| `Fault_AlmDiag` | `BOOL` | FB | `FALSE` | diagnostic alarm active |
| `Fault_AlmRange` | `BOOL` | FB | `FALSE` | range alarm active |
| `Fault_Alm` | `BOOL` | FB | `FALSE` | overall fault |
| `Fault_AlmNotAckd` | `BOOL` | FB | `FALSE` | alarm not acknowledged (shared across both classes) |
| `Fault_AlmNotClr` | `BOOL` | FB | `FALSE` | alarm not cleared (shared across both classes) |
| `Fault_AlmDiagLatched` | `BOOL` | FB | `FALSE` | diagnostic alarm latched |
| `Fault_AlmRangeLatched` | `BOOL` | FB | `FALSE` | range alarm latched |

### 4.6 Internal / retained (`Prev_*`, state)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Prev_EnableCmd` | `BOOL` | FB | `FALSE` | previous-scan value (edge detection) |
| `Prev_DisableCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_EnableAutoCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_EnableManCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_EnableSimCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_DisableSimCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_AlmAck` | `BOOL` | FB | `FALSE` | — |
| `Prev_AlmClr` | `BOOL` | FB | `FALSE` | — |
| `Diag_State` | `eDiagAlarmState` | FB | `Diag_Inactive` | diagnostic alarm state-machine state |
| `Range_State` | `eRangeAlarmState` | FB | `Range_Inactive` | range alarm state-machine state |

---

## 5. Enumerated types

```iecst
TYPE eDiagAlarmState :
(
    Diag_Inactive,
    Diag_Active
);
END_TYPE

TYPE eRangeAlarmState :
(
    Range_Inactive,
    Range_Active
);
END_TYPE
```

---

## 6. Processing function block `FB_CM_AO`

```iecst
FUNCTION_BLOCK FB_CM_AO
VAR_IN_OUT
    rec : CM_AO;             // the control-module record (single source of truth)
END_VAR
VAR
    // edge flags — transient working values
    EnableEdge     : BOOL;
    DisableEdge    : BOOL;
    EnableAutoEdge : BOOL;
    EnableManEdge  : BOOL;
    EnableSimEdge  : BOOL;
    DisableSimEdge : BOOL;
    AckEdge        : BOOL;
    ClrEdge        : BOOL;
END_VAR
```

> No tick input: an AO has no timer.

### 6.1 Execution order

1. detect command edges
2. process enable/disable, auto/manual mode, and simulation commands
3. compute the effective value (`Val_Eff`) and the range alarm condition
4. force `0.0` when disabled or interlocked; else apply scaling to produce `Val_Act`
5. evaluate the range alarm state machine
6. evaluate the diagnostic alarm state machine
7. apply acknowledge / clear
8. compute the overall fault output
9. store `Prev_*` for the next scan

---

## 7. Edge detection

```iecst
EnableEdge     := rec.Commands_EnableCmd     AND NOT rec.Prev_EnableCmd;
DisableEdge    := rec.Commands_DisableCmd    AND NOT rec.Prev_DisableCmd;
EnableAutoEdge := rec.Commands_EnableAutoCmd AND NOT rec.Prev_EnableAutoCmd;
EnableManEdge  := rec.Commands_EnableManCmd  AND NOT rec.Prev_EnableManCmd;
EnableSimEdge  := rec.Commands_EnableSimCmd  AND NOT rec.Prev_EnableSimCmd;
DisableSimEdge := rec.Commands_DisableSimCmd AND NOT rec.Prev_DisableSimCmd;
AckEdge        := rec.Commands_AlmAck        AND NOT rec.Prev_AlmAck;
ClrEdge        := rec.Commands_AlmClr        AND NOT rec.Prev_AlmClr;
```

At the end of the scan (§6.1 step 9):

```iecst
rec.Prev_EnableCmd     := rec.Commands_EnableCmd;
rec.Prev_DisableCmd    := rec.Commands_DisableCmd;
rec.Prev_EnableAutoCmd := rec.Commands_EnableAutoCmd;
rec.Prev_EnableManCmd  := rec.Commands_EnableManCmd;
rec.Prev_EnableSimCmd  := rec.Commands_EnableSimCmd;
rec.Prev_DisableSimCmd := rec.Commands_DisableSimCmd;
rec.Prev_AlmAck        := rec.Commands_AlmAck;
rec.Prev_AlmClr        := rec.Commands_AlmClr;
```

## 8. Command processing

```iecst
IF EnableEdge     THEN rec.Status_Enabled    := TRUE;  END_IF;
IF DisableEdge    THEN rec.Status_Enabled    := FALSE; END_IF;
IF EnableAutoEdge THEN rec.Status_Auto       := TRUE;  END_IF;
IF EnableManEdge  THEN rec.Status_Auto       := FALSE; END_IF;
IF EnableSimEdge  THEN rec.Status_SimEnabled := TRUE;  END_IF;
IF DisableSimEdge THEN rec.Status_SimEnabled := FALSE; END_IF;
```

## 9. Value processing

### 9.1 Effective value selection

```iecst
IF NOT rec.Status_Enabled THEN
    rec.Val_Eff := 0.0;
ELSIF rec.Status_SimEnabled THEN
    rec.Val_Eff := rec.Val_Sim;
ELSIF rec.Status_Auto THEN
    rec.Val_Eff := rec.Val_AutoIn;
ELSE
    rec.Val_Eff := rec.Val_ManIn;
END_IF;
```

### 9.2 Range alarm condition

```iecst
rec.Fault_AlmRangeCond := (rec.Val_Eff < rec.Config_Min) OR (rec.Val_Eff > rec.Config_Max);
```

### 9.3 Interlock and scaling

```iecst
IF (NOT rec.Status_Enabled) OR rec.Val_Interlock THEN
    rec.Val_Eff := 0.0;
    rec.Val_Act := 0.0; (* forced safe — bypasses the scaling *)
ELSIF rec.Config_LinearScale THEN
    rec.Val_Act := rec.Config_MinOut +
                   ((rec.Val_Eff - rec.Config_Min) *
                    (rec.Config_MaxOut - rec.Config_MinOut)) /
                   (rec.Config_Max - rec.Config_Min);
ELSIF (rec.Val_Eff <= 0.0) OR (rec.Config_Min <= 0.0) THEN  (* no logarithm: the low end *)
    rec.Val_Act := rec.Config_MinOut;
ELSE
    rec.Val_Act := rec.Config_MinOut +
                   ((LN(rec.Val_Eff) - LN(rec.Config_Min)) /
                    (LN(rec.Config_Max) - LN(rec.Config_Min))) *
                   (rec.Config_MaxOut - rec.Config_MinOut);
END_IF;
```

## 10. Alarm state machines

### 10.1 Range alarm

```iecst
CASE rec.Range_State OF

    Range_Inactive:
        rec.Fault_AlmRange := FALSE;

        IF rec.Status_Enabled AND rec.Config_AlmOn AND rec.Fault_AlmRangeCond THEN
            rec.Range_State           := Range_Active;
            rec.Fault_AlmRange        := TRUE;
            rec.Fault_AlmNotAckd      := TRUE;
            rec.Fault_AlmNotClr       := TRUE;
            rec.Fault_AlmRangeLatched := TRUE;
        END_IF;

    Range_Active:
        rec.Fault_AlmRange := TRUE;

        IF NOT rec.Status_Enabled THEN
            rec.Range_State    := Range_Inactive;
            rec.Fault_AlmRange := FALSE;

        ELSIF NOT rec.Fault_AlmRangeCond THEN
            IF rec.Config_RangeInterlock THEN
                rec.Range_State := Range_Active;
            ELSIF ClrEdge THEN
                rec.Range_State           := Range_Inactive;
                rec.Fault_AlmRange        := FALSE;
                rec.Fault_AlmRangeLatched := FALSE;
                rec.Fault_AlmNotClr       := FALSE;
            ELSE
                rec.Range_State           := Range_Inactive;
                rec.Fault_AlmRange        := FALSE;
                rec.Fault_AlmRangeLatched := FALSE;
            END_IF;
        END_IF;

        IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

END_CASE;
```

### 10.2 Diagnostic alarm

```iecst
CASE rec.Diag_State OF

    Diag_Inactive:
        rec.Fault_AlmDiag := FALSE;

        IF rec.Status_Enabled AND rec.Config_AlmOn AND rec.Fault_AlmDiagCond THEN
            rec.Diag_State           := Diag_Active;
            rec.Fault_AlmDiag        := TRUE;
            rec.Fault_AlmNotAckd     := TRUE;
            rec.Fault_AlmNotClr      := TRUE;
            rec.Fault_AlmDiagLatched := TRUE;
        END_IF;

    Diag_Active:
        rec.Fault_AlmDiag := TRUE;

        IF NOT rec.Status_Enabled THEN
            rec.Diag_State    := Diag_Inactive;
            rec.Fault_AlmDiag := FALSE;

        ELSIF NOT rec.Fault_AlmDiagCond THEN
            IF rec.Config_DiagInterlock THEN
                rec.Diag_State := Diag_Active;
            ELSIF ClrEdge THEN
                rec.Diag_State           := Diag_Inactive;
                rec.Fault_AlmDiag        := FALSE;
                rec.Fault_AlmDiagLatched := FALSE;
                rec.Fault_AlmNotClr      := FALSE;
            ELSE
                rec.Diag_State           := Diag_Inactive;
                rec.Fault_AlmDiag        := FALSE;
                rec.Fault_AlmDiagLatched := FALSE;
            END_IF;
        END_IF;

        IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

END_CASE;
```

## 11. Acknowledge and clear rules

```iecst
IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

IF ClrEdge THEN
    IF NOT rec.Fault_AlmRangeCond THEN
        rec.Fault_AlmRangeLatched := FALSE;
        rec.Fault_AlmNotClr       := FALSE;
    END_IF;
    IF NOT rec.Fault_AlmDiagCond THEN
        rec.Fault_AlmDiagLatched := FALSE;
        rec.Fault_AlmNotClr      := FALSE;
    END_IF;
END_IF;
```

Acknowledge clears only the not-acknowledged flag (never resets alarms). Clear is edge-triggered and
acts on each alarm independently when its underlying condition is absent.

## 12. Overall fault output

```iecst
IF NOT rec.Status_Enabled THEN
    rec.Fault_Alm := FALSE;
ELSE
    rec.Fault_Alm := rec.Fault_AlmDiag OR rec.Fault_AlmRange;
END_IF;
```

## 13. Disabled-mode behavior

When `rec.Status_Enabled = FALSE`, the output is forced safe and alarm signalling is bypassed:

```iecst
rec.Val_Act        := 0.0;
rec.Fault_AlmDiag  := FALSE;
rec.Fault_AlmRange := FALSE;
rec.Fault_Alm      := FALSE;
```

---

## 14. I/O mapping (`map_io`)

| Record field | Direction | Physical | Notes |
|---|---|---|---|
| `rec.Val_Act` | record → output `%Q` | REAL | written **after** the FB call |
| `rec.Fault_AlmDiagCond` | input → record | BOOL | optional — only if a physical diagnostic bit is bound |

> Per the M11↔M12 boundary (SIGMA §5.6), M11 emits the record + FB + I/O List **additively**; the physical
> `Val_Act → %Q` write and removal of the legacy output path happen at the M12 cut-over.

## 15. Timing / tick requirements

None — the AO has no timer (no alarm delay).

## 16. Required generator semantics  *(contract)*

- `Commands_EnableAutoCmd` / `Commands_EnableManCmd` (edge-triggered) select auto / manual mode.
- `Status_Auto = TRUE` → `Val_Act` follows `Val_AutoIn`; `FALSE` → follows `Val_ManIn`.
- `Config_LinearScale = TRUE` selects linear scaling; `FALSE` selects logarithmic, which
  takes no logarithm of 0 or less: `Val_Act` is then `Config_MinOut`.
- `Val_Interlock = TRUE` forces `Val_Eff` and `Val_Act` to `0.0`, in simulation, auto and manual. The
  generated code sets it before the call, TRUE while the module's interlock condition does not hold.
- `Fault_AlmRangeCond` is a live computed condition (`Val_Eff < Config_Min OR Val_Eff > Config_Max`),
  evaluated each scan before the interlock and the alarm state machines.
- Range and diagnostic alarms are the only alarm classes; both latch immediately (no delay timer).
- `Commands_AlmAck` clears only the not-acknowledged flag; `Commands_AlmClr` clears each latch
  independently when the respective underlying condition is absent.
- `Status_Enabled = FALSE` forces `Val_Act = 0.0` and bypasses all alarms.

## 17. Configuration & tuning

| Tunable | Default | Range | Exposed on faceplate |
|---|---|---|---|
| `Config_Min` | `0.0` | any REAL < `Config_Max` | yes |
| `Config_Max` | `100.0` | any REAL > `Config_Min` | yes |
| `Config_MinOut` | `0.0` | any REAL | yes |
| `Config_MaxOut` | `100.0` | any REAL | yes |
| `Config_LinearScale` | `TRUE` | — | yes |
| `Config_AlmOn` | `TRUE` | — | yes |
| `Config_DiagInterlock` | `FALSE` | — | yes |
| `Config_RangeInterlock` | `FALSE` | — | yes |
| `Config_AlmClass` | `1` | vendor alarm-class range | yes |

## 18. Notes / open implementation points

- **Corrections applied during the re-cast:**
  - All fields moved into the `CM_AO` record; the FB is all-`VAR` and operates on `rec.*` —
    resolving the original spec's `VAR_INPUT` fields that were written (`Status_*`).
  - The original `Commands_AutoIn` / `Commands_ManIn` (BOOL edge-triggers used to "select" a REAL
    value) replaced by continuously-written `Val_AutoIn` / `Val_ManIn` (REAL) with mode selection
    via `Status_Auto`. The BOOL-command pattern belongs to CM_DO (discrete), not CM_AO (analog).
  - The original mismatch-condition logic (`Fault_AlmDiagCond := TRUE` when both BOOL commands were
    simultaneously TRUE) is removed — it conflated an external hardware diagnostic with a computed
    condition. AO has no auto/manual command-mismatch concept.
  - Added `Commands_EnableSimCmd` / `Commands_DisableSimCmd` and corresponding `Prev_*` tracking
    (the original had no explicit simulation toggle commands).
  - Added `Commands_AlmClr`, `Fault_AlmNotClr`, and Clear semantics matching CM_DO.
  - Dropped `Config_AlmPersist` (a DI concept — was listed in the original but unused in logic).
  - Dropped the unused `eAOMode` enum (mode is the `Status_Auto` boolean, same as CM_DO).
  - Normalized `Config_InputChannelAddr` → `Config_ChannelAddr`.
- "Safe output" is `Val_Act = 0.0`. Projects with a live-zero loop (e.g. 4–20 mA where 0 mA
  signals a wire break) should add a `Config_SafeOut` field in a future revision.
- For logarithmic scaling, set `Config_Min` and `Config_Max` above 0. With the default `Config_Min`
  of 0 the output stays at `Config_MinOut`, and `sigma validate` and `sigma generate` print a note.
- `Fault_AlmNotClr` is shared across both alarm classes. If per-class independent clearing is
  needed, split into `Fault_AlmDiagNotClr` and `Fault_AlmRangeNotClr` in a future revision.
- CM_DO currently lacks explicit `Commands_EnableSimCmd` / `Commands_DisableSimCmd` in its Commands
  table (sim toggle mentioned in §3 narrative but not wired up in §4.3). This should be aligned
  with CM_AO in a future CM_DO revision.
