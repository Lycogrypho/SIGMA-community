package it.grypho.scala.sigma.hmicore

import upickle.default.*

/** A parameter as the editors show it.
  *
  * @param initial      the starting value in force for this module — for a bound one, its
  *                     override when it has one, else the class default (SIGMA F_0004)
  * @param instance     the starting value is this instance's to set: the module is bound
  *                     to a class, so editing it sets an override (decided 2026-10-13;
  *                     SIGMA DesignNotes §5.48), never the class default
  * @param classInitial the class default, shown beside an instance's value
  * @param overridden   this instance has its own value rather than the class default
  * @param paramKind    `Real`, `Bool` or `Str` (SIGMA F_0014): a `Bool` starts at 0 or 1, a `Str`
  *                     from `initialText`, and neither shows a range
  * @param initialText  a `Str` parameter's starting text */
case class ParameterNode(
    name:         String,
    unit:         String,
    min:          Double,
    max:          Double,
    initial:      Option[Double] = None,
    instance:     Boolean        = false,
    classInitial: Option[Double] = None,
    overridden:   Boolean        = false,
    paramKind:    String         = "Real",
    initialText:  Option[String] = None
) derives ReadWriter

/** One condition entry in the catalog, flattened for HMI display and editing.
  * `index` is 1-based (the `(##)` reference used by M17).  Unused payload
  * fields are `None`.
  *
  * Leaf kinds: Clock | Status | OverThreshold | BelowThreshold | SquareWave | PeriodicPulse | TimerOver
  * Combinator kinds: And | Or | Xor | Negate
  *   - And/Or/Xor: leftRef + rightRef (names of other catalog entries)
  *   - Negate:     innerRef (name of another catalog entry)
  * OverThreshold / BelowThreshold / TimerOver carry either thresholdLiteral or thresholdParam (not both).
  * TimerOver also carries timerRef (the timer name). */
case class ConditionNode(
    name: String,
    index: Int,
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
    /** The condition as an editable boolean expression (M35.12).
      *
      * Rendered server-side, because the browser holds DTOs rather than the
      * `Condition` ADT and rendering needs the ADT. Present for every condition,
      * not just combinators: the expression editor has to be able to open any
      * entry, and an empty box for a leaf would look like data loss. */
    expr: Option[String]             = None
) derives ReadWriter

/** @param params phase parameter name → EM parameter name (M37.7). Empty for an
  *               assignment that carries no wiring, which is most of them. */
case class DeviceStatusNode(
    em: String,
    status: String,
    params: Map[String, String] = Map.empty
) derives ReadWriter

case class SubStatusNode(name: String, statuses: Vector[DeviceStatusNode]) derives ReadWriter

case class TransitionNode(condition: String, targetKind: String, targetName: String) derives ReadWriter

/** One ISA-88 outer-state slot.
  * `kind` = "Flat"    → `statuses` carries the flat EM assignments; `subStatuses` and `transitions` are empty.
  * `kind` = "Machine" → `subStatuses` + `transitions` carry the inner state machine; `statuses` is empty. */
case class PhaseSlotNode(
    kind:        String,
    statuses:    Vector[DeviceStatusNode],
    subStatuses: Vector[SubStatusNode],
    transitions: Vector[TransitionNode]
) derives ReadWriter

/** One named timer on a phase.
  * `kind` = "PhaseDuration" | "StateDuration" | "SubstateDuration".
  * `stateKey` is only set when `kind` = "StateDuration". */
case class PhaseTimerNode(name: String, kind: String, stateKey: Option[String] = None) derives ReadWriter

/** All seven ISA-88 outer-state slots for one phase, plus the timer list. */
case class PhaseNode(
    name: String,
    slots: Map[String, PhaseSlotNode],
    timers: Vector[PhaseTimerNode] = Vector.empty,
    /** Values the operator sets when the phase runs, wired into EM parameters by
      * `DeviceStatusNode.params` (M37.7). */
    parameters: Vector[ParameterNode] = Vector.empty
) derives ReadWriter

/** One field descriptor from `CmFieldRegistry`,
  * sent to the frontend so it can render a type-appropriate config editor without duplicating the registry. */
