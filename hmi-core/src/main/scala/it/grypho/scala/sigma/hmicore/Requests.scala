package it.grypho.scala.sigma.hmicore

import upickle.default.*

case class StatusMutationRequest(
    cell: String, unit: String, phase: String, state: String, em: String, status: String
) derives ReadWriter

case class RenameRequest(
    kind: String,
    cell: String,
    unit: Option[String] = None,
    em: Option[String]   = None,
    newName: String
) derives ReadWriter

/** `configText` the new module's text fields (SIGMA F_0010): a type with a required one is refused
  * without it. */
case class AddCmRequest(
    cell: String, unit: String, em: String, cmType: String, tag: String, description: String = "",
    configText: Map[String, String] = Map.empty
) derives ReadWriter

case class RemoveCmRequest(cell: String, unit: String, em: String, tag: String) derives ReadWriter

case class DescriptionRequest(
    kind: String,
    cell: String,
    unit: Option[String] = None,
    em: Option[String]   = None,
    tag: Option[String]  = None,
    text: String
) derives ReadWriter

// ── structural mutations (M13.2) ─────────────────────────────────────────────

case class AddCellRequest(name: String, role: String) derives ReadWriter
case class RemoveCellRequest(name: String) derives ReadWriter

case class AddUnitRequest(cell: String, id: String, role: String) derives ReadWriter
case class RemoveUnitRequest(cell: String, unit: String) derives ReadWriter

/** `emClass` is required when the unit is class-bound: a `UnitClass` holds EM
  * *slots*, so adding a module there means adding a slot and saying which
  * `EmClass` fills it (1.24b4c). Ignored for a standalone unit. */
case class AddEmRequest(cell: String, unit: String, id: String, role: String,
                        emClass: Option[String] = None) derives ReadWriter
case class RemoveEmRequest(cell: String, unit: String, em: String) derives ReadWriter

// ── nested EM mutations (M26.6) ──────────────────────────────────────────────

/** `emClass` is required when the *outer* module is class-bound, for the reason
  * [[AddEmRequest]] gives one level up (1.24b5). */
case class AddInnerEmRequest(cell: String, unit: String, outerEm: String, id: String, role: String,
                             emClass: Option[String] = None) derives ReadWriter
case class RemoveInnerEmRequest(cell: String, unit: String, outerEm: String, innerEm: String) derives ReadWriter
case class SetInnerEmRoleRequest(cell: String, unit: String, outerEm: String, innerEm: String, role: String) derives ReadWriter

case class AddPhaseRequest(cell: String, unit: String, name: String) derives ReadWriter
case class RemovePhaseRequest(cell: String, unit: String, name: String) derives ReadWriter
/** Rename a phase, following the name into every `ToPhase` arc and scenario (SIGMA F_0002). */
case class RenamePhaseRequest(cell: String, unit: String, oldName: String, newName: String) derives ReadWriter

// ── parameter mutations (M13.4) ──────────────────────────────────────────────

/** Add or update a parameter on an EM. `paramUnit` is the engineering unit
  * (e.g. "%" or "°C"); `unit` is the ProcessUnit id — named differently to
  * avoid ambiguity in the JSON field names. */
case class ParameterMutationRequest(
    cell: String, unit: String, em: String,
    name: String, paramUnit: String, min: Double, max: Double,
    /** The starting value, on add (SIGMA F_0004). An update leaves it alone: it is set through
      * [[SetParamStartRequest]], which knows whether it belongs to the instance. */
    initial: Option[Double] = None,
    /** `Real`, `Bool` or `Str`, on add (SIGMA F_0014); an update keeps the kind. A `Bool`'s range is
      * 0..1 whatever `min` and `max` say, and a `Str`'s start is `initialText`. */
    paramKind: String = "Real",
    initialText: Option[String] = None
) derives ReadWriter

/** Set or clear (`value = None`) a module parameter's starting value (SIGMA F_0004 step 6): the
  * parameter's own on an inline module, the instance's override on a bound one. A `Str`
  * parameter's start is `text` (SIGMA F_0014), and only its own: a bound module's text is the
  * class's. */
