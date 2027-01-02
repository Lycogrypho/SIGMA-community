---
title: CM_AI
parent: Control modules
nav_order: 3
---

<img src="../logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# SIGMA Control Module Specification — CM_AI (Generic ISA-88 Analog Input Control Module)

> Re-cast onto `_TEMPLATE.md` (M11a). Architecture: one `CM_AI` UDT per module (the single source of
> truth), processed once per scan by the reusable `FB_CM_AI`. See SIGMA §5.6 of `SIGMA DesignNotes.md` for the design
> rationale.

---

## 0. Metadata

| Field | Value |
|---|---|
| Type code | `CM_AI` |
| Full name | Generic ISA-88 Analog Input Control Module |
| Category | primitive |
| Signal direction | input |
| Physical channels | 1 × REAL input (`%I → Val_Raw`) |
| Command channels | none (value is read, not commanded) |
| Feedback channels | none |
| Alarm classes present | LL alarm ✔ · L alarm ✔ · H alarm ✔ · HH alarm ✔ |
| SIGMA `CmType` | `AI` |
| Depends on ticks | `Tick_1s` (alarm-delay counters) |

---

## 1. Overview  *(narrative — documentation)*

An Analog Input control module reads a single real-valued field sensor — a temperature transmitter,
a pressure transducer, a level instrument, a flow meter — and presents it in engineering units to
the phase logic and HMI. It applies configurable linear or logarithmic scaling from the raw signal
range to engineering units, and monitors the resulting value against four independent threshold
alarms: low-low (LL), low (L), high (H), and high-high (HH). Each alarm has its own threshold,
confirmation delay, deadband, enable bit, and latching-interlock flag. Simulation substitutes a
fixed value for the raw signal without disturbing the alarm logic. There is no auto/manual concept —
the module is a pure input.

## 2. Functional description  *(narrative — documentation)*

### 2.1 How `Val_Act` is produced

| Influencing variable | Disabled | Simulation | Normal |
|---|:---:|:---:|:---:|
| `Status_Enabled` | 0 | 1 | 1 |
| `Status_SimEnabled` | – | 1 | 0 |
| **→ `Val_Eff`** | **0.0** | **`Val_Sim`** | **`Val_Raw`** |
| **→ `Val_Act`** | **0.0** | **`scale(Val_Sim)`** | **`scale(Val_Raw)`** |

> _`scale()` maps `Val_Eff` from raw range [`Config_MinRaw`, `Config_MaxRaw`] to engineering range
> [`Config_MinAct`, `Config_MaxAct`]. `Config_LinearScale = TRUE` selects linear interpolation;
> `FALSE` selects logarithmic, which gives `Config_MinAct` when `Val_Eff` or `Config_MinRaw` is 0 or
> less. Disabled forces `Val_Act = 0.0` directly, bypassing scaling._

### 2.2 Threshold alarms (LL / L / H / HH)

All four alarms follow the same state-machine pattern. The table below uses **XX** as a placeholder
for LL, L, H, or HH; substitute the corresponding fields and parameters for each instance.

| Influencing variable | Idle | Timing | Active | Held | Auto-reset | Disabled |
|---|:---:|:---:|:---:|:---:|:---:|:---:|
| `Status_Enabled` | 1 | 1 | 1 | 1 | 1 | 0 |
| `Config_AlmOn` | – | 1 | 1 | – | – | – |
| `Config_Enable_XX` | – | 1 | 1 | – | – | – |
| `Fault_AlmXXCond` | 0 | 1 | 1 | 0 | 0 | – |
| timer ≥ `Config_XXDelay` | – | 0 | 1 | – | – | – |
| clear condition met (deadband) | – | – | 0 | 0 | 1 | – |
| `Config_XXInterlock` | – | – | – | 1 | 0 | – |
| **→ Event** | no alarm | **timing** | **alarm latches** | **stays active** | **alarm clears** | **bypassed** |