case class CmFieldSchemaNode(name: String, plcType: String, default: Double, current: Double) derives ReadWriter

/** One text configuration field (SIGMA F_0010) with the names it may hold — its module's EM states, or
  * the unit's modules of the types it takes — so the editor offers a choice the model accepts. */
case class CmTextFieldNode(name: String, options: Vector[String], required: Boolean, current: Option[String] = None)
    derives ReadWriter

/** `configSchema` and `configText` are populated only for primitive CMs; composite CMs leave them empty. */
case class CmNode(kind: String, tags: Vector[String], description: String,
    configSchema: Vector[CmFieldSchemaNode] = Vector.empty,
    configText: Vector[CmTextFieldNode] = Vector.empty,
    /** Whether an EM state may command it (SIGMA F_0010): an output, a composite, or an internal
      * module, which is reset — never an input. */
    commandable: Boolean = true,
    /** A `CM_AC`'s configuration (SIGMA F_0095); none for any other type. */
    ac: Option[AcConfigNode] = None) derives ReadWriter:
  /** Whether the inspector has anything to edit. */
  def configurable: Boolean = configSchema.nonEmpty || configText.nonEmpty || ac.isDefined

// ── advanced controllers (SIGMA F_0095) ────────────────────────────────────────────────────────────────────

/** A closed interval of a `CM_AC` member, in its unit. */
case class AcRangeNode(lo: Double = 0.0, hi: Double = 100.0) derives ReadWriter

/** A controller input: analog input module `source`, known as `alias`. `role` as the contract
  * spells it (`measured`, `disturbance`). */
case class AcInputNode(alias: String, source: String, unit: String = "", role: String = "measured",
    range: AcRangeNode = AcRangeNode()) derives ReadWriter

/** A controlled variable: `terms` each input alias with its coefficient; `role` `setpoint`,
  * `upper`, `lower` or `within`; a learning limit per side (SIGMA F_0104) — an `upper` CV's upper one, a
  * `lower` CV's lower one, a `within` CV's either or both. */
case class AcCvNode(alias: String, unit: String = "", terms: Map[String, Double] = Map.empty,
    role: String = "setpoint", range: AcRangeNode = AcRangeNode(), learnLower: Option[Double] = None,
    learnUpper: Option[Double] = None) derives ReadWriter

/** A controller output, driving analog output module `target`. */
case class AcOutputNode(alias: String, target: String, unit: String = "", range: AcRangeNode = AcRangeNode(),
    rate: Double = 0.0, learnBand: AcRangeNode = AcRangeNode(), deadBand: Double = 0.0) derives ReadWriter

/** An engineered parameter: a `number` or a `text`, exactly one of them. */
case class AcParamNode(name: String, number: Option[Double] = None, text: Option[String] = None) derives ReadWriter

/** A `CM_AC`'s configuration (SIGMA F_0095). `identity` is the server's to make and keep: a request's
  * is ignored. */
case class AcConfigNode(
    identity:    String                = "",
    kind:        String                = "",
    aca:         String                = "",
    kindVersion: Int                   = 1,
    ts:          Double                = 1.0,
    inputs:      Vector[AcInputNode]   = Vector.empty,
    cvs:         Vector[AcCvNode]      = Vector.empty,
    outputs:     Vector[AcOutputNode]  = Vector.empty,
    parameters:  Vector[AcParamNode]   = Vector.empty,
    // SIGMA F_0158 - the name of its hypothesis, a file beside the ACA's configuration.
    hypothesis:  Option[String]        = None
) derives ReadWriter

/** An ACA instance, with the `CM_AC`s that name it (`<cell>/<unit>/<em>/<tag>`). */
case class AcaNode(name: String, description: String = "", controllers: Vector[String] = Vector.empty)
    derives ReadWriter

/** One parameter of a controller kind, as AIACE's `kinds.json` describes it (SIGMA F_0095 step 1).
  * `scope` `kind`, `cv` or `mv` (a member's name a template, `w_<cv>`); `paramClass`
  * `engineered`, `tuned` or `learnt`, of which only an engineered one is configured; `paramType`
  * `real`, `integer`, `flag` (0 or 1) or `choice`, whose `options` are listed or described in
  * `note`; `default` as the file gives it, rendered. */
