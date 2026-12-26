package it.grypho.scala.sigma.core.behavior

import scala.util.matching.Regex

/** How an interface's data travels between two controllers (SIGMA F_0056; SIGMA DesignNotes §5.52). */
enum Protocol:
  case PutGet, ProducedConsumed, Msg, TsendTrcv, ModbusTcp, OpcUa

  /** The entry that will generate this mechanism, while none does yet: validation refuses
    * an interface over it rather than emit blocks nothing transports. */
  def pendingIn: Option[String] = None   // every mechanism is generated since SIGMA F_0064

  /** What this mechanism calls a role: Modbus speaks of master and slave. */
  def roleName(role: Role): String = (this, role) match
    case (ModbusTcp, Role.Client) => "master"
    case (ModbusTcp, Role.Server) => "slave"
    case (_, Role.Client)         => "client"
    case (_, Role.Server)         => "server"

  /** The name an integrator knows the mechanism by. */
  def label: String = this match
    case PutGet           => "PUT/GET"
    case ProducedConsumed => "produced/consumed"
    case Msg              => "MSG"
    case TsendTrcv        => "TSEND_C/TRCV_C"
    case ModbusTcp        => "Modbus TCP"
    case OpcUa            => "OPC UA"

/** Which end of an interface starts each exchange (SIGMA F_0061; SIGMA DesignNotes §5.54): the consumers
  * reading the producer, as PUT/GET's `GET` does, or the producer writing each consumer. The
  * initiator is the Modbus master or OPC UA client; the other end serves. */
enum Initiator:
  case Consumer, Producer

/** The two halves of an exchange: the end that initiates it and the end that serves it. */
enum Role:
  case Client, Server

// `WordOrder` lives in `sigma-signals` since SIGMA F_0093 (a Modbus client reads it too) and is
// re-exported by `signals.scala`.

/** What is generated, by PLC family, mechanism and role (SIGMA F_0061; SIGMA DesignNotes §5.54) — the one
  * capability table. Validation refuses every other combination, naming the reason, so
  * nothing is emitted without a transport. */
object Mechanisms:

  /** `None` when SIGMA generates `protocol` in `role` for `brand`; otherwise why not. */
  def refusal(brand: PlcBrand, protocol: Protocol, role: Role): Option[String] =
    (protocol, brand, role) match
      case (Protocol.PutGet, PlcBrand.Siemens, _)                 => None
      case (Protocol.PutGet, _, _)                                => Some("PUT/GET runs between Siemens controllers")
      case (Protocol.ModbusTcp, PlcBrand.Rockwell, Role.Server)   =>
        Some("a Logix controller has no native Modbus TCP slave")
      case (Protocol.ModbusTcp, _, _)                             => None
      case (Protocol.OpcUa, PlcBrand.Rockwell, Role.Client)       =>
        Some("a Logix controller's OPC UA client is not generated: its MSG instruction is unconfirmed")
      case (Protocol.OpcUa, _, _)                                 => None
      // SIGMA F_0064 — each brand's native mechanisms, between controllers of that brand.
      case (Protocol.TsendTrcv, PlcBrand.Siemens, _)              => None
      case (Protocol.TsendTrcv, _, _)                             => Some("TSEND_C/TRCV_C runs between Siemens controllers")
      case (Protocol.ProducedConsumed | Protocol.Msg, PlcBrand.Rockwell, _) => None
      case (p @ (Protocol.ProducedConsumed | Protocol.Msg), _, _) => Some(s"${p.label} runs between Logix controllers")

/** What an interface carries, as the user chose it: a whole unit, an equipment module with
  * everything beneath it, or one signal. A group expands when used, so a module added under
  * a chosen one joins the interface (SIGMA F_0056). */
enum MemberSelection:
  case OfUnit(cell: String, unit: String)
  case OfEm(cell: String, unit: String, emPath: String)
  case OfSignal(tag: Tag)

  /** How a message names this selection. */
  def describe: String = this match
    case OfUnit(c, u)    => s"unit '$c/$u'"
    case OfEm(c, u, em)  => s"module '$c/$u/$em'"
    case OfSignal(t)     => s"signal '${t.value}'"

