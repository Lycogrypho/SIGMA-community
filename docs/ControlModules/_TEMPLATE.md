# SIGMA Control Module Specification — «CM_TYPE» («Full name»)

> **Canonical CM specification template.**
> Copy this file to `docs/src/control-modules/CM_<TYPE>.md` and fill every «placeholder».
> A completed spec is **both** the implementation blueprint for the code generators **and** the
> end-user documentation for the control module — so keep the narrative sections (1–3) readable by
> a process/commissioning engineer, and the technical sections (4–18) precise enough to generate
> from.

---

## How to use this template

**Architecture (SIGMA M11 — see SIGMA ToDo.md §3.11).** Every control-module *type* is described by:

1. a **data structure** — one UDT/`STRUCT` per CM type (`CM_<TYPE>`) that is the **single source of
   truth**: it carries the module's configuration, status, commands, values and faults;
2. a **reusable processing function block** — one `FB_CM_<TYPE>` per type that implements the logic
   **once**. It takes the record by reference (`VAR_IN_OUT rec : CM_<TYPE>`), reads it, computes
   status/alarms, and writes it back. **Every FB variable is internal (`VAR`)** — nothing that
   changes is a read-only `VAR_INPUT`; the record is the only mutable state.
3. **One instance per control module.** The generator emits a named record per CM (e.g. `LSH_Tank :
   CM_DI;`) and **one FB call per CM** (`FB_CM_DI(rec := LSH_Tank, ...ticks);`). The FB template and
   the UDT are emitted **once per project**; the records and calls are emitted per CM. (This is the
   portable "option (a)" baseline. The array-batch "option (b)" — one `CM_<TYPE>_Recs` array
   per type and one FB instance in a `FOR` loop — is `generate --cm-layout batched` for ST, and
   the dialects that offer it, since SIGMA F_0011. It requires that the FB keep **no state of its own across calls**: anything
   persistent belongs in the record.)

**Ownership of fields (who writes what).** State this per field in §4:
- **HMI faceplate (end user)** — configuration fields and toggle/mode commands;
- **Phase / EM logic (or phase parameters)** — setpoints and automatic commands;
- **I/O map (`map_io`)** — raw physical values in, actuated values out (from the project `Binding`);
- **FB** — status, alarms, effective values, edge/`Prev_*` bookkeeping.

**Naming convention (grouped field prefixes).** Use these prefixes on record fields so config /
status / commands / values / faults are visually separated (they map to SIGMA's `Tag` /
`description` / `Binding` — the richer names only add the group distinction):

| Prefix | Meaning | Typically written by |
|---|---|---|
| `Config_` | static configuration / tuning | HMI faceplate |
| `Status_` | operating status flags | FB (some toggled by faceplate commands) |
| `Commands_` | momentary/toggle commands & auto inputs | HMI faceplate / phase logic |
| `Val_` | process values (raw, sim, effective, actual) | I/O map, phase logic, FB |
| `Fault_` | alarm outputs / latches / timers | FB |
| `Prev_` | previous-scan values for edge detection | FB (internal bookkeeping) |

**Placeholders & conventions in this template.**
- «…» marks text to replace. `> _Guidance:_` blockquotes are instructions — delete them in the final spec.
- Sections marked **(if applicable)** are optional: include them only when the CM type needs them
  (e.g. a Digital Output has diagnostic alarms only — no I/O timeout alarm; an analog input may add
  range/threshold alarms).
- ST code blocks are tagged ```iecst``` and are the **generation blueprint** — the generator's ST
  template must reproduce their semantics exactly; other dialects adapt idiomatically.

---

## 0. Metadata

