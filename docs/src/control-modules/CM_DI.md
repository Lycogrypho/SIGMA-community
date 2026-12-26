---
title: CM_DI
parent: Control modules
nav_order: 1
---

<img src="../logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# SIGMA Control Module Specification — CM_DI (Generic ISA-88 Digital Input Control Module)

---

## 0. Metadata

| Field | Value |
|---|---|
| Type code | `CM_DI` |
| Full name | Generic ISA-88 Digital Input Control Module |
| Category | primitive |
| Signal direction | input |
| Physical channels | 1 × BOOL input (`%I → Val_Raw`) |
| Command channels | none (operator toggles only) |
| Feedback channels | n/a |
| Alarm classes present | I/O alarm ✔ (with timeout) · Diagnostic alarm ✔ |
| SIGMA `CmType` | `DI` |
| Depends on ticks | `Tick_1s` (I/O alarm timeout accumulator) |

---

## 1. Overview  *(narrative — documentation)*

A Digital Input control module conditions a single on/off field signal — a level/limit/pressure
switch, a proximity sensor, a tank high-level safety switch — for use by the phase logic and by
other modules' interlocks. It adds value inversion, enable/disable, a **timed I/O alarm** (the
signal has been in its alarm state longer than a configurable delay) with acknowledge / clear /
persistence / interlock options, and a separate **diagnostic alarm**.

There is no manual mode — a DI is a pure input and drives no physical output. **Simulation mode**
substitutes a user-set `Val_Sim` for the raw physical signal, letting the phase logic run against a
controlled test value without real-plant conditions. Inversion is not applied to `Val_Sim`; the
operator sets it directly as the logical value the system should see.

## 2. Functional description  *(narrative — documentation)*

Each scan the module produces the processed value `Val_Act`, then runs two independent alarm state
machines (I/O and diagnostic). The tables below give the behaviour without the state-machine detail:
each **column** is a meaningful combination of the influencing **variables** (rows), and the bottom
row is the resulting **event**. `–` means "don't care"; `1`/`0` are boolean values. The full
transition detail is in §9–§11.

### 2.1 How `Val_Act` is produced

| Influencing variable | Disabled | Simulation | Normal | Normal (inverted) |
|---|:---:|:---:|:---:|:---:|
| `Status_Enabled` | 0 | 1 | 1 | 1 |
| `Status_SimEnabled` | – | 1 | 0 | 0 |
| `Config_Invert` | – | – | 0 | 1 |
| **→ `Val_Act`** | **0** | **`Val_Sim`** | **`Val_Raw`** | **NOT `Val_Raw`** |

### 2.2 I/O alarm

Read left→right: the first column whose listed conditions all match is the active behaviour.

| Influencing variable | Idle | Timing | Trigger | Acknowledge | Reset (auto) | Reset-pending | Reset (by Clear) | Disabled |
|---|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|
| `Status_Enabled` | 1 | 1 | 1 | 1 | 1 | 1 | 1 | 0 |
| `Status_AlmEnabled` | 1 | 1 | 1 | – | – | – | – | – |
| `Config_AlmOn` | 1 | 1 | 1 | – | – | – | – | – |
| `Fault_AlmCond` (alarm condition) | 0 | 1 | 1 | 1 | 0 | 0 | 0 | – |
| timer ≥ `Config_AlmTOut` | – | no | yes | – | – | – | – | – |
| `Config_AlmPersist` **or** `Config_AlmInterlock` | – | – | – | – | 0 | 1 | – | – |
| `Config_AlmInterlock` | – | – | – | 0 | – | – | – | – |
| `Commands_AlmAck` (rising edge) | – | – | – | 1 | – | – | – | – |
| `Commands_AlmClr` (rising edge) | – | – | – | – | – | – | 1 | – |
| from state `IO_State` | Inactive | Inactive/Pending | Pending | ActiveUnacked | Active\* | Active\* | ResetPending | any |
| **→ Event** | no alarm; timer = 0 | **timer running** (Pending) | **alarm ON** (unacked) | **acknowledged** (alarm stays ON) | **alarm OFF** | **stays ON, awaits Clear** | **alarm OFF** | **bypassed**; timer = 0 |