case class SetParamStartRequest(
    cell: String, unit: String, em: String, name: String, value: Option[Double],
    text: Option[String] = None
) derives ReadWriter

case class RemoveParameterRequest(cell: String, unit: String, em: String, name: String) derives ReadWriter

// ── condition mutations (M15) ─────────────────────────────────────────────────

/** Add or update a named condition in the unit's ConditionCatalog.
  * Payload fields mirror [[ConditionNode]]; unused fields may be omitted. */
case class ConditionMutationRequest(
    cell: String, unit: String, name: String,
    kind: String,
    tagField: Option[String]         = None,
    periodMs: Option[Long]           = None,
    dutyCycle: Option[Double]        = None,
    thresholdLiteral: Option[Double] = None,
    thresholdParam: Option[String]   = None,
    leftRef: Option[String]          = None,
    rightRef: Option[String]         = None,
    innerRef: Option[String]         = None,
    timerRef: Option[String]         = None,
    /** With `kind = "Expr"`, the whole condition as text (M35.11).
      *
      * The flat fields above can describe a leaf or a one-level combinator and
      * nothing deeper — `leftRef`/`rightRef` name *catalog entries*, so a nested
      * sub-expression has no field to live in. Rather than grow a recursive DTO
      * on both sides of the wire, an arbitrarily nested condition travels as the
      * text the operator typed and is parsed server-side. */
    expr: Option[String]             = None
) derives ReadWriter

case class RemoveConditionRequest(cell: String, unit: String, name: String) derives ReadWriter

/** Move the condition at `fromIndex` (1-based) to `toIndex` (1-based). */
case class ReorderConditionRequest(cell: String, unit: String, fromIndex: Int, toIndex: Int) derives ReadWriter

// ── EM-state mutations (M16.2) ───────────────────────────────────────────────

case class AddStateRequest(cell: String, unit: String, em: String, name: String) derives ReadWriter
case class RenameStateRequest(cell: String, unit: String, em: String, oldName: String, newName: String) derives ReadWriter
case class RemoveStateRequest(cell: String, unit: String, em: String, name: String) derives ReadWriter

/** Set (upsert) the command for `cmTag` inside an EM state.
  * `valueKind` is "param" or "literal" (absent = no value / OFF).
  * `guards` are condition names resolved by Validate. With `controller` and `controllerOutput`
  * (SIGMA F_0096), the AO is handed to that `CM_AC`'s output, and the value — required then — is what it
  * takes while the controller is inactive. */
case class SetCommandRequest(
    cell: String, unit: String, em: String, state: String, cmTag: String,
    action: String,
    valueKind: Option[String]        = None,
    valueParam: Option[String]       = None,
    valueLiteral: Option[Double]     = None,
    guards: Vector[String]           = Vector.empty,
    controller: Option[String]       = None,
    controllerOutput: Option[String] = None
) derives ReadWriter

case class ClearCommandRequest(
    cell: String, unit: String, em: String, state: String, cmTag: String
) derives ReadWriter

/** Set (upsert) the state `childState` that state `state` of EM `em` puts its direct child
  * `child` in, `params` wiring the EM's parameters into the child's (SIGMA F_0074). */
case class SetChildStateRequest(
    cell: String, unit: String, em: String, state: String, child: String, childState: String,
    params: Map[String, String] = Map.empty
) derives ReadWriter

case class ClearChildStateRequest(cell: String, unit: String, em: String, state: String, child: String) derives ReadWriter

case class RemoveDeviceStatusRequest(
    cell: String, unit: String, phase: String, state: String, em: String
) derives ReadWriter

// ── phase inner-machine mutations (M17.6) ────────────────────────────────────

case class ConvertToMachineRequest(cell: String, unit: String, phase: String, state: String) derives ReadWriter
case class ConvertToFlatRequest(cell: String, unit: String, phase: String, state: String) derives ReadWriter

case class AddSubStatusRequest(cell: String, unit: String, phase: String, state: String, subStatus: String) derives ReadWriter
case class RemoveSubStatusRequest(cell: String, unit: String, phase: String, state: String, subStatus: String) derives ReadWriter
case class RenameSubStatusRequest(cell: String, unit: String, phase: String, state: String, oldName: String, newName: String) derives ReadWriter

