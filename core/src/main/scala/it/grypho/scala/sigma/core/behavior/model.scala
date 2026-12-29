package it.grypho.scala.sigma.core.behavior

/** Prototype "hybrid style" behaviour model.
  *
  * It grew from a single vertical slice (a heater with an interlock) into enough
  * of the language to express the full extended reference tank: a cell → unit →
  * condition catalog + equipment modules (parameters, control modules, states)
  * + phases. The point it demonstrates throughout:
  *
  *   - libraries of kinds as typed ADTs ([[Condition]], [[CmType]]) rather than
  *     `type: String` tags with untyped payloads;
  *   - cross-links as typed reference wrappers ([[ConditionRef]], [[ParamRef]],
  *     [[CmRef]], [[EmRef]], [[StateRef]]) rather than bare strings;
  *   - resolution of every reference by [[Validate]], which collects precise
  *     errors instead of failing at run time on a typo.
  *
  * This is an evaluation prototype in its own package; it does not touch the
  * production model in `it.grypho.scala.sigma.core.model`.
  */

// `Tag` lives in `sigma-signals` since SIGMA F_0093 and is re-exported by `signals.scala`.

/** Hardware I/O address for a field signal, e.g. `%IW0.0.1` (Siemens) or
  * `Local:1:I.Ch0Data` (Rockwell). Opaque so it cannot be silently swapped
  * with a tag string or description. */
opaque type IOAddress = String
object IOAddress:
  def apply(s: String): IOAddress = s
  extension (a: IOAddress) def value: String = a

/** A fixed duration. Kept local to avoid a `scala.concurrent` import, which the
  * `it.grypho.scala` package segment would otherwise shadow. */
final case class Duration(millis: Long)

// --- typed references --------------------------------------------------------

/** Reference to a named entry in a [[ConditionCatalog]], or one of the two
  * built-in sentinels — [[ConditionRef.AlwaysTrue]] and [[ConditionRef.AlwaysFalse]].
  *
  * The sentinels are deliberately *not* catalog entries. A condition named
  * "always" in the catalog would be renameable, deletable and per-unit; these are
  * neither, and every layer that evaluates a `ConditionRef` recognises them
  * without a lookup. */
final case class ConditionRef(name: String)
object ConditionRef:
  /** Sentinel: no real interlock — the device is always enabled. Used as the
    * default so every control module has a uniform interlock field. */
  val AlwaysTrue: ConditionRef = ConditionRef("__always_true__")

  /** Sentinel: never satisfied (M32.3).
    *
    * The counterpart to [[AlwaysTrue]], and useful for the same reason: an
    * explicit "never" **states an intention**. Disabling a transition by setting
    * its guard to this leaves the arc, its target and its place in the ordering
    * visible, where deleting it loses all three and re-authoring it later is
    * guesswork. Requested as P18c. */
  val AlwaysFalse: ConditionRef = ConditionRef("__always_false__")

  /** The two sentinels, for the call sites that must treat both alike — chiefly
    * validation, which has to skip the catalog lookup for either. */
  val sentinels: Set[ConditionRef] = Set(AlwaysTrue, AlwaysFalse)

  /** True for a reference that resolves without consulting a catalog. */
  def isSentinel(ref: ConditionRef): Boolean = sentinels.contains(ref)

/** Reference to a named [[Parameter]]. */
final case class ParamRef(name: String)

/** Reference to a [[ControlModule]] by its tag. */
final case class CmRef(tag: Tag)

/** Reference to an [[EquipmentModule]] by its id or slash-separated path.
  *
  * A single-segment id (e.g. `"EM-01"`) resolves against the unit's top-level EMs as before.
  * A multi-segment path (e.g. `"arbiter/pump01"`) resolves the first segment against top-level
  * EMs, then each subsequent segment against that EM's `equipmentModules`.
  * EM ids must not contain `/` — [[Validate]] enforces this. */
final case class EmRef(id: String):
  def segments: Vector[String] = if id.contains('/') then id.split('/').toVector else Vector(id)
  def isTopLevel: Boolean = !id.contains('/')

/** Reference to a named [[State]] of an equipment module. */
final case class StateRef(name: String)

// --- conditions --------------------------------------------------------------

/** A numeric threshold: either a literal or a reference to a named parameter. */
enum Threshold:
  case Literal(value: Double)
  case Param(ref: ParamRef)

/** The value sent to an AO control module in a command: a literal setpoint, a reference to a
  * named parameter, or the output of an advanced controller. */
enum CommandValue:
  case Literal(v: Double)
  case Param(ref: ParamRef)
  /** The AO handed to output `output` (its alias) of the `CM_AC` tagged `cm`, a module of the
    * same EM (SIGMA F_0096, DECISION A; SIGMA DesignNotes J.11): the controller's applied value while it is
    * active, `otherwise` while it is not. A state that does not hand the AO over commands it as
    * ever. */
  case Ac(cm: Tag, output: String, otherwise: CommandValue.Fixed)

  /** The parameter it reads, if any: its own, or the one a handed-over AO takes otherwise. */
  def param: Option[ParamRef] = this match
    case Param(p)           => Some(p)
    case Ac(_, _, Param(p)) => Some(p)
    case _                  => None

object CommandValue:
  /** A value that names no controller: what an AO takes while its controller is inactive. */
  type Fixed = Literal | Param

/** The library of condition kinds SIGMA understands. Each kind carries its own
  * typed payload — contrast the sketch's `type: String` plus an untyped `param`
  * whose shape depended on the string.
  *
  * Logical combinators expose Scala operators so condition expressions read like
  * boolean logic: `(tempHigh || pressureHigh) && !valveOpen`. Operator precedence
  * follows the first character: `!` > `&&` > `^` > `||`, matching boolean rules. */
enum Condition:
  case Clock(period: Duration)
  case Status(tag: Tag)
  case OverThreshold(tag: Tag, threshold: Threshold)
  case BelowThreshold(tag: Tag, threshold: Threshold)
  /** True during the high part of a periodic square wave: `elapsedMs % period.millis < dutyCycle * period.millis`. */
  case SquareWave(period: Duration, dutyCycle: Double)
  /** Edge-triggered: fires on the tick that crosses each period boundary (once per
    * period, even when the runtime step does not evenly divide `period`). */
  case PeriodicPulse(period: Duration)
  /** True when the phase timer named `timerRef` has accumulated at least `threshold` seconds. */
  case TimerOver(timerRef: String, threshold: Threshold)
  /** True while control module `tag` latches fault `member`, one of those [[CmFaults.of]] lists
    * for it (SIGMA F_0101): a machine reacting to a problem its own modules detected. The tag goes
    * through [[mapTags]], so a class's `$slotTag` resolves like any other reference. */
  case CmFault(tag: Tag, member: String)
  /** True while the unit's controller has lost interface `interface` (SIGMA F_0101): one it consumes,
    * or a device interface it runs — the watchdog the consumer's input copy keeps. The name is
    * the interface's, never a tag, so [[mapTags]] leaves it alone. */
  case CommLost(interface: String)
  /** Another entry of the same [[ConditionCatalog]], by name (M35.1).
    *
    * A *reference*, not a copy. Before this the HMI resolved a named operand to
    * the referenced condition's **value**, so `!tempHigh` stored a structural
    * duplicate of `tempHigh` and the name was gone: editing `tempHigh` left every
    * user of it stale, and rendering back could only guess the name by searching
    * the catalog for a structurally equal entry.
    *
    * Resolution is the consumer's job — [[Validate]] checks that the name exists
    * and that no cycle is reachable, and the runtime and generators look it up in
    * the enclosing catalog. */
  case Ref(name: String)
  case Negate(inner: Condition)
  case And(left: Condition, right: Condition)
  case Or(left: Condition, right: Condition)
  case Xor(left: Condition, right: Condition)

  def unary_! : Condition             = Condition.Negate(this)
  def &&(other: Condition): Condition = Condition.And(this, other)
  def ||(other: Condition): Condition = Condition.Or(this, other)
  def ^ (other: Condition): Condition = Condition.Xor(this, other)

  /** Rewrite every field tag this condition reads, leaving its structure untouched.
    *
    * The single traversal of `Condition`'s tag-bearing arms, so that a new arm carrying
    * a [[Tag]] has one place to be added rather than several to be remembered in. Both
    * directions of the class/instance tag indirection go through it: [[Flatten]] uses it
    * to resolve a class's `$slotTag` to the bound physical tag, and promotion uses it to
    * write physical tags back as slot references (SIGMA §1.25a).
    *
    * Arms that read no tag — `Clock`, `TimerOver`, `Ref` and the rest — are returned as
    * they are; the boolean combinators recurse. */
  def mapTags(f: Tag => Tag): Condition = this match
    case Condition.Status(t)             => Condition.Status(f(t))
    case Condition.OverThreshold(t, th)  => Condition.OverThreshold(f(t), th)
    case Condition.BelowThreshold(t, th) => Condition.BelowThreshold(f(t), th)
    case Condition.CmFault(t, m)         => Condition.CmFault(f(t), m)
    case Condition.Negate(i)             => Condition.Negate(i.mapTags(f))
    case Condition.And(l, r)             => Condition.And(l.mapTags(f), r.mapTags(f))
    case Condition.Or(l, r)              => Condition.Or(l.mapTags(f), r.mapTags(f))
    case Condition.Xor(l, r)             => Condition.Xor(l.mapTags(f), r.mapTags(f))
    case other                           => other

  /** Every node of this condition, itself first, then its operands left to right; a
    * [[Condition.Ref]] is a node and is not followed (SIGMA F_0101). */
  def nodes: Vector[Condition] = this match
    case Condition.Negate(i) => this +: i.nodes
    case Condition.And(l, r) => (this +: l.nodes) ++ r.nodes
    case Condition.Or(l, r)  => (this +: l.nodes) ++ r.nodes
    case Condition.Xor(l, r) => (this +: l.nodes) ++ r.nodes
    case leaf                => Vector(leaf)

/** How a [[PhaseTimer]] accumulates seconds. */
enum TimerKind:
  /** Increments each tick while the phase is in any active outer state. */
  case PhaseDuration
  /** Increments each tick while the phase is in the specific outer state `key`. */
  case StateDuration(key: String)
  /** Increments each tick while the current sub-status remains unchanged (resets on change). */
  case SubstateDuration

/** A named elapsed-time counter attached to a [[Phase]].
  * The runtime increments it according to `kind`; [[Condition.TimerOver]] evaluates it
  * against a threshold expressed in seconds. */
final case class PhaseTimer(name: String, kind: TimerKind)

/** A named, reusable catalog of conditions, scoped to a unit.
  * `order` is the declared sequence of condition names; entries not listed are
  * appended in alphabetical order by `orderedEntries`.  The default
  * `Vector.empty` keeps all existing call sites source-compatible. */
final case class ConditionCatalog(byName: Map[String, Condition], order: Vector[String] = Vector.empty):
  def get(ref: ConditionRef): Option[Condition] = byName.get(ref.name)
  def orderedEntries: Vector[(String, Condition)] =
    val known   = order.flatMap(n => byName.get(n).map(n -> _))
    val covered = order.toSet
    val rest    = byName.view.filterKeys(!covered(_)).toVector.sortBy(_._1)
    known ++ rest

// --- structure and behaviour -------------------------------------------------

/** What a parameter is (SIGMA F_0014; SIGMA DesignNotes §5.61). Its value is SIGMA F_0004's. */
enum ParameterKind:
  /** A number in `min`..`max`: a setpoint, a threshold. The default. */
  case Real
  /** On or off, held as 0 or 1 so it travels the numeric paths; its range is 0..1. What a
    * digital output's command may follow, as an analog output's follows a `Real`. */
  case Bool
  /** Text, at most [[ParameterKind.MaxTextLength]] characters: declared, retained, shown,
    * written over OPC and exported to the SCADA, and read by no logic — nothing in a
    * condition or a command takes a string. Its value travels beside the numbers, never as
    * one: [[Parameter.initialText]]. */
  case Str

object ParameterKind:
  /** The longest text a [[Str]] parameter holds: `STRING[80]` in every backend, the IEC
    * default and within Logix's 82. */
  val MaxTextLength: Int = 80

/** An engineering parameter: kind, unit, range, and the value a run starts from (SIGMA F_0004).
  *
  * @param initial     the authored starting value, validated inside `min`..`max`. `None` means
  *                    none was authored; a consumer that needs a value uses [[initialOrMin]],
  *                    which is in range by construction. Retained once running: the operator
  *                    or a phase changes it, and nothing resets it (decided 2026-10-04).
  * @param kind        what it is (SIGMA F_0014): a `Bool` is 0 or 1 with the range 0..1; a `Str`
  *                    keeps `min`, `max` and `initial` unused and starts from `initialText`
  * @param initialText a `Str` parameter's authored start; `None` is the empty text
  */
final case class Parameter(
    name: String, unit: String, min: Double, max: Double, initial: Option[Double] = None,
    kind: ParameterKind = ParameterKind.Real, initialText: Option[String] = None
):
  /** The starting value a consumer that needs one uses: `initial`, else `min`. */
  def initialOrMin: Double = initial.getOrElse(min)

  /** A `Str` parameter's starting text: `initialText`, else empty. */
  def initialTextOrEmpty: String = initialText.getOrElse("")

  /** True for the kinds whose value is a number — `Real` and `Bool` — and so travels the
    * numeric value maps; false for `Str`. */
  def isNumeric: Boolean = kind != ParameterKind.Str

/** What a control-module type's channel is (SIGMA F_0010; SIGMA DesignNotes §5.63): a physical input or
  * output, or none — an internal module, whose input is another signal of its controller. */
enum CmIo:
  case Input, Output, Internal

/** The library of primitive control-module types. Each says what its channel is and whether
  * its value is analog, so a site that needs either asks the type rather than naming the four
  * that existed when it was written (SIGMA F_0010).
  *
  * @param io     its channel
  * @param analog its `Val_Eff` is a `REAL` (a `BOOL` otherwise)
  */
enum CmType(val io: CmIo, val analog: Boolean):
  case AI extends CmType(CmIo.Input, true)
  case DI extends CmType(CmIo.Input, false)
  case AO extends CmType(CmIo.Output, true)
  case DO extends CmType(CmIo.Output, false)
  /** An operating-hours meter: counts the seconds its EM spends in a state (SIGMA F_0010). */
  case RunHour extends CmType(CmIo.Internal, true)
  /** Integrates an analog source's rate into a total (SIGMA F_0010). */
  case Totalizer extends CmType(CmIo.Internal, true)
  /** Counts a digital source's rising edges (SIGMA F_0010). */
  case Counter extends CmType(CmIo.Internal, true)
  /** An advanced controller: AIACE's controller kind run by an ACA, its inputs analog input
    * modules and its outputs analog outputs (SIGMA F_0095). Its configuration is [[PrimitiveCM.ac]]. */
  case AC extends CmType(CmIo.Internal, false)

  def isInput: Boolean    = io == CmIo.Input
  def isOutput: Boolean   = io == CmIo.Output
  def isInternal: Boolean = io == CmIo.Internal

object CmType:
  /** The order every backend scans its module types in, and the simulation steps them: inputs
    * in, then the internal modules that read them, then the outputs (SIGMA F_0010). One definition —
    * the backends had three orders, and an accumulator must follow its source. */
  val scanOrder: Vector[CmType] =
    // Digital before analog within a group, as the ST and TIA scans always ran them.
    Vector(CmIo.Input, CmIo.Internal, CmIo.Output).flatMap(io => values.toVector.filter(_.io == io).sortBy(_.analog))

/** Common interface for all control-module variants (primitive and composite).
  * Generators iterate over [[EquipmentModule.controlModules]] typed as this
  * sealed trait; pattern-match on [[PrimitiveCM]] for I/O-level access. */
sealed trait ControlModule:
  def description: String

object ControlModule:
  /** Factory that creates a [[PrimitiveCM]] — kept for backward compat so
    * existing call sites `ControlModule(CmType.AI, tag, desc)` still compile. */
  def apply(
      cmType: CmType,
      tag: Tag,
      description: String,
      interlock: ConditionRef = ConditionRef.AlwaysTrue
  ): PrimitiveCM = PrimitiveCM(cmType, tag, description, interlock)

/** A primitive control module: one typed I/O channel with an interlock.
  * Formerly the only concrete [[ControlModule]]; still the target of every
  * generator I/O declaration. */
final case class PrimitiveCM(
    cmType: CmType,
    tag: Tag,
    description: String,
    interlock: ConditionRef = ConditionRef.AlwaysTrue,
    configParams: Map[String, Double] = Map.empty,
    /** The text configuration fields, keyed by [[CmFieldRegistry.textFields]] name (SIGMA F_0010;
      * SIGMA DesignNotes §5.63): design-time references — an EM state, another module's tag — that
      * the generator turns into code and `Validate` resolves. No PLC reads them. */
    configText: Map[String, String] = Map.empty,
    /** A `CM_AC`'s configuration (SIGMA F_0095): present on that type alone, which validation
      * requires. */
    ac: Option[AcConfig] = None
) extends ControlModule

/** Two-states valve: one DO open-command + one DI closed-feedback. */
final case class CM_V2S(
    openCmd: Tag,
    closedFb: Tag,
    description: String = ""
) extends ControlModule

/** Controlled valve: one AO position-command + one AI position-feedback. */
final case class CM_CV(
    positionCmd: Tag,
    positionFb: Tag,
    description: String = ""
) extends ControlModule

/** Two-states motor: one DO run-command + one DI run-feedback. */
final case class CM_M2S(
    runCmd: Tag,
    runFb: Tag,
    description: String = ""
) extends ControlModule

/** Variable-frequency-drive motor: one AO speed-command + one AI speed-feedback. */
final case class CM_MFD(
    speedCmd: Tag,
    speedFb: Tag,
    description: String = ""
) extends ControlModule

/** The two channels a composite control module is made of (SIGMA §1.14).
  *
  * Every composite is exactly **one command channel plus one feedback channel**,
  * and each behaves as a primitive of a known type:
  *
  * {{{
  *   CM_V2S  openCmd     → DO   closedFb    → DI
  *   CM_CV   positionCmd → AO   positionFb  → AI
  *   CM_M2S  runCmd      → DO   runFb       → DI
  *   CM_MFD  speedCmd    → AO   speedFb     → AI
  * }}}
  *
  * This exists because every consumer independently wrote
  * `controlModules.collect { case cm: PrimitiveCM => … }` and so silently
  * dropped composites: a `Command` targeting a composite's command tag
  * **validated**, was **declared** as I/O, and was then written by nothing. No
  * error at author time, none at generate time, and a valve that is declared and
  * never opened — a difference that first appears on a commissioned plant.
  *
  * A composite is a *bare I/O point*: unlike a primitive it has no UDT instance,
  * no AOI/FB, no interlock and no config parameters, so a command on one is a
  * direct write to the declared variable rather than a write into a CM instance.
  * If composites ever gain their own UDT (SIGMA ToDo §4.4 / §5.21), this is the seam
  * that changes.
  */