> _Trigger conditions and clear conditions per alarm class:_
> - _LL / L (low-limit): trigger when `Val_Act ≤ Config_XX`; clear when `Val_Act > Config_XX + Config_XXDeadband`._
> - _H / HH (high-limit): trigger when `Val_Act ≥ Config_XX`; clear when `Val_Act < Config_XX − Config_XXDeadband`._
>
> _`Commands_AlmAck` (rising edge) clears the shared `Fault_AlmNotAckd` at any point while any alarm
> is Active. `Commands_AlmClr` (rising edge) releases a Held alarm (condition absent + deadband, but
> interlock kept it latched). `Fault_AlmNotClr` is the live OR of all four latch flags._

When disabled the output is forced `0.0` and all alarms are bypassed.

## 3. Operator / faceplate interface  *(narrative — documentation)*

- **Editable configuration:** `Config_MinRaw`, `Config_MaxRaw`, `Config_MinAct`, `Config_MaxAct`,
  `Config_LinearScale`, `Config_AlmOn`, `Config_AlmClass`; per-alarm: `Config_XX`,
  `Config_XXDelay`, `Config_XXDeadband`, `Config_Enable_XX`, `Config_XXInterlock`
  (plus read-only `Config_Tag` / `Config_Desc` / `Config_ChannelAddr` / `Config_Unit`).
- **Operator commands:** Enable / Disable, EnableSim / DisableSim, AlmAck, AlmClr.
- **Displayed status & alarms:** `Status_Enabled`, `Status_SimEnabled`, `Val_Raw`, `Val_Act`,
  `Fault_Alm`, `Fault_AlmLL`, `Fault_AlmL`, `Fault_AlmH`, `Fault_AlmHH`, `Fault_AlmNotAckd`,
  `Fault_AlmNotClr`, `Fault_AlmLLLatched`, `Fault_AlmLLatched`, `Fault_AlmHLatched`,
  `Fault_AlmHHLatched`.
- **Coming from phase logic / parameters (not the faceplate):** none (AI is a pure input).

---

## 4. Data structure — UDT `CM_AI`  *(single source of truth)*

### 4.1 Configuration (`Config_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Config_Tag` | `STRING` | project | — | SIGMA `Tag` |
| `Config_Desc` | `STRING` | project | — | SIGMA `description` |
| `Config_ChannelAddr` | `STRING` | project | — | physical input channel (informational; `map_io` uses the `Binding`) |
| `Config_Unit` | `STRING` | HMI | `''` | engineering unit / label |
| `Config_MinRaw` | `REAL` | HMI | `0.0` | raw signal minimum |
| `Config_MaxRaw` | `REAL` | HMI | `100.0` | raw signal maximum |
| `Config_MinAct` | `REAL` | HMI | `0.0` | engineering range minimum |
| `Config_MaxAct` | `REAL` | HMI | `100.0` | engineering range maximum |
| `Config_LinearScale` | `BOOL` | HMI | `TRUE` | `TRUE` = linear; `FALSE` = logarithmic |
| `Config_AlmOn` | `BOOL` | HMI | `TRUE` | global alarm enable (gates all four classes) |
| `Config_AlmClass` | `INT` | HMI | `1` | alarm class / priority |
| `Config_LL` | `REAL` | HMI | `0.0` | low-low threshold (engineering units) |
| `Config_L` | `REAL` | HMI | `10.0` | low threshold |
| `Config_H` | `REAL` | HMI | `90.0` | high threshold |
| `Config_HH` | `REAL` | HMI | `100.0` | high-high threshold |
| `Config_LLDelay` | `UINT` | HMI | `0` | LL confirmation delay (seconds) |
| `Config_LDelay` | `UINT` | HMI | `0` | L confirmation delay |
| `Config_HDelay` | `UINT` | HMI | `0` | H confirmation delay |
| `Config_HHDelay` | `UINT` | HMI | `0` | HH confirmation delay |
| `Config_LLDeadband` | `REAL` | HMI | `0.0` | LL hysteresis band (engineering units) |
| `Config_LDeadband` | `REAL` | HMI | `0.0` | L hysteresis band |
| `Config_HDeadband` | `REAL` | HMI | `0.0` | H hysteresis band |
| `Config_HHDeadband` | `REAL` | HMI | `0.0` | HH hysteresis band |
| `Config_Enable_LL` | `BOOL` | HMI | `TRUE` | enable LL alarm |
| `Config_Enable_L` | `BOOL` | HMI | `TRUE` | enable L alarm |
| `Config_Enable_H` | `BOOL` | HMI | `TRUE` | enable H alarm |
| `Config_Enable_HH` | `BOOL` | HMI | `TRUE` | enable HH alarm |
| `Config_LLInterlock` | `BOOL` | HMI | `FALSE` | keep LL alarm latched until condition clears |
| `Config_LInterlock` | `BOOL` | HMI | `FALSE` | keep L alarm latched until condition clears |
| `Config_HInterlock` | `BOOL` | HMI | `FALSE` | keep H alarm latched until condition clears |
| `Config_HHInterlock` | `BOOL` | HMI | `FALSE` | keep HH alarm latched until condition clears |