case class SetSubStatusDeviceStatusRequest(
    cell: String, unit: String, phase: String, state: String, subStatus: String, em: String, emState: String
) derives ReadWriter

case class RemoveSubStatusDeviceStatusRequest(
    cell: String, unit: String, phase: String, state: String, subStatus: String, em: String
) derives ReadWriter

case class AddTransitionRequest(
    cell: String, unit: String, phase: String, state: String,
    condition: String, targetKind: String, targetName: String
) derives ReadWriter

case class RemoveTransitionRequest(
    cell: String, unit: String, phase: String, state: String, condition: String
) derives ReadWriter

// ── phase timer mutations (M24.5) ───────────────────────────────────────────

case class AddPhaseTimerRequest(
    cell: String, unit: String, phase: String,
    name: String, kind: String, stateKey: Option[String] = None
) derives ReadWriter

case class RemovePhaseTimerRequest(cell: String, unit: String, phase: String, name: String) derives ReadWriter

case class RenamePhaseTimerRequest(cell: String, unit: String, phase: String, oldName: String, newName: String) derives ReadWriter

// ── CM config mutations (M25.6) ─────────────────────────────────────────────

case class SetCmConfigParamRequest(
    cell: String, unit: String, em: String, tag: String, param: String, value: Double
) derives ReadWriter

case class RemoveCmConfigParamRequest(
    cell: String, unit: String, em: String, tag: String, param: String
) derives ReadWriter

/** A text configuration field (SIGMA F_0010): the state or module it names. */
case class SetCmConfigTextRequest(
    cell: String, unit: String, em: String, tag: String, field: String, value: String
) derives ReadWriter

case class RemoveCmConfigTextRequest(
    cell: String, unit: String, em: String, tag: String, field: String
) derives ReadWriter

// ── class / instance mutations (M18.5) ──────────────────────────────────────

case class AddUnitClassRequest(name: String) derives ReadWriter
case class AddEmClassRequest(name: String, defaultRole: String = "") derives ReadWriter

/** `kind` = "unit" | "em" | "cell" */
case class RemoveClassRequest(kind: String, name: String) derives ReadWriter

/** `kind` = "unit" | "em" | "cell" */
case class RenameClassRequest(kind: String, oldName: String, newName: String) derives ReadWriter

case class AddEmSlotRequest(unitClassName: String, slotName: String, emClassName: String) derives ReadWriter
case class RemoveEmSlotRequest(unitClassName: String, slotName: String) derives ReadWriter

case class UpdateBindingRequest(
    cell: String, unit: String, slotName: String,
    tagBindings: Map[String, String],
    paramOverrides: Map[String, Double]
) derives ReadWriter

case class ForkClassRequest(cell: String, unit: String, newUnitClassName: String) derives ReadWriter

case class PromoteToClassRequest(cell: String, unit: String, className: String) derives ReadWriter

/** Promote one equipment module to an `EmClass` and bind it in place (M40.4).
  * `em` is a slash path, so an inner EM can be promoted on its own. */
case class PromoteEmToClassRequest(cell: String, unit: String, em: String, className: String) derives ReadWriter

/** Resolve a class-bound equipment module back to inline form (M40.5). */
case class UnbindEmRequest(cell: String, unit: String, em: String) derives ReadWriter

// ── element moves (M41) ─────────────────────────────────────────────────────

/** Relocate one control module to another equipment module (M41.3). */
case class MoveCmRequest(
    fromCell: String, fromUnit: String, fromEm: String,
    toCell:   String, toUnit:   String, toEm:   String,
    tag:      String
) derives ReadWriter

/** Relocate one equipment module (M41.4).
  *
  * `fromEm` is a slash path inside the source unit. `toParent` is `None` for the
  * destination unit's top level and `Some(path)` to nest it inside a module there,
  * so promotion and demotion are this one request rather than two more. */
