package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.*
import scala.xml.*

/** XML encode/decode for [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]] using `scala-xml`.
  *
  * Schema root: `<SigmaProject sigmaFormatVersion="1" sigmaVersion="…">` with
  * nested `<cells>`, `<cell>`, `<units>`, `<unit>`, `<conditions>`,
  * `<equipment>`, `<em>`, `<controlModules>`, `<phases>`, and `<ioMap>`.
  *
  * This codec is parallel to the JSON codec in [[Codecs]]: same model, different
  * wire format.  The `sigmaFormatVersion` attribute gates incompatible schema
  * changes using the same [[it.grypho.scala.sigma.persistence.SigmaProject.CurrentFormatVersion SigmaProject.CurrentFormatVersion]] constant.
  *
  * Use [[it.grypho.scala.sigma.persistence.SigmaProject.encodeXml SigmaProject.encodeXml]] and [[it.grypho.scala.sigma.persistence.SigmaProject.decodeXml SigmaProject.decodeXml]] as the
  * primary entry points.
  */
object XmlCodecs:

  /** Serialize `project` to an XML string.
    *
    * @param project the project to encode
    * @param indent  spaces per indentation level; `0` (default `2`) produces compact output
    */
  def encodeXml(project: SigmaProject, indent: Int = 2): String =
    val elem = encodeProject(project)
    if indent <= 0 then Utility.trim(elem).toString()
    else new PrettyPrinter(Int.MaxValue, indent).format(elem)

  /** Deserialize an XML string to a [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]].
    *
    * Checks `sigmaFormatVersion` before deserializing, mirroring the JSON codec.
    *
    * @return `Right` on success; `Left` with a [[DecodeError]] on any failure — never throws
    */
  def decodeXml(xml: String): Either[DecodeError, SigmaProject] =
    // SIGMA F_0147 — the walks below recurse a level at a time; a document too deep is refused first.
    Nesting.check(xml, xml = true).left.map(DecodeError.ParseError(_)).flatMap(_ => decodeXmlBounded(xml))
      .flatMap(SigmaProject.finite)

  private def decodeXmlBounded(xml: String): Either[DecodeError, SigmaProject] =
    try
      val root = SafeXml.loadString(xml)
      val fvText = (root \ "@sigmaFormatVersion").text
      if fvText.isEmpty then
        return Left(DecodeError.ParseError("missing sigmaFormatVersion attribute"))
      val fv = fvText.toInt
      if !SigmaProject.isVersionSupported(fv) then Left(DecodeError.UnsupportedVersion(fv))
      else Right(decodeProject(root))
    catch
      case e: Exception => Left(DecodeError.ParseError(e.getMessage))

  // ── Encode ──────────────────────────────────────────────────────────────────

  private def encodeProject(p: SigmaProject): Elem =
    val classesNode: NodeSeq =
      if p.classes == ClassCatalog.empty then NodeSeq.Empty
      else encodeClasses(p.classes)
    <SigmaProject sigmaFormatVersion={p.sigmaFormatVersion.toString} sigmaVersion={p.sigmaVersion}>
      <cells>{p.cells.map(encodeCell)}</cells>
      {classesNode}
      {p.platform.map(encodePlatform).getOrElse(NodeSeq.Empty)}
      {p.ioMap.map(encodeIoMaps).getOrElse(NodeSeq.Empty)}
      {if p.scenarios.isEmpty then NodeSeq.Empty
       else <scenarios>{p.scenarios.map(encodeScenario)}</scenarios>}
      {if p.modes == UnitMode.standard then NodeSeq.Empty
       else <modes>{p.modes.map(encodeMode)}</modes>}
      {if p.controllers.isEmpty then NodeSeq.Empty
       else <controllers>{p.controllers.map(encodeController)}</controllers>}
      {if p.interfaces.isEmpty then NodeSeq.Empty
       else <interfaces>{p.interfaces.map(encodeInterface)}</interfaces>}
      {if p.deviceInterfaces.isEmpty then NodeSeq.Empty
       else <deviceInterfaces>{p.deviceInterfaces.map(encodeDeviceInterface)}</deviceInterfaces>}
      {if p.acas.isEmpty then NodeSeq.Empty
       else <acas>{p.acas.map(a => <aca name={a.name} description={a.description}/>)}</acas>}
    </SigmaProject>

  /** SIGMA F_0063 — an interface to a device outside the project: its controller, the device end,
    * the mechanism and the controller's role, timing, heartbeat, and its points in order. */
  private def encodeDeviceInterface(d: DeviceInterface): Elem =
    def num(o: Option[Int]) = o.map(n => Text(n.toString))
    def str(o: Option[String]) = o.map(Text(_))
    val e = d.device
    <deviceInterface name={d.name} controller={d.controller} direction={d.direction.toString}
                     protocol={d.protocol.toString} plcRole={d.plcRole.toString}
                     updatePeriodMs={d.updatePeriodMs.toString} timeoutS={d.timeoutS.toString}
                     heartbeat={str(d.heartbeat)} wordOrder={d.wordOrder.toString}>
      <device id={e.id} address={e.address} port={num(e.port)} unitId={num(e.unitId)} endpoint={str(e.endpoint)}
              namespaceUri={str(e.namespaceUri)} dbNumber={num(e.dbNumber)} rack={num(e.rack)} slot={num(e.slot)}
              connectionId={num(e.connectionId)}/>
      {d.points.map(pt => <point name={pt.name} analog={pt.analog.toString} at={str(pt.at)}/>)}
    </deviceInterface>

  /** SIGMA F_0057 — the project's modes, written only when they are not the standard three, so a
    * project that never declared its own writes the XML it always did. States are sorted:
    * a set has no order, and an unchanged project must write identical XML. */
  private def encodeMode(m: UnitMode): Elem =
    <mode name={m.name} number={m.number.toString}>
      {m.states.toVector.sorted.map(s => <state key={s}/>)}
      {m.commandGuards.toVector.sortBy(_._1).map((c, r) => <guard command={c} condition={r.name}/>)}
    </mode>

  /** SIGMA F_0048 — a controller, with its own PLC when it has one; SIGMA F_0056 — its ID, and its
    * connection when it has any, so a controller without either writes the XML it did. */
  private def encodeController(c: Controller): Elem =
    val bare = <controller name={c.name} brand={c.plc.map(p => Text(p.brand))}
                           address={c.plc.map(p => Text(p.address))} id={c.id.map(Text(_))}/>
    if c.conn == Connection() then bare
    else
      def num(o: Option[Int]) = o.map(n => Text(n.toString))
      def str(o: Option[String]) = o.map(Text(_))
      bare.copy(minimizeEmpty = false, child =
        <connection rack={num(c.conn.rack)} slot={num(c.conn.slot)}
                    putGetLimitBytes={num(c.conn.putGetLimitBytes)} interfaceDbBase={num(c.conn.interfaceDbBase)}
                    modbusPort={num(c.conn.modbusPort)} modbusUnitId={num(c.conn.modbusUnitId)}
                    registerBase={num(c.conn.registerBase)} opcUaEndpoint={str(c.conn.opcUaEndpoint)}
                    opcUaNamespaceUri={str(c.conn.opcUaNamespaceUri)} opcUaDevice={str(c.conn.opcUaDevice)}
                    opcUaSecurityPolicy={str(c.conn.opcUaSecurityPolicy)} opcUaSecurityMode={str(c.conn.opcUaSecurityMode)}
                    opcUaIdentity={str(c.conn.opcUaIdentity.map(_.wire))} opcUaUser={str(c.conn.opcUaUser)}>
          {c.conn.connectionIds.toVector.sortBy(_._1).map((p, id) => <connectionId partner={p} id={id.toString}/>)}
        </connection>)

  /** SIGMA F_0056 — an interface: its ends, protocol and timing, and the selections it was built
    * from, in order. */
  private def encodeInterface(i: Interface): Elem =
    <interface name={i.name} producer={i.producer} protocol={i.protocol.toString}
               updatePeriodMs={i.updatePeriodMs.toString} heartbeatS={i.heartbeatS.toString}
               initiator={i.initiator.toString} wordOrder={i.wordOrder.toString}>
      {i.consumers.map(c => <consumer name={c}/>)}
      {i.selections.map {
        case MemberSelection.OfUnit(c, u)   => <unit cell={c} unit={u}/>
        case MemberSelection.OfEm(c, u, em) => <em cell={c} unit={u} path={em}/>
        case MemberSelection.OfSignal(t)    => <signal tag={t.value}/>
      }}
    </interface>

  /** `e` with a `controller` attribute when `c` names one (SIGMA F_0048). */
  private def withController(e: Elem, c: Option[String]): Elem =
    c.fold(e)(name => e % scala.xml.Attribute(None, "controller", Text(name), scala.xml.Null))

  /** M38.6. Omitted entirely when there are none, so a project without
    * scenarios produces the XML it always did. */
  private def encodeScenario(s: Scenario): Elem =
    <scenario name={s.name} cell={s.cell} ticks={s.ticks.toString}>
      {s.starts.map(st => <start unit={st.unit} phase={st.phase}/>)}
      {s.injections.map(i => <inject tick={i.tick.toString} tag={i.tag.value} value={i.value.toString}/>)}
      {s.expectations.map { e =>
        // An absent attribute is omitted rather than written empty (scala-xml drops a None).
        <expect tick={e.tick.toString} outerState={e.outerState}
                subStatus={e.subStatus.map(scala.xml.Text(_))} unit={e.unit.map(scala.xml.Text(_))}/>
      }}
    </scenario>

  private def encodeCell(c: ProcessCell): Elem = withController(encodeCellBody(c), c.controller)

  private def encodeCellBody(c: ProcessCell): Elem =
    c.classRef match
      case Some(className) =>
        <cell name={c.name} role={c.role} classRef={className}>
          <units>{c.units.map(encodeUnit)}</units>
        </cell>
      case None =>
        <cell name={c.name} role={c.role}>
          <units>{c.units.map(encodeUnit)}</units>
        </cell>

  private def encodeUnit(u: ProcessUnit): Elem = withController(encodeUnitBody(u), u.controller)

  private def encodeUnitBody(u: ProcessUnit): Elem =
    u.classRef match
      case Some(className) =>
        <unit id={u.id} role={u.role} classRef={className}>
          <emBindings>{u.emBindings.map(encodeEmBinding)}</emBindings>
          {if u.interfaceBindings.isEmpty then NodeSeq.Empty
           else <interfaceBindings>{u.interfaceBindings.map(encodeInterfaceBinding)}</interfaceBindings>}
        </unit>
      case None =>
        <unit id={u.id} role={u.role}>
          <conditions>{u.conditions.orderedEntries.map { case (n, c) => encodeCondition(n, c) }}</conditions>
          <equipment>{u.equipmentModules.map(encodeEm)}</equipment>
          <phases kind={u.phases.kind.toString}>{u.phases.phases.map(encodePhase)}</phases>
        </unit>

  private def encodeCondition(name: String, cond: Condition): Elem = cond match
    case Condition.Clock(Duration(ms)) =>
      <condition name={name} type="Clock" periodMs={ms.toString}/>
    case Condition.Status(tag) =>
      <condition name={name} type="Status" tag={tag.value}/>
    case Condition.OverThreshold(tag, threshold) =>
      encodeThresholdCondition(name, "OverThreshold", tag, threshold)
    case Condition.BelowThreshold(tag, threshold) =>
      encodeThresholdCondition(name, "BelowThreshold", tag, threshold)
    case Condition.SquareWave(Duration(ms), dc) =>
      <condition name={name} type="SquareWave" periodMs={ms.toString} dutyCycle={dc.toString}/>
    case Condition.PeriodicPulse(Duration(ms)) =>
      <condition name={name} type="PeriodicPulse" periodMs={ms.toString}/>
    case Condition.Negate(inner) =>
      <condition name={name} type="Negate">{encodeAnon(inner)}</condition>
    case Condition.And(l, r) =>
      <condition name={name} type="And">{encodeAnon(l)}{encodeAnon(r)}</condition>
    case Condition.Or(l, r) =>
      <condition name={name} type="Or">{encodeAnon(l)}{encodeAnon(r)}</condition>
    case Condition.Xor(l, r) =>
      <condition name={name} type="Xor">{encodeAnon(l)}{encodeAnon(r)}</condition>
    case Condition.TimerOver(ref, threshold) =>
      encodeThresholdTimerCondition(name, ref, threshold)
    // M35.2 — `target`, not `name`: the element already carries the entry's own
    // name, and two attributes called `name` meaning different things is how a
    // schema becomes unreadable.
    case Condition.Ref(target) =>
      <condition name={name} type="Ref" target={target}/>
    // SIGMA F_0101
    case Condition.CmFault(tag, member) =>
      <condition name={name} type="CmFault" tag={tag.value} member={member}/>
    case Condition.CommLost(iface) =>
      <condition name={name} type="CommLost" interface={iface}/>

  private def encodeAnon(cond: Condition): Elem = cond match
    case Condition.Clock(Duration(ms)) =>
      <cond type="Clock" periodMs={ms.toString}/>
    case Condition.Status(tag) =>
      <cond type="Status" tag={tag.value}/>
    case Condition.OverThreshold(tag, t) =>
      encodeAnonThreshold("OverThreshold", tag, t)
    case Condition.BelowThreshold(tag, t) =>
      encodeAnonThreshold("BelowThreshold", tag, t)
    case Condition.SquareWave(Duration(ms), dc) =>
      <cond type="SquareWave" periodMs={ms.toString} dutyCycle={dc.toString}/>
    case Condition.PeriodicPulse(Duration(ms)) =>
      <cond type="PeriodicPulse" periodMs={ms.toString}/>
    case Condition.Negate(inner) =>
      <cond type="Negate">{encodeAnon(inner)}</cond>
    case Condition.And(l, r) =>
      <cond type="And">{encodeAnon(l)}{encodeAnon(r)}</cond>
    case Condition.Or(l, r) =>
      <cond type="Or">{encodeAnon(l)}{encodeAnon(r)}</cond>
    case Condition.Xor(l, r) =>
      <cond type="Xor">{encodeAnon(l)}{encodeAnon(r)}</cond>
    case Condition.TimerOver(ref, threshold) =>
      encodeAnonTimerCondition(ref, threshold)
    case Condition.Ref(target) =>
      <cond type="Ref" target={target}/>
    case Condition.CmFault(tag, member) =>
      <cond type="CmFault" tag={tag.value} member={member}/>
    case Condition.CommLost(iface) =>
      <cond type="CommLost" interface={iface}/>

  private def encodeThresholdCondition(name: String, tpe: String, tag: Tag, t: Threshold): Elem =
    t match
      case Threshold.Literal(v) =>
        <condition name={name} type={tpe} tag={tag.value} thresholdKind="literal" thresholdValue={v.toString}/>
      case Threshold.Param(ParamRef(p)) =>
        <condition name={name} type={tpe} tag={tag.value} thresholdKind="param" thresholdParam={p}/>

  private def encodeAnonThreshold(tpe: String, tag: Tag, t: Threshold): Elem =
    t match
      case Threshold.Literal(v) =>
        <cond type={tpe} tag={tag.value} thresholdKind="literal" thresholdValue={v.toString}/>
      case Threshold.Param(ParamRef(p)) =>
        <cond type={tpe} tag={tag.value} thresholdKind="param" thresholdParam={p}/>

  private def encodeThresholdTimerCondition(name: String, timerRef: String, t: Threshold): Elem =
    t match
      case Threshold.Literal(v) =>
        <condition name={name} type="TimerOver" timerRef={timerRef} thresholdKind="literal" thresholdValue={v.toString}/>
      case Threshold.Param(ParamRef(p)) =>
        <condition name={name} type="TimerOver" timerRef={timerRef} thresholdKind="param" thresholdParam={p}/>

  private def encodeAnonTimerCondition(timerRef: String, t: Threshold): Elem =
    t match
      case Threshold.Literal(v) =>
        <cond type="TimerOver" timerRef={timerRef} thresholdKind="literal" thresholdValue={v.toString}/>
      case Threshold.Param(ParamRef(p)) =>
        <cond type="TimerOver" timerRef={timerRef} thresholdKind="param" thresholdParam={p}/>

  /** A class-bound EM (M40.1) carries only its wiring, exactly as a class-bound unit
    * does; a standalone one is encoded as before, so v5 output is unchanged. */
  private def encodeEm(em: EquipmentModule): Elem =
    em.classRef match
      case Some(className) =>
        <em id={em.id} role={em.role} classRef={className}>
          <tagBindings>{encodeTagBindings(em.tagBindings)}</tagBindings>
          <paramOverrides>{encodeParamOverrides(em.paramOverrides)}</paramOverrides>
          {if em.innerBindings.isEmpty then NodeSeq.Empty else <innerBindings>{em.innerBindings.map(encodeEmBinding)}</innerBindings>}
        </em>
      case None =>
        <em id={em.id} role={em.role}>
          <parameters>{em.parameters.map(encodeParameter)}</parameters>
          <controlModules>{em.controlModules.map(encodeCm)}</controlModules>
          <states>{em.states.map(encodeState)}</states>
          {if em.equipmentModules.isEmpty then NodeSeq.Empty else <equipmentModules>{em.equipmentModules.map(encodeEm)}</equipmentModules>}
        </em>

  /** `initial` only when authored, so a document with none re-encodes byte-identically (SIGMA F_0004);
    * likewise `kind` only when not `Real`, and `initialText` only when authored (SIGMA F_0014). */
  private def encodeParameter(p: Parameter): Elem =
    def attr(e: Elem, name: String, value: String) = e % scala.xml.Attribute(None, name, scala.xml.Text(value), scala.xml.Null)
    val base     = <parameter name={p.name} unit={p.unit} min={p.min.toString} max={p.max.toString}/>
    val withInit = p.initial.fold(base)(v => attr(base, "initial", v.toString))
    val withKind = if p.kind == ParameterKind.Real then withInit else attr(withInit, "kind", p.kind.toString)
    p.initialText.fold(withKind)(attr(withKind, "initialText", _))

  private def encodeCm(cm: ControlModule): Elem = cm match
    case pcm: PrimitiveCM =>
      <cm type={pcm.cmType.toString} tag={pcm.tag.value} description={pcm.description} interlock={pcm.interlock.name}>
        {if pcm.configParams.isEmpty then NodeSeq.Empty else <configParams>{pcm.configParams.toSeq.sortBy(_._1).map { (k, v) => <param name={k} value={v.toString}/> }}</configParams>}{encodeConfigText(pcm.configText)}{pcm.ac.fold(NodeSeq.Empty)(encodeAc)}
      </cm>
    case CM_V2S(openCmd, closedFb, desc) =>
      <cm type="CM_V2S" openCmd={openCmd.value} closedFb={closedFb.value} description={desc}/>
    case CM_CV(positionCmd, positionFb, desc) =>
      <cm type="CM_CV" positionCmd={positionCmd.value} positionFb={positionFb.value} description={desc}/>
    case CM_M2S(runCmd, runFb, desc) =>
      <cm type="CM_M2S" runCmd={runCmd.value} runFb={runFb.value} description={desc}/>
    case CM_MFD(speedCmd, speedFb, desc) =>
      <cm type="CM_MFD" speedCmd={speedCmd.value} speedFb={speedFb.value} description={desc}/>

  private def encodeState(st: State): Elem =
    <state name={st.name}>{st.commands.map(encodeCommand)}{st.children.map(c => encodeDevice(c).copy(label = "child"))}</state>

  private def encodeCommand(cmd: Command): Elem =
    val valueNode = cmd.value match
      case None                          => NodeSeq.Empty
      case Some(CommandValue.Param(p))   => <value name={p.name}/>
      case Some(CommandValue.Literal(v)) => <value literal={v.toString}/>
      // SIGMA F_0096 — format 24: the controller and its output beside the fallback.
      case Some(CommandValue.Ac(cm, out, CommandValue.Param(p)))   => <value controller={cm.value} output={out} name={p.name}/>
      case Some(CommandValue.Ac(cm, out, CommandValue.Literal(v))) => <value controller={cm.value} output={out} literal={v.toString}/>
    val guardNodes = cmd.guards.map(g => <guard name={g.name}/>)
    <command target={cmd.target.tag.value} action={cmd.action}>
      {valueNode}{guardNodes}
    </command>

  // An element or attribute whose name is computed cannot be an XML literal, and
  // scala-xml's constructors take `null` as their documented "no prefix". These
  // two helpers are the only place SIGMA writes that null (SIGMA F_0021).
  private def elem(label: String, attrs: MetaData, children: scala.xml.Node*): Elem =
    Elem(null, label, attrs, TopScope, false, children*) // null-ok: scala-xml "no prefix"
  private def attr(key: String, value: String, next: MetaData = Null): MetaData =
    Attribute(null, key, value, next) // null-ok: scala-xml "no prefix"

  private def encodePhaseSlot(label: String, slot: PhaseSlot): NodeSeq =
    slot match
      case PhaseSlot.Flat(devs) =>
        if devs.isEmpty then NodeSeq.Empty
        else elem(label, Null, devs.map(encodeDevice)*)
      case PhaseSlot.Machine(subs, trans) =>
        val subNodes: NodeSeq = subs.map(ss => elem("subStatus", attr("name", ss.name), ss.assignments.map(encodeDevice)*))
        val transNodes: NodeSeq = trans.map { t =>
          val targetAttr = t.target match
            case TransitionTarget.ToSubStatus(n)  => attr("toSubStatus", n)
            case TransitionTarget.ToOuterState(k) => attr("toOuterState", k)
            case TransitionTarget.ToPhase(n)      => attr("toPhase", n)
          elem("transition", attr("condition", t.condition.name, targetAttr))
        }
        elem(label, Null, elem("machine", Null, (subNodes ++ transNodes)*))

  /** One element per outer state that has content, in PLC order (M42.3).
    *
    * The XML was already keyed by state name, so widening from seven states to
    * seventeen changed no element's shape — an old document's `<execute>` still
    * reads as `<execute>`. `encodePhaseSlot` omits an empty `Flat` slot, so a
    * phase that authors three states still writes three elements. */
  private def encodePhase(ph: Phase): Elem =
    val blockNodes: NodeSeq =
      OuterStateRegistry.all.foldLeft(NodeSeq.Empty: NodeSeq): (acc, s) =>
        acc ++ encodePhaseSlot(s.key, ph.slot(s.key))
    <phase name={ph.name}>
      {blockNodes}
      {if ph.timers.isEmpty then NodeSeq.Empty else <timers>{ph.timers.map(encodeTimer)}</timers>}
      {if ph.parameters.isEmpty then NodeSeq.Empty else <parameters>{ph.parameters.map(encodeParameter)}</parameters>}
    </phase>

  private def encodeTimer(t: PhaseTimer): Elem =
    t.kind match
      case TimerKind.PhaseDuration    => <timer name={t.name} kind="PhaseDuration"/>
      case TimerKind.StateDuration(k) => <timer name={t.name} kind="StateDuration" stateKey={k}/>
      case TimerKind.SubstateDuration => <timer name={t.name} kind="SubstateDuration"/>

  private def encodeDevice(ds: DeviceStatus): Elem =
    // M37: the wiring rides on the assignment it qualifies, sorted so an
    // unchanged project re-encodes byte-identically. Omitted entirely when empty,
    // so a project that uses no phase parameters produces the XML it always did.
    if ds.params.isEmpty then <device em={ds.device.id} state={ds.status.name}/>
    else
      <device em={ds.device.id} state={ds.status.name}>
        {ds.params.toSeq.sortBy(_._1).map { case (from, to) => <param from={from} to={to}/> }}
      </device>

  /** SIGMA F_0143 — a `<controller name=…>` per controller, each holding its entries. */
  private[persistence] def encodeIoMaps(ms: IoMaps): Elem =
    <ioMap>{ms.byController.toSeq.sortBy(_._1).map { case (c, b) =>
      <controller name={c}>{ioEntries(b)}</controller>
    }}</ioMap>

  private def ioEntries(b: IoMap): Seq[Elem] =
    // `unchecked` rides on the entry it applies to rather than as a sibling list:
    // XML has a natural place for a per-entry flag and a second list would have
    // to be kept in step with the entries by hand. An exemption without an address
    // is an entry with an empty one.
    (b.entries.keySet ++ b.unchecked).toSeq.sortBy(_.value).map { tag =>
      val addr = b.get(tag).fold("")(_.value)
      if b.isUnchecked(tag) then <entry tag={tag.value} address={addr} unchecked="true"/>
      else                       <entry tag={tag.value} address={addr}/>
    }

  /** SIGMA F_0143 — the V24→V25 step for XML: a flat `<ioMap>` placed on its controllers, the rest
    * of the document as written. */
  private[persistence] def ioMapsPerController(xml: String): String =
    val root = SafeXml.loadString(xml)
    (root \ "ioMap").headOption match
      case None      => xml
      case Some(old) =>
        val cells = (root \ "cells" \ "cell").map(decodeCell).toVector
        val next  = encodeIoMaps(IoMaps.distribute(cells, decodeIoMap(old)))
        root.copy(child = root.child.map(c => if c eq old then next else c)).toString

  // ── Class / instance model (M18) — encode ────────────────────────────────────

  private def encodeClasses(catalog: ClassCatalog): Elem =
    <classes>
      <emClasses>{catalog.emClasses.toSeq.sortBy(_._1).map { case (name, ec) => encodeEmClass(name, ec) }}</emClasses>
      <unitClasses>{catalog.unitClasses.toSeq.sortBy(_._1).map { case (name, uc) => encodeUnitClass(name, uc) }}</unitClasses>
      <cellClasses>{catalog.cellClasses.toSeq.sortBy(_._1).map { case (name, cc) => encodeCellClass(name, cc) }}</cellClasses>
    </classes>

  private def encodeCellClass(name: String, cc: CellClass): Elem =
    <cellClass name={name}>
      <unitSlots>{cc.unitSlots.map(encodeUnitSlot)}</unitSlots>
    </cellClass>

  private def encodeUnitSlot(s: UnitSlot): Elem =
    <unitSlot slotName={s.slotName} unitClassName={s.unitClassName}/>

  private def encodeEmClass(name: String, ec: EmClass): Elem =
    <emClass name={name} defaultRole={ec.defaultRole}>
      <parameters>{ec.parameters.map(encodeParameter)}</parameters>
      <controlModules>{ec.controlModules.map(encodeCmShape)}</controlModules>
      <states>{ec.states.map(encodeState)}</states>
      {if ec.innerEmSlots.isEmpty then NodeSeq.Empty else <innerEmSlots>{ec.innerEmSlots.map(encodeEmSlot)}</innerEmSlots>}
    </emClass>

  /** Config params are a child element, not attributes, exactly as [[PrimitiveCM]]'s are.
    * The element keeps its self-closing form when the map is empty, so a catalog written
    * before 1.24b1 re-encodes byte-identically. */
  private def encodeCmShape(s: CmShape): Elem =
    val base = <cmShape type={s.cmType.toString} slotTag={s.slotTag} description={s.description} interlock={s.interlock.name}/>
    val params =
      if s.configParams.isEmpty then NodeSeq.Empty
      else <configParams>{s.configParams.toSeq.sortBy(_._1).map { (k, v) => <param name={k} value={v.toString}/> }}</configParams>
    val children = params ++ encodeConfigText(s.configText) ++ s.ac.fold(NodeSeq.Empty)(encodeAc)
    if children.isEmpty then base else base.copy(child = children)

  /** A `CM_AC`'s configuration (SIGMA F_0095), absent when there is none. Roles by their contract
    * names; terms and parameters sorted, so an unchanged project writes identical XML. */
  private def encodeAc(a: AcConfig): Elem =
    def d(v: Double) = v.toString
    <ac identity={a.identity.toString} kind={a.kind} kindVersion={a.kindVersion.toString} aca={a.aca} ts={d(a.ts)}
        hypothesis={a.hypothesis.map(Text(_))}>
      {a.inputs.map(i => <input alias={i.alias} source={i.source.tag.value} unit={i.unit} role={i.role.wire}
                                lo={d(i.range.lo)} hi={d(i.range.hi)}/>)}
      {a.cvs.map(c => <cv alias={c.alias} unit={c.unit} role={c.role.wire} lo={d(c.range.lo)} hi={d(c.range.hi)}
                          learnLower={c.learnLower.map(v => Text(d(v)))} learnUpper={c.learnUpper.map(v => Text(d(v)))}>{
        c.terms.toSeq.sortBy(_._1).map((k, v) => <term input={k} coefficient={d(v)}/>)}</cv>)}
      {a.outputs.map(o => <output alias={o.alias} target={o.target.tag.value} unit={o.unit} lo={d(o.range.lo)}
                                  hi={d(o.range.hi)} rate={d(o.rate)} learnLo={d(o.learnBand.lo)}
                                  learnHi={d(o.learnBand.hi)} deadBand={d(o.deadBand)}/>)}
      {a.parameters.toSeq.sortBy(_._1).map {
        case (k, AcValue.Num(v))  => <parameter name={k} number={d(v)}/>
        case (k, AcValue.Text(t)) => <parameter name={k} text={t}/>
      }}
    </ac>

  private def decodeAc(n: Node): AcConfig =
    def attr(x: Node, a: String) = (x \ s"@$a").text
    def num(x: Node, a: String)  = attr(x, a).toDouble
    def range(x: Node, lo: String, hi: String) = AcRange(num(x, lo), num(x, hi))
    def known[A](what: String, s: String, of: String => Option[A]): A =
      of(s).getOrElse(throw IllegalArgumentException(s"unknown CM_AC $what '$s'"))
    AcConfig(
      identity    = known("identity", attr(n, "identity"), AcId.parse),
      kind        = attr(n, "kind"),
      aca         = attr(n, "aca"),
      kindVersion = attr(n, "kindVersion").toInt,
      ts          = num(n, "ts"),
      inputs      = (n \ "input").map(i => AcInput(attr(i, "alias"), CmRef(Tag(attr(i, "source"))), attr(i, "unit"),
        known("input role", attr(i, "role"), AcInputRole.fromWire), range(i, "lo", "hi"))).toVector,
      cvs         = (n \ "cv").map(c => AcCv(attr(c, "alias"), attr(c, "unit"),
        (c \ "term").map(t => attr(t, "input") -> num(t, "coefficient")).toMap,
        known("CV role", attr(c, "role"), AcCvRole.fromWire), range(c, "lo", "hi"),
        attr(c, "learnLower").toDoubleOption, attr(c, "learnUpper").toDoubleOption)).toVector,
      outputs     = (n \ "output").map(o => AcOutput(attr(o, "alias"), CmRef(Tag(attr(o, "target"))), attr(o, "unit"),
        range(o, "lo", "hi"), num(o, "rate"), range(o, "learnLo", "learnHi"), num(o, "deadBand"))).toVector,
      parameters  = (n \ "parameter").map { p =>
        attr(p, "name") -> p.attribute("text").fold(AcValue.Num(num(p, "number")))(t => AcValue.Text(t.text))
      }.toMap,
      hypothesis  = n.attribute("hypothesis").map(_.text)
    )

  /** A module's text configuration (SIGMA F_0010), beside its numeric one and absent when empty, so a
    * document without any re-encodes byte-identically. */
  private def encodeConfigText(text: Map[String, String]): NodeSeq =
    if text.isEmpty then NodeSeq.Empty
    else <configText>{text.toSeq.sortBy(_._1).map { (k, v) => <text name={k} value={v}/> }}</configText>

  private def decodeConfigText(n: Node): Map[String, String] =
    (n \ "configText" \ "text").map(t => (t \ "@name").text -> (t \ "@value").text).toMap

  private def encodeUnitClass(name: String, uc: UnitClass): Elem =
    <unitClass name={name}>
      <emSlots>{uc.emSlots.map(encodeEmSlot)}</emSlots>
      <conditions>{uc.conditions.orderedEntries.map { case (n, c) => encodeCondition(n, c) }}</conditions>
      <phases kind={uc.phases.kind.toString}>{uc.phases.phases.map(encodePhase)}</phases>
      {if uc.interfaces.isEmpty then NodeSeq.Empty
       else <interfaces>{uc.interfaces.map(encodeClassInterface)}</interfaces>}
    </unitClass>

  /** SIGMA F_0062 — an interface a unit class offers: its members in class terms. */
  private def encodeClassInterface(ci: ClassInterface): Elem =
    <interface name={ci.name}>{ci.members.map {
      case ClassMember.WholeUnit       => <wholeUnit/>
      case ClassMember.OfSlot(p)       => <slot path={p}/>
      case ClassMember.OfSlotTag(p, t) => <slotTag path={p} tag={t}/>
    }}</interface>

  /** SIGMA F_0062 — one instance's wiring of its class's interface. */
  private def encodeInterfaceBinding(b: InterfaceBinding): Elem =
    <interfaceBinding name={b.name} protocol={b.protocol.toString} updatePeriodMs={b.updatePeriodMs.toString}
                      heartbeatS={b.heartbeatS.toString} initiator={b.initiator.toString}
                      wordOrder={b.wordOrder.toString}>{b.consumers.map(c => <consumer name={c}/>)}</interfaceBinding>

  private def encodeEmSlot(s: EmSlot): Elem =
    <emSlot slotName={s.slotName} emClassName={s.emClassName}/>

  /** Sorted so the output is stable, which is what makes a project file diffable. */
  private def encodeTagBindings(tags: Map[String, String]): Seq[Elem] =
    tags.toSeq.sortBy(_._1).map { case (slot, phys) => <tagBinding slotTag={slot} physicalTag={phys}/> }

  private def encodeParamOverrides(params: Map[String, Double]): Seq[Elem] =
    params.toSeq.sortBy(_._1).map { case (n, v) => <paramOverride name={n} value={v.toString}/> }

  private def encodeEmBinding(b: EmBinding): Elem =
    <emBinding slotName={b.slotName} instanceId={b.instanceId} instanceRole={b.instanceRole}>
      <tagBindings>{encodeTagBindings(b.tagBindings)}</tagBindings>
      <paramOverrides>{encodeParamOverrides(b.paramOverrides)}</paramOverrides>
      {if b.innerBindings.isEmpty then NodeSeq.Empty else <innerBindings>{b.innerBindings.map(encodeEmBinding)}</innerBindings>}
    </emBinding>

  private def encodePlatform(p: PlatformConfig): Elem =
    val plcNode   = p.plc.map(c => <plc brand={c.brand} address={c.address}/>).getOrElse(NodeSeq.Empty)
    val scadaNode = p.scada.map(c => <scada brand={c.brand}/>).getOrElse(NodeSeq.Empty)
    val opcNode   = p.opc.map(c => <opc brand={c.brand}/>).getOrElse(NodeSeq.Empty)
    <platform>{plcNode}{scadaNode}{opcNode}</platform>

  // ── Decode ──────────────────────────────────────────────────────────────────

  private def decodeProject(root: Node): SigmaProject =
    SigmaProject(
      sigmaFormatVersion = (root \ "@sigmaFormatVersion").text.toInt,
      sigmaVersion       = (root \ "@sigmaVersion").text,
      cells              = (root \ "cells" \ "cell").map(decodeCell).toVector,
      platform           = (root \ "platform").headOption.map(decodePlatform),
      // `<ioMap>` since format version 3; `<binding>` before it (M36.1). Both are
      // read, so a v2 document that has never been migrated still opens.
      // SIGMA F_0143 — per controller from version 25; before it, one flat map placed on its
      // controllers as the V24→V25 migration places it.
      ioMap              = (root \ "ioMap").headOption.orElse((root \ "binding").headOption).map(m =>
                             if (root \ "@sigmaFormatVersion").text.toInt < 25 then
                               IoMaps.distribute((root \ "cells" \ "cell").map(decodeCell).toVector, decodeIoMap(m))
                             else IoMaps((m \ "controller").map(c => (c \ "@name").text -> decodeIoMap(c)).toMap)),
      classes            = (root \ "classes").headOption.fold(ClassCatalog.empty)(decodeClasses),
      scenarios          = (root \ "scenarios" \ "scenario").map(decodeScenario).toVector,
      // SIGMA F_0057 — absent when the project runs the standard modes.
      modes              = (root \ "modes").headOption.fold(UnitMode.standard)(ms =>
                             (ms \ "mode").map(decodeMode).toVector),
      controllers        = (root \ "controllers" \ "controller").map(decodeController).toVector,
      interfaces         = (root \ "interfaces" \ "interface").map(decodeInterface).toVector,
      deviceInterfaces   = (root \ "deviceInterfaces" \ "deviceInterface").map(decodeDeviceInterface).toVector,
      acas               = (root \ "acas" \ "aca").map(a => AcaInstance((a \ "@name").text, (a \ "@description").text)).toVector
    )

  private def decodeDeviceInterface(n: Node): DeviceInterface =
    def attr(x: Node, a: String) = (x \ s"@$a").text
    def num(x: Node, a: String)  = attr(x, a).toIntOption
    def str(x: Node, a: String)  = Option(attr(x, a)).filter(_.nonEmpty)
    val dev = (n \ "device").headOption.getOrElse(throw Exception(s"device interface '${attr(n, "name")}' has no <device>"))
    DeviceInterface(
      name           = attr(n, "name"),
      controller     = attr(n, "controller"),
      device         = DeviceEnd(attr(dev, "id"), attr(dev, "address"), num(dev, "port"), num(dev, "unitId"),
                         str(dev, "endpoint"), str(dev, "namespaceUri"), num(dev, "dbNumber"), num(dev, "rack"),
                         num(dev, "slot"), num(dev, "connectionId")),
      direction      = DeviceDirection.valueOf(attr(n, "direction")),
      protocol       = Protocol.valueOf(attr(n, "protocol")),
      plcRole        = Role.valueOf(attr(n, "plcRole")),
      updatePeriodMs = attr(n, "updatePeriodMs").toInt,
      timeoutS       = attr(n, "timeoutS").toInt,
      heartbeat      = str(n, "heartbeat"),
      wordOrder      = WordOrder.valueOf(attr(n, "wordOrder")),
      points         = (n \ "point").map(p => DevicePoint(attr(p, "name"), attr(p, "analog") == "true", str(p, "at"))).toVector)

  private def decodeMode(n: Node): UnitMode =
    UnitMode(
      name          = (n \ "@name").text,
      number        = (n \ "@number").text.toInt,
      states        = (n \ "state").map(s => (s \ "@key").text).toSet,
      commandGuards = (n \ "guard").map(g => (g \ "@command").text -> ConditionRef((g \ "@condition").text)).toMap)

  private def decodeController(n: Node): Controller =
    val brand = (n \ "@brand").text
    val conn = (n \ "connection").headOption.fold(Connection()) { c =>
      def num(a: String) = (c \ s"@$a").text.toIntOption
      def str(a: String) = Option((c \ s"@$a").text).filter(_.nonEmpty)
      Connection(num("rack"), num("slot"),
        (c \ "connectionId").map(x => (x \ "@partner").text -> (x \ "@id").text.toInt).toMap,
        num("putGetLimitBytes"), num("interfaceDbBase"), num("modbusPort"), num("modbusUnitId"),
        num("registerBase"), str("opcUaEndpoint"), str("opcUaNamespaceUri"), str("opcUaDevice"),
        str("opcUaSecurityPolicy"), str("opcUaSecurityMode"),
        str("opcUaIdentity").map(w => OpcUaIdentity.parse(w).fold(e => throw IllegalArgumentException(e), i => i)),
        str("opcUaUser"))
    }
    Controller((n \ "@name").text, Option.when(brand.nonEmpty)(PlcConfig(brand, (n \ "@address").text)),
      Option((n \ "@id").text).filter(_.nonEmpty), conn)

  private def decodeInterface(n: Node): Interface =
    def attr(a: String) = (n \ s"@$a").text
    Interface(
      name           = attr("name"),
      producer       = attr("producer"),
      consumers      = (n \ "consumer").map(c => (c \ "@name").text).toVector,
      protocol       = Protocol.valueOf(attr("protocol")),
      updatePeriodMs = attr("updatePeriodMs").toInt,
      heartbeatS     = attr("heartbeatS").toInt,
      // SIGMA F_0061 — absent from a v14 file: the consumer initiates, the high word first.
      initiator      = Option(attr("initiator")).filter(_.nonEmpty).fold(Initiator.Consumer)(Initiator.valueOf),
      wordOrder      = Option(attr("wordOrder")).filter(_.nonEmpty).fold(WordOrder.HighFirst)(WordOrder.valueOf),
      selections     = n.child.toVector.collect {
        case e: Elem if e.label == "unit"   => MemberSelection.OfUnit((e \ "@cell").text, (e \ "@unit").text)
        case e: Elem if e.label == "em"     =>
          MemberSelection.OfEm((e \ "@cell").text, (e \ "@unit").text, (e \ "@path").text)
        case e: Elem if e.label == "signal" => MemberSelection.OfSignal(Tag((e \ "@tag").text))
      })

  /** The `controller` attribute of a cell or unit (SIGMA F_0048). */
  private def controllerOf(n: Node): Option[String] = Option((n \ "@controller").text).filter(_.nonEmpty)

  private def decodeScenario(n: Node): Scenario =
    Scenario(
      name   = (n \ "@name").text,
      cell   = (n \ "@cell").text,
      starts = (n \ "start").map(s => ScenarioStart((s \ "@unit").text, (s \ "@phase").text)).toVector,
      ticks  = (n \ "@ticks").text.toIntOption.getOrElse(10),
      injections = (n \ "inject").map(i =>
        ScenarioInjection((i \ "@tick").text.toInt, Tag((i \ "@tag").text), (i \ "@value").text.toDouble)
      ).toVector,
      expectations = (n \ "expect").map { e =>
        val ss = (e \ "@subStatus").text
        ScenarioExpectation(
          (e \ "@tick").text.toInt,
          (e \ "@outerState").text,
          // Absent attribute reads as "", which means "do not pin the sub-status"
          // rather than "pin it to the empty one".
          if ss.nonEmpty then Some(ss) else None,
          Option((e \ "@unit").text).filter(_.nonEmpty)
        )
      }.toVector
    )

  private def decodeCell(n: Node): ProcessCell =
    val classRef = (n \ "@classRef").text
    ProcessCell(
      name     = (n \ "@name").text,
      role     = (n \ "@role").text,
      units    = (n \ "units" \ "unit").map(decodeUnit).toVector,
      classRef = if classRef.nonEmpty then Some(classRef) else None,
      controller = controllerOf(n)
    )

  private def decodeUnit(n: Node): ProcessUnit =
    val classRef = (n \ "@classRef").text
    if classRef.nonEmpty then
      ProcessUnit(
        id               = (n \ "@id").text,
        role             = (n \ "@role").text,
        conditions       = ConditionCatalog(Map.empty),
        equipmentModules = Vector.empty,
        phases           = Phases(PhaseModelKind.StateMachine, Vector.empty),
        classRef         = Some(classRef),
        emBindings       = (n \ "emBindings" \ "emBinding").map(decodeEmBinding).toVector,
        controller       = controllerOf(n),
        interfaceBindings = (n \ "interfaceBindings" \ "interfaceBinding").map { b =>
          def attr(a: String) = (b \ s"@$a").text
          InterfaceBinding(attr("name"), (b \ "consumer").map(c => (c \ "@name").text).toVector,
            Protocol.valueOf(attr("protocol")), attr("updatePeriodMs").toInt, attr("heartbeatS").toInt,
            Initiator.valueOf(attr("initiator")), WordOrder.valueOf(attr("wordOrder")))
        }.toVector
      )
    else
      ProcessUnit(
        id               = (n \ "@id").text,
        role             = (n \ "@role").text,
        conditions       = decodeCatalog(n \ "conditions"),
        equipmentModules = (n \ "equipment" \ "em").map(decodeEm).toVector,
        phases           = decodePhases(n \ "phases"),
        controller       = controllerOf(n)
      )

  private def decodeCatalog(ns: NodeSeq): ConditionCatalog =
    val entries = (ns \ "condition").map(decodeConditionEntry).toVector
    ConditionCatalog(byName = entries.toMap, order = entries.map(_._1))

  private def decodeConditionEntry(n: Node): (String, Condition) =
    (n \ "@name").text -> decodeCondNode(n)

  /** One condition element; `depth` is its level, the outermost one, and one past
    * [[it.grypho.scala.sigma.core.behavior.ConditionExpr.MaxDepth]] is refused, as the
    * expression parser refuses it (SIGMA F_0147). */
  private def decodeCondNode(n: Node, depth: Int = 1): Condition =
    if depth > ConditionExpr.MaxDepth then
      throw IllegalArgumentException(s"a condition is nested more than ${ConditionExpr.MaxDepth} levels deep")
    def child(c: Node) = decodeCondNode(c, depth + 1)
    (n \ "@type").text match
      case "Clock" =>
        Condition.Clock(Duration((n \ "@periodMs").text.toLong))
      case "Status" =>
        Condition.Status(Tag((n \ "@tag").text))
      case "OverThreshold" =>
        Condition.OverThreshold(Tag((n \ "@tag").text), decodeThreshold(n))
      case "BelowThreshold" =>
        Condition.BelowThreshold(Tag((n \ "@tag").text), decodeThreshold(n))
      case "SquareWave" =>
        Condition.SquareWave(Duration((n \ "@periodMs").text.toLong), (n \ "@dutyCycle").text.toDouble)
      case "PeriodicPulse" =>
        Condition.PeriodicPulse(Duration((n \ "@periodMs").text.toLong))
      case "Negate" =>
        Condition.Negate(child((n \ "cond").head))
      case "And" =>
        val cs = (n \ "cond")
        Condition.And(child(cs(0)), child(cs(1)))
      case "Or" =>
        val cs = (n \ "cond")
        Condition.Or(child(cs(0)), child(cs(1)))
      case "Xor" =>
        val cs = (n \ "cond")
        Condition.Xor(child(cs(0)), child(cs(1)))
      case "TimerOver" =>
        Condition.TimerOver((n \ "@timerRef").text, decodeThreshold(n))
      case "Ref" =>
        Condition.Ref((n \ "@target").text)
      case "CmFault" =>
        Condition.CmFault(Tag((n \ "@tag").text), (n \ "@member").text)
      case "CommLost" =>
        Condition.CommLost((n \ "@interface").text)
      case other =>
        throw IllegalArgumentException(s"Unknown condition type: $other")

  private def decodeThreshold(n: Node): Threshold =
    (n \ "@thresholdKind").text match
      case "literal" => Threshold.Literal((n \ "@thresholdValue").text.toDouble)
      case "param"   => Threshold.Param(ParamRef((n \ "@thresholdParam").text))
      case other     => throw IllegalArgumentException(s"Unknown threshold kind: $other")

  /** One path for both EM shapes: every collection defaults to empty when its element
    * is absent, so a standalone EM reads exactly as it did before M40 and a bound one
    * simply has the other half of the fields present. */
  private def decodeEm(n: Node): EquipmentModule =
    val classRef = (n \ "@classRef").text
    EquipmentModule(
      id               = (n \ "@id").text,
      role             = (n \ "@role").text,
      parameters       = (n \ "parameters" \ "parameter").map(decodeParameter).toVector,
      controlModules   = (n \ "controlModules" \ "cm").map(decodeCm).toVector,
      states           = (n \ "states" \ "state").map(decodeState).toVector,
      equipmentModules = (n \ "equipmentModules" \ "em").map(decodeEm).toVector,
      classRef         = Option.when(classRef.nonEmpty)(classRef),
      tagBindings      = decodeTagBindings(n),
      paramOverrides   = decodeParamOverrides(n),
      innerBindings    = (n \ "innerBindings" \ "emBinding").map(decodeEmBinding).toVector
    )

  private def decodeParameter(n: Node): Parameter =
    Parameter(
      name = (n \ "@name").text,
      unit = (n \ "@unit").text,
      min  = (n \ "@min").text.toDouble,
      max  = (n \ "@max").text.toDouble,
      initial = Option((n \ "@initial").text).filter(_.nonEmpty).map(_.toDouble),
      kind    = Option((n \ "@kind").text).filter(_.nonEmpty).fold(ParameterKind.Real)(ParameterKind.valueOf),
      // Present-but-empty is an authored empty text, not none.
      initialText = n.attribute("initialText").map(_.text)
    )

  private def decodeCm(n: Node): ControlModule =
    (n \ "@type").text match
      // Every primitive type, not the four spelled out: a new type reads without an edit here (SIGMA F_0010).
      case t if CmType.values.exists(_.toString == t) =>
        val configParams = (n \ "configParams" \ "param").map { p =>
          (p \ "@name").text -> (p \ "@value").text.toDouble
        }.toMap
        PrimitiveCM(
          cmType       = CmType.valueOf(t),
          tag          = Tag((n \ "@tag").text),
          description  = (n \ "@description").text,
          interlock    = ConditionRef((n \ "@interlock").text),
          configParams = configParams,
          configText   = decodeConfigText(n),
          ac           = (n \ "ac").headOption.map(decodeAc)
        )
      case "CM_V2S" =>
        CM_V2S(Tag((n \ "@openCmd").text), Tag((n \ "@closedFb").text), (n \ "@description").text)
      case "CM_CV" =>
        CM_CV(Tag((n \ "@positionCmd").text), Tag((n \ "@positionFb").text), (n \ "@description").text)
      case "CM_M2S" =>
        CM_M2S(Tag((n \ "@runCmd").text), Tag((n \ "@runFb").text), (n \ "@description").text)
      case "CM_MFD" =>
        CM_MFD(Tag((n \ "@speedCmd").text), Tag((n \ "@speedFb").text), (n \ "@description").text)
      case other =>
        throw IllegalArgumentException(s"Unknown CM type: $other")

  private def decodeState(n: Node): State =
    State(
      name     = (n \ "@name").text,
      commands = (n \ "command").map(decodeCommand).toVector,
      // SIGMA F_0074 — the children it commands, shaped as a phase's `<device>`.
      children = (n \ "child").map(decodeDevice).toVector
    )

  private def decodeCommand(n: Node): Command =
    Command(
      target = CmRef(Tag((n \ "@target").text)),
      action = (n \ "@action").text,
      value  = (n \ "value").headOption.map { v =>
        val lit = (v \ "@literal").text
        val fixed: CommandValue.Fixed =
          if lit.nonEmpty then CommandValue.Literal(lit.toDouble)
          else CommandValue.Param(ParamRef((v \ "@name").text))
        val controller = (v \ "@controller").text
        if controller.isEmpty then fixed else CommandValue.Ac(Tag(controller), (v \ "@output").text, fixed)
      },
      guards = (n \ "guard").map(g => ConditionRef((g \ "@name").text)).toVector
    )

  private def decodePhases(ns: NodeSeq): Phases =
    Phases(
      kind   = PhaseModelKind.valueOf((ns \ "@kind").text),
      phases = (ns \ "phase").map(decodePhase).toVector
    )

  private def decodePhaseSlot(n: NodeSeq): PhaseSlot =
    val machineNode = (n \ "machine").headOption
    machineNode match
      case Some(m) =>
        val subs = (m \ "subStatus").map { ss =>
          SubStatus((ss \ "@name").text, (ss \ "device").map(decodeDevice).toVector)
        }.toVector
        val trans = (m \ "transition").map { t =>
          val cond = ConditionRef((t \ "@condition").text)
          val target =
            if (t \ "@toSubStatus").nonEmpty then TransitionTarget.ToSubStatus((t \ "@toSubStatus").text)
            else if (t \ "@toPhase").nonEmpty then TransitionTarget.ToPhase((t \ "@toPhase").text)
            else TransitionTarget.ToOuterState((t \ "@toOuterState").text)
          Transition(cond, target)
        }.toVector
        PhaseSlot.Machine(subs, trans)
      case None =>
        PhaseSlot.Flat((n \ "device").map(decodeDevice).toVector)

  private def decodePhase(n: Node): Phase =
    // Only states the document actually carries: an absent element means the
    // phase does not author that state, which is what an empty slot means too.
    val slots = OuterStateRegistry.all.flatMap { s =>
      val node = n \ s.key
      Option.when(node.nonEmpty)(s.key -> decodePhaseSlot(node))
    }.toMap
    Phase(
      name         = (n \ "@name").text,
      slotsByState = slots,
      timers       = (n \ "timers" \ "timer").map(decodeTimer).toVector,
      // Scoped to the phase's own child, not `n \\ "parameters"`: a descendant
      // search would also pick up every EM's parameter block.
      parameters   = (n \ "parameters" \ "parameter").map(decodeParameter).toVector
    )

  private def decodeTimer(n: Node): PhaseTimer =
    val kind = (n \ "@kind").text match
      case "PhaseDuration"    => TimerKind.PhaseDuration
      case "StateDuration"    => TimerKind.StateDuration((n \ "@stateKey").text)
      case "SubstateDuration" => TimerKind.SubstateDuration
      case other              => throw IllegalArgumentException(s"Unknown TimerKind: $other")
    PhaseTimer((n \ "@name").text, kind)

  private def decodeDevice(n: Node): DeviceStatus =
    DeviceStatus(
      EmRef((n \ "@em").text),
      StateRef((n \ "@state").text),
      (n \ "param").map(p => (p \ "@from").text -> (p \ "@to").text).toMap
    )

  private def decodeIoMap(n: Node): IoMap =
    val entries = (n \ "entry")
    IoMap(
      entries.filter(e => (e \ "@address").text.nonEmpty)
        .map(e => Tag((e \ "@tag").text) -> IOAddress((e \ "@address").text)).toMap,
      // Absent attribute reads as "" and so as checked, which is the right
      // default: an entry says nothing about being exempt unless it says so.
      entries.filter(e => (e \ "@unchecked").text == "true").map(e => Tag((e \ "@tag").text)).toSet
    )

  private def decodePlatform(n: Node): PlatformConfig =
    PlatformConfig(
      plc   = (n \ "plc").headOption.map(p =>
                 PlcConfig((p \ "@brand").text, (p \ "@address").text)),
      scada = (n \ "scada").headOption.map(s => ScadaConfig((s \ "@brand").text)),
      opc   = (n \ "opc").headOption.map(o => OpcConfig((o \ "@brand").text))
    )

  // ── Class / instance model (M18) — decode ────────────────────────────────────

  private def decodeClasses(n: Node): ClassCatalog =
    ClassCatalog(
      emClasses   = (n \ "emClasses"   \ "emClass"  ).map(decodeEmClass  ).toMap,
      unitClasses = (n \ "unitClasses" \ "unitClass" ).map(decodeUnitClass).toMap,
      cellClasses = (n \ "cellClasses" \ "cellClass" ).map(decodeCellClass).toMap
    )

  private def decodeCellClass(n: Node): (String, CellClass) =
    val name = (n \ "@name").text
    val cc   = CellClass(unitSlots = (n \ "unitSlots" \ "unitSlot").map(decodeUnitSlot).toVector)
    name -> cc

  private def decodeUnitSlot(n: Node): UnitSlot =
    UnitSlot((n \ "@slotName").text, (n \ "@unitClassName").text)

  private def decodeEmClass(n: Node): (String, EmClass) =
    val name = (n \ "@name").text
    val ec   = EmClass(
      defaultRole    = (n \ "@defaultRole").text,
      parameters     = (n \ "parameters"    \ "parameter").map(decodeParameter).toVector,
      controlModules = (n \ "controlModules" \ "cmShape"  ).map(decodeCmShape ).toVector,
      states         = (n \ "states"         \ "state"    ).map(decodeState    ).toVector,
      innerEmSlots   = (n \ "innerEmSlots"   \ "emSlot"   ).map(decodeEmSlot  ).toVector
    )
    name -> ec

  private def decodeCmShape(n: Node): CmShape =
    CmShape(
      cmType       = CmType.valueOf((n \ "@type").text),
      slotTag      = (n \ "@slotTag").text,
      description  = (n \ "@description").text,
      interlock    = ConditionRef((n \ "@interlock").text),
      configParams = (n \ "configParams" \ "param").map { p =>
        (p \ "@name").text -> (p \ "@value").text.toDouble
      }.toMap,
      configText   = decodeConfigText(n),
      ac           = (n \ "ac").headOption.map(decodeAc)
    )

  private def decodeUnitClass(n: Node): (String, UnitClass) =
    val name = (n \ "@name").text
    val uc   = UnitClass(
      emSlots    = (n \ "emSlots" \ "emSlot").map(decodeEmSlot).toVector,
      conditions = decodeCatalog(n \ "conditions"),
      phases     = decodePhases(n \ "phases"),
      interfaces = (n \ "interfaces" \ "interface").map { i =>
        ClassInterface((i \ "@name").text, i.child.toVector.collect {
          case e: Elem if e.label == "wholeUnit" => ClassMember.WholeUnit
          case e: Elem if e.label == "slot"      => ClassMember.OfSlot((e \ "@path").text)
          case e: Elem if e.label == "slotTag"   => ClassMember.OfSlotTag((e \ "@path").text, (e \ "@tag").text)
        })
      }.toVector
    )
    name -> uc

  private def decodeEmSlot(n: Node): EmSlot =
    EmSlot((n \ "@slotName").text, (n \ "@emClassName").text)

  private def decodeTagBindings(n: Node): Map[String, String] =
    (n \ "tagBindings" \ "tagBinding")
      .map(t => (t \ "@slotTag").text -> (t \ "@physicalTag").text).toMap

  private def decodeParamOverrides(n: Node): Map[String, Double] =
    (n \ "paramOverrides" \ "paramOverride")
      .map(p => (p \ "@name").text -> (p \ "@value").text.toDouble).toMap

  private def decodeEmBinding(n: Node): EmBinding =
    EmBinding(
      slotName       = (n \ "@slotName").text,
      instanceId     = (n \ "@instanceId").text,
      instanceRole   = (n \ "@instanceRole").text,
      tagBindings    = decodeTagBindings(n),
      paramOverrides = decodeParamOverrides(n),
      innerBindings  = (n \ "innerBindings" \ "emBinding").map(decodeEmBinding).toVector
    )