object CompositeCm:

  /** Which way a channel flows. */
  enum ChannelKind:
    case Command, Feedback

  /** One channel of a composite: the tag it is addressed by, the primitive type
    * it behaves as, and which way it flows. */
  final case class CmChannel(tag: Tag, cmType: CmType, kind: ChannelKind):
    def isCommand: Boolean = kind == ChannelKind.Command
    /** Suffix for a generated description, so a tag list does not show two
      * entries with identical text. Derived from `kind` rather than written per
      * composite type, which would be a second copy of wording the generators'
      * globals blocks already own. */
    def roleSuffix: String = if isCommand then "command" else "feedback"

  /** Both channels of `cm`, command first. The single definition — the two
    * accessors below are derived from it, so a new composite type is described
    * in exactly one place. Empty for a [[PrimitiveCM]]. */
  def channels(cm: ControlModule): Vector[CmChannel] =
    // Qualified, not imported: `ChannelKind.Command` and the model's `Command`
    // case class would otherwise be an ambiguous reference.
    val cmd = ChannelKind.Command
    val fb  = ChannelKind.Feedback
    cm match
      case CM_V2S(openCmd, closedFb, _) =>
        Vector(CmChannel(openCmd, CmType.DO, cmd), CmChannel(closedFb, CmType.DI, fb))
      case CM_CV(positionCmd, positionFb, _) =>
        Vector(CmChannel(positionCmd, CmType.AO, cmd), CmChannel(positionFb, CmType.AI, fb))
      case CM_M2S(runCmd, runFb, _) =>
        Vector(CmChannel(runCmd, CmType.DO, cmd), CmChannel(runFb, CmType.DI, fb))
      case CM_MFD(speedCmd, speedFb, _) =>
        Vector(CmChannel(speedCmd, CmType.AO, cmd), CmChannel(speedFb, CmType.AI, fb))
      case _ => Vector.empty

  /** The writable channel: the tag a [[Command]] targets, and the primitive type
    * that channel behaves as.
    *
    * `None` for a [[PrimitiveCM]] — deliberately, because a primitive is
    * commanded *through its own CM instance* and every caller already handles
    * that path. This answers only "is this the command tag of a composite?". */
  def commandChannel(cm: ControlModule): Option[(Tag, CmType)] =
    channels(cm).find(_.isCommand).map(c => c.tag -> c.cmType)

  /** The read-only channel, and the primitive type it behaves as. */
  def feedbackChannel(cm: ControlModule): Option[(Tag, CmType)] =
    channels(cm).find(!_.isCommand).map(c => c.tag -> c.cmType)

  /** Command channels of every composite in `cms`, keyed by tag — the lookup a
    * backend consults when a command target is not one of its primitives. */
  def commandChannels(cms: Vector[ControlModule]): Map[Tag, CmType] =
    cms.flatMap(commandChannel).toMap

/** A single command issued to a control module within a state: an action, an
  * optional value (literal or param) and zero or more guard conditions. */
final case class Command(
    target: CmRef,
    action: String,
    value: Option[CommandValue] = None,
    guards: Vector[ConditionRef] = Vector.empty
):
  /** Each module it names, renamed through `rename`; a name `rename` does not know is kept, for
    * validation to report. Its target and, handed to a controller, the controller (SIGMA F_0096). The
    * one rule for both directions between a class's slots and an instance's tags. */
  def renameModules(rename: Tag => Option[Tag]): Command =
    def r(t: Tag) = rename(t).getOrElse(t)
    copy(target = CmRef(r(target.tag)), value = value.map {
      case CommandValue.Ac(cm, out, otherwise) => CommandValue.Ac(r(cm), out, otherwise)
      case v                                   => v
    })

/** A named equipment state (the sketch's "status"): the commands it issues to its own control
  * modules, and the states it puts its direct child EMs in (SIGMA F_0074; SIGMA DesignNotes §5.60) — each
  * child by its id, with this EM's parameter → the child's in `params`. Command flows down the
  * hierarchy one level at a time: a phase commands top-level EMs, an EM its children; a child
  * its parent's state does not name keeps its last state. */
final case class State(name: String, commands: Vector[Command], children: Vector[DeviceStatus] = Vector.empty)

/** An equipment module: parameters, control modules, named states, and optional inner EMs.
  *
  * `equipmentModules` holds directly nested child EMs (M26).  Depth is bounded to 2 by
  * [[Validate]]; the field defaults to empty so all existing call sites are unaffected.
  *
  * Like [[ProcessUnit]], an EM is either *standalone* (`classRef == None`) — structure
  * held inline, as before M40 — or *class-bound* (`classRef = Some(name)`), in which case
  * its structure lives in an [[EmClass]] and this record carries only the per-instance
  * wiring: `tagBindings` resolves the class's [[CmShape.slotTag]]s to physical tags,
  * `paramOverrides` its parameter values, and `innerBindings` one [[EmBinding]] per
  * [[EmClass.innerEmSlots]] entry.  [[Flatten.em]] resolves a bound EM back to the
  * standalone form generators and the runtime consume; [[Validate]] rejects an EM that
  * is both bound and carrying inline structure, since only one of the two can be true.
  *
  * The three wiring fields repeat [[EmBinding]]'s payload rather than embedding one,
  * because an EM already *is* its own instance: `slotName` and `instanceId` would both
  * duplicate `id`, and `instanceRole` would duplicate `role`.  [[Flatten]] adapts them
  * into an [[EmBinding]] at the call site so that both binding paths share one resolver
  * (SIGMA DesignNotes §5.32). */
final case class EquipmentModule(
    id: String,
    role: String,
    parameters: Vector[Parameter] = Vector.empty,
    controlModules: Vector[ControlModule] = Vector.empty,
    states: Vector[State] = Vector.empty,
    equipmentModules: Vector[EquipmentModule] = Vector.empty,
    classRef: Option[String] = None,
    tagBindings: Map[String, String] = Map.empty,
    paramOverrides: Map[String, Double] = Map.empty,
    innerBindings: Vector[EmBinding] = Vector.empty
):
  /** True when this EM's structure lives in an [[EmClass]] rather than inline. */
  def isClassBound: Boolean = classRef.isDefined

  /** The inline collections this EM carries, by name — empty for a well-formed
    * class-bound EM.  One definition, so [[Validate]]'s check and any future
    * consumer cannot disagree about what "carries inline structure" means. */
  def inlineData: Vector[String] =
    Vector(
      Option.when(parameters.nonEmpty)("parameters"),
      Option.when(controlModules.nonEmpty)("control modules"),
      Option.when(states.nonEmpty)("states"),
      Option.when(equipmentModules.nonEmpty)("inner equipment modules")
    ).flatten

object EquipmentModule:

  /** Every EM of `ems` and below with its slash path (`arbiter/pump01`), parents first, in
    * declaration order: the one walk of the EM tree (SIGMA F_0191). A walk that collects something
    * per EM reads this and maps; `prefix` is the path `ems` sit under. */
  def tree(ems: Vector[EquipmentModule], prefix: String = ""): Vector[(String, EquipmentModule)] =
    ems.flatMap { em =>
      val path = if prefix.isEmpty then em.id else s"$prefix/${em.id}"
      (path, em) +: tree(em.equipmentModules, path)
    }

/** Assignment of a state to an equipment module inside a phase step. */
/** An EM commanded into a named state, optionally carrying phase parameters into
  * that EM's own parameters (M37).
  *
  * @param params phase parameter name → EM parameter name. The wiring lives here
  *               rather than in a parallel collection because it is per EM per
  *               phase state, which is exactly what a `DeviceStatus` already
  *               identifies: every consumer that walks assignments finds the
  *               wiring without being told to look somewhere else. Two
  *               collections kept in step is the shape of SIGMA §1.14's four
  *               hand-written command lookups.
  */
final case class DeviceStatus(
    device: EmRef,
    status: StateRef,
    params: Map[String, String] = Map.empty
)

// --- inner state machine (M17) -----------------------------------------------

/** Target of an inner-machine transition: advance to a named sibling sub-status,
  * jump to an ISA-88 outer state by its canonical key (e.g. "aborting"), or hand
  * off control to a different [[Phase]] of the same unit (M28). */
sealed trait TransitionTarget
object TransitionTarget:
  final case class ToSubStatus(name: String)  extends TransitionTarget
  final case class ToOuterState(key: String)  extends TransitionTarget
  /** Hand off to another phase of the owning unit.  Self-reference is allowed —
    * a phase re-entering its own start is a legitimate batch-loop pattern. */
  final case class ToPhase(name: String)      extends TransitionTarget

/** A guarded outgoing arc in an inner machine.  The first arc whose condition
  * evaluates to true fires; remaining arcs are skipped that tick. */
final case class Transition(condition: ConditionRef, target: TransitionTarget)

/** A named step inside an inner machine: a flat set of EM→state assignments. */
final case class SubStatus(name: String, assignments: Vector[DeviceStatus] = Vector.empty)

/** The content of one ISA-88 outer-state slot in a [[Phase]]:
  * either a flat assignment list (the M16 baseline) or an inner state machine.
  *
  * `assignments` exposes the initial sub-status assignments for callers
  * (generators, runtime) that do not yet interpret inner machines. */
sealed trait PhaseSlot:
  def assignments: Vector[DeviceStatus]

  /** Every assignment in the slot, including **all** sub-statuses of a
    * `Machine` — as distinct from [[assignments]], which reports only the
    * initial ones for callers that do not interpret inner machines.
    *
    * Wanted wherever the question is about the slot as a whole rather than about
    * where it starts: "which EM parameters does any state of this phase write?"
    * (M37.5) is answered wrongly by the initial assignments alone. */
  def allAssignments: Vector[DeviceStatus] = this match
    case PhaseSlot.Flat(a)          => a
    case PhaseSlot.Machine(subs, _) => subs.flatMap(_.assignments)

object PhaseSlot:
  final case class Flat(assignments: Vector[DeviceStatus] = Vector.empty) extends PhaseSlot
  final case class Machine(
      subStatuses: Vector[SubStatus],
      transitions: Vector[Transition]
  ) extends PhaseSlot:
    def assignments: Vector[DeviceStatus] =
      subStatuses.headOption.map(_.assignments).getOrElse(Vector.empty)

// --- phase -------------------------------------------------------------------

/** A phase: what each PackML outer state commands, plus its timers and
  * parameters.  Each slot is either a flat assignment list (`Flat`) or an inner
  * state machine (`Machine`).
  *
  * Slots are **keyed by [[OuterStateRegistry]] key** rather than held in named
  * fields (M42.2).  Seven named fields were workable while there were seven
  * states; seventeen would not be, and every consumer that enumerated them by
  * hand — nineteen main-source files — is the shape that produced SIGMA §1.14. A map
  * also expresses the truth that most phases define a handful of states and
  * leave the rest empty.
  *
  * A state with no entry reads as an empty `Flat` slot, so asking for one is
  * always safe and "not authored" and "authored empty" are deliberately the same
  * thing: there is nothing a PLC could do differently with the distinction.
  *
  * The named accessors below (`execute`, `aborting`, …) are kept because they
  * read better than `slot("execute")` at call sites that mean one specific
  * state, and because they let the M42.2 restructure land without touching a
  * hundred and forty call sites.
  */
final case class Phase(
    name:         String,
    /** Outer-state key → what that state commands. Absent means empty. */
    slotsByState: Map[String, PhaseSlot],
    timers:       Vector[PhaseTimer],
    /** Values the operator sets when the phase runs, wired into EM parameters
      * per phase state by [[DeviceStatus.params]] (M37).
      *
      * One entry here can reach several EM instances, and a different state may
      * bind a different phase parameter to the same EM parameter — which is the
      * whole point: without it the same effect costs one EM state per variant. */
    parameters:   Vector[Parameter]
):
  /** What outer state `key` commands; empty when the phase does not define it. */
  def slot(key: String): PhaseSlot = slotsByState.getOrElse(key, PhaseSlot.Flat())

  /** This phase with outer state `key` replaced.
    *
    * Setting a state to an empty `Flat` slot **removes** it, because absent and
    * empty mean the same thing and only one of them can be canonical. Without
    * that, two phases that command exactly the same things would compare unequal
    * and round-trip differently depending on which states someone had touched —
    * XML omits an empty slot on encode, so it would come back missing. */
  def withSlot(key: String, s: PhaseSlot): Phase =
    copy(slotsByState = if Phase.isEmpty(s) then slotsByState - key else slotsByState + (key -> s))

  def resetting:    PhaseSlot = slot("resetting")
  def starting:     PhaseSlot = slot("starting")
  def execute:      PhaseSlot = slot("execute")
  def completing:   PhaseSlot = slot("completing")
  def aborting:     PhaseSlot = slot("aborting")
  def holding:      PhaseSlot = slot("holding")
  def held:         PhaseSlot = slot("held")
  def clearing:     PhaseSlot = slot("clearing")
  def stopped:      PhaseSlot = slot("stopped")
  def idle:         PhaseSlot = slot("idle")
  def suspended:    PhaseSlot = slot("suspended")
  def stopping:     PhaseSlot = slot("stopping")
  def aborted:      PhaseSlot = slot("aborted")
  def unholding:    PhaseSlot = slot("unholding")
  def suspending:   PhaseSlot = slot("suspending")
  def unsuspending: PhaseSlot = slot("unsuspending")
  def complete:     PhaseSlot = slot("complete")

  /** Every outer-state slot, in the order a controller runs them. */
  def slots: Vector[PhaseSlot] = OuterStateRegistry.all.map(s => slot(s.key))

  /** Every device assignment in every slot, sub-statuses included (M37.5). */
  def allAssignments: Vector[DeviceStatus] = slots.flatMap(_.allAssignments)

object Phase:
  /** Build a phase from named states, as every call site did before M42.2.
    *
    * Kept deliberately: the alternative was rewriting a hundred and forty
    * construction sites in the same change that restructured the type, which
    * would have left no way to tell a restructuring mistake from a transcription
    * one. States absent here are simply absent from the map. */
  def apply(
      name:         String,
      execute:      PhaseSlot,
      aborting:     PhaseSlot,
      resetting:    PhaseSlot          = PhaseSlot.Flat(),
      starting:     PhaseSlot          = PhaseSlot.Flat(),
      completing:   PhaseSlot          = PhaseSlot.Flat(),
      holding:      PhaseSlot          = PhaseSlot.Flat(),
      held:         PhaseSlot          = PhaseSlot.Flat(),
      timers:       Vector[PhaseTimer] = Vector.empty,
      parameters:   Vector[Parameter]  = Vector.empty
  ): Phase =
    Phase(
      name,
      // Empty slots are dropped rather than stored: see `withSlot`. A caller that
      // passes the default for a state it does not use gets a phase that says so.
      Map("execute" -> execute, "aborting" -> aborting, "resetting" -> resetting,
          "starting" -> starting, "completing" -> completing, "holding" -> holding,
          "held" -> held).filterNot((_, s) => isEmpty(s)),
      timers,
      parameters
    )

  /** An empty phase — every state unauthored. */
  def empty(name: String): Phase = Phase(name, Map.empty, Vector.empty, Vector.empty)

  /** A slot that commands nothing. A `Machine` never counts as empty even with no
    * sub-statuses: an inner state machine is authored intent, not an absence. */
  def isEmpty(s: PhaseSlot): Boolean = s match
    case PhaseSlot.Flat(a) => a.isEmpty
    case _                 => false

/** The two behaviour formalisms a phase set can use. */
enum PhaseModelKind:
  case StateMachine, PetriNet

/** The phase set of a unit. */
final case class Phases(kind: PhaseModelKind, phases: Vector[Phase])

/** A process unit: its condition catalog, equipment modules and phase set.
  *
  * A unit is either *standalone* (`classRef == None`) — structure and I/O
  * co-located, as before M18 — or *class-bound* (`classRef = Some(name)`), in
  * which case its structure lives in a [[UnitClass]] and this record carries
  * only the per-instance [[EmBinding]]s.  [[Flatten.unit]] resolves a
  * class-bound unit into an equivalent standalone one for generators/runtime. */
final case class ProcessUnit(
    id: String,
    role: String,
    conditions: ConditionCatalog,
    equipmentModules: Vector[EquipmentModule],
    phases: Phases,
    classRef: Option[String]        = None,
    emBindings: Vector[EmBinding]   = Vector.empty,
    /** The controller this unit runs on when it is not its cell's (SIGMA F_0048; SIGMA DesignNotes §5.51).
      * Instance identity, so a class-bound unit keeps its own. */
    controller: Option[String]      = None,
    /** A class-bound unit's wiring of its class's interfaces (SIGMA F_0062; SIGMA DesignNotes §5.55). */
    interfaceBindings: Vector[InterfaceBinding] = Vector.empty
)

/** Root of the extended process tree.
  * `classRef` (M27), when set, records which [[CellClass]] this cell was
  * instantiated from — provenance for the HMI only. Unlike [[ProcessUnit.classRef]]
  * it carries no structural-resolution semantics: each unit in `units` already
  * resolves independently via [[Flatten.unit]], so no cell-level flatten step
  * is needed. */
final case class ProcessCell(
    name: String,
    role: String,
    units: Vector[ProcessUnit],
    classRef: Option[String] = None,
    /** The controller this cell's units run on, unless one names its own (SIGMA F_0048). With
      * none, the cell is its own implicit controller, named after it — the layout before
      * controllers existed. */
    controller: Option[String] = None
)

// --- class / instance model (M18) --------------------------------------------

/** A control-module blueprint inside an [[EmClass]]: a CM type plus a symbolic
  * `slotTag` that is resolved to a physical [[Tag]] per instance via
  * [[EmBinding.tagBindings]].  Commands in the owning class's [[State]]s target
  * this module by `CmRef(Tag(slotTag))`; [[Flatten.unit]] rewrites those targets
  * to the bound physical tag.  Only primitive (single-channel) CMs are modelled
  * as classes for now; composite CMs remain available in standalone units. */
final case class CmShape(
    cmType: CmType,
    slotTag: String,
    description: String = "",
    interlock: ConditionRef = ConditionRef.AlwaysTrue,
    /** As [[PrimitiveCM.configParams]] — the CM's configuration fields, keyed by
      * [[CmFieldRegistry]] field name (1.24b1).
      *
      * Without it a `CmShape` could not express everything a `PrimitiveCM` holds,
      * so extracting a configured module into a class dropped the settings — which
      * [[Flatten]] then made visible as a promotion that refused, because
      * `promoteEmToClass` proves its round trip. Config params are structure, and
      * so belong to the class; a per-instance override would live on
      * [[EmBinding]] alongside `paramOverrides`, and is deliberately not modelled
      * until something needs it. */
    configParams: Map[String, Double] = Map.empty,
    /** As [[PrimitiveCM.configText]]; a module reference names a slot tag (`$flow`), which
      * [[Flatten]] resolves as it resolves the shape's own (SIGMA F_0010). */
    configText: Map[String, String] = Map.empty,
    /** As [[PrimitiveCM.ac]]; its modules are slot tags, resolved as `configText`'s are, and
      * its identity is the class's, from which [[Flatten.cell]] derives each instance's
      * (SIGMA F_0095). */
    ac: Option[AcConfig] = None
)

/** Structural blueprint for an equipment module: parameter schema, control-module
  * shapes, named states and optional inner EM slots (M26).
  * Shared by every instance; per-instance identity and wiring live in an [[EmBinding]]. */
final case class EmClass(
    defaultRole: String,
    parameters: Vector[Parameter] = Vector.empty,
    controlModules: Vector[CmShape] = Vector.empty,
    states: Vector[State] = Vector.empty,
    innerEmSlots: Vector[EmSlot] = Vector.empty
)

/** A named EM position inside a [[UnitClass]]: `slotName` is the EM id used by the
  * class's phases and conditions; `emClassName` selects the [[EmClass]] blueprint. */
final case class EmSlot(slotName: String, emClassName: String)

/** Structural blueprint for a process unit: EM slots, condition catalog and phase
  * set.  Conditions reference field signals by a `$`-prefixed slot tag (e.g.
  * `Tag("$level")`), resolved to a physical tag per instance; phases reference EMs
  * by slot name (`EmRef(slotName)`), rewritten to the instance id at flatten time. */
final case class UnitClass(
    emSlots: Vector[EmSlot] = Vector.empty,
    conditions: ConditionCatalog = ConditionCatalog(Map.empty),
    phases: Phases = Phases(PhaseModelKind.StateMachine, Vector.empty),
    /** What every instance offers other controllers (SIGMA F_0062; SIGMA DesignNotes §5.55). */
    interfaces: Vector[ClassInterface] = Vector.empty
)