\* `Active*` = `IO_ActiveUnacked` or `IO_ActiveAcked`.

- **Acknowledge** only lowers `Fault_AlmNotAckd` — it never turns the alarm off.
- **Clear** acts only on the rising edge **and** only while `Fault_AlmCond = 0` — it never resets an
  active alarm.

### 2.3 Diagnostic alarm

| Influencing variable | Idle | Trigger | Held | Cleared |
|---|:---:|:---:|:---:|:---:|
| `Status_Enabled` | 1 | 1 | 1 | 1 |
| `Fault_AlmDiagCond` | 0 | 1 (rising) | 0 | 0 |
| `Config_DiagInterlock` | – | – | 1 | 0 |
| `Commands_AlmClr` (rising edge) | – | – | – | 1 |
| **→ Event** | no diagnostic alarm | **latched** | **stays latched** | **cleared** |

`Commands_AlmAck` lowers `Fault_AlmNotAckd` as for the I/O alarm; disabling the module clears the
diagnostic alarm. The diagnostic alarm runs whenever the module is enabled — `Status_AlmEnabled` gates
only the **I/O** alarm.

Disabling the module forces the value to 0, resets the timer and bypasses alarm signalling.

## 3. Operator / faceplate interface  *(narrative — documentation)*

- **Editable configuration:** `Config_Invert`, `Config_AlmTOut`, `Config_AlmOn`, `Config_AlmPersist`,
  `Config_AlmInterlock`, `Config_DiagInterlock`, `Config_AlmClass` (plus read-only `Config_Tag` /
  `Config_Desc` / `Config_ChannelAddr` / `Config_Unit`).
- **Operator commands:** Enable / Disable, Sim enable / disable (+ `Val_Sim`), Alm enable / disable,
  AlmAck, AlmClr.
- **Displayed status & alarms:** `Status_Enabled`, `Status_SimEnabled`, `Status_AlmEnabled`, `Val_Act`,
  `Fault_Alm`, `Fault_AlmIO`, `Fault_AlmDiag`, `Fault_AlmTmr`, `Fault_AlmNotAckd`, `Fault_AlmNotClr`,
  `Fault_AlmDiagLatched`.
- **Coming from phase logic / conditions (not the faceplate):** `Fault_AlmCond` (the I/O alarm
  condition) and `Fault_AlmDiagCond` (the diagnostic condition) when derived from other signals.
- **Not applicable:** a DI drives no output, so the M11 safety-interlock input (`Val_Interlock`) does
  **not** apply here — a DI is typically itself an interlock *source*, not something forced safe.

---

## 4. Data structure — UDT `CM_DI`  *(single source of truth)*

### 4.1 Configuration (`Config_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Config_Tag` | `STRING` | project | — | SIGMA `Tag` |
| `Config_Desc` | `STRING` | project | — | SIGMA `description` |
| `Config_ChannelAddr` | `STRING` | project | — | physical input channel (informational; `map_io` uses the `Binding`) |
| `Config_Unit` | `STRING` | HMI | `''` | engineering unit / label |
| `Config_Invert` | `BOOL` | HMI | `FALSE` | invert the raw signal |
| `Config_AlmTOut` | `TIME` | HMI | `T#0s` | I/O alarm on-delay |
| `Config_AlmOn` | `BOOL` | HMI | `TRUE` | enable alarming |
| `Config_AlmPersist` | `BOOL` | HMI | `FALSE` | require explicit Clear after the condition clears |
| `Config_AlmInterlock` | `BOOL` | HMI | `FALSE` | hold the I/O alarm until cleared (interlocking) |
| `Config_DiagInterlock` | `BOOL` | HMI | `FALSE` | hold the diagnostic alarm until its condition clears |
| `Config_AlmClass` | `INT` | HMI | `1` | alarm class / priority |

### 4.2 Status (`Status_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Status_Enabled` | `BOOL` | FB (via cmd) | `FALSE` | module enabled |
| `Status_SimEnabled` | `BOOL` | FB (via cmd) | `FALSE` | simulation active |
| `Status_AlmEnabled` | `BOOL` | FB (via cmd) | `FALSE` | I/O alarm evaluation enabled |

