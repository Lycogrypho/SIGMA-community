---
title: CM_DO
parent: Control modules
nav_order: 2
---

<img src="../logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# SIGMA Control Module Specification — CM_DO (Generic ISA-88 Digital Output Control Module)

> Re-cast onto `_TEMPLATE.md` (M11a). Architecture: one `CM_DO` UDT per module (the single source of
> truth), processed once per scan by the reusable `FB_CM_DO`. See SIGMA §5.6 of `SIGMA DesignNotes.md` for the design
> rationale.

---

## 0. Metadata

| Field | Value |
|---|---|
| Type code | `CM_DO` |
| Full name | Generic ISA-88 Digital Output Control Module |
| Category | primitive |
| Signal direction | output |
| Physical channels | 1 × BOOL output (`Val_Act → %Q`) |
| Command channels | auto command (phase logic) + manual command (faceplate) |
| Feedback channels | none |
| Alarm classes present | I/O alarm ✘ · Diagnostic alarm ✔ (no delay) |
| SIGMA `CmType` | `DO` |
| Depends on ticks | none (no timer) |

---

## 1. Overview  *(narrative — documentation)*

A Digital Output control module drives a single on/off actuator — a solenoid valve, a contactor, a
lamp, a two-state device — from either an **automatic** command (issued by the phase logic) or a
**manual** command (issued by the operator from the faceplate). It adds enable/disable, output
inversion, a safety interlock that forces the output to its safe state, and a diagnostic alarm.
It has **no output-status alarm and no alarm delay** — diagnostics are the only alarm class.

Two modes serve different commissioning needs. In **simulation mode** the phase logic continues to
run and write automatic commands, but the physical output receives a user-set `Val_Sim` instead of
the commanded value — the plant is frozen at `Val_Sim` while the sequence can be fully exercised.
In **manual mode** the operator directly commands the physical output through `Val_ManIn`, bypassing
the phase logic and observing the plant's real response.

## 2. Functional description  *(narrative — documentation)*

### 2.1 How `Val_Act` is produced

| Influencing variable | Disabled | Interlocked | Simulation | Auto | Manual |
|---|:---:|:---:|:---:|:---:|:---:|
| `Status_Enabled` | 0 | 1 | 1 | 1 | 1 |
| `Val_Interlock` | – | 1 | 0 | 0 | 0 |
| `Status_SimEnabled` | – | – | 1 | 0 | 0 |
| `Status_Auto` | – | – | – | 1 | 0 |
| `Config_Invert` | – | – | 0/1 | 0/1 | 0/1 |
| **→ `Val_Act`** | **FALSE** | **FALSE** | **`Val_Sim XOR Invert`** | **`Val_AutoIn XOR Invert`** | **`Val_ManIn XOR Invert`** |

> _Inversion bypasses when Disabled or Interlocked — the output is forced `FALSE` regardless of
> `Config_Invert`. `Val_AutoIn` / `Val_ManIn` are latched on the rising edge of their respective
> command bits and drop when the bit is released; when both are asserted simultaneously manual wins
> and `Fault_AlmMismatchCond` is raised._

### 2.2 Diagnostic alarm

| Influencing variable | Idle | Trigger | Held | Auto-reset | Disabled |
|---|:---:|:---:|:---:|:---:|:---:|
| `Status_Enabled` | 1 | 1 | 1 | 1 | 0 |
| `Config_AlmOn` | – | 1 | – | – | – |
| `Fault_AlmDiagCond` OR `Fault_AlmMismatchCond` | 0 | 1 (rising) | 0 | 0 | – |
| `Config_DiagInterlock` | – | – | 1 | 0 | – |
| **→ Event** | no alarm | **alarm latches** | **stays active** | **alarm clears** | **bypassed** |

> _`Commands_AlmAck` (rising edge) clears `Fault_AlmNotAckd` at any point in Active state — never
> resets the alarm. `Commands_AlmClr` (rising edge) clears `Fault_AlmNotClr` and
> `Fault_AlmDiagLatched` only while all diagnostic conditions are absent._

When disabled the output is forced `FALSE` and alarms are bypassed.

## 3. Operator / faceplate interface  *(narrative — documentation)*

- **Editable configuration:** `Config_Invert`, `Config_AlmOn`, `Config_DiagInterlock`, `Config_AlmClass`
  (plus read-only `Config_Tag` / `Config_Desc` / `Config_ChannelAddr` / `Config_Unit`).
- **Operator commands:** Enable / Disable, EnableAuto / EnableMan, ManIn (manual output), Sim enable +
  `Val_Sim`, AlmAck, AlmClr.
