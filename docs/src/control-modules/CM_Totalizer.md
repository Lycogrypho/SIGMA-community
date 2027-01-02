---
title: CM_Totalizer
parent: Control modules
nav_order: 6
---

<img src="../logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# SIGMA Control Module Specification — CM_Totalizer (Flow Totalizer)

---

## 0. Metadata

| Field | Value |
|---|---|
| Type code | `CM_Totalizer` |
| Full name | Flow Totalizer |
| Category | primitive, internal (SIGMA F_0010) |
| Signal direction | none — internal |
| Physical channels | none |
| Alarm classes present | none |
| SIGMA `CmType` | `Totalizer` |
| Depends on ticks | `Tick_1s` (one second of rate) |
| Wired from | `Config_SourceTag`: an AI of the same unit, its `Val_Act` → `Val_Rate` |

## 1. Overview

Integrates a flow (or any rate) into a total: "charge 500 kg", the archetypal batch operation.
The source is an analog input of the same unit, named by `Config_SourceTag`. Each second it adds
`Val_Rate / Config_RateTimeBase` — set the time base to 60 for a rate per minute, 3600 per hour.
A rate at or below `Config_LowCutoff` adds nothing, so a transmitter's noise at zero flow does
not creep into the total. `Status_Reached` is set once the total reaches `Config_Preset`; a phase
reads the total itself (`Val_Eff`) in a condition.

## 2. Functional description

| Influencing variable | Reset | Counting | Below cut-off |
|---|:---:|:---:|:---:|
| `Commands_Reset` | 1 | 0 | 0 |
| `Val_Rate > Config_LowCutoff` | – | 1 | 0 |
| `Tick_1s` | – | 1 | – |
| **→ `Val_Total`** | **0** | **+ `Val_Rate / Config_RateTimeBase`** | **unchanged** |

## 4. Data structure — UDT `CM_Totalizer`

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Config_Tag`, `Config_Desc`, `Config_ChannelAddr`, `Config_Unit` | `STRING` | project | — | as every module |
| `Config_RateTimeBase` | `REAL` | HMI | `1.0` | seconds per unit of rate |
| `Config_LowCutoff` | `REAL` | HMI | `0.0` | a rate at or below it adds nothing |
| `Config_Preset` | `REAL` | HMI | `0.0` | the target; `0` = none |
| `Status_Reached` | `BOOL` | FB | `FALSE` | the total reached the preset |
| `Commands_Reset` | `BOOL` | EM state / SCADA | `FALSE` | level: zeroes the total, then clears itself |
| `Val_Rate` | `REAL` | generated wiring | `0.0` | the source's `Val_Act`, in engineering units |
| `Val_Total` | `LREAL` | FB | `0.0` | retained |
| `Val_Eff` | `REAL` | FB | `0.0` | the total, rounded to a `REAL`'s seven digits |

The total is an `LREAL`, which the controller must support: a `REAL` holds about seven digits, so
with 100 per hour it would stop counting at 524,288, where a second adds less than half its last
digit. Only the value read, `Val_Eff`, is rounded.

`Config_SourceTag` is design-time: `Validate` refuses one naming no module of the unit, or a
module that is not an AI.

## 6. Processing function block `FB_CM_Totalizer`

```iecst
IF rec.Commands_Reset THEN rec.Val_Total := 0.0; rec.Commands_Reset := FALSE; END_IF;
IF Tick_1s AND (rec.Val_Rate > rec.Config_LowCutoff) AND (rec.Config_RateTimeBase > 0.0) THEN
    rec.Val_Total := rec.Val_Total + REAL_TO_LREAL(rec.Val_Rate / rec.Config_RateTimeBase);
END_IF;
rec.Val_Eff := LREAL_TO_REAL(rec.Val_Total);
rec.Status_Reached := (rec.Config_Preset > 0.0) AND (rec.Val_Total >= REAL_TO_LREAL(rec.Config_Preset));
```

## 11. Generated wiring and placement

```iecst
TOT_01.Val_Rate := FT_01.Val_Act;  (* Config_SourceTag 'FT-01' *)
FB_TOT_01(rec := TOT_01, Tick_1s := Tick_1s);
```

The scan runs after the input scans, so the source's value is this scan's.

## 12. Simulation

`runtime.Accumulators` adds the source signal's value over the time base once a simulated second,
above the cut-off.
