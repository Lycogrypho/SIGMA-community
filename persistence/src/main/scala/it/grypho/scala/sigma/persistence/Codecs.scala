package it.grypho.scala.sigma.persistence

import upickle.default.*
import it.grypho.scala.sigma.core.behavior.*

/** uPickle `ReadWriter` instances for all `core.behavior` types and the
  * [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]] envelope.
  *
  * Bring into scope with:
  * {{{
  *   import it.grypho.scala.sigma.persistence.Codecs.given
  * }}}
  * then call `upickle.default.write` / `read` as normal.
  *
  * == Encoding conventions ==
  *   - Opaque types (`Tag`, `IOAddress`) — plain JSON strings
  *   - Simple enums (`CmType`, `PhaseModelKind`) — plain JSON strings
  *   - ADTs with payloads (`Condition`, `Threshold`) — `"\$type"` discriminator
  *   - Optional fields — `null` when `None`, always present
  *   - `IoMap` — JSON object `{"tag": "ioAddress", ...}` (not array of pairs)
  *   - `IoMaps` — JSON object `{"controller": <IoMap>, ...}` (SIGMA F_0143)
  */
object Codecs:

  // ── Opaque types ─────────────────────────────────────────────────────────
  given ReadWriter[Tag]       = summon[ReadWriter[String]].bimap(_.value,  Tag.apply)
  given ReadWriter[IOAddress] = summon[ReadWriter[String]].bimap(_.value,  IOAddress.apply)

  // ── Simple typed references ───────────────────────────────────────────────
  given ReadWriter[Duration]     = macroRW
  given ReadWriter[ConditionRef] = macroRW
  given ReadWriter[ParamRef]     = macroRW
  given ReadWriter[CmRef]        = macroRW
  given ReadWriter[EmRef]        = macroRW
  given ReadWriter[StateRef]     = macroRW
  // SIGMA F_0014 — a plain string; absent (the default, `Real`) in every file written before it.
  given ReadWriter[ParameterKind] =
    summon[ReadWriter[String]].bimap(_.toString, ParameterKind.valueOf)
  given ReadWriter[Parameter]    = macroRW

  // ── Enums without payloads — plain string ────────────────────────────────
  given ReadWriter[CmType] =
    summon[ReadWriter[String]].bimap(_.toString, CmType.valueOf)

  given ReadWriter[PhaseModelKind] =
    summon[ReadWriter[String]].bimap(_.toString, PhaseModelKind.valueOf)

  // ── ADTs with payloads — $type discriminator (uPickle default) ───────────
  // Each enum case must have an explicit codec *before* the parent macroRW is
  // called; otherwise macroRW tries to derive the case codecs recursively and
  // hits uPickle's CurrentlyDeriving guard.
  private given ReadWriter[Threshold.Literal] = macroRW
  private given ReadWriter[Threshold.Param]   = macroRW
  given ReadWriter[Threshold]                 = macroRW

  // Hand-written bimap for Condition handles all 12 cases (including the 4
  // recursive combinator cases Negate/And/Or/Xor) without Scala initialization-
  // order issues.  Format matches what macroRW would produce — backward compat
  // with project files written before M9.
  given ReadWriter[Condition] =
    readwriter[ujson.Value].bimap(writeCondJson, readCondJson(_))

  private def writeCondJson(cond: Condition): ujson.Value = cond match
    case Condition.Clock(p) =>
      ujson.Obj("$type" -> "Clock", "period" -> writeJs[Duration](p))
    case Condition.Status(t) =>
      ujson.Obj("$type" -> "Status", "tag" -> writeJs[Tag](t))
    case Condition.OverThreshold(t, th) =>
      ujson.Obj("$type" -> "OverThreshold", "tag" -> writeJs[Tag](t), "threshold" -> writeJs[Threshold](th))
    case Condition.BelowThreshold(t, th) =>
      ujson.Obj("$type" -> "BelowThreshold", "tag" -> writeJs[Tag](t), "threshold" -> writeJs[Threshold](th))
    case Condition.SquareWave(p, dc) =>
      ujson.Obj("$type" -> "SquareWave", "period" -> writeJs[Duration](p), "dutyCycle" -> dc)
    case Condition.PeriodicPulse(p) =>
      ujson.Obj("$type" -> "PeriodicPulse", "period" -> writeJs[Duration](p))
    case Condition.Negate(inner) =>
      ujson.Obj("$type" -> "Negate", "inner" -> writeCondJson(inner))
    case Condition.And(l, r) =>
      ujson.Obj("$type" -> "And", "left" -> writeCondJson(l), "right" -> writeCondJson(r))
    case Condition.Or(l, r) =>
      ujson.Obj("$type" -> "Or", "left" -> writeCondJson(l), "right" -> writeCondJson(r))
    case Condition.Xor(l, r) =>
      ujson.Obj("$type" -> "Xor", "left" -> writeCondJson(l), "right" -> writeCondJson(r))
    case Condition.TimerOver(ref, th) =>
      ujson.Obj("$type" -> "TimerOver", "timerRef" -> ref, "threshold" -> writeJs[Threshold](th))
    // M35.2 — additive, and the reason CurrentFormatVersion is 2: a v1 reader
    // has no case for this and would fail with a parse error instead of saying
    // the file is newer than it understands.
    case Condition.Ref(n) =>
      ujson.Obj("$type" -> "Ref", "name" -> n)
    // SIGMA F_0101 — additive, and with them CurrentFormatVersion became 21.
    case Condition.CmFault(t, m) =>
      ujson.Obj("$type" -> "CmFault", "tag" -> writeJs[Tag](t), "member" -> m)
    case Condition.CommLost(i) =>
      ujson.Obj("$type" -> "CommLost", "interface" -> i)

  /** One condition; `depth` is its level, the outermost one, and one past
    * [[it.grypho.scala.sigma.core.behavior.ConditionExpr.MaxDepth]] is refused, as the
    * expression parser refuses it (SIGMA F_0147). */
  private def readCondJson(json: ujson.Value, depth: Int = 1): Condition =
    if depth > ConditionExpr.MaxDepth then
      throw IllegalArgumentException(s"a condition is nested more than ${ConditionExpr.MaxDepth} levels deep")
    def child(key: String) = readCondJson(json(key), depth + 1)
    json("$type").str match
      case "Clock"          => Condition.Clock(read[Duration](json("period")))
      case "Status"         => Condition.Status(read[Tag](json("tag")))
      case "OverThreshold"  => Condition.OverThreshold(read[Tag](json("tag")), read[Threshold](json("threshold")))
      case "BelowThreshold" => Condition.BelowThreshold(read[Tag](json("tag")), read[Threshold](json("threshold")))
      case "SquareWave"     => Condition.SquareWave(read[Duration](json("period")), json("dutyCycle").num)
      case "PeriodicPulse"  => Condition.PeriodicPulse(read[Duration](json("period")))
      case "Ref"            => Condition.Ref(json("name").str)
      case "Negate"         => Condition.Negate(child("inner"))
      case "And"            => Condition.And(child("left"), child("right"))
      case "Or"             => Condition.Or(child("left"), child("right"))
      case "Xor"            => Condition.Xor(child("left"), child("right"))
      case "TimerOver"      => Condition.TimerOver(json("timerRef").str, read[Threshold](json("threshold")))
      case "CmFault"        => Condition.CmFault(read[Tag](json("tag")), json("member").str)
      case "CommLost"       => Condition.CommLost(json("interface").str)
      case other            => throw IllegalArgumentException(s"Unknown Condition type: $other")

  // ── Behaviour model ──────────────────────────────────────────────────────
  // A CM_AC's configuration (SIGMA F_0095). Hand-written so it reads as AIACE's contract does: roles
  // by their wire names, a CV's terms and the engineered parameters as objects, a parameter a
  // JSON number or string as the kind types it. Keys sorted, so an unchanged project writes
  // identical JSON.
  given ReadWriter[AcConfig] = readwriter[ujson.Value].bimap[AcConfig](writeAc, readAc)
  given ReadWriter[AcaInstance] = macroRW

  private def rangeJs(r: AcRange): ujson.Value = ujson.Arr(r.lo, r.hi)
  private def rangeOf(v: ujson.Value): AcRange = AcRange(v(0).num, v(1).num)
  private def sortedObj(kvs: Iterable[(String, ujson.Value)]): ujson.Obj = ujson.Obj.from(kvs.toVector.sortBy(_._1))

  // SIGMA F_0158: a hypothesis is written only when named, so a file without one is unchanged.
  private def writeAc(a: AcConfig): ujson.Value =
    val o = writeAcFields(a)
    a.hypothesis.foreach(h => o("hypothesis") = h)
    o

  private def writeAcFields(a: AcConfig): ujson.Obj = ujson.Obj(
    "identity"    -> a.identity.toString,
    "kind"        -> a.kind,
    "kindVersion" -> a.kindVersion,
    "aca"         -> a.aca,
    "ts"          -> a.ts,
    "inputs"      -> ujson.Arr.from(a.inputs.map(i => ujson.Obj(
      "alias" -> i.alias, "source" -> i.source.tag.value, "unit" -> i.unit, "role" -> i.role.wire,
      "range" -> rangeJs(i.range)))),
    "cvs"         -> ujson.Arr.from(a.cvs.map(c => ujson.Obj(
      "alias" -> c.alias, "unit" -> c.unit, "terms" -> sortedObj(c.terms.map((k, v) => k -> ujson.Num(v))),
      "role" -> c.role.wire, "range" -> rangeJs(c.range),
      "learnLower" -> c.learnLower.fold[ujson.Value](ujson.Null)(ujson.Num(_)),
      "learnUpper" -> c.learnUpper.fold[ujson.Value](ujson.Null)(ujson.Num(_))))),
    "outputs"     -> ujson.Arr.from(a.outputs.map(o => ujson.Obj(
      "alias" -> o.alias, "target" -> o.target.tag.value, "unit" -> o.unit, "range" -> rangeJs(o.range),
      "rate" -> o.rate, "learnBand" -> rangeJs(o.learnBand), "deadBand" -> o.deadBand))),
    "parameters"  -> sortedObj(a.parameters.map {
      case (k, AcValue.Num(v))  => k -> ujson.Num(v)
      case (k, AcValue.Text(t)) => k -> ujson.Str(t)
    })
  )

  private def readAc(v: ujson.Value): AcConfig =
    def known[A](what: String, s: String, of: String => Option[A]): A =
      of(s).getOrElse(throw IllegalArgumentException(s"unknown CM_AC $what '$s'"))
    AcConfig(
      identity    = known("identity", v("identity").str, AcId.parse),
      kind        = v("kind").str,
      aca         = v("aca").str,
      kindVersion = v("kindVersion").num.toInt,
      ts          = v("ts").num,
      inputs      = v("inputs").arr.toVector.map(i => AcInput(i("alias").str, CmRef(Tag(i("source").str)),
        i("unit").str, known("input role", i("role").str, AcInputRole.fromWire), rangeOf(i("range")))),
      cvs         = v("cvs").arr.toVector.map(c => AcCv(c("alias").str, c("unit").str,
        c("terms").obj.map((k, x) => k -> x.num).toMap, known("CV role", c("role").str, AcCvRole.fromWire),
        rangeOf(c("range")), c.obj.get("learnLower").filterNot(_ == ujson.Null).map(_.num),
        c.obj.get("learnUpper").filterNot(_ == ujson.Null).map(_.num))),
      outputs     = v("outputs").arr.toVector.map(o => AcOutput(o("alias").str, CmRef(Tag(o("target").str)),
        o("unit").str, rangeOf(o("range")), o("rate").num, rangeOf(o("learnBand")), o("deadBand").num)),
      parameters  = v("parameters").obj.map {
        case (k, ujson.Str(t)) => k -> AcValue.Text(t)
        case (k, x)            => k -> AcValue.Num(x.num)
      }.toMap,
      hypothesis  = v.obj.get("hypothesis").filterNot(_ == ujson.Null).map(_.str)
    )

  // uPickle 4.x macroRW for a sealed-trait subtype adds "$type", which would
  // break backward compat for PrimitiveCM (old files have no "$type").
  // Use a hand-written bimap that matches the original ControlModule JSON shape.
  given ReadWriter[PrimitiveCM] = readwriter[ujson.Value].bimap[PrimitiveCM](
    cm =>
      val base = ujson.Obj(
        "cmType"      -> writeJs[CmType](cm.cmType),
        "tag"         -> cm.tag.value,
        "description" -> cm.description,
        "interlock"   -> writeJs[ConditionRef](cm.interlock)
      )
      if cm.configParams.nonEmpty then
        base("configParams") = writeJs[Map[String, Double]](cm.configParams)
      if cm.configText.nonEmpty then
        base("configText") = writeJs[Map[String, String]](cm.configText)
      cm.ac.foreach(a => base("ac") = writeJs[AcConfig](a))
      base,
    v => PrimitiveCM(
      cmType       = read[CmType](v("cmType")),
      tag          = Tag(v("tag").str),
      description  = v("description").str,
      interlock    = read[ConditionRef](v("interlock")),
      configParams = v.obj.get("configParams").fold(Map.empty[String, Double])(read[Map[String, Double]](_)),
      configText   = v.obj.get("configText").fold(Map.empty[String, String])(read[Map[String, String]](_)),
      ac           = v.obj.get("ac").filterNot(_ == ujson.Null).map(read[AcConfig](_))
    )
  )

  // Sealed ControlModule: PrimitiveCM is written without $type (backward compat
  // with project files saved before 3.5.5b); composite subtypes carry "$type".
  given ReadWriter[ControlModule] = readwriter[ujson.Value].bimap[ControlModule](
    {
      case cm: PrimitiveCM => writeJs[PrimitiveCM](cm)
      case cm: CM_V2S => ujson.Obj("$type" -> "CM_V2S", "openCmd" -> cm.openCmd.value,
                           "closedFb" -> cm.closedFb.value, "description" -> cm.description)
      case cm: CM_CV  => ujson.Obj("$type" -> "CM_CV", "positionCmd" -> cm.positionCmd.value,
                           "positionFb" -> cm.positionFb.value, "description" -> cm.description)
      case cm: CM_M2S => ujson.Obj("$type" -> "CM_M2S", "runCmd" -> cm.runCmd.value,
                           "runFb" -> cm.runFb.value, "description" -> cm.description)
      case cm: CM_MFD => ujson.Obj("$type" -> "CM_MFD", "speedCmd" -> cm.speedCmd.value,
                           "speedFb" -> cm.speedFb.value, "description" -> cm.description)
    },
    { v =>
      val obj = v.obj
      obj.get("$type").filterNot(_ == ujson.Null).map(_.str) match
        case None => read[PrimitiveCM](v)
        case Some("CM_V2S") => CM_V2S(Tag(obj("openCmd").str), Tag(obj("closedFb").str),
                                 obj.get("description").map(_.str).getOrElse(""))
        case Some("CM_CV")  => CM_CV(Tag(obj("positionCmd").str), Tag(obj("positionFb").str),
                                 obj.get("description").map(_.str).getOrElse(""))
        case Some("CM_M2S") => CM_M2S(Tag(obj("runCmd").str), Tag(obj("runFb").str),
                                 obj.get("description").map(_.str).getOrElse(""))
        case Some("CM_MFD") => CM_MFD(Tag(obj("speedCmd").str), Tag(obj("speedFb").str),
                                 obj.get("description").map(_.str).getOrElse(""))
        case Some(other)    => throw IllegalArgumentException(s"Unknown ControlModule type: $other")
    }
  )
  // Backward-compat: legacy project files stored command value as {"name":"..."}
  // (a plain ParamRef).  New files use {"$type":"Param","name":"..."} or
  // {"$type":"Literal","v":...}.  The reader accepts both shapes.
  // SIGMA F_0096 — format 24: {"$type":"Ac","cm":"AC-01","output":"flow","otherwise":<Literal or Param>}.
  given ReadWriter[CommandValue] = readwriter[ujson.Value].bimap[CommandValue](writeCommandValue, readCommandValue)

  private def writeCommandValue(v: CommandValue): ujson.Value = v match
    case CommandValue.Literal(x)     => ujson.Obj("$type" -> "Literal", "v" -> x)
    case CommandValue.Param(p)       => ujson.Obj("$type" -> "Param",   "name" -> p.name)
    case CommandValue.Ac(cm, out, w) =>
      ujson.Obj("$type" -> "Ac", "cm" -> cm.value, "output" -> out, "otherwise" -> writeCommandValue(w))

  private def readCommandValue(json: ujson.Value): CommandValue =
    val obj = json.obj
    obj.get("$type").map(_.str) match
      case Some("Literal") => CommandValue.Literal(obj("v").num)
      case Some("Param")   => CommandValue.Param(ParamRef(obj("name").str))
      case Some("Ac")      => readCommandValue(obj("otherwise")) match
        case w: CommandValue.Fixed => CommandValue.Ac(Tag(obj("cm").str), obj("output").str, w)
        case _                     => throw IllegalArgumentException("an advanced controller's 'otherwise' is a literal or a parameter")
      case _               => CommandValue.Param(ParamRef(obj("name").str)) // legacy

  given ReadWriter[Command]          = macroRW
  given ReadWriter[State]            = macroRW
  // EquipmentModule is recursive (contains Vector[EquipmentModule]); lazy prevents circular init.
  implicit lazy val equipmentModuleRW: ReadWriter[EquipmentModule] = macroRW
  given ReadWriter[DeviceStatus]     = macroRW

  given ReadWriter[TransitionTarget] = readwriter[ujson.Value].bimap[TransitionTarget](
    {
      case TransitionTarget.ToSubStatus(name) => ujson.Obj("$type" -> "subStatus",  "name" -> name)
      case TransitionTarget.ToOuterState(key) => ujson.Obj("$type" -> "outerState", "key"  -> key)
      case TransitionTarget.ToPhase(name)     => ujson.Obj("$type" -> "phase",      "name" -> name)
    },
    json =>
      val obj = json.obj
      obj("$type").str match
        case "subStatus"  => TransitionTarget.ToSubStatus(obj("name").str)
        case "outerState" => TransitionTarget.ToOuterState(obj("key").str)
        case "phase"      => TransitionTarget.ToPhase(obj("name").str)
        case t            => throw Exception(s"Unknown TransitionTarget type: $t")
  )

  given ReadWriter[Transition] = macroRW
  given ReadWriter[SubStatus]  = macroRW

  given ReadWriter[PhaseSlot] = readwriter[ujson.Value].bimap[PhaseSlot](
    {
      case PhaseSlot.Flat(assignments) => writeJs(assignments)   // plain array — backward compat
      case PhaseSlot.Machine(subs, trans) =>
        ujson.Obj(
          "$type"       -> ujson.Str("machine"),
          "subStatuses" -> writeJs(subs),
          "transitions" -> writeJs(trans)
        )
    },
    json => json match
      case arr: ujson.Arr => PhaseSlot.Flat(read[Vector[DeviceStatus]](arr))
      case obj: ujson.Obj =>
        obj.obj.get("$type").map(_.str) match
          case Some("machine") =>
            PhaseSlot.Machine(
              read[Vector[SubStatus]](obj("subStatuses")),
              read[Vector[Transition]](obj("transitions"))
            )
          case _ => PhaseSlot.Flat(Vector.empty)
      case _ => PhaseSlot.Flat(Vector.empty)
  )

  given ReadWriter[TimerKind] = readwriter[ujson.Value].bimap[TimerKind](
    {
      case TimerKind.PhaseDuration    => ujson.Obj("kind" -> "PhaseDuration")
      case TimerKind.StateDuration(k) => ujson.Obj("kind" -> "StateDuration", "key" -> k)
      case TimerKind.SubstateDuration => ujson.Obj("kind" -> "SubstateDuration")
    },
    json => json("kind").str match
      case "PhaseDuration"    => TimerKind.PhaseDuration
      case "StateDuration"    => TimerKind.StateDuration(json("key").str)
      case "SubstateDuration" => TimerKind.SubstateDuration
      case other              => throw IllegalArgumentException(s"Unknown TimerKind: $other")
  )
  given ReadWriter[PhaseTimer]       = macroRW
  /** Hand-written since M42.2, to read a pre-v7 phase as well as a current one.
    *
    * v7 stores slots under `slotsByState`; every earlier version stored the seven
    * it had as top-level keys. The decoder accepts both, exactly as it accepts the
    * pre-M36 `binding` alongside `ioMap` — and for a sharper reason: `slotsByState`
    * has no default, so without this an unmigrated project would either fail to
    * open or, if given one, open with **every phase silently empty**. Losing the
    * logic quietly is the one outcome a format bump exists to prevent.
    *
    * Writing is always the current shape; this is a migration aid, not a format. */
  private val LegacySlotKeys =
    Vector("execute", "aborting", "resetting", "starting", "completing", "holding", "held")

  given ReadWriter[Phase] = readwriter[ujson.Value].bimap[Phase](
    ph =>
      ujson.Obj(
        "name"         -> ph.name,
        "slotsByState" -> ujson.Obj.from(ph.slotsByState.toVector.map((k, s) => k -> writeJs(s))),
        "timers"       -> writeJs(ph.timers),
        "parameters"   -> writeJs(ph.parameters)
      ),
    json =>
      val obj    = json.obj
      val nested = obj.get("slotsByState").map(_.obj.toVector.map((k, v) => k -> read[PhaseSlot](v)))
      val legacy = LegacySlotKeys.flatMap(k => obj.get(k).map(v => k -> read[PhaseSlot](v)))
      val slots  = nested.getOrElse(legacy).toMap.filterNot((_, s) => Phase.isEmpty(s))
      Phase(
        name         = obj("name").str,
        slotsByState = slots,
        timers       = obj.get("timers").fold(Vector.empty)(read[Vector[PhaseTimer]](_)),
        parameters   = obj.get("parameters").fold(Vector.empty)(read[Vector[Parameter]](_))
      )
  )
  // M38.6 — scenarios travel with the project.
  given ReadWriter[ScenarioInjection]   = macroRW
  given ReadWriter[ScenarioExpectation] = macroRW
  given ReadWriter[ScenarioStart]       = macroRW   // SIGMA F_0047
  given ReadWriter[Scenario]            = macroRW
  given ReadWriter[UnitMode]            = macroRW
  given ReadWriter[Phases]           = macroRW
  given ReadWriter[ConditionCatalog] = readwriter[ujson.Value].bimap[ConditionCatalog](
    c => ujson.Obj("byName" -> writeJs(c.byName), "order" -> writeJs(c.order)),
    json =>
      val obj    = json.obj
      val byName = read[Map[String, Condition]](obj("byName"))
      val order  = obj.get("order").fold(Vector.empty[String])(read[Vector[String]](_))
      // F_0029 — a name listed twice made the condition two, and one of no condition was passed over.
      order.diff(order.distinct).headOption.foreach(n =>
        throw IllegalArgumentException(s"the conditions' order lists '$n' twice"))
      order.find(!byName.contains(_)).foreach(n =>
        throw IllegalArgumentException(s"the conditions' order lists '$n', which is not one of them"))
      ConditionCatalog(byName, order)
  )
  // ── Interfaces on unit classes (SIGMA F_0062) — before the class and unit codecs that hold them ──
  given ReadWriter[Protocol] =
    summon[ReadWriter[String]].bimap(_.toString, Protocol.valueOf)
  given ReadWriter[Initiator] =   // SIGMA F_0061
    summon[ReadWriter[String]].bimap(_.toString, Initiator.valueOf)
  given ReadWriter[WordOrder] =   // SIGMA F_0061
    summon[ReadWriter[String]].bimap(_.toString, WordOrder.valueOf)
  given ReadWriter[ClassMember] = readwriter[ujson.Value].bimap[ClassMember](
    {
      case ClassMember.WholeUnit       => ujson.Obj("$type" -> "wholeUnit")
      case ClassMember.OfSlot(p)       => ujson.Obj("$type" -> "slot", "path" -> p)
      case ClassMember.OfSlotTag(p, t) => ujson.Obj("$type" -> "slotTag", "path" -> p, "tag" -> t)
    },
    json =>
      val obj = json.obj
      obj("$type").str match
        case "wholeUnit" => ClassMember.WholeUnit
        case "slot"      => ClassMember.OfSlot(obj("path").str)
        case "slotTag"   => ClassMember.OfSlotTag(obj("path").str, obj("tag").str)
        case t           => throw Exception(s"Unknown ClassMember type: $t")
  )
  given ReadWriter[ClassInterface]   = macroRW
  given ReadWriter[InterfaceBinding] = macroRW

  // ── Class / instance model (M18) ─────────────────────────────────────────
  // All plain case classes — macroRW.  Defaulted fields (CmShape.description /
  // interlock, empty collections) are omitted when equal to their default and
  // restored on read, which keeps class-bound projects compact and legacy files
  // (no "classRef"/"emBindings"/"classes") reading cleanly.
  given ReadWriter[CmShape]      = macroRW
  given ReadWriter[EmClass]      = macroRW
  given ReadWriter[EmSlot]       = macroRW
  given ReadWriter[UnitClass]    = macroRW
  given ReadWriter[EmBinding]    = macroRW
  given ReadWriter[UnitSlot]     = macroRW
  given ReadWriter[CellClass]    = macroRW
  given ReadWriter[ClassCatalog] = macroRW

  given ReadWriter[ProcessUnit]      = macroRW
  given ReadWriter[ProcessCell]      = macroRW

  // ── IoMap ──────────────────────────────────────────────────────────────
  // Tag and IOAddress are opaque Strings; encode entries as a plain JSON object
  // {"tag": "ioAddress", ...} so the file is human-readable and diffable.
  //
  // Two shapes, and the flat one is the point (M36.4). `unchecked` is almost
  // always empty, and forcing every project to carry
  // `{"entries": {...}, "unchecked": []}` would trade the readability this
  // encoding was chosen for against a field nobody is using. So: a bare object
  // of tag → address when nothing is exempt, and the explicit form only when
  // something is. Both are read, so neither shape is a version concern.
  given ReadWriter[IoMap] =
    readwriter[ujson.Value].bimap[IoMap](
      m =>
        val entries = ujson.Obj.from(m.entries.map { (k, v) => k.value -> ujson.Str(v.value) })
        if m.unchecked.isEmpty then entries
        else ujson.Obj(
          "entries"   -> entries,
          "unchecked" -> ujson.Arr.from(m.unchecked.toVector.map(_.value).sorted.map(ujson.Str(_)))
        )
      ,
      json =>
        val obj = json.obj
        // The explicit form is recognised by its two keys. A flat map could only
        // collide with it by having a tag literally called `entries` *and* one
        // called `unchecked`, with the first holding an object rather than a
        // string — which is not an address, so it could not have been written.
        if obj.contains("entries") && obj.contains("unchecked") then
          IoMap(
            entries   = obj("entries").obj.map { (k, v) => Tag(k) -> IOAddress(v.str) }.toMap,
            unchecked = obj("unchecked").arr.map(v => Tag(v.str)).toSet
          )
        else IoMap(obj.map { (k, v) => Tag(k) -> IOAddress(v.str) }.toMap)
    )

  // SIGMA F_0143 — one IoMap per controller, under its name, in name order.
  given ReadWriter[IoMaps] =
    readwriter[ujson.Value].bimap[IoMaps](
      m => ujson.Obj.from(m.byController.toVector.sortBy(_._1).map((c, x) => c -> writeJs(x))),
      json => IoMaps(json.obj.map((c, v) => c -> read[IoMap](v)).toMap)
    )

  // ── Platform config ───────────────────────────────────────────────────────
  // Simple case classes for the three platform targets — no optional fields,
  // so macroRW is fine.
  given ReadWriter[PlcConfig]   = macroRW
  given ReadWriter[ScadaConfig] = macroRW
  given ReadWriter[OpcConfig]   = macroRW
  // SIGMA F_0109 — by its wire name, as the XML writes it.
  given ReadWriter[OpcUaIdentity] = readwriter[String].bimap[OpcUaIdentity](_.wire, w =>
    OpcUaIdentity.parse(w).fold(e => throw IllegalArgumentException(e), i => i))
  given ReadWriter[Connection]  = macroRW   // SIGMA F_0056
  given ReadWriter[Controller]  = macroRW   // SIGMA F_0048

  // ── Interfaces (SIGMA F_0056) ─────────────────────────────────────────────────────────
  given ReadWriter[MemberSelection] = readwriter[ujson.Value].bimap[MemberSelection](
    {
      case MemberSelection.OfUnit(c, u)   => ujson.Obj("$type" -> "unit", "cell" -> c, "unit" -> u)
      case MemberSelection.OfEm(c, u, em) => ujson.Obj("$type" -> "em", "cell" -> c, "unit" -> u, "em" -> em)
      case MemberSelection.OfSignal(t)    => ujson.Obj("$type" -> "signal", "tag" -> t.value)
    },
    json =>
      val obj = json.obj
      obj("$type").str match
        case "unit"   => MemberSelection.OfUnit(obj("cell").str, obj("unit").str)
        case "em"     => MemberSelection.OfEm(obj("cell").str, obj("unit").str, obj("em").str)
        case "signal" => MemberSelection.OfSignal(Tag(obj("tag").str))
        case t        => throw Exception(s"Unknown MemberSelection type: $t")
  )

  given ReadWriter[Interface] = macroRW

  // ── Interfaces to devices (SIGMA F_0063) ──
  given ReadWriter[Role] =
    summon[ReadWriter[String]].bimap(_.toString, Role.valueOf)
  given ReadWriter[DeviceDirection] =
    summon[ReadWriter[String]].bimap(_.toString, DeviceDirection.valueOf)
  given ReadWriter[DeviceEnd]       = macroRW
  given ReadWriter[DevicePoint]     = macroRW
  given ReadWriter[DeviceInterface] = macroRW

  // Hand-written bimap so each sub-config is always present in the JSON output
  // (null when None), consistent with the project-level optional-field convention.
  // Use `.get` when reading so that a missing key (files from older releases that
  // pre-date this field) defaults to None rather than throwing.
  given ReadWriter[PlatformConfig] = readwriter[ujson.Value].bimap[PlatformConfig](
    p => ujson.Obj(
      "plc"   -> p.plc.fold[ujson.Value](ujson.Null)(writeJs(_)),
      "scada" -> p.scada.fold[ujson.Value](ujson.Null)(writeJs(_)),
      "opc"   -> p.opc.fold[ujson.Value](ujson.Null)(writeJs(_))
    ),
    json => PlatformConfig(
      plc   = json.obj.get("plc").filterNot(_ == ujson.Null).map(read[PlcConfig](_)),
      scada = json.obj.get("scada").filterNot(_ == ujson.Null).map(read[ScadaConfig](_)),
      opc   = json.obj.get("opc").filterNot(_ == ujson.Null).map(read[OpcConfig](_))
    )
  )

  // ── Project envelope ─────────────────────────────────────────────────────
  // Hand-written instead of macroRW so that every field is always present in
  // the JSON output, even when its value equals the case-class default.
  // macroRW omits fields matching their defaults, which is wrong for
  // sigmaFormatVersion (version 1 must be explicit) and optional fields (null
  // is meaningful and aids migration detection).
  given ReadWriter[SigmaProject] = readwriter[ujson.Value].bimap[SigmaProject](
    p => ujson.Obj(
      "sigmaFormatVersion" -> ujson.Num(p.sigmaFormatVersion),
      "sigmaVersion"       -> ujson.Str(p.sigmaVersion),
      "cells"              -> writeJs(p.cells),
      "classes"            -> writeJs(p.classes),
      "platform"           -> p.platform.fold[ujson.Value](ujson.Null)(writeJs(_)),
      "ioMap"              -> p.ioMap.fold[ujson.Value](ujson.Null)(writeJs(_)),
      "scenarios"          -> writeJs(p.scenarios),
      // SIGMA F_0057 — never written before: a project's own modes were lost on every save.
      "modes"              -> writeJs(p.modes),
      "controllers"        -> writeJs(p.controllers),  // SIGMA F_0048
      "interfaces"         -> writeJs(p.interfaces),   // SIGMA F_0056
      "deviceInterfaces"   -> writeJs(p.deviceInterfaces),  // SIGMA F_0063
      "acas"               -> writeJs(p.acas)               // SIGMA F_0095
    ),
    json => SigmaProject(
      sigmaFormatVersion = json("sigmaFormatVersion").num.toInt,
      sigmaVersion       = json("sigmaVersion").str,
      cells              = read[Vector[ProcessCell]](json("cells")),
      // `classes` is absent in pre-M18 files → default to the empty catalog.
      classes            = json.obj.get("classes")
                             .filterNot(_ == ujson.Null)
                             .fold(ClassCatalog.empty)(c => read[ClassCatalog](c)),
      platform           = json.obj.get("platform")
                             .filterNot(_ == ujson.Null)
                             .map(p => read[PlatformConfig](p)),
      // `ioMap` was called `binding` before format version 3 (M36.1). Both keys
      // are read, and the old one is *not* a migration concern: a v2 file that
      // has never been through `Migration` must still open, so the decoder is
      // lenient here and `Migration` V2→V3 handles the on-disk rename separately.
      // SIGMA F_0143 — before format version 25 one map held one address per tag: placed on its
      // controllers here as the V24→V25 migration places it.
      ioMap              = json.obj.get("ioMap").orElse(json.obj.get("binding"))
                             .filterNot(_ == ujson.Null)
                             .map(b =>
                               if json("sigmaFormatVersion").num.toInt < 25 then
                                 IoMaps.distribute(read[Vector[ProcessCell]](json("cells")), read[IoMap](b))
                               else read[IoMaps](b)),
      // Absent in pre-M38.6 files → no scenarios, which is also what a v4
      // document means. **This codec is hand-written, so a field added to
      // `SigmaProject` is silently dropped until it is listed here** — that is
      // how `scenarios` was lost on its first run, caught only by a round-trip
      // assertion in the exit criterion.
      scenarios          = json.obj.get("scenarios")
                             .filterNot(_ == ujson.Null)
                             .fold(Vector.empty[Scenario])(s => read[Vector[Scenario]](s)),
      // SIGMA F_0057 — absent from every file written before the fix: the standard modes,
      // which is what those files ran in once reopened anyway.
      modes              = json.obj.get("modes")
                             .filterNot(_ == ujson.Null)
                             .fold(UnitMode.standard)(m => read[Vector[UnitMode]](m)),
      controllers        = json.obj.get("controllers")
                             .filterNot(_ == ujson.Null)
                             .fold(Vector.empty[Controller])(c => read[Vector[Controller]](c)),
      interfaces         = json.obj.get("interfaces")
                             .filterNot(_ == ujson.Null)
                             .fold(Vector.empty[Interface])(i => read[Vector[Interface]](i)),
      deviceInterfaces   = json.obj.get("deviceInterfaces")
                             .filterNot(_ == ujson.Null)
                             .fold(Vector.empty[DeviceInterface])(d => read[Vector[DeviceInterface]](d)),
      acas               = json.obj.get("acas")
                             .filterNot(_ == ujson.Null)
                             .fold(Vector.empty[AcaInstance])(a => read[Vector[AcaInstance]](a))
    )
  )