case class MoveEmRequest(
    fromCell: String, fromUnit: String, fromEm: String,
    toCell:   String, toUnit:   String, toParent: Option[String] = None
) derives ReadWriter

/** Relocate one unit to another cell (M41.5). */
case class MoveUnitRequest(fromCell: String, toCell: String, unit: String) derives ReadWriter

/** What a move could not carry unchanged, as operator-facing lines (M41.2).
  *
  * A move answers with this instead of the project, because the notes are the
  * half the caller cannot reconstruct: the new hierarchy is one `GET` away, and
  * "three commands were dropped" is nowhere in it. */
case class MoveResultResponse(notes: Vector[String] = Vector.empty) derives ReadWriter

// ── instantiate from class (M27.5) ──────────────────────────────────────────

case class AddCellClassRequest(name: String) derives ReadWriter
case class AddUnitSlotRequest(cellClassName: String, slotName: String, unitClassName: String) derives ReadWriter
case class RemoveUnitSlotRequest(cellClassName: String, slotName: String) derives ReadWriter

case class InstantiateUnitClassRequest(cell: String, newUnitId: String, unitClassName: String) derives ReadWriter
case class AssignUnitClassRequest(cell: String, unit: String, unitClassName: String) derives ReadWriter
case class InstantiateCellClassRequest(cellClassName: String, newCellName: String) derives ReadWriter
case class InstantiateEmClassRequest(cell: String, unit: String, newEmId: String, emClassName: String) derives ReadWriter

// ── class-level phase / condition / status mutations (M22.9) ────────────────

case class AddClassPhaseRequest(className: String, phaseName: String) derives ReadWriter
case class RemoveClassPhaseRequest(className: String, phaseName: String) derives ReadWriter

case class ClassConditionMutationRequest(
    className: String, name: String, kind: String,
    tagField: Option[String]         = None,
    periodMs: Option[Long]           = None,
    dutyCycle: Option[Double]        = None,
    thresholdLiteral: Option[Double] = None,
    thresholdParam: Option[String]   = None,
    leftRef: Option[String]          = None,
    rightRef: Option[String]         = None,
    innerRef: Option[String]         = None,
    timerRef: Option[String]         = None,
    /** As [[ConditionMutationRequest.expr]]. The class-level and unit-level
      * condition editors are two hand-maintained copies of one form (SIGMA §2.12), so
      * a field added to one and not the other is how they drift. */
    expr: Option[String]             = None
) derives ReadWriter

case class RemoveClassConditionRequest(className: String, name: String) derives ReadWriter

case class SetClassDeviceStatusRequest(
    className: String, phaseName: String, outerState: String, slotName: String, stateName: String
) derives ReadWriter

case class RemoveClassDeviceStatusRequest(
    className: String, phaseName: String, outerState: String, slotName: String
) derives ReadWriter

// ── library mutations (M19) ─────────────────────────────────────────────────

/** Save a class from the current project catalog to the global library.
  * `kind` = "unit" | "em" | "cm" */
case class SaveToLibraryRequest(
    kind: String, className: String,
    description: String = "", version: String = "1.0"
) derives ReadWriter

/** Copy a library entry into the current project's class catalog.
  * `kind` = "unit" | "em" | "cm" */
case class InstantiateFromLibraryRequest(kind: String, name: String) derives ReadWriter

/** A generate run's answer: the files it wrote, and its notes, a line each (SIGMA F_0202). */
case class GenerateResponse(platform: String, outDir: String, files: Vector[String], notes: Vector[String] = Vector.empty)
    derives ReadWriter

/** One platform `generate` offers, from `GET /api/project/platforms` (SIGMA F_0125): the name the
  * route takes and the label the selector shows, in the server's order. The selector kept its own
  * list until then, which lacked `scala`. */
case class PlatformNode(name: String, label: String) derives ReadWriter

/** Where the open project came from, for the UI (M34.4).
  *
  * `kind` is `"new" | "imported" | "folder"`. The browser needs the distinction
  * because `Save` means different things in each: only a `folder` project has
  * somewhere to write, so the other two must ask first. `describe` is
  * ready-to-display text, so the banner does not re-derive the wording. */