### 4.3 Commands (`Commands_*`)  — all edge-triggered

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Commands_EnableCmd` | `BOOL` | faceplate | `FALSE` | enable |
| `Commands_DisableCmd` | `BOOL` | faceplate | `FALSE` | disable |
| `Commands_EnableSimCmd` | `BOOL` | faceplate | `FALSE` | enable simulation |
| `Commands_DisableSimCmd` | `BOOL` | faceplate | `FALSE` | disable simulation |
| `Commands_EnableAlmCmd` | `BOOL` | faceplate | `FALSE` | enable I/O alarming |
| `Commands_DisableAlmCmd` | `BOOL` | faceplate | `FALSE` | disable I/O alarming |
| `Commands_AlmAck` | `BOOL` | faceplate | `FALSE` | acknowledge alarm |
| `Commands_AlmClr` | `BOOL` | faceplate | `FALSE` | clear alarm |

### 4.4 Values (`Val_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Val_Raw` | `BOOL` | map_io | `FALSE` | raw physical input |
| `Val_Sim` | `BOOL` | HMI | `FALSE` | simulation value |
| `Val_Eff` | `BOOL` | FB | `FALSE` | effective value (internal) |
| `Val_Act` | `BOOL` | FB | `FALSE` | processed value (read by conditions / phase logic) |

### 4.5 Faults (`Fault_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Fault_AlmCond` | `BOOL` | phase/conditions / map_io | `FALSE` | I/O alarm condition (input) |
| `Fault_AlmDiagCond` | `BOOL` | phase/conditions / map_io | `FALSE` | diagnostic condition (input) |
| `Fault_AlmIO` | `BOOL` | FB | `FALSE` | I/O alarm active |
| `Fault_AlmDiag` | `BOOL` | FB | `FALSE` | diagnostic alarm active |
| `Fault_Alm` | `BOOL` | FB | `FALSE` | overall fault |
| `Fault_AlmTmr` | `TIME` | FB | `T#0s` | I/O alarm timeout accumulator |
| `Fault_AlmNotAckd` | `BOOL` | FB | `FALSE` | alarm not acknowledged |
| `Fault_AlmNotClr` | `BOOL` | FB | `FALSE` | alarm not cleared |
| `Fault_AlmDiagLatched` | `BOOL` | FB | `FALSE` | diagnostic alarm latched |

### 4.6 Internal / retained (`Prev_*`, state)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Prev_EnableCmd` | `BOOL` | FB | `FALSE` | previous-scan value (edge detection) |
| `Prev_DisableCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_EnableSimCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_DisableSimCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_EnableAlmCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_DisableAlmCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_AlmAck` | `BOOL` | FB | `FALSE` | — |
| `Prev_AlmClr` | `BOOL` | FB | `FALSE` | — |
| `IO_State` | `eIOAlarmState` | FB | `IO_Inactive` | I/O alarm state-machine state |
| `Diag_State` | `eDiagAlarmState` | FB | `Diag_Inactive` | diagnostic state-machine state |

---

## 5. Enumerated types

```iecst
TYPE eIOAlarmState :
(
    IO_Inactive,
    IO_Pending,
    IO_ActiveUnacked,
    IO_ActiveAcked,
    IO_Interlocked,
    IO_ResetPending
);
END_TYPE

TYPE eDiagAlarmState :
(
    Diag_Inactive,
    Diag_Active
);
END_TYPE
```

---

## 6. Processing function block `FB_CM_DI`

```iecst
FUNCTION_BLOCK FB_CM_DI
VAR_IN_OUT
    rec : CM_DI;           // the control-module record (single source of truth)
END_VAR
VAR_INPUT
    Tick_1s : BOOL;        // project-global 1 s tick (alarm-timeout accumulator)
END_VAR
VAR
    // edge flags — transient working values
    EnableEdge     : BOOL;
    DisableEdge    : BOOL;
    EnableSimEdge  : BOOL;
    DisableSimEdge : BOOL;
    EnableAlmEdge  : BOOL;
    DisableAlmEdge : BOOL;
    AckEdge        : BOOL;
    ClrEdge        : BOOL;
    // derived conditions — transient
    IO_AlarmCond   : BOOL;
    IO_TimedOut    : BOOL;
END_VAR
```