/** Per-instance binding of one EM slot: the concrete EM id/role, the physical tags
  * for the class's slot tags, and parameter-value overrides (validated against the
  * [[EmClass]] parameter schema; value application awaits the parameter-value
  * model, SIGMA §4.11). */
final case class EmBinding(
    slotName: String,
    instanceId: String,
    instanceRole: String,
    tagBindings: Map[String, String] = Map.empty,
    paramOverrides: Map[String, Double] = Map.empty,
    /** One binding per [[EmClass.innerEmSlots]] entry of the class this binding
      * selects (M40.2).  Without it [[EmClass.innerEmSlots]] had no per-instance
      * counterpart, which is why [[Flatten]] ignored the field for four milestones
      * and quietly dropped every nested EM it described. */
    innerBindings: Vector[EmBinding] = Vector.empty
)

/** A named unit position inside a [[CellClass]] (M27): `slotName` is the unit id
  * used when instantiating; `unitClassName` selects the [[UnitClass]] blueprint. */
final case class UnitSlot(slotName: String, unitClassName: String)

/** Structural blueprint for a process cell (M27): a set of unit-slots, each bound
  * to a [[UnitClass]]. Instantiating a `CellClass` creates one concrete,
  * class-bound [[ProcessUnit]] per slot (see `ProjectMutations.instantiateCellClass`
  * in the hmi module) — there is no separate per-instance binding type at cell
  * granularity, because unit-level binding ([[EmBinding]]) already carries all the
  * per-instance detail. */
final case class CellClass(unitSlots: Vector[UnitSlot] = Vector.empty)

/** The project-level catalog of reusable cell, unit and EM classes. */
final case class ClassCatalog(
    unitClasses: Map[String, UnitClass] = Map.empty,
    emClasses: Map[String, EmClass] = Map.empty,
    cellClasses: Map[String, CellClass] = Map.empty
)
object ClassCatalog:
  val empty: ClassCatalog = ClassCatalog()

// --- scenarios (M38.6) -------------------------------------------------------

/** Set `tag` to `value` at the start of tick `tick` (M38.6). */
final case class ScenarioInjection(tick: Int, tag: Tag, value: Double)

/** What unit `unit` must be in at the end of tick `tick`.
  *
  * `outerState` is an ISA-88 outer state by name (`"Execute"`, `"Held"`, …);
  * `subStatus`, when given, additionally pins the active inner sub-status. `unit` may be
  * left out only when the scenario starts one unit, which it then means (SIGMA F_0047). */
final case class ScenarioExpectation(
    tick: Int, outerState: String, subStatus: Option[String] = None, unit: Option[String] = None)

/** Unit `unit` is started in phase `phase` when the scenario begins (SIGMA F_0047). */
final case class ScenarioStart(unit: String, phase: String)

/** A repeatable simulation run with expected results — an acceptance test for
  * phase logic, written in the model's own terms (M38.6).
  *
  * Persisted **with the project**, not beside it: a scenario is design
  * verification, so it belongs to the design, travels with it, and is reviewed
  * in the same diff as the logic it checks. A sidecar would make it easy to lose
  * in a copy or omit from a review — and SIGMA §5.24's sidecar rule is about *view
  * state*, which this is not.
  *
  * **A scenario runs a whole cell** (SIGMA F_0047, SIGMA DesignNotes §5.50), as the simulation does:
  * every phased unit of `cell` runs on one clock, the units in `starts` are started in
  * their phase, and injections are cell-wide.
  *
  * @param starts which units are started, and in which phase
  * @param ticks how long to run, up to [[Scenario.MaxTicks]]; an injection or an expectation
  *              outside it is refused ([[Scenario.tickProblems]]) rather than letting a
  *              scenario pass by never reaching the assertion
  */
final case class Scenario(
    name:         String,
    cell:         String,
    starts:       Vector[ScenarioStart],
    ticks:        Int                          = 10,
    injections:   Vector[ScenarioInjection]    = Vector.empty,
    expectations: Vector[ScenarioExpectation]  = Vector.empty
):
  /** The units the scenario starts, in order. */
  def units: Vector[String] = starts.map(_.unit)

  /** The unit `e` checks: the one it names, or the only one started. `None` when it
    * names none and the scenario starts several — which `Validate` refuses. */
  def unitOf(e: ScenarioExpectation): Option[String] =
    e.unit.orElse(if starts.size == 1 then starts.headOption.map(_.unit) else None)

  /** Why the run could not do what its ticks say (F_0017): it is too long, or an injection or an
    * expectation is at a tick it never reaches, which would be skipped and pass having tested
    * nothing. Injections are applied from tick 1; tick 0, before the first, can only be
    * expected at. Refused by `Validate`, and by the runner itself, which a front end may
    * call on a project nothing validated. */
  def tickProblems: Vector[String] =
    def past(what: String, tick: Int) =
      Option.when(tick > ticks)(s"$what at tick $tick, but the run is only $ticks ticks long")
    if ticks < 1 || ticks > Scenario.MaxTicks then Vector(s"ticks must be 1 to ${Scenario.MaxTicks}, was $ticks")
    else
      injections.flatMap(i =>
        Option.when(i.tick < 1)(s"injects at tick ${i.tick}, but the first tick is 1").orElse(past("injects", i.tick))) ++
        expectations.flatMap(e =>
          Option.when(e.tick < 0)(s"expects at tick ${e.tick}, but the earliest is 0, before the first tick")
            .orElse(past("expects", e.tick)))

object Scenario:
  /** The longest run: a simulated day, a tick being a second (F_0017). The count comes from a
    * project file or an HMI request, and the run holds its thread until the end. Measured
    * 2026-12-29 on JDK 25: 0.07 ms a tick with 10 modules, 9 ms with 500, 117 ms with 1 500, so
    * a day takes 6 s, 13 minutes and 2.8 hours. */
  val MaxTicks = 86400

  /** A scenario starting one unit — the only kind before SIGMA F_0047. */
  def single(
      name: String, cell: String, unit: String, phase: String, ticks: Int = 10,
      injections: Vector[ScenarioInjection] = Vector.empty,
      expectations: Vector[ScenarioExpectation] = Vector.empty
  ): Scenario = Scenario(name, cell, Vector(ScenarioStart(unit, phase)), ticks, injections, expectations)

// --- I/O map -----------------------------------------------------------------

/** The map from abstract signal tags to hardware I/O addresses.
  *
  * Built independently from the logic model and validated by [[Validate.ioMap]]
  * before a generator may consume it.
  *
  * **Named `IoMap`, not `Binding` (M36.1.)** `Binding` meant *tag → I/O address*
  * while [[EmBinding]] means *class instance → slot tags and parameter
  * overrides*: two unrelated concepts one character apart, already confusable in
  * code and untenable the moment a UI says "binding" to a user. The JSON key is
  * `ioMap` from format version 3; the decoder still reads the old `binding` key,
  * so a file that has not been migrated still opens.
  */
final case class IoMap(
    entries: Map[Tag, IOAddress],
    /** Tags whose address is exempt from grammar checking (M36.4).
      *
      * The escape hatch that lets strictness stay the default. A malformed
      * address is a hard error, which is right — but vendor notations have
      * corners, and without a way to say "this one is deliberate" the only
      * remedy for a form the grammar does not know would be editing SIGMA.
      *
      * A `Set` of tags rather than a per-entry record because M36 needs exactly
      * one flag; if a second per-entry attribute ever appears (module, channel,
      * a description), that is the moment to promote `entries` to a record, and
      * this converts into it cleanly. */
    unchecked: Set[Tag] = Set.empty
):
  def get(tag: Tag): Option[IOAddress] = entries.get(tag)
  /** True when `tag`'s address is deliberately exempt from grammar checking. */
  def isUnchecked(tag: Tag): Boolean = unchecked.contains(tag)

/** Every controller's I/O map: one [[IoMap]] per controller, keyed by the controller's name as
  * [[ControllerLayout]] gives it (SIGMA F_0143).
  *
  * A tag names one point **per controller**, not per project: `TT-01` on `PLC1` and `TT-01` on
  * `PLC2` are two transmitters with two addresses, each checked in its own controller's
  * notation, and each generator reads only its own controller's map. A project-wide map held
  * one address per tag, so the second controller got the first one's. */
final case class IoMaps(byController: Map[String, IoMap] = Map.empty):
  /** `controller`'s map, the one its generated code reads. */
  def of(controller: String): Option[IoMap] = byController.get(controller)
  def get(controller: String, tag: Tag): Option[IOAddress] = of(controller).flatMap(_.get(tag))
  def isUnchecked(controller: String, tag: Tag): Boolean = of(controller).exists(_.isUnchecked(tag))
  /** Every entry as (controller, tag, address), ordered by tag, then controller. */
  def entries: Vector[(String, Tag, IOAddress)] =
    byController.toVector.flatMap((c, m) => m.entries.toVector.map((t, a) => (c, t, a)))
      .sortBy((c, t, _) => (t.value, c))
  /** Every addressed (controller, tag). */
  def keys: Set[(String, String)] = entries.map((c, t, _) => (c, t.value)).toSet
  /** `controller`'s map changed by `f`, created on first write; one left with no entry and no
    * exemption is dropped. */
  def update(controller: String)(f: IoMap => IoMap): IoMaps =
    val next = f(of(controller).getOrElse(IoMap(Map.empty)))
    IoMaps(if next.entries.isEmpty && next.unchecked.isEmpty then byController - controller
           else byController.updated(controller, next))

  /** These maps after the layout changed from `before` to `after` (SIGMA F_0174): an entry, with its
    * exemption, whose controller held a signal of its tag and no longer does moves to the one
    * controller that newly holds one. So a controller renamed, a cell renamed while it is its
    * own controller, or a cell or unit run on another controller takes its addresses along;
    * before, they stayed under a name nothing used. Anything else stays where it is, for
    * validation to report: an orphan, an entry whose signal two controllers newly hold, or one
    * whose target already has an entry or exemption for the tag. Never a copy: one address
    * never becomes two points. */
  def follow(before: Vector[ProcessCell], after: Vector[ProcessCell]): IoMaps =
    def holders(cells: Vector[ProcessCell]) =
      IoInventory.signals(cells).map(s => (s.controller, s.tag.value)).toSet
    val (was, now) = (holders(before), holders(after))
    val gained     = (now -- was).toVector.groupMap(_._2)(_._1)
    val candidates = for
      (c, m)  <- byController.toVector
      t       <- (m.entries.keySet ++ m.unchecked).toVector
      if was((c, t.value)) && !now((c, t.value))
      target  <- gained.get(t.value).collect { case Vector(only) => only }
      if of(target).forall(held => !held.entries.contains(t) && !held.unchecked(t))
    yield (c, t, target)
    val moves = candidates.groupBy((_, t, target) => (target, t)).values.collect { case Vector(one) => one }
    moves.foldLeft(this) { case (maps, (c, t, target)) =>
      val (address, exempt) = (get(c, t), isUnchecked(c, t))
      maps.update(c)(m => m.copy(entries = m.entries - t, unchecked = m.unchecked - t))
        .update(target)(m => m.copy(entries = address.fold(m.entries)(a => m.entries + (t -> a)),
                                     unchecked = if exempt then m.unchecked + t else m.unchecked))
    }

object IoMaps:
  def from(maps: (String, IoMap)*): IoMaps = IoMaps(maps.toMap)

  /** A map of the shape before format version 25, one address per tag, placed on the
    * controllers of `cells` (SIGMA F_0143): each entry, and each exemption, goes to every controller
    * with a signal of that tag in [[IoInventory.signals]] — one, in any project the stage 1
    * check accepted; several reproduce what each controller generated before. An entry no
    * signal names goes to the first controller, where validation reports it an orphan. */
  def distribute(cells: Vector[ProcessCell], legacy: IoMap): IoMaps =
    val signals  = IoInventory.signals(cells)
    val fallback = ControllerLayout.assignment(cells).headOption.map(_._1)
      .orElse(cells.headOption.map(_.name)).getOrElse("")
    def controllersOf(t: Tag): Vector[String] =
      signals.filter(_.tag == t).map(_.controller).distinct match
        case Vector() => Vector(fallback)
        case cs       => cs
    val tags = (legacy.entries.keySet ++ legacy.unchecked).toVector.sortBy(_.value)
    val byController = tags.flatMap(t => controllersOf(t).map(_ -> t)).groupMap(_._1)(_._2)
    IoMaps(byController.map((c, ts) => c -> IoMap(
      ts.flatMap(t => legacy.get(t).map(t -> _)).toMap, ts.filter(legacy.isUnchecked).toSet)))

// --- validation --------------------------------------------------------------

/** " on controller 'C'", or nothing when no controller is meant (SIGMA F_0143). */
private[behavior] def onController(c: String): String = if c.isEmpty then "" else s" on controller '$c'"

/** A structural-validation finding, with enough location context to be shown by
  * a CLI or GUI later. */