case class ProjectOriginNode(
    kind: String,
    describe: String,
    folder: Option[String] = None
) derives ReadWriter:
  /** True when `Save` has nowhere to write and must become `Save As`. */
  def needsDestination: Boolean = folder.isEmpty

/** Create a project folder named `name` inside the existing directory `at` (M34.6). */
case class NewProjectRequest(name: String, at: String) derives ReadWriter

/** Open the project folder `dir` (M34.6). */
case class OpenFolderRequest(dir: String) derives ReadWriter

/** Use `file` as `dir`'s model, copying or converting it first (M34.6). */
case class AdoptModelRequest(dir: String, file: String) derives ReadWriter

/** A folder with no `<folderName>.json`.
  *
  * Carries the candidates so the dialog can offer the files that are really
  * there instead of asking the user to retype a path. `expected` is the name
  * that will be *written*, which the dialog states plainly — adopting a file
  * copies it under a new name, and that should not be a surprise. */
case class MissingModelNode(
    dir: String,
    expected: String,
    candidates: Vector[String]
) derives ReadWriter

/** Result of an open attempt. A missing model is a question, not a failure, so
  * it travels in the success body rather than as an HTTP error (M34.6). */
case class OpenFolderResponse(
    ok: Boolean,
    missing: Option[MissingModelNode] = None
) derives ReadWriter

case class MutationError(error: String) derives ReadWriter

// ── phase parameters and their wiring (M37.7) ────────────────────────────────

/** Declare a parameter the operator sets when the phase runs; `paramKind` and `initialText`
  * as in [[ParameterMutationRequest]] (SIGMA F_0014). */
case class AddPhaseParamRequest(
    cell: String, unit: String, phase: String,
    name: String, unitLabel: String, min: Double, max: Double,
    initial: Option[Double] = None,
    paramKind: String = "Real",
    initialText: Option[String] = None
) derives ReadWriter

/** Replace a phase parameter's unit, range and starting value (SIGMA F_0004 step 6) — phase
  * parameters could only be added and removed before. The kind is kept; a `Str`'s start is
  * `initialText` (SIGMA F_0014). */
case class UpdatePhaseParamRequest(
    cell: String, unit: String, phase: String,
    name: String, unitLabel: String, min: Double, max: Double,
    initial: Option[Double] = None,
    initialText: Option[String] = None
) derives ReadWriter

/** Remove a phase parameter, and every wiring that reads it. */
case class RemovePhaseParamRequest(cell: String, unit: String, phase: String, name: String) derives ReadWriter

/** Wire one phase parameter into one EM parameter for one assignment; an empty
  * `emParam` removes the wiring. */
case class SetStatusWiringRequest(
    cell: String, unit: String, phase: String, state: String,
    em: String, phaseParam: String, emParam: String
) derives ReadWriter

// ── I/O addressing (M36b.3) ──────────────────────────────────────────────────

/** Bind `tag` to `address`. The server grades the address's **shape** and
  * rejects a malformed one; completeness is not checked here, since a project
  * is addressed one tag at a time. */
case class SetIoAddressRequest(tag: String, address: String, controller: String = "") derives ReadWriter

/** Unbind `tag`, dropping any grammar exemption with it. */
case class ClearIoAddressRequest(tag: String, controller: String = "") derives ReadWriter

/** Exempt `tag`'s address from shape checking, or stop exempting it (M36.4). */
case class SetIoUncheckedRequest(tag: String, unchecked: Boolean, controller: String = "") derives ReadWriter

// SIGMA F_0143 — `controller` names whose map the request edits; empty, the one controller the tag is
// a signal of, refused when it is a signal of several.

// ── Simulation mode (SIGMA §3.10.6) ────────────────────────────────────────────────

/** Start an in-process simulation of every phased unit of `cell` (SIGMA F_0047), each in the
  * phase `phases` gives for it or its first. `unit`/`phase`, the form before SIGMA F_0047, add one
  * entry to `phases`. */
case class SimStartRequest(
    cell: String, unit: String = "", phase: String = "", phases: Map[String, String] = Map.empty
) derives ReadWriter:
  /** The starting phase per unit this request asks for. */
  def startPhases: Map[String, String] = phases ++ Option.when(unit.nonEmpty)(unit -> phase)