case class AcParamSpecNode(
    name: String, scope: String, paramClass: String, paramType: String, unit: String = "",
    options: Vector[String] = Vector.empty, note: String = "", min: Option[Double] = None,
    max: Option[Double] = None, default: String = "", description: String = ""
) derives ReadWriter

/** One of AIACE's controller kinds (SIGMA F_0095 step 1): its version, least sample time in seconds
  * (none for no least), the roles it accepts and its parameters; and whether a controller of
  * it names a hypothesis (SIGMA F_0158): `required`, `optional` or `none`. */
case class AcKindNode(
    id: String, name: String, version: Int, minimumTs: Option[Double] = None,
    inputRoles: Vector[String] = Vector.empty, cvRoles: Vector[String] = Vector.empty,
    parameters: Vector[AcParamSpecNode] = Vector.empty, hypothesis: String = "none"
) derives ReadWriter

/** What the contract fixes and the editor must respect, sent so the frontend keeps no copy:
  * read by the server from the vendored contract files (SIGMA F_0095 step 1). `notice`, the banner's
  * line, says that no contract is installed while the project runs a `CM_AC` (SIGMA F_0202). */
case class AcContractNode(
    capacity:     Int                = 0,
    aliasPattern: String             = "",
    inputRoles:   Vector[String]     = Vector.empty,
    cvRoles:      Vector[String]     = Vector.empty,
    kinds:        Vector[AcKindNode] = Vector.empty,
    notice:       Option[String]     = None
) derives ReadWriter

/** One command inside an EM state, flattened for HMI display and editing.
  * `valueKind` is "param", "literal", or absent.  `guards` are condition names.
  * `controller` and `controllerOutput` (SIGMA F_0096): the AO is handed to that `CM_AC`'s output, and
  * the value is what it takes while the controller is inactive. */
case class CommandNode(
    cmTag: String,
    action: String,
    valueKind: Option[String]        = None,
    valueParam: Option[String]       = None,
    valueLiteral: Option[Double]     = None,
    guards: Vector[String]           = Vector.empty,
    controller: Option[String]       = None,
    controllerOutput: Option[String] = None
) derives ReadWriter

/** One EM state with the commands it issues per CM, and the states it puts its direct child
  * EMs in (SIGMA F_0074): each child by its id, `params` this EM's parameter → the child's. */
case class StateNode(
    name: String, commands: Vector[CommandNode] = Vector.empty, children: Vector[DeviceStatusNode] = Vector.empty
) derives ReadWriter

case class EmNode(
    id: String,
    role: String,
    parameters: Vector[ParameterNode],
    states: Vector[StateNode],
    cms: Vector[CmNode],
    innerEms: Vector[EmNode] = Vector.empty,
    /** The `EmClass` this module is bound to, if any (M40.8).
      *
      * The other fields carry the *resolved* structure, so the screen can show what
      * the module is; this one says where that structure came from, which is what
      * decides whether the inline editors are offered or the binding view is. */
    classRef: Option[String] = None
) derives ReadWriter

/** One EM slot definition inside a UnitClass, as seen from the HMI. */
/** The two built-in condition sentinels, by wire name (M32.3).
  *
  * Mirrors `core.behavior.ConditionRef.AlwaysTrue` / `.AlwaysFalse`. `hmi-core`
  * cross-compiles to Scala.js and does not depend on `core`, so the browser
  * cannot reference them directly — and the names travel as plain strings in
  * `TransitionNode.condition` anyway.
  *
  * `ConditionRefSpec` pins these against the core values, because a divergence
  * would not fail to compile: the HMI would author `__always_true__` against a
  * core that had renamed it, and the guard would resolve to nothing. */
object Sentinels:
  val AlwaysTrue  = "__always_true__"
  val AlwaysFalse = "__always_false__"

  /** Label for display; the raw sentinel name is never shown to a user. */
  def label(conditionName: String): Option[String] = conditionName match
    case AlwaysTrue  => Some("always")
    case AlwaysFalse => Some("never")
    case _           => None

