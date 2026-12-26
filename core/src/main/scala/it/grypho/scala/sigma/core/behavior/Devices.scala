package it.grypho.scala.sigma.core.behavior

/** Which way a device interface carries its points (SIGMA F_0063). */
enum DeviceDirection:
  case FromDevice, ToDevice

/** The far end of a device interface — a drive, a skid, a third-party PLC that SIGMA does not
  * generate (SIGMA F_0063; SIGMA DesignNotes §5.56) — and what reaching it takes, which no controller
  * holds for it.
  *
  * @param id           three to five characters naming its blocks and the points received
  *                     from it, unique among controllers and devices
  * @param address      its IPv4 address or host name
  * @param port         the Modbus TCP port it serves on; `None` is 502
  * @param unitId       its Modbus unit id; `None` is 1
  * @param endpoint     its OPC UA endpoint; `None` is `opc.tcp://<address>:4840`
  * @param namespaceUri the OPC UA namespace its nodes are in, resolved to an index at runtime
  * @param dbNumber     the DB PUT/GET reads or writes on a third-party S7
  * @param rack         an S7's rack, stated for the connection
  * @param slot         an S7's slot, likewise
  * @param connectionId the controller's connection to it: an S7 connection or a `TCON` id
  */
final case class DeviceEnd(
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
)

/** One value a device interface carries (SIGMA F_0063): received from the device and read as
  * `<device ID>_<name>`, or — sent to it — the controller's own signal `name`.
  *
  * @param analog a REAL rather than a BOOL; of a sent point the signal's own kind decides
  * @param at     its address on the device, used where the controller is the client: a
  *               holding register `R` or `R.b` (Modbus, the 0-based protocol address), a DB
  *               byte `B` or `B.b` (PUT/GET), a node identifier (OPC UA). `None` takes the
  *               point's place in SIGMA's own image */
final case class DevicePoint(name: String, analog: Boolean = false, at: Option[String] = None)

/** Signals one controller exchanges with a device outside the project (SIGMA F_0063; SIGMA DesignNotes
  * §5.56), in one direction, over a mechanism the controller's brand generates in `plcRole`.
  *
  * @param timeoutS  the link is lost after this long without a successful exchange — or, when
  *                  `heartbeat` names a point received from the device, without it changing
  * @param heartbeat a point the device keeps changing, watched as well as the request status
  */
final case class DeviceInterface(
    name:           String,
    controller:     String,
    device:         DeviceEnd,
    direction:      DeviceDirection     = DeviceDirection.FromDevice,
    protocol:       Protocol            = Protocol.ModbusTcp,
    plcRole:        Role                = Role.Client,
    updatePeriodMs: Int                 = 1000,
    timeoutS:       Int                 = 5,
    heartbeat:      Option[String]      = None,
    wordOrder:      WordOrder           = WordOrder.HighFirst,
    points:         Vector[DevicePoint] = Vector.empty
):
  def receives: Boolean = direction == DeviceDirection.FromDevice

/** Where a point sits on the device (SIGMA F_0063): a Modbus holding register and, for a BOOL, its
  * bit; a DB byte and, for a BOOL, its bit; an OPC UA node identifier. */
enum DeviceAddress:
  case Register(word: Int, bit: Int)
  case Bytes(byte: Int, bit: Int)
  case Node(id: String)

/** A point with its kind and its address resolved — the one place a default is chosen, read
  * by validation and every backend alike. */
final case class ResolvedPoint(name: String, analog: Boolean, address: DeviceAddress)

/** The rules for device interfaces (SIGMA F_0063): names, addresses and checks, in one place as
  * [[Interfaces]] holds them between controllers. */