### 6.1 Execution order

1. detect command edges
2. process enable / simulation / alarm-enable commands
3. compute the effective value
4. evaluate the I/O alarm state machine (conditions → timer → `CASE`)
5. evaluate the diagnostic alarm state machine
6. compute alarm flags and the overall fault output
7. store `Prev_*` for the next scan

---

## 7. Edge detection

```iecst
EnableEdge     := rec.Commands_EnableCmd     AND NOT rec.Prev_EnableCmd;
DisableEdge    := rec.Commands_DisableCmd    AND NOT rec.Prev_DisableCmd;
EnableSimEdge  := rec.Commands_EnableSimCmd  AND NOT rec.Prev_EnableSimCmd;
DisableSimEdge := rec.Commands_DisableSimCmd AND NOT rec.Prev_DisableSimCmd;
EnableAlmEdge  := rec.Commands_EnableAlmCmd  AND NOT rec.Prev_EnableAlmCmd;
DisableAlmEdge := rec.Commands_DisableAlmCmd AND NOT rec.Prev_DisableAlmCmd;
AckEdge        := rec.Commands_AlmAck        AND NOT rec.Prev_AlmAck;
ClrEdge        := rec.Commands_AlmClr        AND NOT rec.Prev_AlmClr;
```

At the end of the scan (§6.1 step 7):

```iecst
rec.Prev_EnableCmd     := rec.Commands_EnableCmd;
rec.Prev_DisableCmd    := rec.Commands_DisableCmd;
rec.Prev_EnableSimCmd  := rec.Commands_EnableSimCmd;
rec.Prev_DisableSimCmd := rec.Commands_DisableSimCmd;
rec.Prev_EnableAlmCmd  := rec.Commands_EnableAlmCmd;
rec.Prev_DisableAlmCmd := rec.Commands_DisableAlmCmd;
rec.Prev_AlmAck        := rec.Commands_AlmAck;
rec.Prev_AlmClr        := rec.Commands_AlmClr;
```

## 8. Command processing

```iecst
IF EnableEdge     THEN rec.Status_Enabled    := TRUE;  END_IF;
IF DisableEdge    THEN rec.Status_Enabled    := FALSE; END_IF;
IF EnableSimEdge  THEN rec.Status_SimEnabled := TRUE;  END_IF;
IF DisableSimEdge THEN rec.Status_SimEnabled := FALSE; END_IF;
IF EnableAlmEdge  THEN rec.Status_AlmEnabled := TRUE;  END_IF;
IF DisableAlmEdge THEN rec.Status_AlmEnabled := FALSE; END_IF;
```

## 9. Value processing

The effective value is forced to zero when disabled.

```iecst
IF NOT rec.Status_Enabled THEN
    rec.Val_Eff := FALSE;
ELSIF rec.Status_SimEnabled THEN
    rec.Val_Eff := rec.Val_Sim;
ELSE
    rec.Val_Eff := rec.Val_Raw XOR rec.Config_Invert;
END_IF;

rec.Val_Act := rec.Val_Eff;
```

## 10. I/O alarm state machine

### 10.1 Conditions

```iecst
IO_AlarmCond := rec.Status_Enabled AND rec.Status_AlmEnabled AND rec.Config_AlmOn AND rec.Fault_AlmCond;
IO_TimedOut  := (rec.Fault_AlmTmr >= rec.Config_AlmTOut);
```

### 10.2 Timer behaviour (Tick_1s-driven)

```iecst
IF NOT rec.Status_Enabled THEN
    rec.Fault_AlmTmr := T#0s;
ELSIF IO_AlarmCond THEN
    IF Tick_1s THEN
        rec.Fault_AlmTmr := rec.Fault_AlmTmr + T#1s;
    END_IF;
ELSE
    rec.Fault_AlmTmr := T#0s;
END_IF;
```

### 10.3 State machine