case class EmSlotNode(slotName: String, emClassName: String) derives ReadWriter

/** One per-instance EmBinding, carrying the tag and param overrides for one slot. */
case class EmBindingNode(
    slotName: String,
    instanceId: String,
    instanceRole: String,
    tagBindings: Map[String, String],
    paramOverrides: Map[String, Double]
) derives ReadWriter

/** Full UnitClass data for the Logic View (M22.9). */
case class UnitClassNode(
    name: String,
    emSlots: Vector[EmSlotNode],
    conditions: Vector[ConditionNode],
    phases: Vector[PhaseNode],
    /** How many units are bound to this class (1.24f2).
      *
      * Counted on the server because the browser cannot: an edit made through one instance
      * reaches all of them, and the confirm dialog has to say how many before the user
      * commits to it. A unit's `classRef` does survive into `UnitNode`, so this one *could*
      * be derived client-side — it is shipped anyway so that both counts come from one
      * place and cannot disagree about what "an instance" means. */
    instanceCount: Int = 0,
    /** The interfaces every instance offers (SIGMA F_0062). */
    interfaces: Vector[ClassInterfaceNode] = Vector.empty
) derives ReadWriter

/** One member of a unit class's interface (SIGMA F_0062): `kind` is `unit` (the whole unit), `slot`
  * (`path`, an EM slot and everything beneath it) or `slotTag` (`path` and `tag`). */
case class ClassMemberNode(kind: String, path: String = "", tag: String = "") derives ReadWriter

/** An interface a unit class offers: its name and members (SIGMA F_0062). */
case class ClassInterfaceNode(name: String, members: Vector[ClassMemberNode] = Vector.empty) derives ReadWriter

/** A class-bound unit's wiring of its class's interface `name` (SIGMA F_0062). */
case class InterfaceBindingNode(
    name:           String,
    consumers:      Vector[String] = Vector.empty,
    protocol:       String         = "PutGet",
    updatePeriodMs: Int            = 1000,
    heartbeatS:     Int            = 1,
    initiator:      String         = "Consumer",
    wordOrder:      String         = "HighFirst"
) derives ReadWriter

/** One unit-slot definition inside a CellClass (M27), as seen from the HMI. */
case class UnitSlotNode(slotName: String, unitClassName: String) derives ReadWriter

/** Full CellClass data for the Logic View (M27.5). */
case class CellClassNode(name: String, unitSlots: Vector[UnitSlotNode]) derives ReadWriter

/** Class catalog summary — only what the HMI needs for the Logic View tree.
  * `emClassStates` maps each EM class name to its state names, so the HMI can
  * populate a state-select for an EM slot without a separate round-trip. */
/** One control-module *shape* inside an EM class (M30.2).
  *
  * Distinct from [[CmNode]] because it is not a physical device: `slotTag` is a
  * placeholder such as `$level`, which an instance binds to a real tag through
  * `EmBindingNode.tagBindings`. Showing the two with the same type would suggest
  * an EM class carries instruments, which is exactly the class/instance
  * confusion SIGMA §5.22 records. */
/** `configParams` mirrors `CmShape.configParams` (1.24b1): without it the class
  * view rendered a configured control module exactly like an unconfigured one,
  * which is the read model lagging the model it reads. */
case class CmShapeNode(kind: String, slotTag: String, description: String = "",
                       configParams: Map[String, Double] = Map.empty) derives ReadWriter

/** One EM class in the catalog, with everything a reader needs (M30.2).
  *
  * Previously the catalog shipped EM classes as bare names plus a separate
  * name → state-names map, which was enough to fill a dropdown and nothing else.
  * There was therefore no way to see what an EM class actually contained. */
case class EmClassNode(
    name: String,
    defaultRole: String,
    parameters: Vector[ParameterNode]  = Vector.empty,
    controlModules: Vector[CmShapeNode] = Vector.empty,
    states: Vector[StateNode]          = Vector.empty,
    innerEmSlots: Vector[EmSlotNode]   = Vector.empty,
    /** How many equipment modules are bound to this class (1.24f2).
      *
      * This one the browser genuinely cannot derive: `ProjectDto.toEm` passes `orig = None`
      * for every EM of a class-bound unit, so a bound EM's `classRef` never reaches the
      * wire. Counting here is what makes the confirm dialog able to say "this changes 4
      * modules" rather than "this may change others". */
    instanceCount: Int = 0
) derives ReadWriter