### 4.2 Status (`Status_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Status_Enabled` | `BOOL` | FB (via cmd) | `FALSE` | module enabled |
| `Status_SimEnabled` | `BOOL` | FB (via cmd) | `FALSE` | simulation active |

### 4.3 Commands (`Commands_*`)  — all edge-triggered

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Commands_EnableCmd` | `BOOL` | faceplate | `FALSE` | enable |
| `Commands_DisableCmd` | `BOOL` | faceplate | `FALSE` | disable |
| `Commands_EnableSimCmd` | `BOOL` | faceplate | `FALSE` | enable simulation |
| `Commands_DisableSimCmd` | `BOOL` | faceplate | `FALSE` | disable simulation |
| `Commands_AlmAck` | `BOOL` | faceplate | `FALSE` | acknowledge all active alarms |
| `Commands_AlmClr` | `BOOL` | faceplate | `FALSE` | clear latched alarms whose condition is absent |

### 4.4 Values (`Val_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Val_Raw` | `REAL` | map_io | `0.0` | raw physical input (before scaling) |
| `Val_Sim` | `REAL` | HMI | `0.0` | simulation value (engineering units) |
| `Val_Eff` | `REAL` | FB | `0.0` | effective raw value (raw or sim, before scaling) |
| `Val_Act` | `REAL` | FB | `0.0` | actual process value in engineering units |

### 4.5 Faults (`Fault_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Fault_AlmLLCond` | `BOOL` | FB | `FALSE` | LL condition: `Val_Act ≤ Config_LL` (computed) |
| `Fault_AlmLCond` | `BOOL` | FB | `FALSE` | L condition: `Val_Act ≤ Config_L` (computed) |
| `Fault_AlmHCond` | `BOOL` | FB | `FALSE` | H condition: `Val_Act ≥ Config_H` (computed) |
| `Fault_AlmHHCond` | `BOOL` | FB | `FALSE` | HH condition: `Val_Act ≥ Config_HH` (computed) |
| `Fault_AlmLL` | `BOOL` | FB | `FALSE` | LL alarm active |
| `Fault_AlmL` | `BOOL` | FB | `FALSE` | L alarm active |
| `Fault_AlmH` | `BOOL` | FB | `FALSE` | H alarm active |
| `Fault_AlmHH` | `BOOL` | FB | `FALSE` | HH alarm active |
| `Fault_Alm` | `BOOL` | FB | `FALSE` | overall fault (OR of all active alarms) |
| `Fault_AlmNotAckd` | `BOOL` | FB | `FALSE` | alarm not acknowledged (shared) |
| `Fault_AlmNotClr` | `BOOL` | FB | `FALSE` | live OR of all four latch flags |
| `Fault_AlmLLLatched` | `BOOL` | FB | `FALSE` | LL alarm latched |
| `Fault_AlmLLatched` | `BOOL` | FB | `FALSE` | L alarm latched |
| `Fault_AlmHLatched` | `BOOL` | FB | `FALSE` | H alarm latched |
| `Fault_AlmHHLatched` | `BOOL` | FB | `FALSE` | HH alarm latched |

### 4.6 Internal / retained (`Prev_*`, state, timers)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Prev_EnableCmd` | `BOOL` | FB | `FALSE` | previous-scan value (edge detection) |
| `Prev_DisableCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_EnableSimCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_DisableSimCmd` | `BOOL` | FB | `FALSE` | — |
| `Prev_AlmAck` | `BOOL` | FB | `FALSE` | — |
| `Prev_AlmClr` | `BOOL` | FB | `FALSE` | — |
| `LL_State` | `eACMAlarmState` | FB | `Al_Inactive` | LL alarm state-machine state |
| `L_State` | `eACMAlarmState` | FB | `Al_Inactive` | L alarm state-machine state |
| `H_State` | `eACMAlarmState` | FB | `Al_Inactive` | H alarm state-machine state |
| `HH_State` | `eACMAlarmState` | FB | `Al_Inactive` | HH alarm state-machine state |
| `LL_Timer` | `UINT` | FB | `0` | LL delay counter (Tick_1s ticks) |
| `L_Timer` | `UINT` | FB | `0` | L delay counter |
| `H_Timer` | `UINT` | FB | `0` | H delay counter |
| `HH_Timer` | `UINT` | FB | `0` | HH delay counter |