enum ValidationError:
  case UnknownCondition(location: String, name: String)
  case UnknownParameter(location: String, name: String)
  case UnknownControlModule(location: String, tag: String)
  case UnknownEquipmentModule(location: String, id: String)
  case UnknownState(location: String, id: String, state: String)
  /** A transition targets a sub-status name that does not exist in the same machine. */
  case UnknownSubStatus(location: String, name: String)
  /** A transition targets an outer-state key that is not a valid ISA-88 key. */
  case UnknownOuterStateKey(location: String, key: String)
  /** A signal of `controller` has no entry in that controller's I/O map (SIGMA F_0143: a tag names
    * one point per controller). */
  case UnboundTag(tag: String, controller: String = "")
  /** An entry in `controller`'s I/O map matches no signal of that controller. */
  case OrphanAddress(tag: String, controller: String = "")
  /** An I/O address does not match the grammar of its controller's PLC brand (M36.5, SIGMA F_0143).
    *
    * `expected` is the grammar's own description, quoted verbatim, so the message
    * says what the brand wants rather than only that the address is wrong. */
  case InvalidIoAddress(tag: String, address: String, expected: String, controller: String = "")
  /** A condition carries a numerically invalid parameter (e.g. zero/negative period, out-of-range duty cycle).
    *
    * The third field is named `reason`, not `message`, so it does not collide with
    * the [[ValidationError.message]] renderer shared by every case. */
  case InvalidConditionParameter(location: String, condition: String, reason: String)
  /** A unit's `classRef` names a [[UnitClass]] absent from the [[ClassCatalog]]. */
  case UnknownUnitClass(location: String, name: String)
  /** An [[EmSlot]] (or a class-bound unit) names an [[EmClass]] absent from the catalog. */
  case UnknownEmClass(location: String, name: String)
  /** A [[UnitClass]] EM slot has no matching [[EmBinding]] in an instance. */
  case UnboundEmSlot(location: String, slotName: String)
  /** A `$`-prefixed slot tag (in a condition or CM shape) has no entry in the instance tag bindings. */
  case UnresolvedSlotTag(location: String, slotTag: String)
  /** An [[EmBinding]] parameter override names a parameter absent from the [[EmClass]]. */
  case UnknownOverrideParameter(location: String, name: String)
  /** A [[UnitMode]] is malformed: a duplicate or out-of-range number, a state it
    * names that does not exist, or no modes at all (M42.11). */
  case InvalidUnitMode(mode: String, reason: String)
  /** A [[UnitMode]]'s command guard names a condition a unit does not have.
    *
    * Reported per unit, because a guard names a condition and conditions live in
    * a unit's catalog: a mode is project-wide, so its guard has to resolve in
    * every unit that could run in it. */
  case UnknownModeGuard(mode: String, command: String, unitId: String, condition: String)
  /** A class-bound [[EquipmentModule]] also carries inline structure (M40.3).
    *
    * Both cannot be true: [[Flatten.em]] builds the EM from its class and would
    * discard whatever is held inline, so an EM in this state is one whose author
    * believes edits are being kept that are not. `what` names the offending
    * collection, from [[EquipmentModule.inlineData]]. */
  case BoundEmHasInlineData(location: String, what: String)
  /** A [[Condition.TimerOver]] references a timer name absent from the phase's timer list. */
  case UnknownTimer(location: String, timerRef: String)
  /** A [[PrimitiveCM.configParams]] entry names a field not in [[CmFieldRegistry]] for that CM type. */
  case UnknownCmConfigField(location: String, fieldName: String)
  /** A [[PrimitiveCM.configParams]] value its field's PLC type cannot hold (F_0028). */
  case InvalidCmConfigValue(location: String, fieldName: String, value: Double, reason: String)
  /** A required text configuration field of a [[PrimitiveCM]] is unset (SIGMA F_0010). */
  case MissingCmConfigText(location: String, fieldName: String)
  /** A text configuration field names a state or a module that is not there, or a module of a
    * type the field does not take (SIGMA F_0010). */
  case InvalidCmConfigRef(location: String, fieldName: String, value: String, reason: String)
  /** An EM id contains a `/` character, which is reserved for [[EmRef]] slash-path syntax. */
  case InvalidEmId(location: String, id: String)
  /** A cell name or a unit id contains a `/` (F_0030). `<cell>/<unit>/` is the prefix of the unit's
    * node and runtime names, so with units `B` and `B/C` a command to the second reached the first. */
  case InvalidScopeName(what: String, name: String)
  /** A control-module tag, a composite's channel included, contains a `/`: its node and its
    * runtime names would read as an inner EM's (SIGMA F_0142). */
  case InvalidCmTag(location: String, tag: String)
  /** Two inner EMs at the same level share the same id. */
  case DuplicateInnerEmId(location: String, id: String)
  /** An EM tree node is at depth > 2 (M26 limit). */
  case EmNestingTooDeep(path: String, depth: Int)
  /** A [[DeviceStatus]] EmRef path does not resolve against the unit's EM tree. */
  case UnknownEmRef(location: String, path: String)
  /** A phase assignment names an inner EM, which only a state of its parent may command
    * (SIGMA F_0074; SIGMA DesignNotes §5.60). */
  case PhaseCommandsInnerEm(location: String, path: String, parent: String)
  /** An EM state's child assignment names something that is not that EM's direct child (SIGMA F_0074). */
  case NotAChildEm(location: String, em: String, child: String)
  /** A child assignment wires a parent parameter whose range the child's cannot hold (SIGMA F_0074). */
  case IncompatibleChildParameterRange(location: String, from: String, to: String, detail: String)
  /** A dot-notation condition tag (`"<innerEmId>.<paramName>"`) references an unknown
    * inner EM id or a parameter not declared in that inner EM. */
  case UnknownInnerEmParam(location: String, emId: String, paramName: String)
  /** Two phase parameters share a name (M37.3).
    *
    * Its own case rather than [[NameCollision]], which reports *distinct* names
    * that generate one identifier and explicitly leaves exact duplicates to
    * someone else. Worth rejecting because a wiring names its source by string:
    * with two `charge` parameters, `params.toMap` keeps the last and the other
    * silently stops existing. */
  case DuplicateParameter(location: String, name: String)
  /** A [[DeviceStatus.params]] wiring reads a phase parameter the phase does not declare (M37.3). */
  case UnknownPhaseParameter(location: String, name: String)
  /** A [[DeviceStatus.params]] wiring writes an EM parameter that EM does not declare (M37.3). */
  case UnknownEmParameter(location: String, emPath: String, name: String)
  /** A wired pair whose ranges do not fit: the EM parameter cannot represent every
    * value the phase parameter admits, so some operator entry would be out of range
    * on the PLC rather than rejected here (M37.3). */
  case IncompatibleParameterRange(location: String, phaseParam: String, emParam: String, detail: String)
  /** A [[Scenario]] is malformed: it names something that does not exist, or
    * asserts at a tick the run never reaches (M38.6). */
  case InvalidScenario(name: String, reason: String)
  /** A [[ProcessCell.classRef]] names a [[CellClass]] absent from the [[ClassCatalog]]. */
  case UnknownCellClass(location: String, name: String)
  /** Two or more sibling names collapse to the same generated identifier / file name
    * once the generators fold `-`, `.`, ` ` and `/` to `_` — e.g. `"EM-1"` and `"EM.1"`.
    * Left unchecked the second artifact silently overwrites the first. */
  case NameCollision(location: String, normalized: String, names: List[String])
  /** A [[TransitionTarget.ToPhase]] names a phase absent from the owning unit's phase set. */
  case UnknownPhaseTarget(location: String, name: String)
  /** A [[Condition.Ref]] chain returns to a condition it already visited (M35.3).
    *
    * The one new failure mode named references introduce, and reachable from the
    * HMI in two clicks: define `a` referencing `b`, then edit `b` to reference
    * `a`. `path` is the cycle as traversed, so the message shows the loop rather
    * than just naming one participant. */
  case ConditionCycle(location: String, path: Vector[String])
  /** A condition that grows past a limit once its references are expanded (F_0013), which is what
    * the simulation evaluates and a PLC backend writes: entries that each read the one below
    * twice double at every step. */
  case ConditionTooLarge(location: String, name: String, reason: String)
  /** A number of the model that is NaN or infinite (F_0014): no comparison with NaN holds, so an
    * interlock against it never trips, and neither has a literal in a PLC language. `field` is the
    * path to it under `location`. See [[FiniteNumbers]]. */
  case NonFiniteNumber(location: String, field: String, value: String)
  /** A condition whose name is almost one of the reserved PackTags names — a
    * different case, separator or a one-letter slip (M42.16b).
    *
    * Reported because a magic name is tolerable only when the validator explains
    * it: `EquipmentBlocked` would otherwise be silently ignored, and the PackTags
    * member it was meant to drive would read FALSE forever. */
  case ReservedConditionNearMiss(location: String, name: String, reserved: String)
  /** A reserved condition reads a phase timer (M42.16b). The reserved conditions
    * are evaluated at unit level, once per scan, where no phase's timers exist. */
  case ReservedConditionReadsTimer(location: String, name: String, timer: String)
  /** A parameter's authored starting value lies outside its range (SIGMA F_0004). */
  case ParameterInitialOutOfRange(location: String, name: String, initial: Double, min: Double, max: Double)
  /** A parameter declared or used against its kind (SIGMA F_0014): a `Bool` whose range is not 0..1,
    * a `Str` with a numeric start or too long a text, a threshold reading a non-`Real`, a wiring
    * between two kinds. */
  case ParameterKindError(location: String, name: String, reason: String)
  /** A command's value is not what its target takes (SIGMA F_0014): an analog output takes a literal
    * or a `Real` parameter, a digital output a `Bool` parameter or none, an input none. */
  case InvalidCommandValue(location: String, tag: String, reason: String)
  /** A condition evaluated where no phase runs — reachable from a CM interlock, an EM command
    * guard or a reserved PackTags condition — reads a bare (phase) parameter (SIGMA F_0004, SIGMA §5.44). */
  case PhaseParameterOutsidePhase(location: String, condition: String, name: String)
  /** A phase uses a condition — in a transition or through a mode guard — that reads a bare
    * parameter the phase does not declare (SIGMA F_0004, SIGMA §5.44). */
  case PhaseParameterNotDeclared(location: String, condition: String, phase: String, name: String)
  /** A cell or unit names a controller the project does not declare, or two controllers share
    * a name (SIGMA F_0048). */
  case UnknownController(location: String, name: String)
  /** Two cells' units on one controller collide: the same unit id, or the same control-module
    * tag — one controller's program cannot hold two of either (SIGMA F_0048). */
  case ControllerCollision(controller: String, reason: String)
  /** Logic on one controller reads a signal another owns and no interface brings it, or a
    * signal no control module declares is read on two (SIGMA F_0048, SIGMA F_0056). */
  case CrossControllerReference(location: String, tag: String, reason: String)
  /** Two members of one SCADA block share a name, in any spelling (SIGMA F_0179): every backend would
    * declare it twice, every export list it twice, the SCADA server serve one node for two.
    *
    * @param names   the spellings, more than one when they differ only in case
    * @param sources what each member mirrors */
  case ScadaMemberCollision(location: String, block: String, names: List[String], sources: List[String])
  /** A controller ID that breaks the ID rules or repeats another's (SIGMA F_0056). */
  case InvalidControllerId(controller: String, id: String, reason: String)
  /** An interface that cannot be generated as declared (SIGMA F_0056). */
  case InterfaceProblem(interface: String, reason: String)
  /** A `CM_AC` or an ACA that the contract or the model refuses (SIGMA F_0095): see [[AcValidation]]. */
  case AdvancedControllerProblem(location: String, reason: String)
  /** A controller's connection data that its clients would refuse: its OPC UA security
    * (SIGMA F_0109). */
  case ConnectionProblem(controller: String, reason: String)

  /** The single canonical rendering of this finding as operator-facing text.
    *
    * Every consumer — `sigma validate`, `sigma reverse`, the REPL, and the HMI
    * mutation gate — formats findings through here.  Previously each call site
    * carried its own exhaustive match, so a new case had to be worded two or
    * three times and drifted between them; exhaustiveness is now checked in
    * exactly one place, and adding a case to this enum without extending this
    * match is a compile error rather than a silently missing message.
    *
    * Convention: `location: what went wrong 'offending-name'`, with every
    * model-supplied name single-quoted so an empty or whitespace-only name is
    * still visible in the output.  The two binding-level cases carry no
    * location, because they are cell-wide rather than tied to one element. */
  def message: String = this match
    case UnknownCondition(loc, name)              => s"$loc: unknown condition '$name'"
    case UnknownParameter(loc, name)              => s"$loc: unknown parameter '$name'"
    case UnknownControlModule(loc, tag)           => s"$loc: unknown control module tag '$tag'"
    case UnknownEquipmentModule(loc, id)          => s"$loc: unknown equipment module '$id'"
    case UnknownState(loc, id, state)             => s"$loc: unknown state '$state' of '$id'"
    case UnknownSubStatus(loc, name)              => s"$loc: unknown sub-status '$name'"
    case UnknownOuterStateKey(loc, key)           => s"$loc: unknown outer state key '$key'"
    case UnboundTag(tag, c)                       => s"unbound tag '$tag' has no I/O address${onController(c)}"
    case OrphanAddress(tag, c)                    => s"orphan I/O address '$tag' has no CM tag${onController(c)}"
    case InvalidIoAddress(tag, addr, expected, c) =>
      s"tag '$tag': I/O address '$addr' is not valid for this PLC brand (expected $expected)${onController(c)}"
    case InvalidConditionParameter(loc, c, reason) => s"$loc: condition '$c' — $reason"
    case UnknownUnitClass(loc, name)              => s"$loc: unknown unit class '$name'"
    case UnknownEmClass(loc, name)                => s"$loc: unknown EM class '$name'"
    case UnboundEmSlot(loc, slot)                 => s"$loc: EM slot '$slot' has no binding"
    case UnresolvedSlotTag(loc, slot)             => s"$loc: unresolved slot tag '$slot'"
    case UnknownOverrideParameter(loc, name)      => s"$loc: unknown override parameter '$name'"
    case BoundEmHasInlineData(loc, what)          =>
      s"$loc: class-bound equipment module also carries inline $what"
    case InvalidUnitMode(mode, reason)            => s"unit mode '$mode': $reason"
    case UnknownModeGuard(mode, cmd, unit, cond)  =>
      s"unit mode '$mode': guard on '$cmd' names condition '$cond', which unit '$unit' does not have"
    case UnknownTimer(loc, ref)                   => s"$loc: unknown timer '$ref'"
    case UnknownCmConfigField(loc, field)         => s"$loc: unknown config field '$field'"
    case InvalidCmConfigValue(loc, field, v, why) => s"$loc: config field '$field' is $v, and $why"
    case MissingCmConfigText(loc, field)          => s"$loc: config field '$field' must be set"
    case InvalidCmConfigRef(loc, field, v, why)   => s"$loc: config field '$field' names '$v', $why"
    case InvalidEmId(loc, id)                     => s"$loc: EM id '$id' must not contain '/'"
    case InvalidScopeName(what, name)             => s"$what '$name' must not contain '/'"
    case InvalidCmTag(loc, tag)                   => s"$loc: control module tag '$tag' must not contain '/'"
    case DuplicateInnerEmId(loc, id)              => s"$loc: duplicate inner EM id '$id'"
    case EmNestingTooDeep(path, depth)            =>
      s"EM '$path' at depth $depth exceeds nesting limit (max ${Validate.MaxEmDepth})"
    case UnknownEmRef(loc, path)                  => s"$loc: unknown EM ref '$path'"
    case PhaseCommandsInnerEm(loc, path, parent)  =>
      s"$loc: a phase commands top-level equipment modules only — command '$path' from a state of its parent '$parent'"
    case NotAChildEm(loc, em, child)              =>
      s"$loc: '$child' is not a direct child of EM '$em'; an EM state commands its own children only"
    case IncompatibleChildParameterRange(loc, from, to, detail) =>
      s"$loc: parameter '$from' does not fit child parameter '$to' — $detail"
    case UnknownInnerEmParam(loc, em, param)      => s"$loc: inner EM '$em' has no parameter '$param'"
    case DuplicateParameter(loc, name)            => s"$loc: duplicate parameter '$name'"
    case UnknownPhaseParameter(loc, name)         => s"$loc: phase has no parameter '$name'"
    case UnknownEmParameter(loc, em, name)        => s"$loc: EM '$em' has no parameter '$name'"
    case IncompatibleParameterRange(loc, from, to, detail) =>
      s"$loc: phase parameter '$from' does not fit EM parameter '$to' — $detail"
    case InvalidScenario(name, reason)            => s"scenario '$name': $reason"
    case UnknownCellClass(loc, name)              => s"$loc: unknown cell class '$name'"
    case NameCollision(loc, norm, names)          =>
      s"$loc: ${names.mkString("'", "', '", "'")} all generate the same name '$norm'"
    case UnknownPhaseTarget(loc, name)            => s"$loc: unknown target phase '$name'"
    case ConditionCycle(loc, path)                =>
      s"$loc: condition reference cycle ${path.mkString(" → ")}"
    case ConditionTooLarge(loc, name, reason)     => s"$loc: condition '$name' $reason"
    case NonFiniteNumber(loc, field, value)       => s"$loc: $field is $value, where a finite number is expected"
    case ReservedConditionNearMiss(loc, name, reserved) =>
      val member = PackTagRegistry.reservedConditions.toMap.getOrElse(reserved, reserved)
      s"$loc: '$name' is not the reserved condition '$reserved', which drives PackTags " +
        s"Status.$member — rename it to '$reserved' exactly, or to something unlike it"
    case ReservedConditionReadsTimer(loc, name, timer) =>
      s"$loc: reserved condition '$name' reads phase timer '$timer', but it is evaluated " +
        "at unit level, where no phase timer exists"
    case ParameterInitialOutOfRange(loc, name, initial, min, max) =>
      s"$loc: parameter '$name' starts at $initial, outside its range $min..$max"
    case ParameterKindError(loc, name, reason)    => s"$loc: parameter '$name' — $reason"
    case InvalidCommandValue(loc, tag, reason)    => s"$loc: command on '$tag' — $reason"
    case UnknownController(loc, name)             => s"$loc: unknown controller '$name'"
    case ControllerCollision(ctrl, reason)        => s"controller '$ctrl': $reason"
    case CrossControllerReference(loc, tag, reason) => s"$loc: reads '$tag', $reason"
    case ScadaMemberCollision(loc, block, names, sources) =>
      s"$loc: $block would hold ${names.mkString("'", "' / '", "'")} twice, for ${sources.mkString(" and ")}; rename one"
    case InvalidControllerId(ctrl, id, reason)    => s"controller '$ctrl': ID '$id' $reason"
    case InterfaceProblem(iface, reason)          => s"interface '$iface': $reason"
    case AdvancedControllerProblem(loc, reason)   => s"$loc: $reason"
    case ConnectionProblem(ctrl, reason)          => s"controller '$ctrl': $reason"
    case PhaseParameterOutsidePhase(loc, cond, name) =>
      s"$loc: condition '$cond' reads phase parameter '$name', but it is evaluated where no " +
        s"phase runs (an interlock, a command guard or a reserved condition) — qualify it with " +
        s"the equipment module that holds it: '<emId>.$name'"
    case PhaseParameterNotDeclared(loc, cond, phase, name) =>
      s"$loc: phase '$phase' uses condition '$cond', which reads parameter '$name' — the " +
        "phase declares no such parameter"