case class ClassCatalogNode(
    unitClasses: Vector[UnitClassNode]           = Vector.empty,
    emClasses: Vector[EmClassNode]               = Vector.empty,
    cellClasses: Vector[CellClassNode]           = Vector.empty
) derives ReadWriter:

  /** State names of one EM class, for a slot's state-select.
    *
    * Replaces the `emClassStates` map that used to be shipped alongside: the
    * states are in `emClasses` now, and two representations of one fact can
    * disagree. */
  def statesOf(emClassName: String): Vector[String] =
    emClasses.find(_.name == emClassName).map(_.states.map(_.name)).getOrElse(Vector.empty)

  def emClassNames: Vector[String] = emClasses.map(_.name)

case class UnitNode(
    id: String,
    role: String,
    conditions: Vector[ConditionNode],
    ems: Vector[EmNode],
    phases: Vector[PhaseNode],
    classRef: Option[String]         = None,
    emBindings: Vector[EmBindingNode] = Vector.empty,
    // SIGMA F_0048 — the controller the unit names (None: its cell's), the one it runs on, and its
    // root in the simulation's OPC UA address space. The root is the server's, so the
    // frontend reads it rather than rebuilding it (SIGMA F_0058: five copies, one gone wrong).
    controller: Option[String]       = None,
    runsOn: String                   = "",
    nodePath: String                 = "",
    // SIGMA F_0062 — a class-bound unit's wiring of its class's interfaces
    interfaceBindings: Vector[InterfaceBindingNode] = Vector.empty
) derives ReadWriter

case class CellNode(
    name: String, role: String, units: Vector[UnitNode],
    controller: Option[String] = None   // SIGMA F_0048 — None: the cell is its own controller
) derives ReadWriter

/** A controller of the plant (SIGMA F_0048), with its own PLC when it has one.
  *
  * @param id      the ID naming its interface blocks (SIGMA F_0056)
  * @param conn    what the generated exchange needs to reach it (SIGMA F_0056)
  * @param signals the signals it owns, resolved by the server, that an interface it produces
  *                may carry — the member tree is built from these, never from a walk of
  *                the frontend's own
  * @param family  the PLC family its platform resolves to — `Siemens`, `Rockwell`,
  *                `Iec61131` — by the server's rule, so the frontend keeps no copy (SIGMA F_0061)
  * @param scadaNamespace the namespace URI its SCADA blocks are published in (SIGMA F_0066)
  * @param scada   its SCADA blocks, derived by the server and shown read-only (SIGMA F_0066) */
case class ControllerNode(
    name:    String,
    brand:   Option[String]     = None,
    address: Option[String]     = None,
    id:      Option[String]     = None,
    conn:    ConnectionNode     = ConnectionNode(),
    signals: Vector[SignalNode] = Vector.empty,
    family:  Option[String]     = None,
    scadaNamespace: Option[String]        = None,
    scada:          Vector[ScadaBlockNode] = Vector.empty
) derives ReadWriter

/** One SCADA block of a controller (SIGMA F_0066): `written` when the SCADA writes it. */
case class ScadaBlockNode(name: String, written: Boolean, members: Vector[ScadaMemberNode]) derives ReadWriter

/** One member of a SCADA block: its type (`Bool`, `Int`, `Real`) and its node id on the
  * controller's server (SIGMA F_0066). */
case class ScadaMemberNode(name: String, dataType: String, nodeId: String) derives ReadWriter

/** A controller's connection data: PUT/GET's fields and its connection id to each partner by
  * the partner's name (SIGMA F_0056), Modbus TCP's and OPC UA's (SIGMA F_0061). */