---

## 5. Enumerated types

```iecst
TYPE eACMAlarmState :
(
    Al_Inactive,
    Al_Delay,
    Al_Active
);
END_TYPE
```

---

## 6. Processing function block `FB_CM_AI`

```iecst
FUNCTION_BLOCK FB_CM_AI
VAR_IN_OUT
    rec : CM_AI;             // the control-module record (single source of truth)
END_VAR
VAR_INPUT
    Tick_1s : BOOL;          // project-global 1-second tick (alarm delay counters)
END_VAR
VAR
    // edge flags — transient working values
    EnableEdge     : BOOL;
    DisableEdge    : BOOL;
    EnableSimEdge  : BOOL;
    DisableSimEdge : BOOL;
    AckEdge        : BOOL;
    ClrEdge        : BOOL;
END_VAR
```

### 6.1 Execution order

1. detect command edges
2. process enable / sim commands
3. compute effective value (`Val_Eff`) and scaled actual value (`Val_Act`)
4. compute threshold alarm conditions (`Fault_AlmXXCond`)
5. evaluate LL / L / H / HH alarm state machines
6. apply acknowledge / clear; recompute `Fault_AlmNotClr`
7. compute overall fault output
8. store `Prev_*` for the next scan

---

## 7. Edge detection

```iecst
EnableEdge     := rec.Commands_EnableCmd     AND NOT rec.Prev_EnableCmd;
DisableEdge    := rec.Commands_DisableCmd    AND NOT rec.Prev_DisableCmd;
EnableSimEdge  := rec.Commands_EnableSimCmd  AND NOT rec.Prev_EnableSimCmd;
DisableSimEdge := rec.Commands_DisableSimCmd AND NOT rec.Prev_DisableSimCmd;
AckEdge        := rec.Commands_AlmAck        AND NOT rec.Prev_AlmAck;
ClrEdge        := rec.Commands_AlmClr        AND NOT rec.Prev_AlmClr;
```

At the end of the scan (§6.1 step 8):

```iecst
rec.Prev_EnableCmd     := rec.Commands_EnableCmd;
rec.Prev_DisableCmd    := rec.Commands_DisableCmd;
rec.Prev_EnableSimCmd  := rec.Commands_EnableSimCmd;
rec.Prev_DisableSimCmd := rec.Commands_DisableSimCmd;
rec.Prev_AlmAck        := rec.Commands_AlmAck;
rec.Prev_AlmClr        := rec.Commands_AlmClr;
```

## 8. Command processing

```iecst
IF EnableEdge     THEN rec.Status_Enabled    := TRUE;  END_IF;
IF DisableEdge    THEN rec.Status_Enabled    := FALSE; END_IF;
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
ELSE
    rec.Val_Eff := rec.Val_Raw;
END_IF;
```

### 9.2 Scaling