// ── controllers (SIGMA F_0048) ─────────────────────────────────────────────────────────────────────────

/** Declare controller `name`, or set its PLC: both `brand` and `address`, or neither. */
case class ControllerRequest(name: String, brand: Option[String] = None, address: Option[String] = None) derives ReadWriter
case class RenameControllerRequest(name: String, newName: String) derives ReadWriter
case class RemoveControllerRequest(name: String) derives ReadWriter
/** Run `cell` — or its `unit`, when given — on `controller`; `None` clears it: a unit then
  * runs on its cell's, a cell on its own. */
case class AssignControllerRequest(cell: String, unit: Option[String] = None, controller: Option[String] = None) derives ReadWriter

// ── advanced controllers (SIGMA F_0095) ──────────────────────────────────────────────────────────────

/** Add `CM_AC` `tag` to `em`, configured by `config`; the server gives it its identity. */
case class AddAdvancedControllerRequest(
    cell: String, unit: String, em: String, tag: String, description: String = "", config: AcConfigNode
) derives ReadWriter
/** Replace `CM_AC` `tag`'s configuration with `config`, its identity kept. */
case class SetAdvancedControllerRequest(cell: String, unit: String, em: String, tag: String, config: AcConfigNode)
    derives ReadWriter
/** Declare ACA `name`, or set its description. */
case class AcaRequest(name: String, description: String = "") derives ReadWriter
case class RenameAcaRequest(name: String, newName: String) derives ReadWriter
case class RemoveAcaRequest(name: String) derives ReadWriter

// ── interfaces (SIGMA F_0056) ───────────────────────────────────────────────────────────────────────────────────

/** Set controller `name`'s ID, or clear it with `None`. */
case class ControllerIdRequest(name: String, id: Option[String] = None) derives ReadWriter
/** Replace controller `name`'s connection data. */
case class ControllerConnectionRequest(name: String, conn: ConnectionNode) derives ReadWriter
/** Add `iface`, or replace the interface called `previous` with it. `members` is ignored. */
case class SaveInterfaceRequest(iface: InterfaceNode, previous: Option[String] = None) derives ReadWriter
case class RemoveInterfaceRequest(name: String) derives ReadWriter
/** Add `iface` to unit class `unitClass`, or replace its interface `previous` (SIGMA F_0062). */
case class ClassInterfaceRequest(unitClass: String, iface: ClassInterfaceNode, previous: Option[String] = None) derives ReadWriter
case class RemoveClassInterfaceRequest(unitClass: String, name: String) derives ReadWriter
/** Add a device interface, or replace the one called `previous` (SIGMA F_0063). */
case class SaveDeviceInterfaceRequest(iface: DeviceInterfaceNode, previous: Option[String] = None) derives ReadWriter
case class RemoveDeviceInterfaceRequest(name: String) derives ReadWriter
/** Set a class-bound unit's wiring of one of its class's interfaces (SIGMA F_0062). */
case class InterfaceBindingRequest(cell: String, unit: String, binding: InterfaceBindingNode) derives ReadWriter
case class RemoveInterfaceBindingRequest(cell: String, unit: String, name: String) derives ReadWriter

/** Inject a raw instrument value into the running simulation. */
case class SimInjectRequest(tag: String, value: Double) derives ReadWriter

// ── reverse-import reconciliation (M39.3 / M39.6) ────────────────────────────

/** Preview or apply an edited generated file. `content` is the file's text;
  * `cell` names the cell it belongs to; `fileName` selects the format by
  * extension — `.st`, `.scl` or `.l5x` (M39.5). Defaults to a `.st` name so a
  * caller predating M39.5 keeps working. */
case class ReverseImportRequest(
    cell: String, content: String, fileName: String = "phase.st"
) derives ReadWriter

/** One classified line of a proposed reverse import (M39.3). Verdicts are the
  * `ReverseVerdict` strings: `set`, `overwrite`, `unchanged`, `unresolved`,
  * `unreadable`. `phase` is `<unit>/<phase>` when the file held several phases, as an
  * L5X does (SIGMA F_0130), and empty otherwise. */