case class ConnectionNode(
    rack:              Option[Int]      = None,
    slot:              Option[Int]      = None,
    connectionIds:     Map[String, Int] = Map.empty,
    putGetLimitBytes:  Option[Int]      = None,
    interfaceDbBase:   Option[Int]      = None,
    modbusPort:        Option[Int]      = None,
    modbusUnitId:      Option[Int]      = None,
    registerBase:      Option[Int]      = None,
    opcUaEndpoint:     Option[String]   = None,
    opcUaNamespaceUri: Option[String]   = None,
    opcUaDevice:       Option[String]   = None,
    /** SIGMA F_0109 - what a client of its OPC UA server asks for and says it is; `None` is the
      * default [[OpcUaSecurityNode]] describes. The identity by its wire name. */
    opcUaSecurityPolicy: Option[String] = None,
    opcUaSecurityMode:   Option[String] = None,
    opcUaIdentity:       Option[String] = None,
    opcUaUser:           Option[String] = None
) derives ReadWriter

/** The OPC UA security a controller's connection data may name (SIGMA F_0109), from the model, so the
  * form cannot drift from it: each list's choices, and what an unset field means. */
case class OpcUaSecurityNode(
    policies:   Vector[String] = Vector.empty,
    modes:      Vector[String] = Vector.empty,
    identities: Vector[String] = Vector.empty,
    defaults:   String         = ""
) derives ReadWriter

/** One signal a controller owns (SIGMA F_0056). `emPath` is the slash path of its module;
  * `kind` is DI, DO, AI or AO. */
case class SignalNode(cell: String, unit: String, emPath: String, tag: String, kind: String) derives ReadWriter

/** One choice of what an interface carries (SIGMA F_0056): `kind` is `unit` (cell, unit), `em`
  * (cell, unit, emPath, the module and everything beneath it) or `signal` (tag). */
case class SelectionNode(
    kind: String, cell: String = "", unit: String = "", emPath: String = "", tag: String = ""
) derives ReadWriter

/** An interface (SIGMA F_0056; SIGMA DesignNotes §5.52). `members` are the signals its selections
  * resolve to, by the server, in order. `initiator` is `Consumer` or `Producer` and
  * `wordOrder` `HighFirst` or `LowFirst` (SIGMA F_0061). */
case class InterfaceNode(
    name:           String,
    producer:       String,
    consumers:      Vector[String],
    protocol:       String,
    updatePeriodMs: Int,
    heartbeatS:     Int,
    selections:     Vector[SelectionNode],
    members:        Vector[String] = Vector.empty,
    initiator:      String         = "Consumer",
    wordOrder:      String         = "HighFirst",
    /** Set when a unit class declares it for one instance (SIGMA F_0062): read-only as an
      * interface, it is edited on the class and in the instance's wiring. */
    origin:         Option[ClassOriginNode] = None
) derives ReadWriter

/** Where an interface a unit class declares comes from (SIGMA F_0062): class `unitClass`'s
  * interface `declared`, wired by unit `unit` of cell `cell`. */
case class ClassOriginNode(unitClass: String, declared: String, cell: String, unit: String) derives ReadWriter

/** A mechanism an interface may name (SIGMA F_0056): `pendingIn` is the entry that will generate
  * it, empty when it is generated. */
case class ProtocolNode(name: String, label: String, pendingIn: String = "") derives ReadWriter

case class HierarchyResponse(
    cells: Vector[CellNode],
    classes: ClassCatalogNode = ClassCatalogNode(),
    /** Saved simulation scenarios (M38.6). Project data, so it travels with the
      * hierarchy the rest of the project does — a view that had to fetch them
      * separately would do I/O on mount, which every other view avoids. */
    scenarios: Vector[ScenarioDto] = Vector.empty,
    /** The controllers the project declares (SIGMA F_0048). */
    controllers: Vector[ControllerNode] = Vector.empty,
    /** What crosses between them (SIGMA F_0056), and the mechanisms an interface may name. */
    interfaces: Vector[InterfaceNode] = Vector.empty,
    protocols: Vector[ProtocolNode] = Vector.empty,
    /** What controllers exchange with devices outside the project (SIGMA F_0063). */
    deviceInterfaces: Vector[DeviceInterfaceNode] = Vector.empty,
    /** The primitive control-module types a module may be added as (SIGMA F_0010), the model's. */
    cmTypes: Vector[CmTypeNode] = Vector.empty,
    /** The ACA instances (SIGMA F_0095), and what the `CM_AC` contract fixes. */
    acas: Vector[AcaNode] = Vector.empty,
    acContract: AcContractNode = AcContractNode(),
    /** What a controller's OPC UA security may be (SIGMA F_0109). */
    opcUaSecurity: OpcUaSecurityNode = OpcUaSecurityNode()
) derives ReadWriter