object Validate:

  /** Maximum EM nesting depth (M26): a unit's EMs may contain inner EMs, but no deeper.
    * Single source of truth for both the check and the message it produces. */
  val MaxEmDepth: Int = 2

  /** Slice-level check kept for the heater vertical slice: interlock references
    * must exist in `catalog`, and any threshold-parameter reference used by a
    * catalog condition must name one of `em`'s own parameters as `emId.x`
    * (SIGMA F_0004, SIGMA DesignNotes §5.44). A bare name would be a phase's, and a lone EM
    * has no phase, so it is reported unknown. */
  def equipmentModule(
      em: EquipmentModule,
      catalog: ConditionCatalog
  ): Either[List[ValidationError], EquipmentModule] =
    val paramNames = em.parameters.map(_.name).toSet

    val interlockErrors =
      em.controlModules.flatMap:
        case cm: PrimitiveCM =>
          Option.when(!ConditionRef.isSentinel(cm.interlock) && catalog.get(cm.interlock).isEmpty)(
            ValidationError.UnknownCondition(s"${em.id}/${cm.tag.value}", cm.interlock.name)
          )
        case _ => None

    val emParams = Map(em.id -> paramNames)
    val parameterErrors =
      catalog.byName.toList.flatMap: (condName, cond) =>
        ParamNamespace.refs(cond).distinct.filter(r => ParamNamespace.resolve(r, emParams) == ParamName.OfPhase(r))
          .map(ValidationError.UnknownParameter(s"condition '$condName'", _))

    result(em, interlockErrors.toList ++ parameterErrors ++ conditionRefErrors(s"em '${em.id}'", catalog))

  /** Catalog-level check (M18 + M26 + M27): every [[EmSlot]] in every [[UnitClass]], every
    * [[EmClass.innerEmSlots]], and every [[UnitSlot]] in every [[CellClass]] must name a class
    * present in the same [[ClassCatalog]]. `cells`, when supplied, additionally checks that every
    * [[ProcessCell.classRef]] names a known [[CellClass]] — this is the only place a cell's
    * `classRef` is resolved, since [[Flatten]] has no cell-level step (see [[ProcessCell]]).
    * This is structural integrity of the catalog (and its cell-level references), independent of
    * any unit/EM instance data. */
  def classCatalog(
      catalog: ClassCatalog,
      cells: Vector[ProcessCell] = Vector.empty
  ): Either[List[ValidationError], ClassCatalog] =
    val unitClassErrors = catalog.unitClasses.toList.flatMap: (name, uc) =>
      uc.emSlots
        .filterNot(s => catalog.emClasses.contains(s.emClassName))
        .map(s => ValidationError.UnknownEmClass(s"class '$name'", s.emClassName))
    val emClassErrors = catalog.emClasses.toList.flatMap: (name, ec) =>
      ec.innerEmSlots
        .filterNot(s => catalog.emClasses.contains(s.emClassName))
        .map(s => ValidationError.UnknownEmClass(s"em class '$name'", s.emClassName))
    val cellClassErrors = catalog.cellClasses.toList.flatMap: (name, cc) =>
      cc.unitSlots
        .filterNot(s => catalog.unitClasses.contains(s.unitClassName))
        .map(s => ValidationError.UnknownUnitClass(s"cell class '$name'", s.unitClassName))
    val cellRefErrors = cells.flatMap: c =>
      c.classRef
        .filterNot(catalog.cellClasses.contains)
        .map(name => ValidationError.UnknownCellClass(s"cell '${c.name}'", name))
    // SIGMA F_0062 — the interfaces classes declare, and the instances' wiring of them.
    val interfaceErrors = Interfaces.classProblems(catalog) ++ Interfaces.bindingProblems(cells, catalog)
    // SIGMA F_0074 — a class's phase names its EM slots, never an inner one; an EM class's state
    // commands its own inner slots only, into a state the slot's class has.
    val classPhaseErrors = catalog.unitClasses.toList.flatMap: (name, uc) =>
      for
        ph <- uc.phases.phases.toList
        ds <- ph.allAssignments.toList if !ds.device.isTopLevel
      yield ValidationError.PhaseCommandsInnerEm(s"class '$name' / phase '${ph.name}'", ds.device.id,
        ds.device.segments.init.mkString("/"))
    val classChildErrors = catalog.emClasses.toList.flatMap: (name, ec) =>
      for
        st <- ec.states.toList
        ds <- st.children.toList
        e  <- {
          val where = s"em class '$name'/${st.name}"
          ec.innerEmSlots.find(_.slotName == ds.device.id) match
            case None       => List(ValidationError.NotAChildEm(where, name, ds.device.id))
            case Some(slot) => catalog.emClasses.get(slot.emClassName).toList.flatMap { iec =>
              Option.when(!iec.states.exists(_.name == ds.status.name))(
                ValidationError.UnknownState(where, slot.slotName, ds.status.name)).toList ++
                childWiringErrors(where, name, ec.parameters, slot.slotName, iec.parameters, ds.params)
            }
        }
      yield e
    result(catalog, unitClassErrors ++ emClassErrors ++ cellClassErrors ++ cellRefErrors ++ interfaceErrors ++
      classPhaseErrors ++ classChildErrors ++ FiniteNumbers.errors("class catalog", catalog))

  /** The PackML unit modes of a project, and their guards against every unit (M42.11).
    *
    * A mode is project-wide but a guard names a condition, and conditions live in
    * a *unit's* catalog — so "does this guard resolve?" is only answerable per
    * unit, and is asked of every one. A project with a mode nobody can satisfy is
    * a project whose machines cannot start in it.
    *
    * `Produce = 1`, `Maintenance = 2` and `Manual = 3` are fixed by the standard
    * (OPC 30050 §4.2.4); anything else must be ≥ 4. The check is on the *number*
    * rather than the name, because the number is what a controller reports and
    * what an MES reads.
    */
  def unitModes(
      modes: Vector[UnitMode],
      cells: Vector[ProcessCell]
  ): Either[List[ValidationError], Vector[UnitMode]] =
    val emptyError =
      if modes.isEmpty then List(ValidationError.InvalidUnitMode("", "a project must declare at least one mode"))
      else Nil

    val dupNumbers = modes.groupBy(_.number).collect { case (n, ms) if ms.size > 1 =>
      ValidationError.InvalidUnitMode(ms.map(_.name).sorted.mkString(", "), s"share mode number $n")
    }.toList

    val dupNames = modes.groupBy(_.name).collect { case (n, ms) if ms.size > 1 =>
      ValidationError.InvalidUnitMode(n, "is declared more than once")
    }.toList ++
      // SIGMA F_0137 — a mode's PLC constant is `MODE_` and its name folded, and IEC and Logix ignore
      // case: two names with one collision key would declare one constant twice.
      collisionErrors("unit modes", modes.map(_.name))

    val perMode = modes.toList.flatMap: m =>
      val numberError =
        if m.number < 1 then
          List(ValidationError.InvalidUnitMode(m.name, s"has number ${m.number}; mode numbers start at 1"))
        else if m.number >= UnitMode.FirstUserDefinedNumber || standardNumberOf(m.name).contains(m.number) then Nil
        else List(ValidationError.InvalidUnitMode(m.name,
          s"uses number ${m.number}, which the standard reserves; user-defined modes start at ${UnitMode.FirstUserDefinedNumber}"))

      val stateErrors = m.states.toList.sorted
        .filterNot(k => OuterStateRegistry.get(k).isDefined)
        .map(k => ValidationError.InvalidUnitMode(m.name, s"names unknown state '$k'"))

      val emptyStates =
        if m.states.isEmpty then List(ValidationError.InvalidUnitMode(m.name, "declares no states, so nothing can run in it"))
        else Nil

      // Closed under auto-advance: a mode that keeps a transitional state must
      // keep somewhere for it to advance to, or a machine reaching it would stall
      // there with no command that moves it. This is what lets the runtime simply
      // refuse a successor the mode lacks instead of inventing one.
      val danglingAdvance = m.states.toList.sorted.flatMap: key =>
        for
          state <- OuterStateRegistry.get(key).toList
          next  <- state.autoNext.toList
          if !m.states.contains(next)
        yield ValidationError.InvalidUnitMode(m.name,
          s"keeps '$key' but not '$next', which it advances to — a machine reaching '$key' would stall")

      val guardErrors = for
        (command, ref) <- m.commandGuards.toList.sortBy(_._1)
        if !ConditionRef.isSentinel(ref)
        cell <- cells
        unit <- cell.units
        if !unit.conditions.byName.contains(ref.name)
      yield ValidationError.UnknownModeGuard(m.name, command, unit.id, ref.name)

      // SIGMA F_0004 — a guard is evaluated in whichever phase receives the command, so a bare
      // parameter it reads, through references too, must be declared by every phase of the
      // unit (SIGMA DesignNotes §5.44). Class-bound units are resolved by Flatten first.
      val guardParamErrors = for
        (command, ref) <- m.commandGuards.toList.sortBy(_._1)
        if !ConditionRef.isSentinel(ref)
        cell <- cells
        unit <- cell.units
        if unit.classRef.isEmpty && unit.conditions.byName.contains(ref.name)
        emParams = ParamNamespace.emParams(unit.equipmentModules)
        condName <- ParamNamespace.reachable(Set(ref.name), unit.conditions).toList.sorted
        cond     <- unit.conditions.byName.get(condName).toList
        x <- ParamNamespace.refs(cond).distinct.map(ParamNamespace.resolve(_, emParams))
               .collect { case ParamName.OfPhase(n) => n }
        ph <- unit.phases.phases
        if !ph.parameters.exists(_.name == x)
      yield ValidationError.PhaseParameterNotDeclared(
        s"unit mode '${m.name}' / guard on '$command' / unit ${unit.id}", condName, ph.name, x)

      numberError ++ stateErrors ++ emptyStates ++ danglingAdvance ++ guardErrors ++ guardParamErrors

    result(modes, emptyError ++ dupNames ++ dupNumbers ++ perMode)

  /** The number the standard fixes for a mode of this name, if it fixes one. */
  private def standardNumberOf(name: String): Option[Int] =
    UnitMode.standard.find(_.name == name).map(_.number)

  /** Folds a model name to the identifier / file name every generator derives from it.
    *
    * All backends normalize identically (`-`, `.`, ` ` → `_`); the ST generator also
    * folds `/`, the [[EmRef]] path separator.  Taking the union here makes the
    * collision check conservative: it flags any pair that *any* backend would collapse.
    * Sibling ids never contain `/` anyway — [[ValidationError.InvalidEmId]] rejects that. */
  def normalizedName(s: String): String =
    s.replace('-', '_').replace('.', '_').replace(' ', '_').replace('/', '_')

  /** The key two names collide under: [[normalizedName]], then upper case, because IEC 61131-3
    * identifiers and Rockwell tag names ignore case (SIGMA F_0131). Every collision check groups by it;
    * a generated name keeps [[normalizedName]]'s spelling, case included. */
  def collisionKey(s: String): String = normalizedName(s).toUpperCase(java.util.Locale.ROOT)

  /** Names in one scope that collapse to the same generated identifier.
    * Exact duplicates are somebody else's error (e.g. [[ValidationError.DuplicateInnerEmId]]),
    * so only *distinct* names that collide are reported here. */
  private def collisionErrors(where: String, names: Seq[String]): List[ValidationError] =
    names.distinct
      .groupBy(collisionKey)
      .collect { case (_, group) if group.size > 1 =>
        val sorted = group.sorted.toList
        ValidationError.NameCollision(where, normalizedName(sorted.head), sorted)
      }
      .toList

  /** Full-tree check: resolves every typed reference in `cell`. Parameters,
    * control modules and equipment states are resolved against the whole unit,
    * mirroring the fact that a unit's conditions and phases span its modules.
    *
    * Also rejects sibling names that would generate colliding artifacts (1.10): unit ids
    * within the cell, phase names within a unit, EM ids among siblings at every nesting
    * level, and CM tags across the cell (they share one `globals` block); a `/` in the cell's name or
    * a unit's id (F_0030); and any number that is NaN or infinite (F_0014).
    */
  def processCell(cell: ProcessCell): Either[List[ValidationError], ProcessCell] =
    val errors = cell.units.flatMap(unitErrors)

    val scopeErrors  =
      (Vector("cell name" -> cell.name) ++ cell.units.map(u => s"cell '${cell.name}' / unit id" -> u.id))
        .collect { case (what, name) if name.contains('/') => ValidationError.InvalidScopeName(what, name) }
    val unitIdErrors = collisionErrors(s"cell '${cell.name}' / unit ids", cell.units.map(_.id))
    // One globals block per cell, so CM tags collide cell-wide rather than per unit.
    val cmTagErrors  =
      collisionErrors(s"cell '${cell.name}' / CM tags",
        cell.units.flatMap(u => flattenCmTags(u.equipmentModules).toVector))

    result(cell, errors.toList ++ scopeErrors ++ unitIdErrors ++ cmTagErrors ++ FiniteNumbers.errors(s"cell '${cell.name}'", cell))

  private def unitErrors(u: ProcessUnit): List[ValidationError] =
    val emPathMap  = buildEmPathMap(u.equipmentModules)
    val condNames  = u.conditions.byName.keySet
    val opaque     = boundEmPaths(u.equipmentModules)

    val emTreeErrors = validateEmTree(u.equipmentModules, "", 0) ++ boundEmErrors(u.equipmentModules, "") ++
      childErrors(u.equipmentModules, "") ++
      u.emBindings.flatMap(b => boundTagErrors(b.instanceId, b.tagBindings, b.innerBindings))

    // A class-bound EM's parameters live in its EmClass, so the unit's parameters are knowably
    // incomplete and a "no such parameter" finding would be an artifact of not having
    // resolved the class rather than a real defect. Skipped for the same reason a
    // class-bound *unit*'s references are never checked here: resolution is Flatten's.
    val catalogParamErrors =
      if opaque.nonEmpty then Nil
      else conditionParamNamespaceErrors(u)

    // M35.3 — named references resolve, and no chain loops back on itself.
    val condRefErrors = conditionRefErrors(s"unit ${u.id}", u.conditions)

    // Over the whole tree: an inner EM's modules were checked by nothing (found in SIGMA F_0010).
    val tree = EquipmentModule.tree(u.equipmentModules)

    val interlockErrors =
      tree.flatMap: (path, em) =>
        em.controlModules.flatMap:
          case cm: PrimitiveCM =>
            Option.when(!ConditionRef.isSentinel(cm.interlock) && !condNames(cm.interlock.name))(
              ValidationError.UnknownCondition(s"$path/${cm.tag.value}", cm.interlock.name)
            )
          case _ => None

    val configParamErrors =
      tree.flatMap: (path, em) =>
        em.controlModules.collect { case cm: PrimitiveCM => cm }.flatMap: cm =>
          val loc   = s"$path/${cm.tag.value}"
          val types = CmFieldRegistry.fields.getOrElse(cm.cmType, Vector.empty).map(f => f.name -> f.plcType).toMap
          cm.configParams.toVector.sortBy(_._1).flatMap: (field, value) =>
            types.get(field) match
              case None    => Some(ValidationError.UnknownCmConfigField(loc, field))
              case Some(t) => t.refusal(value).map(ValidationError.InvalidCmConfigValue(loc, field, value, _))

    // SIGMA F_0010 — a text field is known, set when required, and names what it says it names.
    val moduleTypes = tree.flatMap((_, em) => em.controlModules.collect { case cm: PrimitiveCM => cm.tag.value -> cm.cmType }).toMap
    val configTextErrors =
      tree.flatMap: (path, em) =>
        em.controlModules.collect { case cm: PrimitiveCM => cm }.flatMap: cm =>
          configTextErrorsOf(s"$path/${cm.tag.value}", cm, CmFieldRegistry.textFieldsOf(cm.cmType),
            em.states.map(_.name).toSet, moduleTypes)

    // SIGMA F_0139 — an EM commands its own modules (SIGMA F_0074), at every depth: a target is one of this
    // EM's primitives or a composite's command channel, and a value's parameter one of its own,
    // as the backends look them up. Checked against the unit's whole set, and the top level only,
    // a command to another EM's module validated and generated nothing.
    val commandErrors =
      tree.filterNot((path, _) => isOpaque(path, opaque)).flatMap: (path, em) =>
        val targets = em.controlModules.collect { case p: PrimitiveCM => p.tag }.toSet ++
                      CompositeCm.commandChannels(em.controlModules).keySet
        val params  = em.parameters.map(_.name).toSet
        em.states.flatMap: st =>
          st.commands.flatMap: cmd =>
            val where = s"$path/${st.name}"
            val tagError =
              if targets(cmd.target.tag) then Nil
              else List(ValidationError.UnknownControlModule(where, cmd.target.tag.value))
            val valueError = cmd.value.flatMap(_.param).filterNot(p => params(p.name)).toList
              .map(p => ValidationError.UnknownParameter(where, p.name))
            val guardErrors =
              cmd.guards.filter(g => !ConditionRef.isSentinel(g) && !condNames(g.name)).toList
                .map(g => ValidationError.UnknownCondition(where, g.name))
            tagError ++ valueError ++ guardErrors

    val allTimerNames = u.phases.phases.flatMap(_.timers.map(_.name)).toSet

    val allPhaseNames = u.phases.phases.map(_.name).toSet

    val emParamMap = buildEmParamMap(u.equipmentModules)

    val phaseErrors =
      u.phases.phases.flatMap: ph =>
        val where       = s"phase '${ph.name}'"
        val phaseParams = ph.parameters.map(p => p.name -> p).toMap
        // Both checks, because they catch different mistakes: exact duplicates
        // here, and distinct names that generate one PLC identifier (SIGMA §1.10) via
        // `collisionErrors`, which deliberately ignores duplicates.
        val duplicateParamErrors =
          ph.parameters.map(_.name).groupBy(identity).collect {
            case (n, group) if group.size > 1 => ValidationError.DuplicateParameter(where, n)
          }.toList
        val paramNameErrors =
          collisionErrors(s"$where / parameter names", ph.parameters.map(_.name)) ++ duplicateParamErrors
        // Every outer state, from the registry: a hand-written list of the seven slots that
        // predate M42 left the ten it added unvalidated (SIGMA D_0040).
        OuterStateRegistry.all.toList.map(s => ph.slot(s.key))
          .flatMap(slot =>
            slotErrors(slot, where, emPathMap, condNames, allPhaseNames, emParamMap, phaseParams, opaque))
          ++ paramNameErrors

    // Distinct phase names that still generate the same `phase_*` file / FB name (1.10).
    val phaseNameCollisions =
      collisionErrors(s"unit ${u.id} / phase names", u.phases.phases.map(_.name))

    val timerRefErrors =
      u.conditions.byName.toList.flatMap: (condName, cond) =>
        collectTimerRefs(cond).filter(ref => !allTimerNames(ref))
          .map(ref => ValidationError.UnknownTimer(s"unit ${u.id} / condition '$condName'", ref))

    val periodErrors =
      u.conditions.byName.toList.flatMap: (condName, cond) =>
        conditionParamErrors(s"unit ${u.id} / condition '$condName'", condName, cond)

    // Dot-notation condition tags reference inner EM parameters: "innerEmId.paramName".
    // Collect all depth-1 inner EMs (direct children of top-level EMs) by id.
    val depth1ByEmId: Map[String, Vector[EquipmentModule]] =
      u.equipmentModules.flatMap(_.equipmentModules).groupBy(_.id)
    val innerEmParamErrors =
      if opaque.nonEmpty then Nil    // same reason as `catalogParamErrors` above
      else u.conditions.byName.toList.flatMap: (condName, cond) =>
        collectDotTags(cond).flatMap: tag =>
          val parts = tag.split('.').toVector
          if parts.length != 2 then Nil
          else
            val loc = s"unit ${u.id} / condition '$condName'"
            depth1ByEmId.get(parts(0)) match
              case None =>
                List(ValidationError.UnknownInnerEmParam(loc, parts(0), parts(1)))
              case Some(innerEms) if innerEms.length > 1 =>
                List(ValidationError.UnknownInnerEmParam(
                  s"$loc — ambiguous: inner EM id '${parts(0)}' exists under multiple outer EMs", parts(0), parts(1)))
              case Some(Vector(innerEm)) =>
                innerEm.parameters.find(_.name == parts(1)) match
                  case None => List(ValidationError.UnknownInnerEmParam(loc, parts(0), parts(1)))
                  // SIGMA F_0014 — a condition reads a number or a flag, never a text.
                  case Some(p) if p.kind == ParameterKind.Str =>
                    List(ValidationError.ParameterKindError(loc, parts(1), "a condition cannot read text"))
                  case _ => Nil
              case _ => Nil

    // M42.16b — the condition names that drive the PackTags interlock members.
    val reservedErrors = reservedConditionErrors(s"unit ${u.id}", u.conditions)

    // SIGMA F_0004 — an authored starting value lies inside its parameter's range.
    val initialErrors =
      u.phases.phases.flatMap(ph => ph.parameters.flatMap(initialError(s"unit ${u.id} / phase '${ph.name}'", _))) ++
        emParamMap.toVector.sortBy(_._1).flatMap((path, ps) =>
          ps.values.toVector.sortBy(_.name).flatMap(initialError(s"unit ${u.id} / EM '$path'", _)))

    (emTreeErrors ++ catalogParamErrors ++ periodErrors ++ interlockErrors ++ configParamErrors
      ++ configTextErrors ++ commandErrors ++ phaseErrors ++ timerRefErrors ++ innerEmParamErrors ++ initialErrors).toList
      ++ phaseNameCollisions ++ condRefErrors ++ reservedErrors ++ commandValueErrors(u.equipmentModules, "")

  /** Every command's value against its target, at any depth (SIGMA F_0014): an analog output takes a
    * literal or a `Real` parameter of its EM; a digital output a `Bool` parameter, or none — its
    * action sets it then; an input none. A target the EM does not hold, or a parameter it does
    * not declare, is reported elsewhere — this checks only what resolves. */
  private def commandValueErrors(ems: Vector[EquipmentModule], prefix: String): List[ValidationError] =
    EquipmentModule.tree(ems, prefix).toList.flatMap { (path, em) =>
      val targets = em.controlModules.collect { case p: PrimitiveCM => p.tag -> p.cmType }.toMap ++
                    CompositeCm.commandChannels(em.controlModules)
      val params  = em.parameters.map(p => p.name -> p.kind).toMap
      val acs     = em.controlModules.collect { case p: PrimitiveCM if p.cmType == CmType.AC => p.tag -> p.ac }.toMap
      val here = for
        st     <- em.states.toList
        cmd    <- st.commands
        t      <- targets.get(cmd.target.tag).toList
        reason <- (if t == CmType.AC then acs.get(cmd.target.tag).flatten.flatMap(acCommandProblem(cmd, _, params))
                   else if t.isInternal then internalCommandProblem(cmd)
                   else cmd.value.flatMap(commandValueProblem(t, _, params, acs, cmd.target.tag))).toList
      yield ValidationError.InvalidCommandValue(s"$path/${st.name}", cmd.target.tag.value, reason)
      here
    }

  /** An internal module is commanded `reset` and nothing else (SIGMA F_0010): no backend writes any
    * other action, so one would be dropped without a word — refused here instead. */
  private def internalCommandProblem(cmd: Command): Option[String] =
    if cmd.value.nonEmpty then Some("an internal module takes no value: it is only reset")
    else Option.when(!cmd.action.trim.equalsIgnoreCase(InternalReset))(
      s"an internal module is commanded '$InternalReset' only, not '${cmd.action}'")

  /** A command to a `CM_AC` (SIGMA F_0096 step 5, DECISION B): its action a member path of the contract,
    * resolved against `a` ([[AcCommand.resolve]]), and its value what that member takes — a code of
    * the contract, 0 or 1, a version, a CV's value — a literal or a parameter of the right kind. A
    * controller with no configuration is reported by `AcValidation`. */
  private def acCommandProblem(cmd: Command, a: AcConfig, kinds: Map[String, ParameterKind]): Option[String] =
    def kindOf(p: ParamRef) = kinds.get(p.name)
    def real(what: String)(p: ParamRef) =
      kindOf(p).filter(_ != ParameterKind.Real).map(k => s"$what takes a Real parameter; '${p.name}' is $k")
    AcCommand.resolve(cmd.action, a) match
      case Left(why) => Some(why)
      case Right(c) => (c, cmd.value) match
        case (_, Some(CommandValue.Ac(_, _, _))) => Some("a controller is commanded a value, not handed to another")
        case (c, None) if c.takesValue          => Some(s"'${c.path}' needs a value")
        case (c, Some(_)) if !c.takesValue      => Some(s"'${c.path}' takes no value: entering the state is the request")
        case (_, None)                          => None
        // SIGMA F_0160 step 5a — with no contract, any whole number is a code.
        case (AcCommand.Code(p, _, Vector()), Some(CommandValue.Literal(v))) =>
          Option.when(v != math.rint(v))(s"$p takes a code, a whole number, not ${AcKinds.render(v)}")
        case (AcCommand.Code(p, _, codes), Some(CommandValue.Literal(v))) =>
          Option.when(!codes.exists(_._1.toDouble == v))(
            s"$p ${AcKinds.render(v)} is none of the contract's codes: ${codes.map((n, s) => s"$n $s").mkString(", ")}")
        case (AcCommand.Flag(p, _), Some(CommandValue.Literal(v))) =>
          Option.when(v != 0 && v != 1)(s"$p takes 0 or 1, not ${AcKinds.render(v)}")
        case (AcCommand.Flag(p, _), Some(CommandValue.Param(r))) =>
          kindOf(r).filter(_ != ParameterKind.Bool).map(k => s"$p follows a Bool parameter; '${r.name}' is $k")
        case (AcCommand.Request(p, _, _), Some(CommandValue.Literal(v))) =>
          Option.when(v < 0 || v != math.rint(v))(s"$p takes a version, a whole number from 0 (the best), not ${AcKinds.render(v)}")
        case (c, Some(CommandValue.Param(r))) => real(c.path)(r)
        case (_, Some(CommandValue.Literal(_))) => None

  /** The one action an internal module takes (SIGMA F_0010): its EM's state holds it reset. */
  val InternalReset: String = "reset"

  /** `acs`: the EM's `CM_AC`s by tag, each with its configuration if it has one. */
  private def commandValueProblem(
      t: CmType, v: CommandValue, kinds: Map[String, ParameterKind], acs: Map[Tag, Option[AcConfig]], target: Tag
  ): Option[String] =
    def kindOf(p: ParamRef) = kinds.get(p.name)
    (t, v) match
      case (CmType.AO, CommandValue.Literal(_)) => None
      case (CmType.AO, CommandValue.Param(p))   =>
        kindOf(p).filter(_ != ParameterKind.Real).map(k => s"an analog output takes a Real parameter; '${p.name}' is $k")
      // SIGMA F_0096 (DECISION A) — handed to an output of a controller beside it, which drives this module.
      case (CmType.AO, CommandValue.Ac(cm, out, otherwise)) =>
        acs.get(cm) match
          case None          => Some(s"'${cm.value}' is no CM_AC of this EM: an analog output is handed to a controller beside it")
          case Some(None)    => None // its missing configuration is reported by AcValidation
          case Some(Some(a)) => a.outputs.find(_.alias == out) match
            case None => Some(s"'${cm.value}' has no output '$out': its outputs are ${a.outputs.map(_.alias).mkString(", ")}")
            case Some(o) if o.target.tag != target =>
              Some(s"output '$out' of '${cm.value}' drives '${o.target.tag.value}', not this module")
            case Some(_) => commandValueProblem(t, otherwise, kinds, acs, target)
      case (_, CommandValue.Ac(_, _, _)) => Some("only an analog output is handed to an advanced controller")
      case (CmType.DO, CommandValue.Literal(_)) =>
        Some("a digital output takes no literal: its action sets it, or it follows a Bool parameter")
      case (CmType.DO, CommandValue.Param(p))   =>
        kindOf(p).filter(_ != ParameterKind.Bool).map(k => s"a digital output follows a Bool parameter; '${p.name}' is $k")
      case _                                    => Some("an input takes no value")

  /** The reserved-condition convention (M42.16b, decided 2026-09-24).
    *
    * A condition named exactly `equipmentBlocked`, `equipmentStarved` or
    * `materialInterlocked` drives the matching PackTags `Status` member. Two
    * findings:
    *
    *  - a **near-miss** — the same letters in another case or with separators
    *    (`EquipmentBlocked`, `equipment_blocked`), or one character off
    *    (`equipmentBlockd`). Kept that narrow on purpose: wider and an unrelated
    *    name like `equipmentBlock` would be flagged;
    *  - a reserved condition that reads a **phase timer**, directly or through a
    *    reference, since it is evaluated at unit level where none exists.
    */
  private def reservedConditionErrors(where: String, catalog: ConditionCatalog): List[ValidationError] =
    val reserved = PackTagRegistry.reservedConditions.map(_._1)
    val nearMisses = catalog.orderedEntries.toList.flatMap: (name, _) =>
      if reserved.contains(name) then Nil
      else reserved.find(r => isReservedNearMiss(name, r)).toList
        .map(r => ValidationError.ReservedConditionNearMiss(s"$where / condition '$name'", name, r))
    // F_0013 — each entry reached is read once, however many ways lead to it.
    val timerReads = reserved.toList.flatMap: r =>
      val reached = ParamNamespace.reachable(Set(r), catalog)
      catalog.byName.toList.collect { case (name, cond) if reached(name) => collectTimerRefs(cond) }
        .flatten.distinct.sorted
        .map(t => ValidationError.ReservedConditionReadsTimer(s"$where / condition '$r'", r, t))
    nearMisses ++ timerReads

  /** Whether `name` looks like `reserved` without being it: equal once case and
    * separators are ignored, or one edit away. */
  private[behavior] def isReservedNearMiss(name: String, reserved: String): Boolean =
    def fold(s: String) = s.toLowerCase.filter(_.isLetterOrDigit)
    name != reserved && (fold(name) == fold(reserved) || editDistance(name.toLowerCase, reserved.toLowerCase) <= 1)

  private def editDistance(a: String, b: String): Int =
    val row = Array.tabulate(b.length + 1)(identity)
    for i <- 1 to a.length do
      var diag = row(0)
      row(0) = i
      for j <- 1 to b.length do
        val above = row(j)
        row(j) = math.min(math.min(row(j) + 1, row(j - 1) + 1), diag + (if a(i - 1) == b(j - 1) then 0 else 1))
        diag = above
    row(b.length)

  /** The outer states a [[TransitionTarget.ToOuterState]] may name — those a
    * [[Phase]] can carry logic for (M42.1). Derived, so adding a state is an edit
    * to [[OuterStateRegistry]] rather than to this set and eighteen others. */
  private val validOuterStateKeys = OuterStateRegistry.slotKeySet

  /** Builds a map from every reachable EmRef path to the set of state names for that EM.
    * Top-level EM "arbiter" → `"arbiter"` → states.
    * Inner EM "pump01" of "arbiter" → `"arbiter/pump01"` → states. */
  private def buildEmPathMap(
      ems: Vector[EquipmentModule],
      prefix: String = ""
  ): Map[String, Set[String]] =
    EquipmentModule.tree(ems, prefix).map((path, em) => path -> em.states.map(_.name).toSet).toMap

  /** The same walk as [[buildEmPathMap]], carrying each EM's parameters instead
    * of its state names — what [[DeviceStatus.params]] wiring is checked against
    * (M37.3). Kept beside it so the two paths cannot drift; [[ParamNamespace.emParams]]
    * derives from it. */
  private[behavior] def buildEmParamMap(
      ems: Vector[EquipmentModule],
      prefix: String = ""
  ): Map[String, Map[String, Parameter]] =
    EquipmentModule.tree(ems, prefix).map((path, em) => path -> em.parameters.map(p => p.name -> p).toMap).toMap

  /** Validates the EM tree structure: no `/` in ids or control-module tags, no duplicate sibling
    * ids, depth ≤ 2. */
  private def validateEmTree(
      ems: Vector[EquipmentModule],
      parentPath: String,
      depth: Int
  ): List[ValidationError] =
    if depth > MaxEmDepth then
      // Stop recursing; emit one error per EM at this illegal depth.
      return ems.map(em =>
        ValidationError.EmNestingTooDeep(
          if parentPath.isEmpty then em.id else s"$parentPath/${em.id}", depth)
      ).toList

    val idErrors = ems.flatMap: em =>
      if em.id.contains('/') then
        List(ValidationError.InvalidEmId(if parentPath.isEmpty then "<root>" else parentPath, em.id))
      else Nil

    // SIGMA F_0142 — a tag is a node name under its EM's path and a runtime name segment.
    val tagErrors = ems.flatMap: em =>
      val path = if parentPath.isEmpty then em.id else s"$parentPath/${em.id}"
      em.controlModules.flatMap {
        case p: PrimitiveCM => Vector(p.tag)
        case composite      => CompositeCm.channels(composite).map(_.tag)
      }.filter(_.value.contains('/')).map(t => ValidationError.InvalidCmTag(path, t.value)) ++
        boundTagErrors(path, em.tagBindings, em.innerBindings)

    val seen = scala.collection.mutable.Set.empty[String]
    val dupErrors = ems.flatMap: em =>
      if seen(em.id) then List(ValidationError.DuplicateInnerEmId(parentPath, em.id))
      else { seen += em.id; Nil }

    // Distinct sibling ids that still generate the same `em_*` file / `FB_*` name (1.10).
    val collisions = collisionErrors(
      s"${if parentPath.isEmpty then "<root>" else parentPath} / EM ids", ems.map(_.id))

    val childErrors = ems.flatMap: em =>
      val path = if parentPath.isEmpty then em.id else s"$parentPath/${em.id}"
      validateEmTree(em.equipmentModules, path, depth + 1)

    (idErrors ++ tagErrors ++ dupErrors ++ childErrors).toList ++ collisions

  /** SIGMA F_0185 — a class-bound EM's (or unit's) control modules take their tags from its
    * bindings when [[Flatten]] resolves it, so each bound tag is held to [[ValidationError.InvalidCmTag]]'s rule
    * here, on the unflattened cells both gates read; inner bindings under `path/<instance id>`. */
  private def boundTagErrors(path: String, tags: Map[String, String], inner: Vector[EmBinding]): Vector[ValidationError] =
    tags.values.toVector.sorted.filter(_.contains('/')).map(ValidationError.InvalidCmTag(path, _)) ++
      inner.flatMap(ib => boundTagErrors(s"$path/${ib.instanceId}", ib.tagBindings, ib.innerBindings))

  /** What is wrong with `cm`'s text configuration against its type's `fields` (SIGMA F_0010): a field
    * not among them, a required one unset, a state `states` lacks, or a module of the unit
    * (`modules`, tag to type) that is absent or of a type the field does not take. `fields` is a
    * parameter so the rule is testable before a type declares any. */
  private[behavior] def configTextErrorsOf(
      loc: String, cm: PrimitiveCM, fields: Vector[CmTextField], states: Set[String], modules: Map[String, CmType]
  ): Vector[ValidationError] =
    val unknown = cm.configText.keys.toVector.sorted.filterNot(fields.map(_.name).contains)
      .map(ValidationError.UnknownCmConfigField(loc, _))
    val checked = fields.flatMap { f =>
      cm.configText.get(f.name).filter(_.trim.nonEmpty) match
        case None => Option.when(f.required)(ValidationError.MissingCmConfigText(loc, f.name))
        case Some(v) => f.refers match
          case CmTextRef.EmState =>
            Option.when(!states(v))(ValidationError.InvalidCmConfigRef(loc, f.name, v, "no state of its equipment module"))
          case CmTextRef.Module(types) => modules.get(v) match
            case None => Some(ValidationError.InvalidCmConfigRef(loc, f.name, v, "no control module of its unit"))
            case Some(t) if !types(t) =>
              val article = if "AEIOU".contains(t.toString.head) then "an" else "a"
              Some(ValidationError.InvalidCmConfigRef(loc, f.name, v,
                s"$article $t module, where ${types.map(_.toString).toVector.sorted.mkString(" or ")} is expected"))
            case Some(_) => None
    }
    unknown ++ checked


  /** Flattens CM tags from the full EM tree (top-level and inner EMs at all depths). */
  private def flattenCmTags(ems: Vector[EquipmentModule]): Set[String] =
    ems.flatMap: em =>
      // Composites expand through `CompositeCm.channels`, the single definition
      // of what a composite is made of — this used to repeat its four arms, and
      // a fifth composite type would have had to be remembered in both places.
      val direct = em.controlModules.flatMap {
        case cm: PrimitiveCM => Vector(cm.tag.value)
        case composite       => CompositeCm.channels(composite).map(_.tag.value)
      }
      direct ++ flattenCmTags(em.equipmentModules)
    .toSet

  /** Collects condition tags that use dot-notation (`"<innerEmId>.<paramName>"`). */
  private def collectDotTags(cond: Condition): List[String] = cond match
    case Condition.Status(t)            if t.value.contains('.') => List(t.value)
    case Condition.OverThreshold(t, _)  if t.value.contains('.') => List(t.value)
    case Condition.BelowThreshold(t, _) if t.value.contains('.') => List(t.value)
    case Condition.Negate(inner)   => collectDotTags(inner)
    case Condition.And(l, r)       => collectDotTags(l) ++ collectDotTags(r)
    case Condition.Or(l, r)        => collectDotTags(l) ++ collectDotTags(r)
    case Condition.Xor(l, r)       => collectDotTags(l) ++ collectDotTags(r)
    case _                         => Nil

  /** Resolves a [[DeviceStatus]] EmRef path against `emPathMap` and returns any errors. */
  private def deviceStatusErrors(
      assignments: Vector[DeviceStatus],
      where: String,
      emPathMap: Map[String, Set[String]],
      emParamMap: Map[String, Map[String, Parameter]] = Map.empty,
      phaseParams: Map[String, Parameter] = Map.empty,
      opaque: Set[String] = Set.empty
  ): List[ValidationError] =
    assignments.flatMap: ds =>
      val path = ds.device.id
      // A class-bound EM's states and parameters live in its EmClass, and resolving a
      // class is [[Flatten]]'s job, not this one — exactly as for a class-bound unit,
      // whose structure this function never sees either. So the EM itself and anything
      // beneath it are accepted here rather than reported as unknown; Flatten is what
      // catches a genuinely bad reference in that subtree.
      // SIGMA F_0074 — a phase commands top-level EMs only; an inner one is its parent's to command.
      if !ds.device.isTopLevel then
        List(ValidationError.PhaseCommandsInnerEm(where, path, ds.device.segments.init.mkString("/")))
      else if isOpaque(path, opaque) then Nil
      else
        emPathMap.get(path) match
          case None         => List(ValidationError.UnknownEmRef(where, path))
          case Some(states) =>
            val stateError =
              if !states(ds.status.name) then List(ValidationError.UnknownState(where, path, ds.status.name))
              else Nil
            stateError ++ paramWiringErrors(ds, where, path, emParamMap, phaseParams)
    .toList

  /** SIGMA F_0074 — every EM state's child assignments, the whole tree: a direct child, a state it
    * has, a wiring whose ends exist and fit. A class-bound child is [[Flatten]]'s to resolve. */
  private def childErrors(ems: Vector[EquipmentModule], prefix: String): List[ValidationError] =
    EquipmentModule.tree(ems, prefix).toList.flatMap { (path, em) =>
      val here = for
        st <- em.states.toList
        ds <- st.children.toList
        e  <- {
          val where = s"$path/${st.name}"
          em.equipmentModules.find(_.id == ds.device.id) match
            case None                              => List(ValidationError.NotAChildEm(where, path, ds.device.id))
            case Some(child) if child.isClassBound => Nil
            case Some(child) =>
              val childPath = s"$path/${child.id}"
              Option.when(!child.states.exists(_.name == ds.status.name))(
                ValidationError.UnknownState(where, childPath, ds.status.name)).toList ++
                childWiringErrors(where, path, em.parameters, childPath, child.parameters, ds.params)
        }
      yield e
      here
    }

  /** A child assignment's wiring, parent parameter → child parameter: both exist, and the
    * child's range holds every value the parent's admits (SIGMA F_0074), as for a phase's (M37.3). */
  private def childWiringErrors(
      where: String, parent: String, parentParams: Vector[Parameter],
      child: String, childParams: Vector[Parameter], wiring: Map[String, String]
  ): List[ValidationError] =
    wiring.toList.sortBy(_._1).flatMap: (from, to) =>
      (parentParams.find(_.name == from), childParams.find(_.name == to)) match
        case (None, _) => List(ValidationError.UnknownEmParameter(where, parent, from))
        case (_, None) => List(ValidationError.UnknownEmParameter(where, child, to))
        case (Some(f), Some(t)) => wiringProblem(f, t).toList.map {
          case Left(kinds)  => ValidationError.ParameterKindError(where, from, kinds)
          case Right(range) => ValidationError.IncompatibleChildParameterRange(where, from, to, range)
        }

  /** Whether an [[EmRef]] path names a class-bound EM or something inside one. */
  private def isOpaque(path: String, opaque: Set[String]): Boolean =
    opaque.exists(p => path == p || path.startsWith(s"$p/"))

  /** Slash-paths of every class-bound EM in the tree — the roots of the subtrees
    * [[Validate]] deliberately does not resolve. */
  private def boundEmPaths(ems: Vector[EquipmentModule], prefix: String = ""): Set[String] =
    EquipmentModule.tree(ems, prefix).collect { case (path, em) if em.isClassBound => path }.toSet

  /** A class-bound EM must hold no inline structure: [[Flatten.em]] rebuilds it from
    * its class, so anything held here would be silently discarded (M40.3). */
  private def boundEmErrors(ems: Vector[EquipmentModule], prefix: String): List[ValidationError] =
    EquipmentModule.tree(ems, prefix).flatMap: (path, em) =>
      if em.isClassBound then em.inlineData.map(ValidationError.BoundEmHasInlineData(path, _))
      else Vector.empty
    .toList

  /** Checks one assignment's parameter wiring: both ends exist, and the ranges fit
    * (M37.3).
    *
    * The range check is the one that earns its keep. A wiring whose ends both
    * exist can still admit an operator entry the EM parameter cannot represent,
    * and that failure would appear on the PLC as an out-of-range value rather
    * than here as a message.
    */
  private def paramWiringErrors(
      ds: DeviceStatus,
      where: String,
      emPath: String,
      emParamMap: Map[String, Map[String, Parameter]],
      phaseParams: Map[String, Parameter]
  ): List[ValidationError] =
    val emParams = emParamMap.getOrElse(emPath, Map.empty)
    ds.params.toList.sortBy(_._1).flatMap: (fromName, toName) =>
      (phaseParams.get(fromName), emParams.get(toName)) match
        case (None, _) => List(ValidationError.UnknownPhaseParameter(where, fromName))
        case (_, None) => List(ValidationError.UnknownEmParameter(where, emPath, toName))
        case (Some(from), Some(to)) => wiringProblem(from, to).toList.map {
          case Left(kinds)  => ValidationError.ParameterKindError(where, fromName, kinds)
          case Right(range) => ValidationError.IncompatibleParameterRange(where, fromName, toName, range)
        }

  private def slotErrors(
      slot: PhaseSlot,
      where: String,
      emPathMap: Map[String, Set[String]],
      condNames: Set[String],
      phaseNames: Set[String] = Set.empty,
      emParamMap: Map[String, Map[String, Parameter]] = Map.empty,
      phaseParams: Map[String, Parameter] = Map.empty,
      opaque: Set[String] = Set.empty
  ): List[ValidationError] =
    slot match
      case PhaseSlot.Flat(assignments) =>
        deviceStatusErrors(assignments, where, emPathMap, emParamMap, phaseParams, opaque)
      case PhaseSlot.Machine(subStatuses, transitions) =>
        val ssNames   = subStatuses.map(_.name).toSet
        val ssErrors  = subStatuses.flatMap(ss =>
          deviceStatusErrors(ss.assignments, s"$where/sub '${ss.name}'", emPathMap, emParamMap, phaseParams, opaque)
        )
        val transErrors = transitions.flatMap: t =>
          val condErr = Option.when(
            !ConditionRef.isSentinel(t.condition) && !condNames(t.condition.name)
          )(ValidationError.UnknownCondition(where, t.condition.name))
          val targetErr = t.target match
            case TransitionTarget.ToSubStatus(name) =>
              Option.when(!ssNames(name))(ValidationError.UnknownSubStatus(where, name))
            case TransitionTarget.ToOuterState(key) =>
              Option.when(!validOuterStateKeys(key))(
                ValidationError.UnknownOuterStateKey(where, key)
              )
            case TransitionTarget.ToPhase(name) =>
              Option.when(!phaseNames(name))(ValidationError.UnknownPhaseTarget(where, name))
          condErr.toList ++ targetErr.toList
        (ssErrors ++ transErrors).toList

  /** What is wrong with `p`'s declaration and start, for its kind (SIGMA F_0004, SIGMA F_0014). Also how
    * an override is checked: [[Flatten]] and [[paramOverrides]] apply it as the start. */
  private[behavior] def initialError(loc: String, p: Parameter): List[ValidationError] =
    def kind(reason: String) = List(ValidationError.ParameterKindError(loc, p.name, reason))
    p.kind match
      case ParameterKind.Real =>
        if p.initialText.nonEmpty then kind("a Real parameter holds no text")
        else p.initial.filter(v => v < p.min || v > p.max)
          .map(v => ValidationError.ParameterInitialOutOfRange(loc, p.name, v, p.min, p.max)).toList
      case ParameterKind.Bool =>
        if p.min != 0.0 || p.max != 1.0 then kind(s"a Bool parameter's range is 0..1, not ${p.min}..${p.max}")
        else if p.initial.exists(v => v != 0.0 && v != 1.0) then kind("a Bool parameter starts at 0 or 1")
        else if p.initialText.nonEmpty then kind("a Bool parameter holds no text")
        else Nil
      case ParameterKind.Str =>
        if p.initial.nonEmpty then kind("a Str parameter starts from a text, not a number")
        else p.initialText.filter(_.length > ParameterKind.MaxTextLength).toList.flatMap(t =>
          kind(s"its start is ${t.length} characters, more than ${ParameterKind.MaxTextLength}"))

  /** Whether a value of parameter `from` may be wired into `to` (SIGMA F_0014): the same kind, and
    * for a `Real` a range that holds every value `from` admits. `None` when it may. */
  private def wiringProblem(from: Parameter, to: Parameter): Option[Either[String, String]] =
    if from.kind != to.kind then Some(Left(s"is ${from.kind}, but '${to.name}' is ${to.kind}"))
    else Option.when(from.kind == ParameterKind.Real && (from.min < to.min || from.max > to.max))(
      Right(s"[${from.min}, ${from.max}] is not within [${to.min}, ${to.max}]"))

  /** The controller layout (SIGMA F_0048; SIGMA DesignNotes §5.51): every controller a cell or unit names
    * is declared, and once; no two cells, and no two controllers, declared or standing for a
    * cell, share a name under [[collisionKey]] (SIGMA F_0140); a controller hosting units of several cells holds no two units of
    * one id and no two declarations of one tag; and no logic reads a signal another controller
    * owns — a signal belongs to the controller of the unit whose control module declares it,
    * and one no module declares may be read on one controller only. A read of another
    * controller's signal is accepted when an interface brings it to the reader (SIGMA F_0056), and
    * refused otherwise rather than compiled into a name the other PLC never declares; the
    * interfaces themselves are checked by [[Interfaces.validate]].
    *
    * `cells` should be flattened, so a class-bound unit's conditions name physical tags. */
  def controllers(cells: Vector[ProcessCell], declared: Vector[String]): List[ValidationError] =
    controllers(cells, declared.map(ControllerDecl(_)), Vector.empty)

  def controllers(
      cells: Vector[ProcessCell], decls: Vector[ControllerDecl], interfaces: Vector[Interface],
      devices: Vector[DeviceInterface] = Vector.empty
  ): List[ValidationError] =
    import ValidationError.*
    val declared = decls.map(_.name)
    val known = declared.toSet
    val twice = declared.groupBy(identity).toList.sortBy(_._1).collect {
      case (n, g) if g.size > 1 => ControllerCollision(n, "declared twice")
    }
    // SIGMA F_0140 — a cell's name scopes its units' runtime names (`RuntimeTags.unitScope`) and, with
    // no controller, names its controller: two cells of one name, in any spelling, are one cell.
    val cellNames = cells.map(_.name).groupBy(collisionKey).toList.sortBy(_._1).collect {
      case (_, g) if g.size > 1 =>
        val sorted = g.sorted.toList
        NameCollision("cell names", normalizedName(sorted.head), sorted)
    }
    // SIGMA F_0140 — a controller's name is one identifier and one export folder (SIGMA F_0119), so two
    // spellings of it are one controller. A group of cells standing for controllers is the
    // cell-name check's to report.
    val controllerNames =
      (declared ++ ControllerLayout.controllerCells(cells).map(_.name)).distinct
        .groupBy(collisionKey).toList.sortBy(_._1).collect {
          case (_, g) if g.size > 1 && g.exists(known) =>
            val sorted = g.sorted
            ControllerCollision(sorted.head,
              s"${sorted.mkString("'", "', '", "'")} are one name in the generated code and one export folder")
        }
    // SIGMA F_0119 — a controller's SCADA files go in a folder of its name, beside the alarm folders.
    val reservedNames = ControllerLayout.controllerCells(cells).map(_.name).distinct.filter(ControllerLayout.reserved)
      .toList.map(ControllerCollision(_, "the name is reserved for the SCADA exports' alarm folders; rename it"))
    val unknown = cells.toList.flatMap { c =>
      c.controller.filterNot(known).map(UnknownController(c.name, _)).toList ++
        c.units.toList.flatMap(u => u.controller.filterNot(known).map(UnknownController(s"${c.name}/${u.id}", _)))
    }
    val layout = ControllerLayout.assignment(cells)
    def cellsOf(g: Vector[String]) = g.distinct.sorted.mkString("'", "', '", "'")
    // SIGMA F_0118, SIGMA F_0131 — grouped by the collision key, so two spellings of one identifier
    // collide, case included; the spellings are named when they differ.
    def spelled(raw: Vector[String]) =
      raw.distinct.sorted match
        case Vector(one) => s"'$one'"
        case many        => s"'${normalizedName(many.head)}' in the generated code ${cellsOf(many).mkString("(", "", ")")}"
    val collisions = layout.toList.flatMap { (ctrl, cus) =>
      val ids = cus.groupBy(cu => collisionKey(cu._2.id)).toList.sortBy(_._1).collect {
        case (_, g) if g.map(_._1.name).distinct.size > 1 =>
          ControllerCollision(ctrl, s"cells ${cellsOf(g.map(_._1.name))} each have a unit ${spelled(g.map(_._2.id))}")
      }
      val tags = cus.flatMap((c, u) => IoInventory.ownedTags(u).toVector.map(_ -> c.name))
        .groupBy(tc => collisionKey(tc._1)).toList.sortBy(_._1).collect {
          case (_, g) if g.map(_._2).distinct.size > 1 =>
            ControllerCollision(ctrl, s"cells ${cellsOf(g.map(_._2))} each declare tag ${spelled(g.map(_._1))}")
        }
      ids ++ tags
    }
    val owners: Map[String, Set[String]] =
      (for (c, cus) <- layout; (_, u) <- cus; t <- IoInventory.ownedTags(u) yield t -> c)
        .groupMap(_._1)(_._2).view.mapValues(_.toSet).toMap
    val reads =
      for (c, cus) <- layout; (cell, u) <- cus; t <- IoInventory.readTags(u).toVector.sorted
      yield (t, c, s"${cell.name}/${u.id}")
    val receivedBy: Set[(String, String)] =
      (for i <- interfaces; r <- i.consumers; m <- Interfaces.members(i, cells) yield (r, m.tag.value)).toSet
    // SIGMA F_0063 — a point received from a device is its controller's to read, as many as receive it.
    val fromDevices: Set[(String, String)] =
      devices.filter(_.receives).flatMap(d => d.points.map(p => (d.controller, Devices.receivedName(d, p.name)))).toSet
    val cross = reads.toList.flatMap { (t, c, loc) =>
      owners.get(t) match
        case _ if fromDevices((c, t)) => Nil
        case Some(os) if !os(c) && !receivedBy((c, t)) =>
          List(CrossControllerReference(loc, t, s"which controller ${cellsOf(os.toVector)} owns, not " +
            s"'$c'; add it to an interface from ${cellsOf(os.toVector)} to '$c'"))
        case Some(_) => Nil
        case None =>
          // An undeclared signal is the first reader's; another controller reading it is the
          // same two-PLC problem without a module to say whose it is.
          reads.collectFirst { case (`t`, first, _) => first }
            .filter(_ != c)
            .map(first => CrossControllerReference(loc, t,
              s"which no control module declares and controller '$first' already reads; " +
                "declare it in a control module of one of them"))
            .toList
    }
    // SIGMA F_0179 — each SCADA block holds a member name once, in any spelling: one gate for the
    // backends, the exports and the SCADA server, which all read `ScadaBlocks`. Two members
    // mirroring one source are one tag declared twice — a class instance not yet bound, which
    // the mutation gate allows — and are the tag checks' to report.
    val scada = for
      c               <- cells.toList
      u               <- c.units.toList
      (side, members) <- List("the block the SCADA reads" -> ScadaBlocks.toScadaMembers(u),
                              "the block the SCADA writes" -> ScadaBlocks.fromScadaMembers(u))
      (_, g)          <- members.groupBy(m => collisionKey(m.name)).toList.sortBy(_._1)
      if g.map(_.source).distinct.size > 1
    yield ScadaMemberCollision(s"${c.name}/${u.id}", side, g.map(_.name).distinct.sorted.toList,
      g.map(_.source).distinct.map(_.describe).sorted.toList)
    twice ++ cellNames ++ controllerNames ++ reservedNames ++ unknown ++ collisions ++ cross ++ scada ++
      Interfaces.validate(cells, decls, interfaces) ++
      Devices.validate(cells, decls, devices, interfaces) ++
      // SIGMA F_0101 — here because both gates run it on the resolved cells and the layout is known.
      ConditionOperands.validate(cells, interfaces, devices)

  /** Every parameter override against the class parameter it overrides: the name must exist
    * there and the value lie inside its range (SIGMA F_0053). Both kinds — a class-bound module's
    * own `paramOverrides`, at any depth, and a class-bound unit's binding's, inner bindings
    * included.
    *
    * `Flatten` applies the same rules, but the mutation gate deliberately does not flatten (a
    * sibling may be left with unbound tags on purpose), so without this a range narrowed
    * through one instance, or an override typed into another, passed the gate and failed
    * later — at load, simulation or generation, far from the edit that caused it. */
  def paramOverrides(cells: Vector[ProcessCell], classes: ClassCatalog): List[ValidationError] =
    def against(loc: String, params: Vector[Parameter], overrides: Map[String, Double]): List[ValidationError] =
      overrides.toList.sortBy(_._1).flatMap { (name, v) =>
        params.find(_.name == name) match
          case None    => List(ValidationError.UnknownOverrideParameter(loc, name))
          case Some(p) => initialError(loc, p.copy(initial = Some(v)))
      }
    def binding(loc: String, ec: EmClass, b: EmBinding): List[ValidationError] =
      against(loc, ec.parameters, b.paramOverrides) ++ ec.innerEmSlots.flatMap { slot =>
        for
          ib  <- b.innerBindings.find(_.slotName == slot.slotName).toList
          iec <- classes.emClasses.get(slot.emClassName).toList
          e   <- binding(s"$loc/${ib.instanceId}", iec, ib)
        yield e
      }
    def ems(loc: String, es: Vector[EquipmentModule]): List[ValidationError] =
      es.toList.flatMap { e =>
        val here = s"$loc/${e.id}"
        val own  = e.classRef.flatMap(n => classes.emClasses.get(n)).toList
          .flatMap(ec => against(here, ec.parameters, e.paramOverrides))
        own ++ ems(here, e.equipmentModules)
      }
    for
      c <- cells.toList
      u <- c.units
      e <- {
        val loc = s"${c.name}/${u.id}"
        val viaUnit = for
          uc   <- u.classRef.flatMap(n => classes.unitClasses.get(n)).toList
          b    <- u.emBindings
          slot <- uc.emSlots.find(_.slotName == b.slotName).toList
          ec   <- classes.emClasses.get(slot.emClassName).toList
          err  <- binding(s"$loc/${b.instanceId}", ec, b)
        yield err
        viaUnit ++ ems(loc, u.equipmentModules)
      }
    yield e

  /** The phases' use of each condition: for every phase, the catalog entries its inner-machine
    * transitions reach, references followed. */
  private def conditionsUsedByPhase(u: ProcessUnit): Map[String, Set[String]] =
    u.phases.phases.map: ph =>
      val roots = ph.slotsByState.values.toList.flatMap:
        case PhaseSlot.Machine(_, transitions) =>
          transitions.map(_.condition).filterNot(ConditionRef.isSentinel).map(_.name)
        case _ => Nil
      ph.name -> ParamNamespace.reachable(roots.toSet, u.conditions)
    .toMap

  /** The catalog entries evaluated where no phase runs: reachable from a CM interlock, an EM
    * command guard or a reserved PackTags condition, anywhere in the EM tree. */
  private def conditionsEvaluatedOutsidePhases(u: ProcessUnit): Set[String] =
    def ems(es: Vector[EquipmentModule]): Vector[EquipmentModule] = es.flatMap(e => e +: ems(e.equipmentModules))
    val tree       = ems(u.equipmentModules)
    val interlocks = tree.flatMap(_.controlModules).collect { case cm: PrimitiveCM => cm.interlock }
    val guards     = tree.flatMap(_.states).flatMap(_.commands).flatMap(_.guards)
    val reserved   = PackTagRegistry.reservedConditions.map(_._1).filter(u.conditions.byName.contains)
    val roots      = (interlocks ++ guards).filterNot(ConditionRef.isSentinel).map(_.name) ++ reserved
    ParamNamespace.reachable(roots.toSet, u.conditions)

  /** SIGMA F_0004 — every `param(x)` in the unit's catalog names something that exists where the
    * condition is evaluated (SIGMA DesignNotes §5.44). An EM-qualified name resolves against the EM
    * tree; a bare name is a parameter of the running phase, so it must not be read where no
    * phase runs, must be declared by every phase that uses the condition, and — when nothing
    * uses the condition yet — must at least be declared by some phase. */
  private def conditionParamNamespaceErrors(u: ProcessUnit): List[ValidationError] =
    val emDecls     = ParamNamespace.emDeclarations(u.equipmentModules)
    val emParams    = emDecls.view.mapValues(_.keySet).toMap
    val phaseParams = u.phases.phases.map(ph => ph.name -> ph.parameters.map(_.name).toSet).toMap
    val phaseKinds  = u.phases.phases.flatMap(_.parameters).map(p => p.name -> p.kind)
    val outside     = conditionsEvaluatedOutsidePhases(u)
    val usedBy      = conditionsUsedByPhase(u)
    u.conditions.orderedEntries.toList.flatMap: (condName, cond) =>
      val loc   = s"unit ${u.id} / condition '$condName'"
      val users = usedBy.collect { case (ph, cs) if cs(condName) => ph }.toList.sorted
      // SIGMA F_0014 — every name `refs` returns is a threshold, which compares a number.
      def notReal(ref: String, k: ParameterKind) = Option.when(k != ParameterKind.Real)(
        ValidationError.ParameterKindError(loc, ref, s"a threshold compares a number; it is $k"))
      ParamNamespace.refs(cond).distinct.flatMap: ref =>
        ParamNamespace.resolve(ref, emParams) match
          case ParamName.OfEm(path, n) => emDecls.get(path).flatMap(_.get(n)).flatMap(p => notReal(ref, p.kind)).toList
          case ParamName.OfPhase(x) =>
            val outsideErr = Option.when(outside(condName))(ValidationError.PhaseParameterOutsidePhase(loc, condName, x))
            val missing    = users.filterNot(ph => phaseParams.getOrElse(ph, Set.empty)(x))
              .map(ph => ValidationError.PhaseParameterNotDeclared(loc, condName, ph, x))
            val unknown    = Option.when(users.isEmpty && !outside(condName) && !phaseParams.values.exists(_(x)))(
              ValidationError.UnknownParameter(loc, x))
            val kindErr    = phaseKinds.collectFirst { case (`x`, k) if k != ParameterKind.Real => k }.flatMap(notReal(x, _))
            outsideErr.toList ++ missing ++ unknown ++ kindErr

  /** Unresolvable and cyclic [[Condition.Ref]]s in a catalog (M35.3), and the conditions too large
    * once their references are expanded (F_0013).
    *
    * A loop found from either end is one defect and is reported once. The size is judged only in a
    * catalog without cycles, where it means something. [[ConditionGraph]] holds the walk and the
    * limits.
    */
  private[behavior] def conditionRefErrors(
      where: String,
      catalog: ConditionCatalog
  ): List[ValidationError] =
    val unknown =
      catalog.orderedEntries.toList.flatMap: (name, cond) =>
        ConditionGraph.directRefs(cond)
          .filterNot(catalog.byName.contains)
          .map(missing => ValidationError.UnknownCondition(s"$where / condition '$name'", missing))

    val walk = ConditionGraph.walk(catalog)
    val large =
      if walk.cycles.nonEmpty then Vector.empty
      else ConditionGraph.tooLarge(catalog, walk.finished).map(ValidationError.ConditionTooLarge(where, _, _))
    unknown ++ walk.cycles.map(ValidationError.ConditionCycle(where, _)) ++ large

  private def collectTimerRefs(cond: Condition): List[String] = cond match
    case Condition.TimerOver(ref, _) => List(ref)
    case Condition.Negate(inner)     => collectTimerRefs(inner)
    case Condition.And(l, r)         => collectTimerRefs(l) ++ collectTimerRefs(r)
    case Condition.Or(l, r)          => collectTimerRefs(l) ++ collectTimerRefs(r)
    case Condition.Xor(l, r)         => collectTimerRefs(l) ++ collectTimerRefs(r)
    case _                           => Nil

  private def conditionParamErrors(where: String, condName: String, cond: Condition): List[ValidationError] =
    cond match
      case Condition.SquareWave(period, dutyCycle) =>
        val periodErr = Option.when(period.millis <= 0)(
          ValidationError.InvalidConditionParameter(where, condName, s"period must be > 0 ms, got ${period.millis}")
        )
        val dcErr = Option.when(dutyCycle < 0.0 || dutyCycle > 1.0)(
          ValidationError.InvalidConditionParameter(where, condName, s"dutyCycle must be in [0, 1], got $dutyCycle")
        )
        periodErr.toList ++ dcErr.toList
      case Condition.PeriodicPulse(period) =>
        Option.when(period.millis <= 0)(
          ValidationError.InvalidConditionParameter(where, condName, s"period must be > 0 ms, got ${period.millis}")
        ).toList
      case Condition.Negate(inner)   => conditionParamErrors(where, condName, inner)
      case Condition.And(l, r)       => conditionParamErrors(where, condName, l) ++ conditionParamErrors(where, condName, r)
      case Condition.Or(l, r)        => conditionParamErrors(where, condName, l) ++ conditionParamErrors(where, condName, r)
      case Condition.Xor(l, r)       => conditionParamErrors(where, condName, l) ++ conditionParamErrors(where, condName, r)
      case _                         => Nil

  /** Completeness, orphans, and address well-formedness for a whole project, per controller.
    *
    * **Scoped to every cell, not one (M36.5.)** This was `ioMap(cell, …)`, and it
    * could not have been called on a real project: the orphan check
    * `boundTags -- cellTags` reported every *other* cell's address as an orphan. It was
    * also never invoked from anywhere, so the bug had no way to surface — the two facts
    * kept each other hidden.
    *
    * **Per controller (SIGMA F_0143):** each controller's signals against its own map.
    * `grammarOf(controller)` is `None` when that controller's PLC brand, and the
    * project's, is absent or one SIGMA does not recognise; its addresses are then not
    * checked for shape. See [[PlcBrand.parse]] for why that is a real answer rather
    * than an error.
    */
  def ioMap(
      cells:     Vector[ProcessCell],
      maps:      IoMaps,
      grammarOf: String => Option[AddressGrammar] = _ => None
  ): Either[List[ValidationError], IoMaps] =
    // From `IoInventory`, which is also what the addressing screen lists, so a
    // project cannot report an unbound tag the screen offers no row for (M36b.1).
    // SIGMA F_0143 — per controller: each controller's signals against its own map, and its
    // addresses against the grammar its own PLC brand implies (SIGMA F_0048).
    val expected = IoInventory.signals(cells).map(s => (s.controller, s.tag.value)).toSet
    val mapped   = maps.keys
    def byTag(keys: Set[(String, String)]) = keys.toList.sortBy((c, t) => (t, c))
    val unbound = byTag(expected -- mapped).map((c, t) => ValidationError.UnboundTag(t, c))
    val orphans = byTag(mapped -- expected).map((c, t) => ValidationError.OrphanAddress(t, c))

    val malformed = maps.entries.toList
      .filterNot((c, tag, _) => maps.isUnchecked(c, tag))
      .flatMap((c, tag, addr) => grammarOf(c).filterNot(_.isValid(addr))
        .map(g => ValidationError.InvalidIoAddress(tag.value, addr.value, g.describe, c)))

    result(maps, unbound ++ orphans ++ malformed)

  /** Check every [[Scenario]] against the cells it refers to (M38.6).
    *
    * The checks are the ways a scenario could pass or fail for the wrong reason:
    * naming something that does not exist, injecting a tag no control module or
    * condition uses, asserting an outer state that is not one, or **asserting at
    * a tick the run never reaches** — the last is the dangerous one, because an
    * expectation that is never evaluated makes a scenario green by omission.
    */
  def scenarios(
      list:  Vector[Scenario],
      cells: Vector[ProcessCell]
  ): Either[List[ValidationError], Vector[Scenario]] =
    // SIGMA F_0101 — a module's fault and an interface's lost link are injected as a tag is.
    val known = IoInventory.tags(cells) ++ ConditionOperands.injectable(cells)
    val errors = list.toList.flatMap: sc =>
      val err = (reason: String) => ValidationError.InvalidScenario(sc.name, reason)
      // SIGMA F_0047 — every start names a unit of the cell and one of its phases, once.
      val targets = cells.find(_.name == sc.cell) match
        case None => List(s"unknown cell '${sc.cell}'")
        case Some(cell) =>
          sc.starts.toList.flatMap { s =>
            cell.units.find(_.id == s.unit) match
              case None => List(s"unknown unit '${s.unit}'")
              case Some(u) if !u.phases.phases.exists(_.name == s.phase) =>
                List(s"unknown phase '${s.phase}' in unit '${s.unit}'")
              case Some(_) => Nil
          }
      val starts =
        (if sc.starts.isEmpty then List("starts no unit") else Nil)
          ++ sc.units.groupBy(identity).collect { case (u, g) if g.size > 1 => s"starts unit '$u' twice" }
          ++ sc.expectations.toList.flatMap { e =>
               sc.unitOf(e) match
                 case None    => List(s"the expectation at tick ${e.tick} names no unit, and several are started")
                 case Some(u) if !sc.units.contains(u) => List(s"expects unit '$u', which it does not start")
                 case Some(_) => Nil
             }
      (targets ++ starts).map(err)
        ++ (if sc.name.trim.isEmpty then List(err("name must not be blank")) else Nil)
        ++ sc.tickProblems.map(err)
        ++ sc.injections.filterNot(i => known(i.tag.value)).toList.map: i =>
             err(s"injects '${i.tag.value}', which is not a signal in this project")
        ++ sc.expectations.filterNot(e => PhaseStateNames(e.outerState)).toList.map: e =>
             err(s"expects unknown outer state '${e.outerState}'")
        ++ FiniteNumbers.errors(s"scenario '${sc.name}'", sc)
    val dupes = list.map(_.name).groupBy(identity).collect {
      case (n, g) if g.size > 1 => ValidationError.InvalidScenario(n, "duplicate scenario name")
    }.toList
    result(list, errors ++ dupes)

  /** The outer states a scenario may assert, spelled as the runtime reports them
    * (`PhaseState.toString`).
    *
    * Derived from [[OuterStateRegistry]] since M42.9, which is also why it no
    * longer needs the caveat it used to carry: it lived here as a hand-written
    * copy because `core` cannot depend on `runtime`, and the labels happen to be
    * exactly `PhaseState`'s names. Now both sides derive from the same table and
    * a runtime test pins that they still agree. */
  val PhaseStateNames: Set[String] = OuterStateRegistry.all.map(_.label).toSet

  /** Signal tags embedded in a condition tree (Status, OverThreshold,
    * BelowThreshold, and tags nested inside combinators at any depth).
    *
    * Dot-notation tags (inner EM parameter references) are excluded — they are
    * not physical I/O tags and need no address. Shared with [[IoInventory]], so
    * "which condition tags are addressable" is decided once. The keys of
    * [[conditionIoReads]]. */
  private[behavior] def conditionIoTags(cond: Condition): Set[String] = conditionIoReads(cond).keySet

  /** The same tags, each with whether a threshold compares it — read as a number — rather
    * than only as a status (SIGMA F_0070): how a backend types a tag no control module declares.
    * A tag read both ways is a number. */
  private[behavior] def conditionIoReads(cond: Condition): Map[String, Boolean] =
    def one(t: Tag, analog: Boolean) = if t.value.contains('.') then Map.empty else Map(t.value -> analog)
    def both(l: Condition, r: Condition) =
      val (a, b) = (conditionIoReads(l), conditionIoReads(r))
      a ++ b.map((t, n) => t -> (n || a.getOrElse(t, false)))
    cond match
    case Condition.Status(t)            => one(t, analog = false)
    case Condition.OverThreshold(t, _)  => one(t, analog = true)
    case Condition.BelowThreshold(t, _) => one(t, analog = true)
    case Condition.Negate(inner)        => conditionIoReads(inner)
    case Condition.And(l, r)            => both(l, r)
    case Condition.Or(l, r)             => both(l, r)
    case Condition.Xor(l, r)            => both(l, r)
    case Condition.TimerOver(_, _) => Map.empty
    // SIGMA F_0101 — a fault is a member of the module's record, not its value, and a lost link is
    // the interface's: neither declares a variable.
    case Condition.CmFault(_, _) | Condition.CommLost(_) => Map.empty
    // A reference contributes no tags of its own: the target is a catalog entry
    // in the same unit and is walked on its own account, so following the name
    // here would double-count and could not terminate on a cycle.
    case Condition.Ref(_) => Map.empty
    case Condition.Clock(_) | Condition.SquareWave(_, _) | Condition.PeriodicPulse(_) => Map.empty

  private def result[A](value: A, errors: List[ValidationError]): Either[List[ValidationError], A] =
    if errors.isEmpty then Right(value) else Left(errors)