object Devices:

  /** The mechanisms a device is reached over: those with a published wire format. */
  val DeviceProtocols: Set[Protocol] = Set(Protocol.ModbusTcp, Protocol.OpcUa, Protocol.PutGet)

  /** The name logic reads point `point` received from `di` under. */
  def receivedName(di: DeviceInterface, point: String): String = Interfaces.receivedName(di.device.id, point)

  /** The block on the controller: `<SRC>_<DST>_<name>`, the device's ID on its side. */
  def blockName(di: DeviceInterface, controllerId: String): String =
    if di.receives then Interfaces.blockName(di.device.id, controllerId, di.name)
    else Interfaces.blockName(controllerId, di.device.id, di.name)

  /** What a device interface's controller reports, TRUE while its alarm stands. There is no
    * shared layout, so no version check. */
  val Statuses: Vector[String] = Vector(Interfaces.CommLostStatus)

  /** Every status of every device interface: (controller, block, status). */
  def statusPoints(devices: Vector[DeviceInterface], ids: Map[String, String]): Vector[(String, String, String)] =
    for
      di <- devices
      id <- ids.get(di.controller).toVector
      s  <- Statuses
    yield (di.controller, blockName(di, id), s)

  /** The received names of every point controller `reader` receives from a device. */
  def receivedNames(devices: Vector[DeviceInterface], reader: String): Vector[String] =
    for di <- devices if di.receives && di.controller == reader; p <- di.points yield receivedName(di, p.name)

  /** The points of `di` resolved: a sent point's kind from the signal it names among
    * `cells`, every address parsed or defaulted to SIGMA's image without its header — REALs
    * first, then BOOLs packed. A point whose address does not parse takes the default;
    * [[validate]] reports it. */
  def resolved(di: DeviceInterface, cells: Vector[ProcessCell]): Vector[ResolvedPoint] =
    val kinds = Interfaces.ownedBy(di.controller, cells).map(o => o._3.tag.value -> Interfaces.isAnalog(o._3)).toMap
    val typed = di.points.map(p => p -> (if di.receives then p.analog else kinds.getOrElse(p.name, p.analog)))
    val defaulted = typed.filter(_._1.at.forall(at => parse(di.protocol, at).isLeft))
    val (reals, bools) = defaulted.partition(_._2)
    def default(p: DevicePoint, analog: Boolean): DeviceAddress =
      val i = if analog then reals.indexWhere(_._1 == p) else bools.indexWhere(_._1 == p)
      di.protocol match
        case Protocol.PutGet =>
          if analog then DeviceAddress.Bytes(4 * i, 0) else DeviceAddress.Bytes(4 * reals.size + i / 8, i % 8)
        case Protocol.OpcUa => DeviceAddress.Node(Validate.normalizedName(p.name))
        case _ =>
          if analog then DeviceAddress.Register(2 * i, 0) else DeviceAddress.Register(2 * reals.size + i / 16, i % 16)
    typed.map { (p, analog) =>
      ResolvedPoint(p.name, analog, p.at.flatMap(parse(di.protocol, _).toOption).getOrElse(default(p, analog)))
    }

  /** `at` read as an address under `protocol`. */
  def parse(protocol: Protocol, at: String): Either[String, DeviceAddress] =
    val s = at.trim
    def numbered(make: (Int, Int) => DeviceAddress, what: String): Either[String, DeviceAddress] =
      s.split('.').toList match
        case n :: Nil      => n.toIntOption.filter(_ >= 0).map(make(_, 0)).toRight(s"'$at' is not a $what")
        case n :: b :: Nil => (for x <- n.toIntOption; y <- b.toIntOption if x >= 0 && y >= 0 yield make(x, y))
                                .toRight(s"'$at' is not a $what")
        case _             => Left(s"'$at' is not a $what")
    protocol match
      case Protocol.OpcUa  => Either.cond(s.nonEmpty, DeviceAddress.Node(s), "an empty node identifier")
      case Protocol.PutGet => numbered(DeviceAddress.Bytes(_, _), "DB byte, 'B' or 'B.b'")
      case _               => numbered(DeviceAddress.Register(_, _), "holding register, 'R' or 'R.b'")

  /** Every device interface check (SIGMA F_0063): names, the controller and the device, the
    * mechanism against the capability table in the controller's role, timing, and the points
    * — their names, addresses and overlaps, the heartbeat, received names colliding with the
    * controller's own signals, and every name a controller receives, from its devices
    * (SIGMA F_0180) or from other controllers over `interfaces` (SIGMA F_0198), colliding with another.
    * Called by [[Validate.controllers]], so both gates run it. */
  def validate(
      cells: Vector[ProcessCell], decls: Vector[ControllerDecl], devices: Vector[DeviceInterface],
      interfaces: Vector[Interface]
  ): List[ValidationError] =
    import ValidationError.*
    val known = decls.map(d => d.name -> d).toMap
    val controllerIds = decls.flatMap(_.id).map(_.toLowerCase).toSet
    val names = interfaces.map(_.name.toLowerCase).toSet
    val dupNames = devices.groupBy(_.name.toLowerCase).toList.sortBy(_._1).collect {
      case (_, g) if g.size > 1 => InterfaceProblem(g.head.name, "declared twice")
    } ++ devices.filter(d => names(d.name.toLowerCase)).map(d =>
      InterfaceProblem(d.name, "is also the name of an interface between controllers"))
    // One device, one address: two interfaces to it must agree where it is.
    val sameId = devices.groupBy(_.device.id.toLowerCase).toList.sortBy(_._1).flatMap { (_, g) =>
      g.drop(1).filter(_.device.address != g.head.device.address).map(d =>
        InterfaceProblem(d.name, s"device '${d.device.id}' is at '${g.head.device.address}' in interface " +
          s"'${g.head.name}', not '${d.device.address}'"))
    }
    // SIGMA F_0180, SIGMA F_0198 — a controller declares each received name once, so two things it receives,
    // points from its devices and signals from other controllers, may not share one in any
    // spelling. One signal received through two interfaces is one source here: the interfaces'
    // own check refuses it.
    val idOf    = decls.flatMap(d => d.id.map(d.name -> _)).toMap
    val readers = (devices.filter(_.receives).map(_.controller) ++ interfaces.flatMap(_.consumers)).distinct.sorted
    val receivedTwice = readers.toList.flatMap { ctrl =>
      val fromDevices = for di <- devices if di.receives && di.controller == ctrl; p <- di.points
        yield (receivedName(di, p.name), s"point '${p.name}' of device interface '${di.name}'", di.name)
      val fromControllers = Interfaces.received(interfaces, cells, ctrl).flatMap((t, i) =>
        idOf.get(i.producer).map(id => (Interfaces.receivedName(id, t), s"signal '$t' of controller '${i.producer}'", i.name)))
      (fromDevices ++ fromControllers).distinct.groupBy(n => Validate.collisionKey(n._1)).toList.sortBy(_._1).collect {
        case (_, g) if g.map(_._2).distinct.size > 1 =>
          val sorted = g.sortBy(_._2)
          InterfaceProblem(sorted.last._3, s"${sorted.map(_._2).distinct.mkString(" and ")} would both be received as " +
            s"${sorted.map(_._1).distinct.sorted.mkString("'", "' / '", "'")} on controller '$ctrl'; rename one")
      }
    }
    dupNames ++ sameId ++ receivedTwice ++ devices.toList.flatMap(checkOne(_, cells, known, controllerIds))

  private def checkOne(
      di: DeviceInterface, cells: Vector[ProcessCell], known: Map[String, ControllerDecl], controllerIds: Set[String]
  ): List[ValidationError] =
    import ValidationError.*
    def problem(reason: String) = InterfaceProblem(di.name, reason)
    val p = di.protocol
    val client = di.plcRole == Role.Client
    val name = Option.unless(Interfaces.NamePattern.matches(di.name))(
      problem("its name must be letters, digits or '_', starting with a letter")).toList
    val ctrl = known.get(di.controller) match
      case None    => List(problem(s"unknown controller '${di.controller}'"))
      case Some(d) =>
        val noId = Option.when(d.id.isEmpty)(
          problem(s"controller '${d.name}' has no ID, which names the interface's block")).toList
        val role = p.roleName(di.plcRole)
        val capability = p.pendingIn match
          case Some(e) => List(problem(s"${p.label} is not generated yet ($e)"))
          // SIGMA F_0064 — the native mechanisms need SIGMA at both ends.
          case None if !DeviceProtocols(p) =>
            List(problem(s"${p.label} runs between the project's own controllers; a device is reached over " +
              "Modbus TCP, OPC UA or PUT/GET"))
          case None => d.brand match
            case None    => List(problem(s"'${d.name}' is on no known platform, so its ${p.label} $role cannot be generated"))
            case Some(b) => Mechanisms.refusal(b, p, di.plcRole)
              .map(why => problem(s"'${d.name}' would be the ${p.label} $role, and $why")).toList
        noId ++ capability
    val id = di.device.id
    val deviceId =
      if !Interfaces.IdPattern.matches(id) then
        List(problem(s"device ID '$id' must be 3 to 5 letters, digits or '_', starting with a letter"))
      else if id.equalsIgnoreCase(ScadaBlocks.Id) then List(problem(s"device ID '$id' is reserved for the SCADA"))
      else Option.when(controllerIds(id.toLowerCase))(problem(s"device ID '$id' is a controller's ID already")).toList
    // What reaching the device takes, where the controller is the one reaching it.
    val reach =
      if !client then Nil
      else
        Option.when(di.device.address.trim.isEmpty && !(p == Protocol.OpcUa && di.device.endpoint.isDefined))(
          problem(s"device '$id' has no address")).toList ++
          Option.when(p == Protocol.PutGet && di.device.dbNumber.isEmpty)(
            problem(s"PUT/GET needs the DB number on device '$id'")).toList ++
          Option.when(p == Protocol.OpcUa && di.device.namespaceUri.forall(_.trim.isEmpty))(
            problem(s"OPC UA needs the namespace URI of device '$id'")).toList
    val timing =
      Option.when(di.timeoutS < 1)(problem(s"timeout of ${di.timeoutS} s; it must be at least 1 s")).toList ++
        Option.when(di.updatePeriodMs < 1)(problem(s"update period of ${di.updatePeriodMs} ms; it must be positive")).toList
    val owned = Interfaces.ownedBy(di.controller, cells).map(_._3.tag.value).toSet
    val pointNames =
      if di.points.isEmpty then List(problem("carries no point"))
      else
        di.points.map(_.name).diff(di.points.map(_.name).distinct).distinct.map(n => problem(s"lists point '$n' twice")).toList ++
          di.points.toList.flatMap { pt =>
            if di.receives then
              Option.unless(Interfaces.NamePattern.matches(pt.name))(
                problem(s"point '${pt.name}' must be letters, digits or '_', starting with a letter")).toList
            else Option.unless(owned(pt.name))(
              problem(s"sends '${pt.name}', which is no signal controller '${di.controller}' owns")).toList
          }
    val addresses = di.points.toList.flatMap { pt =>
      pt.at.toList.flatMap { at =>
        if !client then List(problem(s"point '${pt.name}' has an address, but the controller serves: " +
          "the device adopts SIGMA's image"))
        else parse(p, at).left.map(why => problem(s"point '${pt.name}': $why")).left.toOption.toList
      }
    }
    val resolvedPoints = resolved(di, cells)
    val shape = resolvedPoints.toList.flatMap { rp =>
      rp.address match
        case DeviceAddress.Register(_, b) if b > 15 => List(problem(s"point '${rp.name}': bit $b of a 16-bit register"))
        case DeviceAddress.Bytes(_, b) if b > 7     => List(problem(s"point '${rp.name}': bit $b of a byte"))
        case DeviceAddress.Bytes(byte, b) if rp.analog && (byte % 2 != 0 || b != 0) =>
          List(problem(s"point '${rp.name}': a REAL starts on an even byte of an S7 DB"))
        case DeviceAddress.Register(_, b) if rp.analog && b != 0 =>
          List(problem(s"point '${rp.name}': a REAL takes two whole registers"))
        case _ => Nil
    }
    val overlaps =
      val cells_ = resolvedPoints.flatMap(rp => occupied(rp).map(_ -> rp.name))
      cells_.groupBy(_._1).toList.sortBy(_._1.toString).collect {
        case (_, g) if g.map(_._2).distinct.size > 1 =>
          val ns = g.map(_._2).distinct
          problem(s"points '${ns(0)}' and '${ns(1)}' share an address on device '$id'")
      }.distinct
    val heartbeat = di.heartbeat.toList.flatMap { hb =>
      if !di.receives then List(problem("a heartbeat is a point received from the device"))
      else Option.unless(di.points.exists(_.name == hb))(problem(s"heartbeat '$hb' is none of its points")).toList
    }
    val collisions =
      if !di.receives then Nil
      else
        val mine = owned.map(t => Validate.collisionKey(t) -> t).toMap
        di.points.toList.flatMap { pt =>
          val rn = receivedName(di, pt.name)
          mine.get(Validate.collisionKey(rn)).map(other =>
            problem(s"'${pt.name}' arrives as '$rn', which signal '$other' of controller '${di.controller}' already names"))
        }
    name ++ ctrl ++ deviceId ++ reach ++ timing ++ pointNames ++ addresses ++ shape ++ overlaps ++ heartbeat ++
      collisions

  /** The bits of the device's image a resolved point takes, for the overlap check: a REAL
    * every bit of its words or bytes, a BOOL its one bit. */
  private def occupied(rp: ResolvedPoint): Vector[(String, Int, Int)] = rp.address match
    case DeviceAddress.Register(w, b) =>
      if rp.analog then for x <- Vector(w, w + 1); bit <- 0 to 15 yield ("w", x, bit) else Vector(("w", w, b))
    case DeviceAddress.Bytes(byte, b) =>
      if rp.analog then for x <- (byte until byte + 4).toVector; bit <- 0 to 7 yield ("b", x, bit)
      else Vector(("b", byte, b))
    case DeviceAddress.Node(id) => Vector((s"n:$id", 0, 0))