/** A text field a module type declares (SIGMA F_0010): what it names — `state`, a state of the
  * module's EM, or `module`, a module of its unit of one of `moduleTypes`. */
case class CmTypeFieldNode(name: String, refers: String, moduleTypes: Vector[String] = Vector.empty, required: Boolean = true)
    derives ReadWriter

/** A primitive module type and the text fields a new module of it must be given (SIGMA F_0010).
  * `advanced`: a module of it is made with an advanced-controller configuration, through
  * `AddAdvancedControllerRequest` (SIGMA F_0095). */
case class CmTypeNode(name: String, textFields: Vector[CmTypeFieldNode] = Vector.empty, advanced: Boolean = false)
    derives ReadWriter

/** A device's end of a device interface (SIGMA F_0063): what reaching it takes. */
case class DeviceEndNode(
    id:           String,
    address:      String         = "",
    port:         Option[Int]    = None,
    unitId:       Option[Int]    = None,
    endpoint:     Option[String] = None,
    namespaceUri: Option[String] = None,
    dbNumber:     Option[Int]    = None,
    rack:         Option[Int]    = None,
    slot:         Option[Int]    = None,
    connectionId: Option[Int]    = None
) derives ReadWriter

/** A point of a device interface (SIGMA F_0063). `at` is its address as typed, empty for SIGMA's
  * image; `resolved` is where it lies, by the server's rule, so the frontend keeps no copy. */
case class DevicePointNode(name: String, analog: Boolean = false, at: String = "", resolved: String = "")
    derives ReadWriter

/** An interface between a controller and a device outside the project (SIGMA F_0063). Enumerations
  * travel by name: `direction` `FromDevice` | `ToDevice`, `plcRole` `Client` | `Server`. */
case class DeviceInterfaceNode(
    name:           String,
    controller:     String,
    device:         DeviceEndNode,
    direction:      String                  = "FromDevice",
    protocol:       String                  = "ModbusTcp",
    plcRole:        String                  = "Client",
    updatePeriodMs: Int                     = 1000,
    timeoutS:       Int                     = 5,
    heartbeat:      String                  = "",
    wordOrder:      String                  = "HighFirst",
    points:         Vector[DevicePointNode] = Vector.empty
) derives ReadWriter

/** Lightweight library entry descriptor — no payload, used for listing. */
case class LibraryEntryMetaNode(
    kind: String, name: String, description: String, version: String, updatedAt: Long
) derives ReadWriter

// ── I/O addressing (M36b) ────────────────────────────────────────────────────

/** One row of the addressing screen: a signal that needs an I/O address.
  *
  * Mirrors `core.IoSignal` plus the map's own two fields, so the screen renders
  * from one response rather than joining two.
  *
  * @param tag       the signal tag, and the key an `IoMap` entry is stored under
  * @param path      `cell / unit / emPath`, so the row locates the device
  * @param kind      primitive signal type (`DO`, `DI`, `AO`, `AI`) or `condition`
  * @param origin    what produced it: CM type, with the role for a composite channel
  * @param address   the mapped address, empty when the tag is still unbound
  * @param unchecked the address is deliberately exempt from **shape** checking —
  *                  never from completeness (M36.4)
  * @param controller whose I/O map holds the address (SIGMA F_0143): a tag names one point per
  *                  controller, so the same tag may have a row on each
  */
case class IoRowNode(
    tag:       String,
    path:      String,
    kind:      String,
    origin:    String,
    address:   String  = "",
    unchecked: Boolean = false,
    controller: String = ""
) derives ReadWriter