/** Signals one controller sends to others (SIGMA F_0056; SIGMA DesignNotes §5.52): one producer, any
  * number of consumers, each receiving every member under the name
  * [[Interfaces.receivedName]]. Generated as a block per producer and consumer, filled by
  * an output copy on the producer and emptied by an input copy on each consumer.
  *
  * @param updatePeriodMs how often the block is exchanged
  * @param heartbeatS     how often the producer advances the heartbeat; a consumer that
  *                       sees it unchanged for twice this long declares the link lost
  * @param initiator      which end starts each exchange (SIGMA F_0061)
  * @param wordOrder      how Modbus splits a 32-bit value (SIGMA F_0061)
  */
final case class Interface(
    name:           String,
    producer:       String,
    consumers:      Vector[String],
    protocol:       Protocol                = Protocol.PutGet,
    updatePeriodMs: Int                     = 1000,
    heartbeatS:     Int                     = 1,
    selections:     Vector[MemberSelection] = Vector.empty,
    initiator:      Initiator               = Initiator.Consumer,
    wordOrder:      WordOrder               = WordOrder.HighFirst
):
  /** The role controller `name` plays in this interface: the initiator's side is the client. */
  def roleOf(name: String): Role =
    val producing = name == producer
    if producing == (initiator == Initiator.Producer) then Role.Client else Role.Server

/** What a unit class's interface carries, in class terms (SIGMA F_0062; SIGMA DesignNotes §5.55): the
  * whole unit, an EM slot — a slash path through inner slots — with everything beneath it,
  * or one control module's slot tag in an EM slot. */
enum ClassMember:
  case WholeUnit
  case OfSlot(path: String)
  case OfSlotTag(path: String, slotTag: String)

  def describe: String = this match
    case WholeUnit             => "the whole unit"
    case OfSlot(p)             => s"slot '$p'"
    case OfSlotTag(p, t)       => s"slot tag '$t' of slot '$p'"

/** An interface a unit class offers: its name and members, the structure every instance
  * shares (SIGMA F_0062). */
final case class ClassInterface(name: String, members: Vector[ClassMember] = Vector.empty)

/** One class-bound unit's wiring of its class's interface `name` (SIGMA F_0062): everything that
  * depends on the controllers it runs between. With no consumer it sends nothing. */
final case class InterfaceBinding(
    name:           String,
    consumers:      Vector[String] = Vector.empty,
    protocol:       Protocol       = Protocol.PutGet,
    updatePeriodMs: Int            = 1000,
    heartbeatS:     Int            = 1,
    initiator:      Initiator      = Initiator.Consumer,
    wordOrder:      WordOrder      = WordOrder.HighFirst
)

/** What carrying interfaces through a run takes: the interfaces, each declared controller's
  * ID by name (SIGMA F_0056), and the interfaces to devices outside the project (SIGMA F_0063).
  * [[InterfaceWiring.none]] carries none. */
final case class InterfaceWiring(
    interfaces: Vector[Interface] = Vector.empty,
    ids:        Map[String, String] = Map.empty,
    devices:    Vector[DeviceInterface] = Vector.empty
)

object InterfaceWiring:
  val none: InterfaceWiring = InterfaceWiring()

/** What a simulation of one cell does with each signal a unit of it receives (SIGMA F_0056;
  * SIGMA DesignNotes §5.52): `copies` — producer's tag, received name — are applied at the tick
  * boundary, the producer being in the same cell; `forced` are received names whose
  * producer is elsewhere, set by the user like an injection. */
final case class CellExchange(copies: Vector[(String, String)], forced: Vector[String])

/** A controller as core validation sees it: `Controller` and its PLC are persistence
  * types, so the gates pass what the checks need — its name, its ID, and the PLC family
  * it resolves to, if any (SIGMA F_0056). */
final case class ControllerDecl(name: String, id: Option[String] = None, brand: Option[PlcBrand] = None)

