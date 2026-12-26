package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.persistence.{Connection, Controller, OpcUaIdentity, SigmaProject}
import it.grypho.scala.sigma.signals.OpcUaSecurityNames

/** Between interfaces and controllers and their wire forms (SIGMA F_0056). A mirror for the same
  * reason [[ScenarioCodec]] is one: `core` is JVM-only. Members and a controller's signals
  * are resolved here, through `Interfaces` and `IoInventory`, so the browser never walks
  * the model itself. */
object InterfaceCodec:

  /** `c` with the signals it owns among `cells`, which should be resolved, the PLC family
    * its platform resolves to (SIGMA F_0061), and its SCADA blocks among `points` (SIGMA F_0066). */
  def controller(
      c: Controller, cells: Vector[ProcessCell], family: Option[PlcBrand],
      points: Vector[ScadaAddresses.Point] = Vector.empty
  ): ControllerNode =
    val own = points.filter(_.server.controller == c.name)
    ControllerNode(c.name, c.plc.map(_.brand), c.plc.map(_.address), c.id, connection(c.conn),
      signals = for
        cell <- cells
        unit <- cell.units if ControllerLayout.of(cell, unit) == c.name
        where = s"${cell.name} / ${unit.id}"
        s    <- IoInventory.ownedSignals(where, unit)
      yield SignalNode(cell.name, unit.id, s.path.stripPrefix(s"$where / "), s.tag.value, s.kind),
      family = family.map(_.toString),
      scadaNamespace = own.headOption.map(_.server.namespaceUri),
      scada = own.map(_.block).distinct.map { b =>
        ScadaBlockNode(b.name, b.direction == ScadaDirection.FromScada, own.filter(_.block == b).map(p =>
          ScadaMemberNode(p.member.name, p.member.dataType.toString, p.nodeId)))
      })

  def connection(c: Connection): ConnectionNode =
    ConnectionNode(c.rack, c.slot, c.connectionIds, c.putGetLimitBytes, c.interfaceDbBase, c.modbusPort,
      c.modbusUnitId, c.registerBase, c.opcUaEndpoint, c.opcUaNamespaceUri, c.opcUaDevice,
      c.opcUaSecurityPolicy, c.opcUaSecurityMode, c.opcUaIdentity.map(_.wire), c.opcUaUser)

  /** `n` as the model's connection; `Left` for an identity that is none of the model's. The
    * policy and mode are the project gate's to check (SIGMA F_0109). */
  def connection(n: ConnectionNode): Either[String, Connection] =
    def text(s: Option[String]) = s.map(_.trim).filter(_.nonEmpty)
    val identity = text(n.opcUaIdentity) match
      case None    => Right(None)
      case Some(w) => OpcUaIdentity.parse(w).map(Some(_))
    identity.map(id => Connection(n.rack, n.slot, n.connectionIds, n.putGetLimitBytes, n.interfaceDbBase, n.modbusPort,
      n.modbusUnitId, n.registerBase, text(n.opcUaEndpoint), text(n.opcUaNamespaceUri), text(n.opcUaDevice),
      text(n.opcUaSecurityPolicy), text(n.opcUaSecurityMode), id, text(n.opcUaUser)))

  /** The security choices the controller form offers (SIGMA F_0109): the model's, and its defaults. */
  lazy val opcUaSecurity: OpcUaSecurityNode =
    val d = Connection()
    OpcUaSecurityNode(OpcUaSecurityNames.Policies, OpcUaSecurityNames.Modes, OpcUaIdentity.values.toVector.map(_.wire),
      s"${d.securityPolicy}, ${d.securityMode}, ${d.identity.wire}; under policy None: None, anonymous")

  /** `i`, with the members its selections resolve to among `cells`, which should be resolved. */
  def of(i: Interface, cells: Vector[ProcessCell]): InterfaceNode =
    InterfaceNode(i.name, i.producer, i.consumers, i.protocol.toString, i.updatePeriodMs, i.heartbeatS,
      i.selections.map(selection), Interfaces.members(i, cells).map(_.tag.value),
      i.initiator.toString, i.wordOrder.toString)

  /** The interfaces unit classes declare, one per wired instance, each saying where it is
    * edited (SIGMA F_0062). `cells` are the unflattened ones, `resolved` the flattened. */
  def fromClasses(p: SigmaProject, resolved: Vector[ProcessCell]): Vector[InterfaceNode] =
    Interfaces.fromClassesWithOrigin(p.cells, p.classes).map { x =>
      of(x.iface, resolved).copy(origin = Some(ClassOriginNode(x.unitClass, x.declared, x.cell, x.unit)))
    }

  def classInterface(ci: ClassInterface): ClassInterfaceNode =
    ClassInterfaceNode(ci.name, ci.members.map {
      case ClassMember.WholeUnit       => ClassMemberNode("unit")
      case ClassMember.OfSlot(p)       => ClassMemberNode("slot", p)
      case ClassMember.OfSlotTag(p, t) => ClassMemberNode("slotTag", p, t)
    })

  def toModel(n: ClassInterfaceNode): Either[String, ClassInterface] =
    n.members.foldLeft[Either[String, Vector[ClassMember]]](Right(Vector.empty)) { (acc, m) =>
      acc.flatMap(v => (m.kind match
        case "unit"    => Right(ClassMember.WholeUnit)
        case "slot"    => Right(ClassMember.OfSlot(m.path))
        case "slotTag" => Right(ClassMember.OfSlotTag(m.path, m.tag))
        case k         => Left(s"unknown member kind '$k'")
      ).map(v :+ _))
    }.map(ClassInterface(n.name, _))

  def binding(b: InterfaceBinding): InterfaceBindingNode =
    InterfaceBindingNode(b.name, b.consumers, b.protocol.toString, b.updatePeriodMs, b.heartbeatS,
      b.initiator.toString, b.wordOrder.toString)

  def toModel(n: InterfaceBindingNode): Either[String, InterfaceBinding] =
    for
      protocol  <- oneOf(Protocol.values, n.protocol, "protocol")
      initiator <- oneOf(Initiator.values, n.initiator, "initiator")
      wordOrder <- oneOf(WordOrder.values, n.wordOrder, "word order")
    yield InterfaceBinding(n.name, n.consumers, protocol, n.updatePeriodMs, n.heartbeatS, initiator, wordOrder)

  /** `d`, each point with where it lies among `cells` (SIGMA F_0063). */
  def device(d: DeviceInterface, cells: Vector[ProcessCell]): DeviceInterfaceNode =
    val e = d.device
    val where = Devices.resolved(d, cells).map(p => p.name -> (p.address match
      case DeviceAddress.Register(w, b) => if p.analog then s"registers $w-${w + 1}" else s"register $w.$b"
      case DeviceAddress.Bytes(x, b)    => if p.analog then s"bytes $x-${x + 3}" else s"byte $x.$b"
      case DeviceAddress.Node(id)       => s"node $id")).toMap
    DeviceInterfaceNode(d.name, d.controller,
      DeviceEndNode(e.id, e.address, e.port, e.unitId, e.endpoint, e.namespaceUri, e.dbNumber, e.rack, e.slot, e.connectionId),
      d.direction.toString, d.protocol.toString, d.plcRole.toString, d.updatePeriodMs, d.timeoutS,
      d.heartbeat.getOrElse(""), d.wordOrder.toString,
      d.points.map(p => DevicePointNode(p.name, p.analog, p.at.getOrElse(""), where.getOrElse(p.name, ""))))

  def toModel(n: DeviceInterfaceNode): Either[String, DeviceInterface] =
    def text(s: String) = Option(s.trim).filter(_.nonEmpty)
    val e = n.device
    for
      direction <- oneOf(DeviceDirection.values, n.direction, "direction")
      protocol  <- oneOf(Protocol.values, n.protocol, "protocol")
      role      <- oneOf(Role.values, n.plcRole, "role")
      wordOrder <- oneOf(WordOrder.values, n.wordOrder, "word order")
    yield DeviceInterface(n.name, n.controller,
      DeviceEnd(e.id.trim, e.address.trim, e.port, e.unitId, e.endpoint.flatMap(text), e.namespaceUri.flatMap(text),
        e.dbNumber, e.rack, e.slot, e.connectionId),
      direction, protocol, role, n.updatePeriodMs, n.timeoutS, text(n.heartbeat), wordOrder,
      n.points.map(p => DevicePoint(p.name.trim, p.analog, text(p.at))))

  private def oneOf[A](values: Array[A], v: String, what: String): Either[String, A] =
    values.find(_.toString == v).toRight(s"unknown $what '$v'")

  def toModel(n: InterfaceNode): Either[String, Interface] =
    for
      protocol   <- oneOf(Protocol.values, n.protocol, "protocol")
      initiator  <- oneOf(Initiator.values, n.initiator, "initiator")
      wordOrder  <- oneOf(WordOrder.values, n.wordOrder, "word order")
      selections <- n.selections.foldLeft[Either[String, Vector[MemberSelection]]](Right(Vector.empty)) {
                      (acc, s) => acc.flatMap(v => selection(s).map(v :+ _))
                    }
    yield Interface(n.name, n.producer, n.consumers, protocol, n.updatePeriodMs, n.heartbeatS, selections,
      initiator, wordOrder)

  def protocols: Vector[ProtocolNode] =
    Protocol.values.toVector.map(p => ProtocolNode(p.toString, p.label, p.pendingIn.getOrElse("")))

  private def selection(s: MemberSelection): SelectionNode = s match
    case MemberSelection.OfUnit(c, u)   => SelectionNode("unit", c, u)
    case MemberSelection.OfEm(c, u, em) => SelectionNode("em", c, u, em)
    case MemberSelection.OfSignal(t)    => SelectionNode("signal", tag = t.value)

  private def selection(n: SelectionNode): Either[String, MemberSelection] = n.kind match
    case "unit"   => Right(MemberSelection.OfUnit(n.cell, n.unit))
    case "em"     => Right(MemberSelection.OfEm(n.cell, n.unit, n.emPath))
    case "signal" => Right(MemberSelection.OfSignal(Tag(n.tag)))
    case k        => Left(s"unknown selection kind '$k'")