- **Displayed status & alarms:** `Status_Enabled`, `Status_Auto`, `Status_SimEnabled`, `Val_Act`,
  `Fault_Alm`, `Fault_AlmDiag`, `Fault_AlmNotAckd`, `Fault_AlmNotClr`, `Fault_AlmDiagLatched`.
- **Coming from phase logic / parameters (not the faceplate):** `Val_AutoIn` (automatic command);
  `Val_Interlock` (evaluated from the CM's SIGMA interlock condition — see §6/§16).

---

## 4. Data structure — UDT `CM_DO`  *(single source of truth)*

### 4.1 Configuration (`Config_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Config_Tag` | `STRING` | project | — | SIGMA `Tag` |
| `Config_Desc` | `STRING` | project | — | SIGMA `description` |
| `Config_ChannelAddr` | `STRING` | project | — | physical output channel (informational; `map_io` uses the `Binding`) |
| `Config_Unit` | `STRING` | HMI | `''` | engineering unit / label |
| `Config_Invert` | `BOOL` | HMI | `FALSE` | invert the physical output |
| `Config_AlmOn` | `BOOL` | HMI | `TRUE` | enable diagnostic alarming |
| `Config_DiagInterlock` | `BOOL` | HMI | `FALSE` | keep the diagnostic alarm latched until its condition clears |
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
| `Commands_AutoIn` | `BOOL` | phase logic | `FALSE` | automatic output command |
| `Commands_ManIn` | `BOOL` | faceplate | `FALSE` | manual output command |
| `Commands_AlmAck` | `BOOL` | faceplate | `FALSE` | acknowledge alarm |
| `Commands_AlmClr` | `BOOL` | faceplate | `FALSE` | clear alarm |

### 4.4 Values (`Val_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Val_AutoIn` | `BOOL` | FB (latched cmd) | `FALSE` | latched automatic command |
| `Val_ManIn` | `BOOL` | FB (latched cmd) | `FALSE` | latched manual command |
| `Val_Sim` | `BOOL` | HMI | `FALSE` | simulation value |
| `Val_Interlock` | `BOOL` | generated interlock eval | `FALSE` | **safety interlock — forces the output safe when `TRUE`** (see §6/§16) |
| `Val_Eff` | `BOOL` | FB | `FALSE` | effective (pre-invert) command |
| `Val_Act` | `BOOL` | FB → `map_io` | `FALSE` | actual physical output |

### 4.5 Faults (`Fault_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Fault_AlmDiagCond` | `BOOL` | map_io / other | `FALSE` | external diagnostic condition (input) |
| `Fault_AlmMismatchCond` | `BOOL` | FB | `FALSE` | auto/manual command mismatch (computed) |
| `Fault_AlmDiag` | `BOOL` | FB | `FALSE` | diagnostic alarm active |
| `Fault_Alm` | `BOOL` | FB | `FALSE` | overall fault |
| `Fault_AlmNotAckd` | `BOOL` | FB | `FALSE` | alarm not acknowledged |
| `Fault_AlmNotClr` | `BOOL` | FB | `FALSE` | alarm not cleared |
| `Fault_AlmDiagLatched` | `BOOL` | FB | `FALSE` | diagnostic alarm latched |

### 4.6 Internal / retained (`Prev_*`, state)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Prev_EnableCmd` | `BOOL` | FB | `FALSE` | previous-scan value (edge detection) |
| `Prev_DisableCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_EnableAutoCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_EnableManCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_AutoIn` | `BOOL` | FB | `FALSE` | — |
| `Prev_ManIn` | `BOOL` | FB | `FALSE` | — |
| `Prev_AlmAck` | `BOOL` | FB | `FALSE` | — |
| `Prev_AlmClr` | `BOOL` | FB | `FALSE` | — |
| `Diag_State` | `eDiagAlarmState` | FB | `Diag_Inactive` | diagnostic state-machine state |

---

## 5. Enumerated types

```iecst
TYPE eDiagAlarmState :
(
    Diag_Inactive,
    Diag_Active
);
END_TYPE
```

---

## 6. Processing function block `FB_CM_DO`

```iecst
FUNCTION_BLOCK FB_CM_DO
VAR_IN_OUT
    rec : CM_DO;            // the control-module record (single source of truth)
END_VAR
VAR
    // edge flags — transient working values
    EnableEdge     : BOOL;
    DisableEdge    : BOOL;
    EnableAutoEdge : BOOL;
    EnableManEdge  : BOOL;
    AutoInEdge     : BOOL;
    ManInEdge      : BOOL;
    AckEdge        : BOOL;
    ClrEdge        : BOOL;
END_VAR
```

> `Val_Interlock` is populated **before** this FB runs, by the generated interlock evaluation of the
> CM's SIGMA interlock condition (§16) — the FB only consumes it. No tick input: a DO has no timer.

### 6.1 Execution order

1. detect command edges
2. process enable/disable and auto/manual mode commands
3. latch `AutoIn` / `ManIn` and compute the mismatch condition
4. compute the output value (disabled/interlock → safe; else sim → auto → manual; then invert)
5. evaluate the diagnostic alarm state machine
6. apply acknowledge / clear
7. compute the overall fault output
8. store `Prev_*` for the next scan

---

## 7. Edge detection

```iecst
EnableEdge     := rec.Commands_EnableCmd     AND NOT rec.Prev_EnableCmd;
DisableEdge    := rec.Commands_DisableCmd    AND NOT rec.Prev_DisableCmd;
EnableAutoEdge := rec.Commands_EnableAutoCmd AND NOT rec.Prev_EnableAutoCmd;
EnableManEdge  := rec.Commands_EnableManCmd  AND NOT rec.Prev_EnableManCmd;
AutoInEdge     := rec.Commands_AutoIn        AND NOT rec.Prev_AutoIn;
ManInEdge      := rec.Commands_ManIn         AND NOT rec.Prev_ManIn;
AckEdge        := rec.Commands_AlmAck        AND NOT rec.Prev_AlmAck;
ClrEdge        := rec.Commands_AlmClr        AND NOT rec.Prev_AlmClr;
```

At the end of the scan (§6.1 step 8):

```iecst
rec.Prev_EnableCmd     := rec.Commands_EnableCmd;
rec.Prev_DisableCmd    := rec.Commands_DisableCmd;
rec.Prev_EnableAutoCmd := rec.Commands_EnableAutoCmd;
rec.Prev_EnableManCmd  := rec.Commands_EnableManCmd;
rec.Prev_AutoIn        := rec.Commands_AutoIn;
rec.Prev_ManIn         := rec.Commands_ManIn;
rec.Prev_AlmAck        := rec.Commands_AlmAck;
rec.Prev_AlmClr        := rec.Commands_AlmClr;
```

## 8. Command processing

```iecst
IF EnableEdge     THEN rec.Status_Enabled := TRUE;  END_IF;
IF DisableEdge    THEN rec.Status_Enabled := FALSE; END_IF;
IF EnableAutoEdge THEN rec.Status_Auto    := TRUE;  END_IF;
IF EnableManEdge  THEN rec.Status_Auto    := FALSE; END_IF;
```

## 9. Value processing

### 9.1 Auto/manual latching and mismatch

`AutoIn` / `ManIn` are latched on their rising edge and dropped when the command bit is released; when
both are asserted, manual has priority (§9.2) and the mismatch condition is raised.

```iecst
IF AutoInEdge THEN rec.Val_AutoIn := TRUE; END_IF;
IF ManInEdge  THEN rec.Val_ManIn := TRUE; END_IF;
IF NOT rec.Commands_AutoIn THEN rec.Val_AutoIn := FALSE; END_IF;
IF NOT rec.Commands_ManIn  THEN rec.Val_ManIn := FALSE; END_IF;

// mismatch is a live condition (TRUE only while both are asserted)
rec.Fault_AlmMismatchCond := rec.Commands_AutoIn AND rec.Commands_ManIn;
```

### 9.2 Output selection (priority: disabled/interlock → sim → auto → manual)

```iecst
IF (NOT rec.Status_Enabled) OR rec.Val_Interlock THEN
    rec.Val_Eff := FALSE;
    rec.Val_Act := FALSE;               // forced safe (de-energised), bypassing invert
ELSE
    IF    rec.Status_SimEnabled THEN rec.Val_Eff := rec.Val_Sim;
    ELSIF rec.Status_Auto       THEN rec.Val_Eff := rec.Val_AutoIn;
    ELSE                             rec.Val_Eff := rec.Val_ManIn;
    END_IF;

    IF rec.Config_Invert THEN rec.Val_Act := NOT rec.Val_Eff;
    ELSE                      rec.Val_Act := rec.Val_Eff;
    END_IF;
END_IF;
```

## 10. Alarm state machine  *(diagnostic only)*

There is no output-status alarm and no alarm delay. Diagnostic conditions are `Fault_AlmDiagCond`
(external) and `Fault_AlmMismatchCond` (computed).

```iecst
CASE rec.Diag_State OF

    Diag_Inactive:
        rec.Fault_AlmDiag := FALSE;

        IF rec.Status_Enabled AND rec.Config_AlmOn
           AND (rec.Fault_AlmDiagCond OR rec.Fault_AlmMismatchCond) THEN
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

        ELSIF NOT (rec.Fault_AlmDiagCond OR rec.Fault_AlmMismatchCond) THEN
            IF rec.Config_DiagInterlock THEN
                rec.Diag_State := Diag_Active;                 // latched until condition clears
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
    IF NOT (rec.Fault_AlmDiagCond OR rec.Fault_AlmMismatchCond) THEN
        rec.Fault_AlmDiagLatched := FALSE;
        rec.Fault_AlmNotClr      := FALSE;
    END_IF;
END_IF;
```

Acknowledge clears only the not-acknowledged flag (never resets the alarm or the latch). Clear is
edge-triggered and acts only when **all** diagnostic conditions are absent — it never resets an active
diagnostic alarm.

## 12. Overall fault output

```iecst
IF NOT rec.Status_Enabled THEN
    rec.Fault_Alm := FALSE;
ELSE
    rec.Fault_Alm := rec.Fault_AlmDiag;
END_IF;
```

## 13. Disabled-mode behavior

When `rec.Status_Enabled = FALSE`, the output is forced safe and alarm signalling is bypassed:

```iecst
rec.Val_Act       := FALSE;
rec.Fault_AlmDiag := FALSE;
rec.Fault_Alm     := FALSE;
```

## 14. I/O mapping (`map_io`)

| Record field | Direction | Physical | Notes |
|---|---|---|---|
| `rec.Val_Act` | record → output `%Q` | BOOL | written **after** the FB call |
| `rec.Fault_AlmDiagCond` | input → record | BOOL | optional — only if a physical diagnostic bit is bound |

> Per the M11↔M12 boundary (SIGMA §5.6), M11 emits the record + FB + I/O List **additively**; the physical
> `Val_Act → %Q` write and removal of the legacy output path happen at the M12 cut-over.

## 15. Timing / tick requirements

None — the DO has no timer (no alarm delay).

## 16. Required generator semantics  *(contract)*

- `Commands_EnableAutoCmd` / `Commands_EnableManCmd` (edge-triggered) select auto / manual mode.
- `Status_Auto = TRUE` → `Val_Act` follows `Val_AutoIn`; `FALSE` → follows `Val_ManIn`.
- If both `Commands_AutoIn` and `Commands_ManIn` are TRUE, **manual wins** and the diagnostic mismatch
  condition rises.
- `Config_Invert` inverts the physical output; a **forced-safe** output (`Val_Act := FALSE`) bypasses
  inversion.
- `Val_Interlock = TRUE` forces the output safe (evaluated from the CM's SIGMA interlock condition
  **before** the FB runs — like `map_io`, but for conditions).
- Diagnostic alarms are the only alarm class; there is no output-status alarm and no delay timer.
- `Commands_AlmAck` clears only the not-acknowledged flag; `Commands_AlmClr` clears only when all
  diagnostic conditions are absent.
- `Status_Enabled = FALSE` forces `Val_Act = 0` and bypasses everything.

## 17. Configuration & tuning

| Tunable | Default | Range | Exposed on faceplate |
|---|---|---|---|
| `Config_Invert` | `FALSE` | — | yes |
| `Config_AlmOn` | `TRUE` | — | yes |
| `Config_DiagInterlock` | `FALSE` | — | yes |
| `Config_AlmClass` | `1` | vendor alarm-class range | yes |

## 18. Notes / open implementation points

- **Corrections applied during the re-cast** (interactive-finalisation, per the template):
  - all fields moved into the `CM_DO` record; the FB is all-`VAR` and operates on `rec` — resolving
    the original spec's `VAR_INPUT` fields that were written (`Status_*`, `Fault_AlmMismatchCond`);
  - `Fault_AlmMismatchCond` is now a **live** condition (`AutoIn AND ManIn`) instead of set-only, so it
    correctly drops when the mismatch clears (the diagnostic SM still latches it via
    `Fault_AlmDiagLatched`);
  - dropped the unused `eDOMode` enum (mode is the `Status_Auto` boolean) and the unused
    `Config_AlmPersist` (a DI concept);
  - added `Val_Interlock` (M11 safety interlock) and merged it with disabled-mode forcing.
- "Safe output" is taken as the de-energised physical state (`Val_Act = FALSE`); if a project needs a
  different safe state, it is a future configuration field.
- `Fault_AlmDiagCond` is an external diagnostic input; bind it via `map_io` only when a physical
  diagnostic signal exists, otherwise leave it `FALSE`.