/** One controller's grammar on the addressing screen (SIGMA F_0143): its addresses are graded in its
  * own PLC's notation. `pattern` and `describe` are `None` together, meaning no opinion. */
case class IoControllerNode(
    name:     String,
    brand:    Option[String] = None,
    describe: Option[String] = None,
    pattern:  Option[String] = None
) derives ReadWriter

/** The addressing screen's payload: every row, plus the grammar to grade against.
  *
  * `pattern` and `describe` are `None` together, and that state means **"no
  * opinion"** rather than "everything is invalid": `PlcConfig.brand` is
  * free-form, and an unrecognised one must leave addresses ungraded rather than
  * condemn them (M36.2, SIGMA DesignNotes.md §5.25). The screen renders that as
  * *unvalidated*, never as *invalid*.
  *
  * `pattern` is a regular expression the browser applies directly, because
  * `core` — where the grammar lives — is JVM-only. It is the same regex the
  * server enforces with, not a copy (SIGMA DesignNotes.md §5.26).
  */
case class IoMapResponse(
    rows:     Vector[IoRowNode],
    brand:    Option[String] = None,
    describe: Option[String] = None,
    pattern:  Option[String] = None,
    /** Each controller with a row, and its own grammar (SIGMA F_0143); the three fields above are
      * the project's, for a row whose controller is not listed. */
    controllers: Vector[IoControllerNode] = Vector.empty
) derives ReadWriter

/** One parsed row of an imported address list, before it is judged. */
case class IoImportRowNode(tag: String, address: String, unchecked: Boolean = false, controller: String = "")
    derives ReadWriter

/** What importing one row would do (M36b.6).
  *
  * @param verdict one of [[IoImportVerdict]] — `set`, `overwrite`, `unchanged`,
  *                `unknownTag` or `malformed`
  * @param current the address the project holds now, so an `overwrite` row can
  *                show what is being replaced rather than only what replaces it
  * @param detail  why a row was rejected; empty when it was not
  */
case class IoImportRowPreview(
    tag:       String,
    address:   String,
    unchecked: Boolean,
    verdict:   String,
    current:   String = "",
    detail:    String = "",
    /** The controller the row applies to: the sheet's, or the one the tag is a signal of
      * (SIGMA F_0143). */
    controller: String = ""
) derives ReadWriter

/** The verdicts a previewed row can carry. Strings on the wire, so the frontend
  * groups and counts them without a shared enum encoding. */
object IoImportVerdict:
  val Set        = "set"
  val Overwrite  = "overwrite"
  val Unchanged  = "unchanged"
  val UnknownTag = "unknownTag"
  val Malformed  = "malformed"

/** The result of previewing an import: never mutates anything.
  *
  * `applicable` is what `apply` would write — `set` and `overwrite` rows only.
  * An unknown tag is **reported and skipped, never created**: a row matching no
  * signal is a mistake in the sheet, and turning it into an entry would move the
  * mistake into the model as an orphan address.
  */
case class IoImportPreview(
    rows:       Vector[IoImportRowPreview],
    applicable: Int,
    errors:     Vector[String] = Vector.empty
) derives ReadWriter

// ── P&ID layout (M21) ────────────────────────────────────────────────────────

/** One overlay glyph on the P&ID canvas.  `x` and `y` are fractional image
  * coordinates in the range [0, 1] measured from the top-left corner. */
case class OverlayObject(
    id: String, cellName: String, unitName: String, emId: String, x: Double, y: Double
) derives ReadWriter

/** Wire mirror of `persistence.LayoutSidecar`.
  *
  * **The two must stay structurally identical**: the server encodes the
  * persistence type and the browser decodes this one, with nothing checking that
  * they agree. A field added to one and not the other is silently dropped in
  * transit — which is what would have happened to `folds` here.
  *
  * `folds` carries the M29.5 fold state; see SIGMA DesignNotes.md §5.24 for why view state
  * lives in the sidecar rather than in `SigmaProject`. */
case class LayoutSidecar(
    overlays: Vector[OverlayObject] = Vector.empty,
    folds: Map[String, Boolean]     = Map.empty
) derives ReadWriter