case class ReverseChangeDto(
    outerState: String, emId: String, current: String, proposed: String,
    verdict: String, detail: String = "", phase: String = ""
) derives ReadWriter

/** What importing an edited file would do, before it does any of it. */
case class ReversePreviewDto(
    cellName: String, phaseName: String,
    changes: Vector[ReverseChangeDto] = Vector.empty,
    applicable: Int = 0
) derives ReadWriter

/** Capture the running simulation as a named scenario (M38.8). */
case class SimRecordRequest(name: String) derives ReadWriter

/** Wire form of `core.Scenario` (M38.6). Mirrored rather than reused because
  * `core` is JVM-only and this type crosses to the browser. */
case class ScenarioInjectionDto(tick: Int, tag: String, value: Double) derives ReadWriter
case class ScenarioExpectationDto(
    tick: Int, outerState: String, subStatus: Option[String] = None, unit: Option[String] = None
) derives ReadWriter
case class ScenarioStartDto(unit: String, phase: String) derives ReadWriter
case class ScenarioDto(
    name: String, cell: String, starts: Vector[ScenarioStartDto], ticks: Int,
    injections:   Vector[ScenarioInjectionDto]   = Vector.empty,
    expectations: Vector[ScenarioExpectationDto] = Vector.empty
) derives ReadWriter

/** One checked expectation, and what the run actually did (M38.7). */
case class AssertionResultDto(tick: Int, expected: String, actual: String, passed: Boolean) derives ReadWriter

/** The outcome of replaying one scenario. `error` set means it could not run at
  * all, which is not the same as running and disagreeing. */
case class ScenarioResultDto(
    name: String, passed: Boolean,
    results: Vector[AssertionResultDto] = Vector.empty,
    error:   Option[String]             = None
) derives ReadWriter

/** Remove a scenario by name. */
case class RemoveScenarioRequest(name: String) derives ReadWriter

/** One observed state change on the simulation timeline (M38.3). */
case class SimTransitionNode(
    tickIndex: Int, elapsedMs: Long, phase: String,
    from: String, to: String, subStatus: Option[String] = None
) derives ReadWriter

/** One unit mode the project declares, as the browser needs it (M42.12).
  *
  * Sent rather than restated in the frontend: a project may declare modes of its
  * own beyond the standard three, and a hardcoded list in the browser would be
  * wrong for exactly those projects.
  */
case class SimModeNode(name: String, number: Int) derives ReadWriter

/** Current simulation state (returned by every `/api/sim` route).
  *
  * Everything past `phase` was added by M38.1: the run's state was computed and
  * none of it left the server, so "spot a problem" meant watching a phase either
  * arrive or not with nothing visible in between.
  *
  * @param ticking      false while paused — a paused run is still `running`
  * @param outerState   ISA-88 outer state, by name
  * @param subStatuses  active inner sub-status per outer-state key
  * @param activations  EM id → the state it is commanded into, omitting idle EMs
  * @param conditions   each named condition of the unit, true or false this tick
  * @param timeline     recent state changes, oldest first
  * @param modelChanged the project has been edited since the run started, so a
  *                     reload is available — offered, never applied (M38.4)
  * @param mode         the unit mode in force, by name (M42.12) — the state alone
  *                     no longer says what the machine may do next
  * @param modes        the modes this project declares, for the selector
  * @param requestedMode a mode asked for mid-sequence and not yet in force — it is
  *                     applied at the first state that permits a change (SIGMA F_0003 16c)
  * @param refusal      what the last tick declined and why, when it declined
  *                     something; a mode guard refuses by design, so an operator
  *                     pressing a button and seeing nothing happen must be told
  * @param params       every parameter's current value, with the range a new one must
  *                     respect and the OPC node it is written through (SIGMA F_0004 step 6)
  * @param scanFailures how many scans of the run threw (SIGMA F_0121): a defect in the simulation,
  *                     shown rather than hidden behind a moving clock
  * @param scanFailure  the last failed scan's message
  */
