---
title: CM_Counter
parent: Control modules
nav_order: 7
---

<img src="../logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# SIGMA Control Module Specification — CM_Counter (Event Counter)

---

## 0. Metadata

| Field | Value |
|---|---|
| Type code | `CM_Counter` |
| Full name | Event Counter |
| Category | primitive, internal (SIGMA F_0010) |
| Signal direction | none — internal |
| Physical channels | none |
| Alarm classes present | none |
| SIGMA `CmType` | `Counter` |
| Depends on ticks | none |
| Wired from | `Config_SourceTag`: a DI or DO of the same unit, its `Val_Eff` → `Val_Input` |

## 1. Overview

Counts the rising edges of a digital module of its unit — strokes, products, pulses — into
`Val_Count`, kept through a warm restart. `Status_Reached` is set once the count reaches
`Config_Preset`; a phase reads the count itself (`Val_Eff`) in a condition. An edge is seen once a
scan, so a source faster than half the scan rate is undercounted: use a hardware counter for it.

## 2. Functional description

| Influencing variable | Reset | Edge | No edge |
|---|:---:|:---:|:---:|
| `Commands_Reset` | 1 | 0 | 0 |
| `Val_Input AND NOT Prev_Input` | – | 1 | 0 |
| **→ `Val_Count`** | **0** | **+1** | **unchanged** |

## 4. Data structure — UDT `CM_Counter`

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Config_Tag`, `Config_Desc`, `Config_ChannelAddr`, `Config_Unit` | `STRING` | project | — | as every module |
| `Config_Preset` | `DINT` | HMI | `0` | the target count; `0` = none |
| `Status_Reached` | `BOOL` | FB | `FALSE` | the count reached the preset |
| `Commands_Reset` | `BOOL` | EM state / SCADA | `FALSE` | level: zeroes the count, then clears itself |
| `Val_Input` | `BOOL` | generated wiring | `FALSE` | the source's `Val_Eff` |
| `Val_Count` | `DINT` | FB | `0` | retained |
| `Val_Eff` | `REAL` | FB | `0.0` | the count |
| `Prev_Input` | `BOOL` | FB | `FALSE` | edge bookkeeping |

`Config_SourceTag` is design-time: `Validate` refuses one naming no module of the unit, or a
module that is not a DI or DO.

## 6. Processing function block `FB_CM_Counter`

```iecst
IF rec.Commands_Reset THEN rec.Val_Count := 0; rec.Commands_Reset := FALSE; END_IF;
IF rec.Val_Input AND NOT rec.Prev_Input THEN rec.Val_Count := rec.Val_Count + 1; END_IF;
rec.Prev_Input := rec.Val_Input;
rec.Val_Eff    := DINT_TO_REAL(rec.Val_Count);
rec.Status_Reached := (rec.Config_Preset > 0) AND (rec.Val_Count >= rec.Config_Preset);
```

## 11. Generated wiring and placement

```iecst
CNT_01.Val_Input := LS_01.Val_Eff;  (* Config_SourceTag 'LS-01' *)
FB_CNT_01(rec := CNT_01);
```

## 12. Simulation

`runtime.Accumulators` adds one on each simulated second whose source signal is on after one that
was off.