/** The rules every consumer of interfaces shares: generators and the simulation name a
  * received signal through [[receivedName]] and expand members through [[members]], never
  * through copies of their own (SIGMA CLAUDE.md §5). */
object Interfaces:

  /** A controller ID: three to five characters, identifier-safe (decided 2026-10-19). */
  val IdPattern: Regex = "[A-Za-z][A-Za-z0-9_]{2,4}".r

  /** An interface name, which ends up in a block name. */
  val NamePattern: Regex = "[A-Za-z][A-Za-z0-9_]*".r

  /** The name a consumer knows signal `tag` by, received from the controller `srcId`. */
  def receivedName(srcId: String, tag: String): String = s"${srcId}_$tag"

  /** The status a [[Condition.CommLost]] reads (SIGMA F_0101), an interface's and a device's alike.
    * Declared before [[Statuses]], which an object initialises in order. */
  val CommLostStatus: String = "CommLost"

  /** The block carrying interface `iface` from `srcId` to `dstId`. */
  def blockName(srcId: String, dstId: String, iface: String): String = s"${srcId}_${dstId}_$iface"

  /** What a consumer's input copy reports, each TRUE while its alarm stands: the heartbeat
    * stood still for twice its period, or the two ends were generated from different
    * layouts. */
  val Statuses: Vector[String] = Vector(CommLostStatus, "VersionMismatch")

  /** What a [[Condition.CommLost]] on `controller` names (SIGMA F_0101): an interface `name` it
    * consumes — the watchdog is the consumer's — or a device interface `name` it runs; the
    * reason, when neither or both. One definition for the gates and the generators. */
  def commLostSource(
      name: String, controller: String, interfaces: Vector[Interface], devices: Vector[DeviceInterface]
  ): Either[String, Either[Interface, DeviceInterface]] =
    val consumed = interfaces.filter(i => i.name == name && i.consumers.contains(controller))
    val device   = devices.filter(d => d.name == name && d.controller == controller)
    (consumed.headOption, device.headOption) match
      case (Some(i), None) => Right(Left(i))
      case (None, Some(d)) => Right(Right(d))
      case (Some(_), Some(_)) =>
        Left(s"'$name' names both an interface and a device interface of controller '$controller'")
      case (None, None) =>
        if interfaces.exists(_.name == name) then
          Left(s"controller '$controller' does not consume interface '$name', and the watchdog is the consumer's")
        else if devices.exists(_.name == name) then Left(s"device interface '$name' is not on controller '$controller'")
        else Left(s"no interface or device interface is named '$name'")

  /** The block holding the `CommLost` a [[Condition.CommLost]] on `controller` reads, by the
    * [[commLostSource]] rule; `None` when it names nothing, or an end has no ID. */
  def commLostBlock(
      name: String, controller: String, interfaces: Vector[Interface], devices: Vector[DeviceInterface],
      ids: Map[String, String]
  ): Option[String] =
    commLostSource(name, controller, interfaces, devices).toOption.flatMap {
      case Left(i)  => for src <- ids.get(i.producer); dst <- ids.get(controller) yield blockName(src, dst, i.name)
      case Right(d) => ids.get(controller).map(Devices.blockName(d, _))
    }

  /** Every status of every consumer: (controller, block, status). The SCADA exports raise
    * alarms on them and the simulation's server serves them, both at
    * [[NodePaths.interfaceStatus]]. An end without an ID is skipped: validation refuses it. */
  def statusPoints(interfaces: Vector[Interface], ids: Map[String, String]): Vector[(String, String, String)] =
    for
      i   <- interfaces
      src <- ids.get(i.producer).toVector
      d   <- i.consumers
      dst <- ids.get(d).toVector
      s   <- Statuses
    yield (d, blockName(src, dst, i.name), s)

  /** What a run of `cell` does with what its units receive: see [[CellExchange]]. */
  def cellExchange(cells: Vector[ProcessCell], wiring: InterfaceWiring, cell: String): CellExchange =
    val received =
      for
        c <- cells if c.name == cell
        u <- c.units
        (t, i) <- Interfaces.received(wiring.interfaces, cells, ControllerLayout.of(c, u))
        id <- wiring.ids.get(i.producer).toVector
      yield (t, receivedName(id, t), ownedBy(i.producer, cells).exists((oc, _, s) => oc == cell && s.tag.value == t))
    val distinct = received.distinctBy(_._2)
    // SIGMA F_0063 — what a device sends has no producer in any run: forced, as from another cell.
    val fromDevices =
      cells.filter(_.name == cell).flatMap(c => c.units.map(ControllerLayout.of(c, _))).distinct
        .flatMap(Devices.receivedNames(wiring.devices, _))
    CellExchange(distinct.collect { case (t, rn, true) => t -> rn },
      (distinct.collect { case (_, rn, false) => rn } ++ fromDevices).distinct)

  /** Whether a member is analog — a REAL on the wire — rather than a BOOL. */
  def isAnalog(member: IoSignal): Boolean = CmType.values.exists(t => t.toString == member.kind && t.analog)

  /** The signals `iface` carries, in selection order, each once. Only the producer's own
    * signals resolve: a selection naming anything else contributes nothing, and
    * [[validate]] says so. */
  def members(iface: Interface, cells: Vector[ProcessCell]): Vector[IoSignal] =
    val owned = ownedBy(iface.producer, cells)
    iface.selections.flatMap(resolve(owned, _)).distinctBy(_.tag.value)

  /** Every tag `reader` receives, with the interface bringing it, in interface order. */
  def received(
      interfaces: Vector[Interface], cells: Vector[ProcessCell], reader: String
  ): Vector[(String, Interface)] =
    for
      i <- interfaces if i.consumers.contains(reader)
      m <- members(i, cells)
    yield m.tag.value -> i

  /** The tags controller `reader` receives, each with the name it reads it under. A tag from
    * a producer without an ID is left out: validation refuses that interface. */
  def receivedNames(
      interfaces: Vector[Interface], cells: Vector[ProcessCell], ids: Map[String, String], reader: String
  ): Map[String, String] =
    received(interfaces, cells, reader)
      .flatMap((t, i) => ids.get(i.producer).map(id => t -> receivedName(id, t))).toMap

  /** `cells` as each unit's controller reads them: a condition reading a signal its
    * controller receives reads it under the received name, so the generated code and the
    * simulation both read what the input copy wrote — one rewrite for both, through
    * [[Condition.mapTags]]. `ids` maps a controller's name to its ID. Unchanged when no
    * interface exists. */
  def consumerView(
      cells: Vector[ProcessCell], interfaces: Vector[Interface], ids: Map[String, String]
  ): Vector[ProcessCell] =
    if interfaces.isEmpty then cells
    else cells.map(c => c.copy(units = c.units.map { u =>
      val names = receivedNames(interfaces, cells, ids, ControllerLayout.of(c, u))
      if names.isEmpty then u
      else u.copy(conditions = u.conditions.copy(byName = u.conditions.byName.view
        .mapValues(_.mapTags(t => names.get(t.value).fold(t)(Tag(_)))).toMap))
    }))

  // ── interfaces declared on unit classes (SIGMA F_0062; SIGMA DesignNotes §5.55) ────────────────────────────────

  /** The name an instance's interface takes: the class's, then the unit's id. */
  def instanceName(iface: String, unit: String): String = s"${iface}_${Validate.normalizedName(unit)}"

  /** The interfaces unit classes declare, one per class-bound instance given consumers, as
    * ordinary interfaces: produced by the instance's controller, members resolved to the
    * instance's modules and tags through its bindings — the lookup `Flatten` uses. `cells` are
    * the unflattened ones, where the bindings live. */
  def fromClasses(cells: Vector[ProcessCell], classes: ClassCatalog): Vector[Interface] =
    fromClassesWithOrigin(cells, classes).map(_.iface)

  /** An interface a unit class declares, as instance `unit` of cell `cell` offers it:
    * class `unitClass`'s interface `declared`. */
  final case class Instanced(iface: Interface, unitClass: String, declared: String, cell: String, unit: String)

  /** [[fromClasses]], each interface with where it comes from. */
  def fromClassesWithOrigin(cells: Vector[ProcessCell], classes: ClassCatalog): Vector[Instanced] =
    for
      cell <- cells
      u    <- cell.units
      cn   <- u.classRef.toVector
      uc   <- classes.unitClasses.get(cn).toVector
      b    <- u.interfaceBindings if b.consumers.nonEmpty
      ci   <- uc.interfaces.find(_.name == b.name).toVector
    yield Instanced(Interface(instanceName(ci.name, u.id), ControllerLayout.of(cell, u), b.consumers, b.protocol,
      b.updatePeriodMs, b.heartbeatS, ci.members.flatMap(selection(cell, u, _)), b.initiator, b.wordOrder),
      cn, ci.name, cell.name, u.id)

  private def selection(cell: ProcessCell, u: ProcessUnit, m: ClassMember): Vector[MemberSelection] = m match
    case ClassMember.WholeUnit       => Vector(MemberSelection.OfUnit(cell.name, u.id))
    case ClassMember.OfSlot(p)       =>
      bindingPath(u.emBindings, p).map(bs => MemberSelection.OfEm(cell.name, u.id, bs.map(_.instanceId).mkString("/"))).toVector
    case ClassMember.OfSlotTag(p, t) =>
      bindingPath(u.emBindings, p).flatMap(_.lastOption).flatMap(_.tagBindings.get(t))
        .map(phys => MemberSelection.OfSignal(Tag(phys))).toVector

  /** The bindings along slot path `path`, outermost first. */
  private def bindingPath(bindings: Vector[EmBinding], path: String): Option[Vector[EmBinding]] =
    path.split('/').toVector.foldLeft(Option((bindings, Vector.empty[EmBinding]))) {
      case (Some((level, acc)), slot) => level.find(_.slotName == slot).map(b => (b.innerBindings, acc :+ b))
      case (None, _)                  => None
    }.map(_._2).filter(_.nonEmpty)

  /** The EM class at slot path `path` of unit class `uc`, if the path names one. */
  private def classAt(uc: UnitClass, path: String, classes: ClassCatalog): Option[EmClass] =
    path.split('/').toList match
      case Nil => None
      case first :: rest =>
        val top = uc.emSlots.find(_.slotName == first).flatMap(s => classes.emClasses.get(s.emClassName))
        rest.foldLeft(top)((ec, slot) =>
          ec.flatMap(_.innerEmSlots.find(_.slotName == slot)).flatMap(s => classes.emClasses.get(s.emClassName)))

  /** Every unit class's interfaces: a name fit for a block, given once, and members naming a
    * slot or a slot tag the class has. */
  def classProblems(classes: ClassCatalog): List[ValidationError] =
    import ValidationError.*
    classes.unitClasses.toList.sortBy(_._1).flatMap { (cn, uc) =>
      def problem(i: String, reason: String) = InterfaceProblem(i, s"of class '$cn': $reason")
      val twice = uc.interfaces.groupBy(_.name.toLowerCase).toList.sortBy(_._1).collect {
        case (_, g) if g.size > 1 => problem(g.head.name, "declared twice")
      }
      twice ++ uc.interfaces.toList.flatMap { ci =>
        val name = Option.unless(NamePattern.matches(ci.name))(
          problem(ci.name, "its name must be letters, digits or '_', starting with a letter")).toList
        val none = Option.when(ci.members.isEmpty)(problem(ci.name, "carries no member")).toList
        val members = ci.members.toList.flatMap {
          case ClassMember.WholeUnit => Nil
          case m @ ClassMember.OfSlot(p) =>
            Option.when(classAt(uc, p, classes).isEmpty)(problem(ci.name, s"${m.describe} names no slot")).toList
          case m @ ClassMember.OfSlotTag(p, t) =>
            Option.when(!classAt(uc, p, classes).exists(_.controlModules.exists(_.slotTag == t)))(
              problem(ci.name, s"${m.describe} names no control module")).toList
        }
        name ++ none ++ members
      }
    }

  /** Every instance's bindings: only a class-bound unit binds, each to an interface its
    * class declares, once. */
  def bindingProblems(cells: Vector[ProcessCell], classes: ClassCatalog): List[ValidationError] =
    import ValidationError.*
    cells.toList.flatMap(c => c.units.toList.flatMap { u =>
      val where = s"unit '${c.name}/${u.id}'"
      val declared = u.classRef.flatMap(cn => classes.unitClasses.get(cn)).fold(Set.empty[String])(_.interfaces.map(_.name).toSet)
      val twice = u.interfaceBindings.groupBy(_.name).toList.sortBy(_._1).collect {
        case (n, g) if g.size > 1 => InterfaceProblem(n, s"$where wires it twice")
      }
      twice ++ u.interfaceBindings.toList.filterNot(b => declared(b.name)).map { b =>
        InterfaceProblem(b.name, u.classRef.fold(s"$where is bound to no class, so it wires no class interface")(
          cn => s"$where wires it, but class '$cn' declares no such interface"))
      }
    })

  /** The signals controller `name` owns, with the cell and unit owning each. */
  private[behavior] def ownedBy(name: String, cells: Vector[ProcessCell]): Vector[(String, String, IoSignal)] =
    for
      cell <- cells
      unit <- cell.units if ControllerLayout.of(cell, unit) == name
      s    <- IoInventory.ownedSignals(s"${cell.name} / ${unit.id}", unit)
    yield (cell.name, unit.id, s)

  private def resolve(owned: Vector[(String, String, IoSignal)], sel: MemberSelection): Vector[IoSignal] =
    sel match
      case MemberSelection.OfUnit(c, u) => owned.collect { case (`c`, `u`, s) => s }
      case MemberSelection.OfEm(c, u, em) =>
        val at = s"$c / $u / $em"
        owned.collect { case (`c`, `u`, s) if s.path == at || s.path.startsWith(s"$at/") => s }
      case MemberSelection.OfSignal(t) => owned.collect { case (_, _, s) if s.tag == t => s }

  /** Every interface check (SIGMA F_0056): controller IDs, each interface's ends, protocol,
    * timing and members, and on each consumer no signal received twice and no received name
    * colliding with one of its own. Called by [[Validate.controllers]], so both gates run it. */
  def validate(
      cells: Vector[ProcessCell], decls: Vector[ControllerDecl], interfaces: Vector[Interface]
  ): List[ValidationError] =
    import ValidationError.*
    val known = decls.map(d => d.name -> d).toMap
    val ids   = decls.toList.flatMap(d => d.id.map(d.name -> _))
    val badIds = ids.collect {
      case (c, id) if !IdPattern.matches(id) =>
        InvalidControllerId(c, id, "must be 3 to 5 letters, digits or '_', starting with a letter")
      case (c, id) if id.equalsIgnoreCase(ScadaBlocks.Id) =>
        InvalidControllerId(c, id, "is reserved for the SCADA (SIGMA F_0066)")
    }
    val dupIds = ids.groupBy(_._2.toLowerCase).toList.sortBy(_._1).flatMap { (_, g) =>
      g.drop(1).map((c, id) => InvalidControllerId(c, id, s"is controller '${g.head._1}''s already"))
    }
    val dupNames = interfaces.groupBy(_.name.toLowerCase).toList.sortBy(_._1).collect {
      case (_, g) if g.size > 1 => InterfaceProblem(g.head.name, "declared twice")
    }
    val own = interfaces.toList.flatMap(checkOne(_, cells, known))
    // A consumer receives each signal once, and under a name none of its own signals has.
    val idOf = decls.flatMap(d => d.id.map(d.name -> _)).toMap
    val consumers = interfaces.flatMap(_.consumers).distinct
    val twice = consumers.toList.flatMap { r =>
      received(interfaces, cells, r).groupBy(_._1).toList.sortBy(_._1).collect {
        case (t, g) if g.map(_._2.name).distinct.size > 1 =>
          val names = g.map(_._2.name).distinct
          InterfaceProblem(names(1), s"controller '$r' already receives '$t' through interface '${names.head}'")
      }
    }
    val collisions = consumers.toList.flatMap { r =>
      val mine = ownedBy(r, cells).map(o => Validate.collisionKey(o._3.tag.value) -> o._3.tag.value).toMap
      received(interfaces, cells, r).distinctBy(_._1).flatMap { (t, i) =>
        idOf.get(i.producer).map(Interfaces.receivedName(_, t)).flatMap { rn =>
          mine.get(Validate.collisionKey(rn)).map(other =>
            InterfaceProblem(i.name, s"'$t' arrives on controller '$r' as '$rn', which its signal '$other' already names"))
        }
      }
    }
    badIds ++ dupIds ++ dupNames ++ own ++ twice ++ collisions

  private def checkOne(
      i: Interface, cells: Vector[ProcessCell], known: Map[String, ControllerDecl]
  ): List[ValidationError] =
    import ValidationError.*
    def problem(reason: String) = InterfaceProblem(i.name, reason)
    val ends = (i.producer +: i.consumers).distinct
    val name = Option.unless(NamePattern.matches(i.name))(
      problem("its name must be letters, digits or '_', starting with a letter")).toList
    val unknown = ends.filterNot(known.contains).map(c => problem(s"unknown controller '$c'")).toList
    val noConsumer = Option.when(i.consumers.isEmpty)(problem("has no consumer")).toList
    val self = Option.when(i.consumers.contains(i.producer))(
      problem(s"controller '${i.producer}' cannot consume what it produces")).toList
    val twiceListed = i.consumers.diff(i.consumers.distinct).distinct
      .map(c => problem(s"lists consumer '$c' twice")).toList
    val noId = ends.flatMap(known.get).filter(_.id.isEmpty)   // get-ok: Map.get as a lookup; unknown ends are reported above
      .map(d => problem(s"controller '${d.name}' has no ID, which names the interface's blocks")).toList
    val pending = i.protocol.pendingIn
      .map(e => problem(s"${i.protocol.label} is not generated yet ($e)")).toList
    // SIGMA F_0061 — each end against the capability table, in the role the initiator gives it.
    val capability =
      if pending.nonEmpty then Nil
      else ends.flatMap(known.get).toList.flatMap { d =>   // get-ok: Map.get as a lookup
        val role = i.protocol.roleName(i.roleOf(d.name))
        d.brand match
          case None => List(problem(s"'${d.name}' is on no known platform, so its ${i.protocol.label} $role " +
            "cannot be generated"))
          case Some(b) => Mechanisms.refusal(b, i.protocol, i.roleOf(d.name))
            .map(why => problem(s"'${d.name}' would be the ${i.protocol.label} $role, and $why")).toList
      }
    val initiator = Option.when(i.protocol == Protocol.PutGet && i.initiator == Initiator.Producer)(
      problem("PUT/GET is initiated by the consumer, which reads with GET")).toList ++
      Option.when(i.protocol == Protocol.ProducedConsumed && i.initiator == Initiator.Producer)(
        problem("produced/consumed is requested by the consumer")).toList
    val timing =
      Option.when(i.heartbeatS < 1)(problem(s"heartbeat of ${i.heartbeatS} s; it must be at least 1 s")).toList ++
        Option.when(i.updatePeriodMs < 1)(problem(s"update period of ${i.updatePeriodMs} ms; it must be positive")).toList
    val owned = ownedBy(i.producer, cells)
    val members =
      if i.selections.isEmpty then List(problem("carries no member"))
      else i.selections.toList.filter(resolve(owned, _).isEmpty)
        .map(s => problem(s"${s.describe} names nothing controller '${i.producer}' owns"))
    name ++ unknown ++ noConsumer ++ self ++ twiceListed ++ noId ++ pending ++ capability ++ initiator ++
      timing ++ members