// --- class flattening (M18) --------------------------------------------------

/** Resolves a class-bound [[ProcessUnit]] into an equivalent standalone unit so
  * that generators, the runtime and validation can consume today's shape without
  * knowing about classes.  A standalone unit (`classRef == None`) is returned
  * unchanged; a class-bound unit is expanded against the [[ClassCatalog]]:
  *
  *   1. each [[EmSlot]] + matching [[EmBinding]] becomes an [[EquipmentModule]]
  *      (slot tags → physical tags, param overrides validated, command targets
  *      rewritten from slot tag to physical tag);
  *   2. the class's conditions are copied with every `$`-prefixed slot tag
  *      resolved via the merged instance tag bindings;
  *   3. the class's phases are copied with every `EmRef(slotName)` rewritten to
  *      the bound `EmRef(instanceId)`.
  *
  * Every unresolved reference is collected as a [[ValidationError]]; the result is
  * `Right` only when the expansion is internally consistent. */
object Flatten:

  /** Flatten one unit against `classes`.
    *
    * A class-bound unit is expanded from its [[UnitClass]].  A *standalone* unit no
    * longer passes straight through: since M40 its own equipment modules may each be
    * class-bound, so they are resolved in place.  Skipping that would leave every
    * downstream consumer — generators, `CmExecutor`, `SigmaNamespace`, `IoInventory` —
    * walking an unresolved tree it believes is final. */
  def unit(u: ProcessUnit, classes: ClassCatalog): Either[List[ValidationError], ProcessUnit] =
    u.classRef match
      case None            => resolveEms(u.equipmentModules, classes).map(ems => u.copy(equipmentModules = ems))
      case Some(className) =>
        classes.unitClasses.get(className) match
          case None     => Left(List(ValidationError.UnknownUnitClass(s"unit ${u.id}", className)))
          case Some(uc) => flattenBound(u, uc, classes)

  /** Flatten one equipment module against `classes` (M40.2).
    *
    * A class-bound EM is built from its [[EmClass]] exactly as a unit-level slot is —
    * same resolver, so the two paths cannot drift.  A standalone EM is returned with
    * its own children resolved, which is what makes a bound EM nested inside an inline
    * one work. */
  def em(e: EquipmentModule, classes: ClassCatalog): Either[List[ValidationError], EquipmentModule] =
    e.classRef match
      case None            => resolveEms(e.equipmentModules, classes).map(cs => e.copy(equipmentModules = cs))
      case Some(className) =>
        val where = s"em '${e.id}'"
        classes.emClasses.get(className) match
          case None     => Left(List(ValidationError.UnknownEmClass(where, className)))
          case Some(ec) => buildEm(where, ec, asBinding(e), classes, depth = 1)

  /** Every tag binding in a binding subtree, this level's and its inner ones' (SIGMA §1.25a).
    *
    * A unit's conditions may name the tag of a control module belonging to an *inner*
    * EM — `Validate.flattenCmTags` recurses, so that is a valid project — but the slot
    * tags for those live in [[EmBinding.innerBindings]]. Reading only the top level left
    * such a tag unresolvable, so it had to stay a physical tag in the class and was then
    * read unchanged by every instance. Collisions between levels resolve to the
    * innermost binding, which is also the one a nested slot tag was minted for. */
  private def allTagBindings(b: EmBinding): Vector[(String, String)] =
    b.tagBindings.toVector ++ b.innerBindings.flatMap(allTagBindings)

  /** Resolve a sibling vector of EMs, collecting every error rather than the first. */
  private def resolveEms(
      ems: Vector[EquipmentModule], classes: ClassCatalog
  ): Either[List[ValidationError], Vector[EquipmentModule]] =
    if !ems.exists(hasBinding) then Right(ems)
    else
      val results = ems.map(em(_, classes))
      val errors  = results.collect { case Left(es) => es }.flatten.toList
      if errors.nonEmpty then Left(errors)
      else Right(results.collect { case Right(e) => e })

  /** Whether this subtree contains anything needing resolution — the fast path's test. */
  private def hasBinding(e: EquipmentModule): Boolean =
    e.isClassBound || e.equipmentModules.exists(hasBinding)

  /** Whether `u` holds any class reference at all, at unit *or* EM granularity.
    *
    * The single definition of "needs flattening", so a caller's fast path cannot
    * test for one kind of binding and silently skip the other. */
  def needsResolution(u: ProcessUnit): Boolean =
    u.classRef.isDefined || u.equipmentModules.exists(hasBinding)

  /** An EM's own wiring, read as the [[EmBinding]] the shared resolver expects.
    * Derived at the call site and never stored, so there is no second copy to keep
    * in step with [[EquipmentModule]]'s fields. */
  private def asBinding(e: EquipmentModule): EmBinding =
    EmBinding(e.id, e.id, e.role, e.tagBindings, e.paramOverrides, e.innerBindings)

  /** Flatten every unit of a cell; errors from all units are collected.
    *
    * Here, where the cell is known, each `CM_AC` a class made gets an identity of its own:
    * derived from the class's and the instance's unit-scoped name, `<cell>/<unit>/<tag>`, so
    * the same on every flattening and distinct per instance (SIGMA F_0095). [[unit]] and [[em]]
    * leave the class's, the view an edit folds back into the class. */
  def cell(c: ProcessCell, classes: ClassCatalog): Either[List[ValidationError], ProcessCell] =
    val results = c.units.map(u => unit(u, classes))
    val errors  = results.collect { case Left(es) => es }.flatten.toList
    if errors.nonEmpty then Left(errors)
    else
      val fromClasses = classAcIds(classes)
      Right(c.copy(units = results.collect { case Right(u) => instanceIdentities(c.name, u, fromClasses) }))

  /** The identities of every `CM_AC` shape of `classes`. */
  private def classAcIds(classes: ClassCatalog): Set[AcId] =
    classes.emClasses.values.flatMap(_.controlModules.flatMap(_.ac.map(_.identity))).toSet

  private def instanceIdentities(cellName: String, u: ProcessUnit, fromClasses: Set[AcId]): ProcessUnit =
    if fromClasses.isEmpty then u
    else
      def em(e: EquipmentModule): EquipmentModule = e.copy(
        controlModules = e.controlModules.map {
          case p: PrimitiveCM => p.copy(ac = p.ac.map(a =>
            if fromClasses(a.identity)
            then a.copy(identity = AcId.derived(a.identity, RuntimeTags.unitScope(cellName, u.id) + p.tag.value))
            else a))
          case other => other
        },
        equipmentModules = e.equipmentModules.map(em))
      u.copy(equipmentModules = u.equipmentModules.map(em))

  private def flattenBound(
      u: ProcessUnit, uc: UnitClass, classes: ClassCatalog
  ): Either[List[ValidationError], ProcessUnit] =
    val where         = s"unit ${u.id}"
    val bindingBySlot = u.emBindings.map(b => b.slotName -> b).toMap
    val tagMap        = u.emBindings.flatMap(allTagBindings).toMap
    val slotToId      = u.emBindings.map(b => b.slotName -> b.instanceId).toMap

    val emResults = uc.emSlots.map: slot =>
      bindingBySlot.get(slot.slotName) match
        case None    => Left(List(ValidationError.UnboundEmSlot(where, slot.slotName)))
        case Some(b) =>
          classes.emClasses.get(slot.emClassName) match
            case None     => Left(List(ValidationError.UnknownEmClass(where, slot.emClassName)))
            case Some(ec) => buildEm(s"$where/${b.instanceId}", ec, b, classes, depth = 1)

    val emErrors                = emResults.collect { case Left(es) => es }.flatten
    val ems                     = emResults.collect { case Right(em) => em }
    val (condCatalog, condErrs) = resolveCatalog(where, uc.conditions, tagMap, slotToId)
    val phases                  = rewritePhases(uc.phases, slotToId)

    val allErrors = (emErrors ++ condErrs).toList
    if allErrors.nonEmpty then Left(allErrors)
    else Right(u.copy(
      conditions       = condCatalog,
      equipmentModules = ems,
      phases           = phases,
      classRef         = None,
      emBindings       = Vector.empty,
      // SIGMA F_0062 — materialised into the project's interfaces by `fromClasses` instead.
      interfaceBindings = Vector.empty
    ))

  /** Build one [[EquipmentModule]] from a class and a binding — the single resolver
    * both the unit-level slot path and [[Flatten.em]] go through.
    *
    * `depth` counts nesting levels so that [[EmClass.innerEmSlots]] recursion is
    * bounded by [[Validate.MaxEmDepth]] like the inline tree is.  It also terminates a
    * cyclic class graph (`A` containing `B` containing `A`), which is unreachable
    * through the HMI but perfectly expressible in a hand-edited file. */
  private def buildEm(
      loc: String, ec: EmClass, b: EmBinding, classes: ClassCatalog, depth: Int
  ): Either[List[ValidationError], EquipmentModule] =
    if depth > Validate.MaxEmDepth then
      return Left(List(ValidationError.EmNestingTooDeep(b.instanceId, depth)))

    val cmResults = ec.controlModules.map: shape =>
      b.tagBindings.get(shape.slotTag) match
        case None       => Left(ValidationError.UnresolvedSlotTag(loc, shape.slotTag))
        case Some(phys) =>
          Right(PrimitiveCM(shape.cmType, Tag(phys), shape.description, shape.interlock,
            shape.configParams, CmFieldRegistry.renameModuleRefs(shape.cmType, shape.configText, b.tagBindings.get),  // get-ok: Map.get as the rename, an Option
            shape.ac.map(_.renameModules(t => b.tagBindings.get(t.value).map(Tag(_))))))
    val cmErrors = cmResults.collect { case Left(e) => e }
    val cms      = cmResults.collect { case Right(cm) => cm }

    val paramNames     = ec.parameters.map(_.name).toSet
    val overrideErrors = b.paramOverrides.keys.toVector
      .filterNot(paramNames)
      .map(n => ValidationError.UnknownOverrideParameter(loc, n))

    // Rewrite command targets from slot tag to the bound physical tag, and (SIGMA F_0074) each
    // child assignment from inner slot name to the inner instance's id.
    val innerIds = b.innerBindings.map(ib => ib.slotName -> ib.instanceId).toMap
    val states = ec.states.map: st =>
      st.copy(
        commands = st.commands.map(_.renameModules(t => b.tagBindings.get(t.value).map(Tag(_)))),
        children = st.children.map(c => innerIds.get(c.device.id).fold(c)(id => c.copy(device = EmRef(id))))
      )

    // The step M26 declared and never took: one inner EM per `innerEmSlots` entry,
    // built from the binding that names it. Missing bindings are reported, never
    // skipped — a dropped EM is exactly the silent loss this closes.
    val innerResults = ec.innerEmSlots.map: slot =>
      b.innerBindings.find(_.slotName == slot.slotName) match
        case None     => Left(List(ValidationError.UnboundEmSlot(loc, slot.slotName)))
        case Some(ib) =>
          classes.emClasses.get(slot.emClassName) match
            case None      => Left(List(ValidationError.UnknownEmClass(loc, slot.emClassName)))
            case Some(iec) => buildEm(s"$loc/${ib.instanceId}", iec, ib, classes, depth + 1)
    val innerErrors = innerResults.collect { case Left(es) => es }.flatten
    val innerEms    = innerResults.collect { case Right(e) => e }

    // SIGMA F_0004 — an override is the instance's starting value for the class's parameter,
    // which is what `paramOverrides` always claimed to be and nothing applied.
    val parameters = ec.parameters.map(p => b.paramOverrides.get(p.name).fold(p)(v => p.copy(initial = Some(v))))
    val rangeErrors = parameters.flatMap(Validate.initialError(loc, _))

    val errors = (cmErrors ++ overrideErrors ++ innerErrors ++ rangeErrors).toList
    if errors.nonEmpty then Left(errors)
    else Right(EquipmentModule(b.instanceId, b.instanceRole, parameters, cms, states, innerEms))

  private def resolveCatalog(
      where: String, catalog: ConditionCatalog, tagMap: Map[String, String],
      slotToId: Map[String, String] = Map.empty
  ): (ConditionCatalog, Vector[ValidationError]) =
    val errs     = Vector.newBuilder[ValidationError]
    // SIGMA F_0004 — a class's condition names an EM parameter by slot (`mixer.speed`); the
    // instance has the EM under its own id, so the prefix is rewritten as a phase's EM
    // reference is in `rewritePhases`.
    def reslot(ref: String): String =
      slotToId.collectFirst {
        case (slot, id) if ref.startsWith(s"$slot.") || ref.startsWith(s"$slot/") => id + ref.drop(slot.length)
      }.getOrElse(ref)
    val resolved = catalog.byName.map((n, cond) =>
      n -> ParamNamespace.mapRefs(resolveTags(where, cond, tagMap, errs))(reslot))
    (catalog.copy(byName = resolved), errs.result())

  private def resolveTags(
      where: String, cond: Condition, tagMap: Map[String, String],
      errs: scala.collection.mutable.Builder[ValidationError, Vector[ValidationError]]
  ): Condition =
    cond.mapTags: t =>
      val v = t.value
      if !v.startsWith("$") then t
      else
        val slot = v.drop(1)
        // Keyed as promotion mints it (`level`) or as the DSL writes it (`$level`): the
        // lookup knew only the first, so a class in the second could never be flattened
        // (SIGMA D_0040).
        tagMap.get(slot).orElse(tagMap.get(v)) match
          case Some(phys) => Tag(phys)
          case None       => errs += ValidationError.UnresolvedSlotTag(where, slot); t

  private def rewritePhases(phases: Phases, slotToId: Map[String, String]): Phases =
    def ds(d: DeviceStatus): DeviceStatus =
      slotToId.get(d.device.id).fold(d)(id => d.copy(device = EmRef(id)))
    def slot(s: PhaseSlot): PhaseSlot = s match
      case PhaseSlot.Flat(a)              => PhaseSlot.Flat(a.map(ds))
      case PhaseSlot.Machine(subs, trans) =>
        PhaseSlot.Machine(subs.map(ss => ss.copy(assignments = ss.assignments.map(ds))), trans)
    // Every slot the phase defines, not a list of seven: with keyed slots (M42.2)
    // this reaches the ten states the named-field version silently skipped.
    def phase(ph: Phase): Phase =
      ph.copy(slotsByState = ph.slotsByState.view.mapValues(slot).toMap)
    phases.copy(phases = phases.phases.map(phase))