```iecst
IF NOT rec.Status_Enabled THEN
    rec.Val_Act := 0.0;
ELSIF rec.Config_LinearScale THEN
    rec.Val_Act := rec.Config_MinAct +
                   ((rec.Val_Eff - rec.Config_MinRaw) *
                    (rec.Config_MaxAct - rec.Config_MinAct)) /
                   (rec.Config_MaxRaw - rec.Config_MinRaw);
ELSIF (rec.Val_Eff <= 0.0) OR (rec.Config_MinRaw <= 0.0) THEN  (* no logarithm: the low end *)
    rec.Val_Act := rec.Config_MinAct;
ELSE
    rec.Val_Act := rec.Config_MinAct +
                   ((LN(rec.Val_Eff) - LN(rec.Config_MinRaw)) /
                    (LN(rec.Config_MaxRaw) - LN(rec.Config_MinRaw))) *
                   (rec.Config_MaxAct - rec.Config_MinAct);
END_IF;
```

### 9.3 Threshold alarm conditions

```iecst
rec.Fault_AlmLLCond := rec.Val_Act <= rec.Config_LL;
rec.Fault_AlmLCond  := rec.Val_Act <= rec.Config_L;
rec.Fault_AlmHCond  := rec.Val_Act >= rec.Config_H;
rec.Fault_AlmHHCond := rec.Val_Act >= rec.Config_HH;
```

## 10. Alarm state machines

All four alarms share the same three-state pattern (`Al_Inactive → Al_Delay → Al_Active`). The LL
machine is written in full; L / H / HH follow identically — substitute the parameter column from
the table at the end of this section.

### 10.1 LL alarm state machine

```iecst
CASE rec.LL_State OF

    Al_Inactive:
        rec.Fault_AlmLL := FALSE;

        IF rec.Status_Enabled AND rec.Config_AlmOn
           AND rec.Config_Enable_LL AND rec.Fault_AlmLLCond THEN
            rec.LL_State  := Al_Delay;
            rec.LL_Timer  := 0;
        END_IF;

    Al_Delay:
        rec.Fault_AlmLL := FALSE;

        IF NOT (rec.Status_Enabled AND rec.Config_AlmOn
                AND rec.Config_Enable_LL AND rec.Fault_AlmLLCond) THEN
            rec.LL_State := Al_Inactive;
            rec.LL_Timer := 0;

        ELSIF Tick_1s THEN
            rec.LL_Timer := rec.LL_Timer + 1;
            IF rec.LL_Timer >= rec.Config_LLDelay THEN
                rec.LL_State         := Al_Active;
                rec.Fault_AlmLL      := TRUE;
                rec.Fault_AlmNotAckd := TRUE;
                rec.Fault_AlmLLLatched := TRUE;
            END_IF;
        END_IF;

    Al_Active:
        rec.Fault_AlmLL := TRUE;

        IF NOT rec.Status_Enabled THEN
            rec.LL_State   := Al_Inactive;
            rec.Fault_AlmLL := FALSE;

        ELSIF rec.Val_Act > (rec.Config_LL + rec.Config_LLDeadband) THEN
            IF rec.Config_LLInterlock THEN
                IF ClrEdge THEN
                    rec.LL_State           := Al_Inactive;
                    rec.Fault_AlmLL        := FALSE;
                    rec.Fault_AlmLLLatched := FALSE;
                END_IF;
            ELSE
                rec.LL_State           := Al_Inactive;
                rec.Fault_AlmLL        := FALSE;
                rec.Fault_AlmLLLatched := FALSE;
            END_IF;
        END_IF;

        IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

END_CASE;
```

### 10.2 L / H / HH alarm state machines

Same pattern as §10.1. Parameter substitution:

| Parameter | LL | L | H | HH |
|---|---|---|---|---|
| State variable | `rec.LL_State` | `rec.L_State` | `rec.H_State` | `rec.HH_State` |
| Timer | `rec.LL_Timer` | `rec.L_Timer` | `rec.H_Timer` | `rec.HH_Timer` |
| Alarm output | `rec.Fault_AlmLL` | `rec.Fault_AlmL` | `rec.Fault_AlmH` | `rec.Fault_AlmHH` |
| Condition | `rec.Fault_AlmLLCond` | `rec.Fault_AlmLCond` | `rec.Fault_AlmHCond` | `rec.Fault_AlmHHCond` |
| Latch flag | `rec.Fault_AlmLLLatched` | `rec.Fault_AlmLLatched` | `rec.Fault_AlmHLatched` | `rec.Fault_AlmHHLatched` |
| Enable | `rec.Config_Enable_LL` | `rec.Config_Enable_L` | `rec.Config_Enable_H` | `rec.Config_Enable_HH` |
| Delay | `rec.Config_LLDelay` | `rec.Config_LDelay` | `rec.Config_HDelay` | `rec.Config_HHDelay` |
| Interlock | `rec.Config_LLInterlock` | `rec.Config_LInterlock` | `rec.Config_HInterlock` | `rec.Config_HHInterlock` |
| Clear condition | `Val_Act > Config_LL + Config_LLDeadband` | `Val_Act > Config_L + Config_LDeadband` | `Val_Act < Config_H − Config_HDeadband` | `Val_Act < Config_HH − Config_HHDeadband` |

## 11. Acknowledge and clear rules

```iecst
IF AckEdge THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

// Fault_AlmNotClr is live — recomputed each scan as the OR of all latch flags
rec.Fault_AlmNotClr := rec.Fault_AlmLLLatched OR rec.Fault_AlmLLatched
                    OR rec.Fault_AlmHLatched   OR rec.Fault_AlmHHLatched;
```

Acknowledge clears the shared not-acknowledged flag and covers all simultaneously active alarms.
`Fault_AlmNotClr` reflects whether any latched alarm remains; it clears automatically when all
latches are gone (whether by auto-reset or by operator Clear releasing an interlock-held alarm).

## 12. Overall fault output

```iecst
IF NOT rec.Status_Enabled THEN
    rec.Fault_Alm := FALSE;
ELSE
    rec.Fault_Alm := rec.Fault_AlmLL OR rec.Fault_AlmL
                  OR rec.Fault_AlmH  OR rec.Fault_AlmHH;
END_IF;
```

## 13. Disabled-mode behavior

When `rec.Status_Enabled = FALSE`, the output is forced safe and alarm signalling is bypassed:

```iecst
rec.Val_Act    := 0.0;
rec.Fault_AlmLL := FALSE;
rec.Fault_AlmL  := FALSE;
rec.Fault_AlmH  := FALSE;
rec.Fault_AlmHH := FALSE;
rec.Fault_Alm   := FALSE;
```

---

## 14. I/O mapping (`map_io`)

| Record field | Direction | Physical | Notes |
|---|---|---|---|
| `rec.Val_Raw` | input `%I…` → record | REAL | copied in **before** the FB call |

> The AI has no physical output. Per the M11↔M12 boundary (SIGMA §5.6), M11 emits the record + FB +
> I/O List **additively**; the physical `%I → Val_Raw` assignment is handled by `map_io`.

## 15. Timing / tick requirements

- `Tick_1s` — increments each alarm's delay counter (`XX_Timer`) by 1 per second while the alarm
  condition is sustained in `Al_Delay`. When `Config_XXDelay = 0` the alarm bypasses `Al_Delay`
  and latches immediately on the first scan the condition is TRUE.

## 16. Required generator semantics  *(contract)*

- `Status_Enabled = FALSE` forces `Val_Act = 0.0`, resets all alarm states to `Al_Inactive`, and
  bypasses all alarm outputs.
- `Status_SimEnabled = TRUE` substitutes `Val_Sim` for `Val_Raw` before scaling.
- `Config_LinearScale = TRUE` selects linear scaling; `FALSE` selects logarithmic, which
  takes no logarithm of 0 or less: `Val_Act` is then `Config_MinAct`.
- Threshold conditions are evaluated on `Val_Act` (post-scaling), not on `Val_Raw`.
- Deadband is applied **only to the clear condition**, not to the initial trigger threshold.
  - Low-limit alarms (LL, L): clear when `Val_Act > threshold + deadband`.
  - High-limit alarms (H, HH): clear when `Val_Act < threshold − deadband`.