```iecst
CASE rec.IO_State OF

    IO_Inactive:
        rec.Fault_AlmIO := FALSE;

        IF NOT rec.Status_Enabled THEN
            rec.Fault_AlmNotAckd := FALSE;
            rec.Fault_AlmNotClr  := FALSE;

        ELSIF rec.Status_AlmEnabled AND rec.Config_AlmOn AND rec.Fault_AlmCond THEN
            rec.Fault_AlmNotAckd := TRUE;
            rec.Fault_AlmNotClr  := TRUE;

            IF IO_TimedOut THEN
                rec.IO_State    := IO_ActiveUnacked;
                rec.Fault_AlmIO := TRUE;
            ELSE
                rec.IO_State := IO_Pending;
            END_IF;
        END_IF;

    IO_Pending:
        rec.Fault_AlmIO := FALSE;

        IF NOT rec.Status_Enabled THEN
            rec.IO_State     := IO_Inactive;
            rec.Fault_AlmTmr := T#0s;

        ELSIF NOT rec.Status_AlmEnabled OR NOT rec.Config_AlmOn THEN
            rec.IO_State := IO_Pending;

        ELSIF NOT rec.Fault_AlmCond THEN
            rec.IO_State     := IO_Inactive;
            rec.Fault_AlmTmr := T#0s;

        ELSIF IO_TimedOut THEN
            rec.IO_State         := IO_ActiveUnacked;
            rec.Fault_AlmIO      := TRUE;
            rec.Fault_AlmNotAckd := TRUE;
            rec.Fault_AlmNotClr  := TRUE;
        END_IF;

    IO_ActiveUnacked:
        rec.Fault_AlmIO := TRUE;

        IF AckEdge AND rec.Fault_AlmCond AND NOT rec.Config_AlmInterlock THEN
            rec.Fault_AlmNotAckd := FALSE;
            rec.IO_State         := IO_ActiveAcked;
        END_IF;

        IF NOT rec.Fault_AlmCond THEN
            IF rec.Config_AlmPersist OR rec.Config_AlmInterlock THEN
                rec.IO_State := IO_ResetPending;
            ELSE
                rec.IO_State        := IO_Inactive;
                rec.Fault_AlmIO     := FALSE;
                rec.Fault_AlmNotClr := FALSE;
            END_IF;
        END_IF;

    IO_ActiveAcked:
        rec.Fault_AlmIO      := TRUE;
        rec.Fault_AlmNotAckd := FALSE;

        IF NOT rec.Fault_AlmCond THEN
            IF rec.Config_AlmPersist OR rec.Config_AlmInterlock THEN
                rec.IO_State := IO_ResetPending;
            ELSIF ClrEdge THEN
                rec.Fault_AlmNotClr := FALSE;
                rec.IO_State        := IO_Inactive;
                rec.Fault_AlmIO     := FALSE;
            ELSE
                rec.IO_State        := IO_Inactive;
                rec.Fault_AlmIO     := FALSE;
                rec.Fault_AlmNotClr := FALSE;
            END_IF;
        END_IF;

    IO_Interlocked:
        rec.Fault_AlmIO := TRUE;

        IF ClrEdge AND NOT rec.Fault_AlmCond THEN
            rec.Fault_AlmNotClr := FALSE;
            rec.IO_State        := IO_Inactive;
            rec.Fault_AlmIO     := FALSE;
        END_IF;

    IO_ResetPending:
        rec.Fault_AlmIO := TRUE;

        IF rec.Fault_AlmCond THEN
            IF IO_TimedOut THEN
                rec.IO_State := IO_ActiveUnacked;
            ELSE
                rec.IO_State := IO_Pending;
            END_IF;

        ELSIF ClrEdge THEN
            rec.Fault_AlmNotClr := FALSE;
            rec.IO_State        := IO_Inactive;
            rec.Fault_AlmIO     := FALSE;

        ELSE
            rec.IO_State := IO_ResetPending;
        END_IF;

END_CASE;
```

## 11. Diagnostic alarm state machine

```iecst
CASE rec.Diag_State OF

    Diag_Inactive:
        rec.Fault_AlmDiag := FALSE;

        IF rec.Status_Enabled AND rec.Fault_AlmDiagCond THEN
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

## 12. Overall fault output

```iecst
IF NOT rec.Status_Enabled THEN
    rec.Fault_Alm := FALSE;