case class SimStatusResponse(
    running:      Boolean,
    phase:        Option[String]         = None,
    ticking:      Boolean                = false,
    tickCount:    Int                    = 0,
    elapsedMs:    Long                   = 0L,
    outerState:   Option[String]         = None,
    subStatuses:  Map[String, String]    = Map.empty,
    activations:  Map[String, String]    = Map.empty,
    conditions:   Map[String, Boolean]   = Map.empty,
    timeline:     Vector[SimTransitionNode] = Vector.empty,
    modelChanged: Boolean                = false,
    mode:         Option[String]         = None,
    modes:        Vector[SimModeNode]    = Vector.empty,
    refusal:      Option[String]         = None,
    requestedMode: Option[String]        = None,
    params:       Vector[SimParamNode]   = Vector.empty,
    // SIGMA F_0047 — a run is a whole cell: which cell, its units, and which one this status is of.
    cell:         Option[String]         = None,
    units:        Vector[String]         = Vector.empty,
    unit:         Option[String]         = None,
    // SIGMA F_0056 — signals this cell receives from a controller in another cell: no run carries
    // their producer, so the operator sets them, as an injection, under their received name.
    received:     Vector[String]         = Vector.empty,
    // SIGMA F_0097 — the viewed unit's advanced controllers, each as its faceplate shows it.
    controllers:  Vector[SimAcNode]      = Vector.empty,
    scanFailures: Int                    = 0,
    scanFailure:  Option[String]         = None
) derives ReadWriter

/** One request to an ACA and its answer (SIGMA F_0097): the request counter the PLC advances, the one
  * the ACA last answered, and that answer's result, a label from the contract's list. */
case class SimAcRequest(requested: Int, answered: Int, result: String) derives ReadWriter

/** A `CM_AC` of the viewed unit, as its faceplate shows it (SIGMA F_0097). Every code is already a
  * label, from the vendored contract's lists on the server, so the browser retypes none.
  *
  * @param mode       the mode its EM state commands; `acaMode` what the ACA reports
  * @param pageAction an action was taken from the ACA's own page (the contract's event 18),
  *                   latched until acknowledged: the operator must know the PLC was bypassed
  * @param faults     the faults raised now, by name without `Fault_` */
case class SimAcNode(
    tag:          String,
    active:       Boolean,
    mode:         String,
    station:      String,
    acaMode:      String,
    acaStation:   String,
    phase:        String,
    refusal:      String,
    ready:        Boolean,
    modelVersion: Int,
    modelFitness: Double,
    bestVersion:  Int,
    bestFitness:  Double,
    autotune:     SimAcRequest,
    restore:      SimAcRequest,
    event:        String,
    eventCount:   Int,
    pageAction:   Boolean,
    faults:       Vector[String]
) derives ReadWriter

/** One parameter of a running simulation (SIGMA F_0004 step 6).
  *
  * @param kind  `"phase"` or `"em"`
  * @param owner the phase's name, or the EM's path
  * @param node  the OPC node path the value is written through — the interface an
  *              external client uses, so the HMI cannot drift from it */
case class SimParamNode(
    kind:  String,
    owner: String,
    name:  String,
    unit:  String,
    min:   Double,
    max:   Double,
    value: Double,
    node:  String,
    /** `Real`, `Bool` or `Str` (SIGMA F_0014) — not `kind`, which says whose it is. */
    paramKind: String = "Real",
    /** A `Str` parameter's current text; `value` is 0 for one. */
    text: String = ""
) derives ReadWriter

// ── class-side editing surface (1.24f) ───────────────────────────────────────

/** Set the role a freshly stamped instance of an EM class starts with (1.24c). */
case class SetEmClassRoleRequest(emClass: String, role: String) derives ReadWriter

/** Add or remove an inner-EM slot of an EM class (1.24b5). */
case class InnerEmSlotRequest(emClass: String, slotName: String, innerClass: String = "") derives ReadWriter

/** Move a class condition within its catalog's order (1.24b4b). */
case class ReorderClassConditionRequest(className: String, fromIndex: Int, toIndex: Int) derives ReadWriter
