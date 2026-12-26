# Adding a primitive control-module type

The recipe `CM_RunHour` set (SIGMA F_0010), and `CM_Totalizer` and `CM_Counter` followed. It covers
**primitive** types — one record, one FB, at most one physical channel. The four composites
(`CM_V2S`, `CM_CV`, `CM_M2S`, `CM_MFD`) are not built this way yet (SIGMA F_0076).

The rule for whether a device earns a type at all is SIGMA DesignNotes §5.21: irreducible, with an
algorithm of its own, and the natural faceplate unit. Most candidates are an EM instead.

## 1. The spec

Copy [`_TEMPLATE.md`](_TEMPLATE.md) to `docs/src/control-modules/CM_<Type>.md`, where the
published specifications live (SIGMA D_0040); the template and this recipe stay here, unpublished. It is the blueprint: the templates must
reproduce its §6 exactly. Write the record table first — every later step reads it.

## 2. The model — `core`

- **`CmType`** (`model.scala`): one case, saying what its channel is (`CmIo.Input`, `Output` or
  `Internal`) and whether its `Val_Eff` is analog. Nothing else names the type to decide either:
  glue variables, I/O lists, addresses, the scan order, SCADA and OPC typing all ask these two.
- **`CmFieldRegistry.fields`**: every numeric or Boolean `Config_*` field an operator may set,
  with the template's default. A field missing here cannot be configured; one whose default
  differs from the template's is configured to two values at once.
- **`CmFieldRegistry.textFields`**, if the type names something: an EM state or a module of the
  unit, and the record member the generator wires from it (`wires`). `Validate` resolves it and
  the HMI offers it as a choice; no backend reads the text itself.
- **`CmFaults.byType`**: each `Fault_*` member that is TRUE while an alarm stands, and the
  configuration fields that must be on for the template to raise it. The SCADA blocks, the alarm
  exports and the OPC fault nodes all follow from it.
- An internal type is commanded `reset` and nothing else; `Validate` refuses any other action.

## 3. The templates — `<module>/src/main/resources/templates`

`st/CM_<Type>.st` in `generators-iec`, and each commercial dialect's own template in its module (SIGMA F_0162): the record `CM_<Type>` and `FB_CM_<Type>`, which keeps
all its state in `rec` (a batched layout scans one FB instance over an array). Declare
`VAR_INPUT Tick_1s : BOOL;` if, and only if, the FB uses the tick: every backend reads that
declaration to decide whether to pass it. Every module exposes `Val_Eff`: a condition, the SCADA
and OPC read it.

A dialect may **derive** its code from the ST template instead of keeping its own. A template
construct its translator does not know is then an `IllegalArgumentException` at generation,
never a silent mistranslation; teach it there.

## 4. The backends

Nothing per type, if the steps above are done: each backend lays out the records, the scan in
`CmType.scanOrder` (inputs, internals, outputs), the glue and I/O list of a type with a channel,
and an internal type's wiring through `CmWiring`. An EM command on a new kind of target is the
one place a backend names a type — its emitter's `cmByTag` match.

## 5. The simulation — `runtime`

An input or output type: an arm in `CmExecutor.compute`. An internal type: an arm in
`Accumulators.step`, which carries state between ticks and writes `Val_Eff` to the module's
signal. Mirror the template, and say in its comment where they differ.

## 6. The HMI

Nothing per type: the add form, the configuration panel and the grammar matrix read the
registries through the hierarchy (`cmTypes`, `configSchema`, `configText`, `commandable`).

## 7. Verify

A spec per layer — `AccumulatorModelSpec`, `AccumulatorGenerationSpec`, `AccumulatorRunSpec`
are the shape — then the five test layers the developer guide's build section lists, and `uiLiteralSnapshot` if a label
changed.