- Alarm delay: the alarm enters `Al_Delay` immediately on trigger and latches only when
  `XX_Timer ≥ Config_XXDelay` (counted via `Tick_1s`). If the condition clears before the timer
  expires, the machine returns to `Al_Inactive` and the timer resets.
- `Config_XXInterlock = TRUE` keeps a triggered alarm latched after condition + deadband clears;
  `Commands_AlmClr` (rising edge) is the only release path.
- `Commands_AlmAck` clears only `Fault_AlmNotAckd` — never resets any alarm.
- `Fault_AlmNotClr` is the live OR of all four latch flags.

## 17. Configuration & tuning

| Tunable | Default | Range | Exposed on faceplate |
|---|---|---|---|
| `Config_MinRaw` | `0.0` | any REAL < `Config_MaxRaw` | yes |
| `Config_MaxRaw` | `100.0` | any REAL > `Config_MinRaw` | yes |
| `Config_MinAct` | `0.0` | any REAL | yes |
| `Config_MaxAct` | `100.0` | any REAL | yes |
| `Config_LinearScale` | `TRUE` | — | yes |
| `Config_AlmOn` | `TRUE` | — | yes |
| `Config_AlmClass` | `1` | vendor alarm-class range | yes |
| `Config_LL` / `Config_L` / `Config_H` / `Config_HH` | `0.0 / 10.0 / 90.0 / 100.0` | engineering units | yes |
| `Config_LLDelay` … `Config_HHDelay` | `0` | UINT (seconds) | yes |
| `Config_LLDeadband` … `Config_HHDeadband` | `0.0` | engineering units ≥ 0 | yes |
| `Config_Enable_LL` … `Config_Enable_HH` | `TRUE` | — | yes |
| `Config_LLInterlock` … `Config_HHInterlock` | `FALSE` | — | yes |

## 18. Notes / open implementation points

- **Corrections applied during the re-cast:**
  - All fields moved into the `CM_AI` record; the FB is all-`VAR` and operates on `rec.*` —
    resolving the original spec's `VAR_INPUT` fields that were written (`Status_Enabled`,
    `Status_SimEnabled`).
  - The original had `Fault_LLCond` / `Fault_LCond` / `Fault_HCond` / `Fault_HHCond` as
    `VAR_INPUT` and a separate `Fault_AlmLLCond` computed from `Val_Act`. The duplicate external
    inputs are removed; `Fault_AlmXXCond` is now solely computed by the FB from `Val_Act`.
  - Added `Commands_AlmClr` and `Prev_AlmClr` (were missing entirely). Without Clear, an
    interlock-held alarm had no operator release path — a correctness bug in the original.
  - `Fault_AlmNotClr` added (was missing). Implemented as the live OR of all latch flags.
  - Dropped `Config_AlmPersist` (was listed in `VAR_INPUT` but never referenced in logic).
  - Dropped `Al_ResetPending` from the enum (was defined but never used in any state machine).
  - Normalized `Config_InputChannelAddr` → `Config_ChannelAddr`.
  - The original `VAR_OUTPUT` block was severely partial (only LL shown); all four alarm outputs
    are now fully specified in §4.5 and §10.
- **Threshold ordering:** the generator or commissioning procedure should verify `Config_LL ≤
  Config_L ≤ Config_H ≤ Config_HH`. Overlapping thresholds are not guarded by the FB.
- For logarithmic scaling, set `Config_MinRaw` and `Config_MaxRaw` above 0. With the default
  `Config_MinRaw` of 0 the value stays at `Config_MinAct`, and `sigma validate` and `sigma generate`
  print a note.
- `Fault_AlmNotAckd` is shared across all four alarm classes. A single `Commands_AlmAck` pulse
  acknowledges all simultaneously active alarms. If per-class independent acknowledgement is
  needed, replace with `Fault_AlmLLNotAckd` etc. in a future revision.
- `Fault_AlmNotClr` being a live OR means it clears automatically on auto-reset (no interlock).
  This is intentional: auto-reset does not require operator action, so there is nothing "not
  cleared" by the operator.