ELSE
    rec.Fault_Alm := rec.Fault_AlmIO OR rec.Fault_AlmDiag;
END_IF;
```

## 13. Disabled-mode behavior

When `rec.Status_Enabled = FALSE`, the exposed outputs are bypassed and inactive:

```iecst
rec.Val_Act       := FALSE;
rec.Fault_AlmIO   := FALSE;
rec.Fault_AlmDiag := FALSE;
rec.Fault_Alm     := FALSE;
rec.Fault_AlmTmr  := T#0s;
```

## 14. I/O mapping (`map_io`)

| Record field | Direction | Physical | Notes |
|---|---|---|---|
| `rec.Val_Raw` | input `%I` → record | BOOL | copied in **before** the FB call |
| `rec.Fault_AlmCond` | input → record | BOOL | optional — only if a physical alarm bit is bound |
| `rec.Fault_AlmDiagCond` | input → record | BOOL | optional — only if a physical diagnostic bit is bound |

> A DI drives no physical output; `Val_Act` is consumed by conditions / phase logic, not written to
> `%Q`. Per SIGMA §5.6, M11 emits the record + FB + I/O List additively.

## 15. Timing / tick requirements

- `Tick_1s` — increments `Fault_AlmTmr` once per second while the I/O alarm condition holds; the alarm
  activates when the accumulator reaches `Config_AlmTOut`. Supplied by the project-global tick contract
  (a platform task/OB); the tick routine itself is generated per dialect in M12.

## 16. Required generator semantics  *(contract)*

- `Commands_AlmAck` and `Commands_AlmClr` are edge-triggered.
- `Val_Act` is forced to `0` when disabled.
- The I/O and diagnostic machines are independent.
- `Config_AlmPersist` and `Config_AlmInterlock` affect I/O alarm clearing; `Config_DiagInterlock`
  affects diagnostic alarm clearing.
- `Commands_AlmAck` clears only the not-acknowledged flag; `Commands_AlmClr` clears only when the
  underlying condition is absent (never resets an active alarm).
- `Status_AlmEnabled = FALSE` disables only the **I/O** alarm evaluation (the diagnostic alarm still
  runs); `Status_Enabled = FALSE` bypasses everything.
- The timer is a tick-based `TIME` accumulation; the tick source is platform-specific (M12).

## 17. Configuration & tuning

| Tunable | Default | Range | Exposed on faceplate |
|---|---|---|---|
| `Config_Invert` | `FALSE` | — | yes |
| `Config_AlmTOut` | `T#0s` | `≥ T#0s` | yes |
| `Config_AlmOn` | `TRUE` | — | yes |
| `Config_AlmPersist` | `FALSE` | — | yes |
| `Config_AlmInterlock` | `FALSE` | — | yes |
| `Config_DiagInterlock` | `FALSE` | — | yes |
| `Config_AlmClass` | `1` | vendor alarm-class range | yes |

## 18. Notes / open implementation points

- **Corrections applied during the re-cast** (interactive-finalisation, per the template): all fields
  moved into the `CM_DI` record; the FB is all-`VAR` (plus the `Tick_1s` input) and operates on `rec`,
  resolving the original `VAR_INPUT` fields that were written (`Status_*`, `Fault_AlmTmr`, …). Dropped
  the unused `TmpEnabled` / `TmpSimEnabled` / `TmpAlmEnabled` scratch variables.
- **Open point — `IO_Interlocked` is unreachable.** The state exists (and has exit logic), but no
  transition currently *enters* it; the `Config_AlmInterlock` path routes `IO_ActiveUnacked` /
  `IO_ActiveAcked` → `IO_ResetPending` instead. Decide before implementation whether interlocked alarms
  should enter `IO_Interlocked` (distinct behaviour) or whether the state should be removed.
- The timer is abstracted as a tick-based `TIME` accumulation; the exact increment mechanism is
  adapted per PLC platform (M12).
- Alarm-state retention is achieved through the record fields — no external latch logic is required.