| Field | Value |
|---|---|
| Type code | `CM_«TYPE»` |
| Full name | «e.g. Generic ISA-88 Digital Input Control Module» |
| Category | «primitive \| composite» |
| Signal direction | «input \| output \| bidirectional» |
| Physical channels | «e.g. 1 × BOOL input» |
| Command channels | «e.g. none / 1 × BOOL output / 1 × REAL setpoint» |
| Feedback channels | «e.g. none / 1 × BOOL» |
| Alarm classes present | «I/O alarm ✔ / ✘ · Diagnostic alarm ✔ / ✘ · other» |
| SIGMA `CmType` / composite | «AI \| DI \| AO \| DO \| CM_V2S \| …» |
| Depends on ticks | «e.g. Tick_1s (alarm timeout)» |

---

## 1. Overview  *(narrative — documentation)*

> _Guidance: 2–4 sentences a process engineer can read. What does this CM represent in the field,
> what is it for, and when should a project use it? Name typical instruments/actuators it models._

«overview»

## 2. Functional description  *(narrative — documentation)*

> _Guidance: use **decision tables** — one per logical concern — instead of prose. Each table has:_
> - _rows = the variables that influence the outcome (`–` = don't care);_
> - _columns = the meaningful combinations to distinguish;_
> - _last row = the resulting event or output value._
>
> _Three standard tables cover most CM types; add or omit as needed:_

### 2.1 How `Val_Act` is produced

> _Guidance: columns = the priority cases (e.g. Disabled / Interlock / Simulation / Auto / Manual /
> Normal); rows = the influencing variables (`Status_Enabled`, `Status_SimEnabled`, `Config_Invert`,
> …); last row = the resulting `Val_Act`. Use `1`/`0` for booleans, short text for complex values,
> `–` for don't-care._

| Influencing variable | «case 1» | «case 2» | «case 3» | … |
|---|:---:|:---:|:---:|:---:|
| `Status_Enabled` | 0 | … | … | … |
| «variable» | – | … | … | … |
| **→ `Val_Act`** | **«safe value»** | **…** | **…** | **…** |

### 2.2 «I/O / output-status alarm»  *(if applicable)*

> _Guidance: columns = the meaningful alarm lifecycle events (Idle / Timing / Trigger / Acknowledge /
> Reset-auto / Reset-pending / Reset-by-Clear / Disabled). Rows = each flag or config that drives a
> transition. Last row = the event name and key state change. Add a note below for Ack/Clear
> semantics that don't fit a cell._

| Influencing variable | Idle | Timing | Trigger | Acknowledge | Reset (auto) | Reset (by Clear) | Disabled |
|---|:---:|:---:|:---:|:---:|:---:|:---:|:---:|
| `Status_Enabled` | 1 | 1 | 1 | 1 | 1 | 1 | 0 |
| `Fault_AlmCond` | 0 | 1 | 1 | 1 | 0 | 0 | – |
| «variable» | … | … | … | … | … | … | … |
| **→ Event** | no alarm | **timer running** | **alarm ON** | **acked** | **alarm OFF** | **alarm OFF** | **bypassed** |

> _Notes: Acknowledge lowers only `Fault_AlmNotAckd` — never turns the alarm off. Clear acts only on
> the rising edge and only while the alarm condition is absent — never resets an active alarm._

### 2.3 «Diagnostic alarm»  *(if applicable)*

> _Guidance: compact table — columns = Idle / Trigger / Held (interlock) / Cleared; rows = the
> flags that gate each transition._

| Influencing variable | Idle | Trigger | Held | Cleared |
|---|:---:|:---:|:---:|:---:|
| `Status_Enabled` | 1 | 1 | 1 | 1 |
| `Fault_AlmDiagCond` | 0 | 1 (rising) | 0 | 0 |
| `Config_DiagInterlock` | – | – | 1 | 0 |
| `Commands_AlmClr` (rising edge) | – | – | – | 1 |
| **→ Event** | no diag alarm | **latched** | **stays latched** | **cleared** |

> _Close §2 with one sentence on disabled-mode bypass (value forced safe, timer reset, alarms
> bypassed)._

## 3. Operator / faceplate interface  *(narrative — documentation)*

> _Guidance: list what the end user sees and controls on the HMI faceplate — which `Config_*` fields
> are editable, which `Commands_*` buttons exist (enable/disable, auto/manual, ack, clear, …), and
> which `Status_*` / `Fault_*` items are displayed. This defines the faceplate contract and the
> config-ownership boundary._

- **Editable configuration:** «list `Config_*` fields exposed on the faceplate»
- **Operator commands:** «list `Commands_*` toggles/buttons»
- **Displayed status & alarms:** «list `Status_*` / `Fault_*` items»
- **Coming from phase logic / parameters (not the faceplate):** «setpoints, automatic commands»

---

## 4. Data structure — UDT `CM_«TYPE»`  *(single source of truth)*

> _Guidance: one row per field. Group by prefix. State **Written by** (faceplate / phase / map_io /
> FB) and a **Default**. This table generates the UDT and drives the faceplate + I/O-list artifacts._

### 4.1 Configuration (`Config_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Config_Tag` | `STRING` | project | — | SIGMA `Tag` |
| `Config_Desc` | `STRING` | project | — | SIGMA `description` |
| «Config_…» | «TYPE» | HMI | «default» | «description» |

### 4.2 Status (`Status_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Status_Enabled` | `BOOL` | FB / faceplate cmd | `FALSE` | module enabled |
| «Status_…» | «TYPE» | «who» | «default» | «description» |

### 4.3 Commands (`Commands_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Commands_EnableCmd` | `BOOL` | faceplate | `FALSE` | edge → enable |
| «Commands_…» | «TYPE» | «faceplate/phase» | «default» | «description» |

### 4.4 Values (`Val_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Val_Raw` | «BOOL/REAL» | map_io | — | raw physical input (if any) |
| `Val_Act` | «BOOL/REAL» | FB → map_io | — | actuated / processed value |
| «Val_…» | «TYPE» | «who» | «default» | «description» |

### 4.5 Faults (`Fault_*`)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Fault_Alm` | `BOOL` | FB | `FALSE` | overall fault |
| «Fault_…» | «TYPE» | FB | «default» | «description» |

### 4.6 Internal / retained (`Prev_*`, state vars)

| Field | Type | Written by | Default | Description |
|---|---|---|---|---|
| `Prev_…` | `BOOL` | FB | `FALSE` | previous-scan value for edge detection |
| «state var» | «enum» | FB | «init» | alarm state-machine state |

---

## 5. Enumerated types

> _Guidance: declare the state enums the alarm/mode state machines use. Omit if none._

```iecst
TYPE «eName» :
(
    «Member1»,
    «Member2»
);
END_TYPE
```

---

## 6. Processing function block `FB_CM_«TYPE»`

> _Guidance: the FB is stateless beyond the record. Interface = the record by reference plus the tick
> contract it needs. All working variables are `VAR` and derived from `rec` each scan._

```iecst
FUNCTION_BLOCK FB_CM_«TYPE»
VAR_IN_OUT
    rec : CM_«TYPE»;          // the control-module record (single source of truth)
END_VAR
VAR_INPUT
    Tick_1s : BOOL;           // project-global tick contract (include only ticks used)
END_VAR
VAR
    // working copies / edge flags / temporaries — all internal
END_VAR
```

### 6.1 Execution order

The FB shall execute once per scan in this order:

1. detect command edges (from `rec.Commands_*` vs `rec.Prev_*`)
2. process enable / mode / sim commands
3. compute the effective/actual value(s)
4. evaluate the alarm state machine(s) *(if applicable)*
5. compute acknowledge / clear
6. compute the overall fault output
7. store `Prev_*` for the next scan

---

## 7. Edge detection

```iecst
«EdgeFlag» := rec.Commands_«X» AND NOT rec.Prev_«X»;
```

At the end of the scan, store previous states:

```iecst
rec.Prev_«X» := rec.Commands_«X»;
```

## 8. Command processing

```iecst
IF «EnableEdge» THEN rec.Status_Enabled := TRUE;  END_IF;
IF «DisableEdge» THEN rec.Status_Enabled := FALSE; END_IF;
// «mode / sim / alarm-enable commands»
```

## 9. Value processing

> _Guidance: state the priority (disabled → sim → auto/manual → raw) and inversion handling. Force
> the safe value when disabled._

```iecst
IF NOT rec.Status_Enabled THEN
    rec.Val_Act := «safe value»;
ELSE
    // «effective-value selection»
END_IF;
```

## 10. Alarm state machine(s)  *(if applicable)*

> _Guidance: one subsection per alarm machine the CM has (e.g. I/O alarm with timeout; diagnostic
> alarm). Give: 10.x.1 conditions, 10.x.2 timer behaviour (if timed), 10.x.3 the `CASE` state
> machine. Reuse the canonical shapes from CM_DI (timed I/O alarm) and CM_DO (diagnostic-only)._

### 10.1 «I/O alarm» *(if applicable)*

```iecst
// conditions, optional timer, CASE «state» OF ... END_CASE;
```

### 10.2 «Diagnostic alarm» *(if applicable)*

```iecst
CASE rec.«DiagState» OF
    // ...
END_CASE;
```

## 11. Acknowledge and clear rules

> _Guidance: both are **edge-triggered**. Acknowledge clears only the not-acknowledged flag; Clear
> acts only on the rising edge and only when the underlying condition is absent — it must not
> forcibly reset an active alarm._

```iecst
IF «AckEdge» THEN rec.Fault_AlmNotAckd := FALSE; END_IF;

IF «ClrEdge» THEN
    IF NOT «alarm condition» THEN
        rec.Fault_AlmNotClr := FALSE;
    END_IF;
END_IF;
```

## 12. Overall fault output

```iecst
IF NOT rec.Status_Enabled THEN
    rec.Fault_Alm := FALSE;
ELSE
    rec.Fault_Alm := «OR of the active alarm outputs»;
END_IF;
```

## 13. Disabled-mode behavior

When `rec.Status_Enabled = FALSE`, the exposed outputs shall be bypassed and inactive:

```iecst
rec.Val_Act := «safe value»;
// «reset exposed fault outputs; alarm-latch retention per policy»
```

---

## 14. I/O mapping (`map_io`)

> _Guidance: which record fields bind to physical addresses. The generator produces this from the
> project `Binding` (SIGMA `Tag → IOAddress`), and it also feeds the **I/O List** documentation
> artifact. Reads happen before the FB call, writes after._

| Record field | Direction | Physical | Notes |
|---|---|---|---|
| `rec.Val_Raw` | input `%I…` → record | «BOOL/REAL» | copied in before FB |
| `rec.Val_Act` | record → output `%Q…` | «BOOL/REAL» | copied out after FB |

## 15. Timing / tick requirements

> _Guidance: which ticks the FB consumes and why. SIGMA assumes a project-global tick contract
> (`Tick_1s`, `Tick_0s2`, …) provided by a platform task/OB; the platform-specific tick routine is
> generated per dialect, not here._

- «e.g. `Tick_1s` — increments the alarm-timeout accumulator»

## 16. Required generator semantics  *(contract)*

> _Guidance: the invariants the generator must preserve across every dialect. Keep this list tight
> and testable — it is the acceptance contract for the CM._

- «e.g. `Commands_*Ack` / `Commands_*Clr` are edge-triggered»
- «e.g. `Val_Act` is forced to the safe value when disabled»
- «e.g. `Status_Enabled = FALSE` bypasses everything»

## 17. Configuration & tuning

> _Guidance: defaults, valid ranges, engineering units, and which items are exposed on the faceplate
> vs. fixed. This complements §4 with the operator-facing tuning guidance._

«table or list of tunables, defaults, ranges»

## 18. Notes / open implementation points

> _Guidance: platform caveats, abstractions (e.g. tick-based `TIME` accumulation), and any points to
> resolve interactively before implementation._

- «notes»
