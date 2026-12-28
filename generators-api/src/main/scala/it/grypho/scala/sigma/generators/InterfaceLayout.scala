package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

/** One interface between one producer and one consumer, laid out as the block both ends
  * declare (SIGMA F_0056; SIGMA DesignNotes §5.52) — backend-neutral, so every backend that emits
  * interfaces lays them out the same way and agrees on the [[version]] checksum.
  *
  * The block is addressed absolutely by a remote read, so its layout is fixed here rather
  * than left to a compiler: `Heartbeat` and `Version`, two DInts, lead; then the REAL
  * members, four bytes each; then the BOOL members, eight to a byte. Reals before bools
  * keeps every Real on an even offset with no padding to compute.
  *
  * '''A device interface (SIGMA F_0063; SIGMA DesignNotes §5.56)''' is laid out the same way, its far
  * end a synthetic controller nothing generates, in **device mode**: no header — there is
  * no SIGMA at the other end to advance a heartbeat or check a version — and every member at
  * its point's address on the device, so a register, a DB byte or a node is wherever the
  * device's manual puts it.
  *
  * @param src     the producer
  * @param dst     the consumer
  * @param members the members in block order, each with its byte offset and, for a BOOL,
  *                its bit
  * @param device  the device interface this lays out, when it is one
  */
private[generators] final case class InterfaceLayout(
    iface:    Interface,
    src:      Controller,
    dst:      Controller,
    members:  Vector[InterfaceLayout.Member],
    srcBrand: Option[PlcBrand] = None,
    dstBrand: Option[PlcBrand] = None,
    device:   Option[DeviceInterface] = None
):
  import InterfaceLayout.*

  // ── device mode (SIGMA F_0063) ──

  /** Whether the block leads with `Heartbeat` and `Version`: only between SIGMA's own ends. */
  def header: Boolean = device.isEmpty

  /** The device's end, when this is a device interface: the end nothing generates. */
  def deviceEnd: Option[Controller] = device.map(d => if d.receives then src else dst)

  /** The controller's end of a device interface — or, between controllers, the consumer. */
  def plcEnd: Controller = device.fold(dst)(d => if d.receives then dst else src)

  /** Whether `c` is the device's end. */
  def isDevice(c: Controller): Boolean = deviceEnd.exists(_.name == c.name)

  // ── roles (SIGMA F_0061) ───────────────────────────────────────────────────────────────────────────

  /** Whether the producer initiates — writes — rather than the consumer reading. */
  def producerInitiates: Boolean = iface.initiator == Initiator.Producer

  /** The end that serves this pair: the producer when the consumer reads, else the consumer. */
  def server: Controller = if producerInitiates then dst else src
  def serverBrand: Option[PlcBrand] = if producerInitiates then dstBrand else srcBrand
  def clientBrand: Option[PlcBrand] = if producerInitiates then srcBrand else dstBrand

  // ── the Modbus register image (SIGMA F_0061; SIGMA DesignNotes §5.54) ──────────────────────────────────────────────
  // Backend-neutral: heartbeat in words 0–1, version 2–3, each REAL in two words from 4,
  // then the BOOLs sixteen to a word, bit 0 the least significant. Every backend packs it
  // explicitly, since their byte orders differ, and splits a 32-bit value in the
  // interface's word order.

  private lazy val reals = members.filter(_.analog)
  private lazy val bools = members.filterNot(_.analog)

  // Each member's place among its kind, once (SIGMA F_0191): an earlier equal member wins, as
  // `indexOf` found it.
  private lazy val realIndex: Map[Member, Int] = reals.zipWithIndex.reverseIterator.toMap
  private lazy val boolIndex: Map[Member, Int] = bools.zipWithIndex.reverseIterator.toMap

  /** The registers the block takes: up to the last one a member occupies. */
  def wordCount: Int =
    if header then HeaderWords + 2 * reals.size + (bools.size + 15) / 16
    else (reals.map(realWord(_) + 2) ++ bools.map(boolBit(_)._1 + 1)).maxOption.getOrElse(0)

  /** The first of the two words of a REAL member: a device point's own, else its place. */
  def realWord(m: Member): Int = if m.word >= 0 then m.word else HeaderWords + 2 * realIndex.getOrElse(m, -1)

  /** The word and bit of a BOOL member. */
  def boolBit(m: Member): (Int, Int) =
    if m.word >= 0 then (m.word, m.bit)
    else
      val i = boolIndex.getOrElse(m, -1)
      (HeaderWords + 2 * reals.size + i / 16, i % 16)

  /** Every register a member occupies, the header's included, ascending. */
  private def occupiedWords: Vector[Int] =
    ((if header then (0 until HeaderWords).toVector else Vector.empty) ++
      reals.flatMap(m => Vector(realWord(m), realWord(m) + 1)) ++ bools.map(boolBit(_)._1)).distinct.sorted

  /** The words a BOOL-packing register holds, each with its members by bit. */
  def boolWords: Vector[(Int, Vector[(Member, Int)])] =
    bools.map(m => m -> boolBit(m)).groupBy(_._2._1).toVector.sortBy(_._1)
      .map((w, ms) => w -> ms.map((m, wb) => m -> wb._2))

  /** Of a 32-bit value starting at word `w`: the indexes of its high and its low word. */
  def halves(w: Int): (Int, Int) =
    if iface.wordOrder == WordOrder.HighFirst then (w, w + 1) else (w + 1, w)

  /** The most registers one request may move, by the client's family: Logix's AOI takes
    * 120 (vendor page); the protocol allows 125 read and 123 written. */
  def registerLimit: Int =
    if clientBrand.contains(PlcBrand.Rockwell) then 120
    else if producerInitiates then 123 else 125

  /** The image cut into requests of at most [[registerLimit]] registers: (first word, count).
    * Over contiguous runs of occupied registers only: a device answers a read of a register
    * it does not map with an exception (SIGMA F_0063), and SIGMA's own image has no gap. */
  lazy val registerSlices: Vector[(Int, Int)] =
    val runs = occupiedWords.foldLeft(Vector.empty[(Int, Int)]) {
      case (acc :+ ((s, n)), w) if w == s + n => acc :+ (s, n + 1)
      case (acc, w)                           => acc :+ (w, 1)
    }
    runs.flatMap((s, n) => (s until s + n by registerLimit).toVector.map(w => w -> math.min(registerLimit, s + n - w)))

  /** Where word `w` of the image is read or written: the index of its request among
    * [[registerSlices]], and its place in that request (SIGMA F_0191). Every backend's client
    * names the word from this. */
  def sliceOf(w: Int): (Int, Int) =
    registerSlices.zipWithIndex.collectFirst { case ((s, n), k) if w >= s && w < s + n => (k, w - s) }
      .getOrElse(throw IllegalStateException(s"word $w outside the image of $block"))

  /** `c`'s IPv4 address, from its PLC address, as a Modbus TCP or TCON connection names it
    * (SIGMA F_0191): refused, naming the interface and its transport, when the address is not four
    * numbers from 0 to 255 (F_0048). */
  def ipv4(c: Controller): Vector[Int] =
    c.plc.map(_.address).collect { case InterfaceLayout.Ipv4(a, b, c, d) => Vector(a, b, c, d).map(_.toInt) }
      .filter(_.forall(_ <= 255))
      .getOrElse(throw IllegalArgumentException(s"interface '${iface.name}': ${iface.protocol.label} needs " +
        (if isDevice(c) then s"the IPv4 address of ${c.name}" else s"controller '${c.name}''s IPv4 address in its PLC address")))

  // ── OPC UA (SIGMA F_0061; SIGMA DesignNotes §5.54) ─────────────────────────────────────────────────────────────

  /** Every variable of the block, as the server's node ids name them (without namespace,
    * which is resolved from [[namespaceUri]] at runtime): `Heartbeat`, `Version`, then the
    * members in block order. */
  def nodeIds: Vector[String] =
    if !header then members.map(m => m.node.getOrElse(m.ident))   // SIGMA F_0063 — the device's own nodes
    else ("Heartbeat" +: "Version" +: members.map(_.ident)).map(v => nodeId(v))

  /** As [[it.grypho.scala.sigma.core.behavior.ScadaAddresses.nodeId ScadaAddresses.nodeId]] spells every brand's (SIGMA F_0066, SIGMA F_0201): the one spelling, a
    * server of no known brand included. A CODESYS server needs its device named. */
  private def nodeId(variable: String): String = serverBrand match
    case b @ Some(PlcBrand.Iec61131) =>
      val device = OpcUaServers.device(server.conn).getOrElse(throw IllegalArgumentException(
        s"interface '${iface.name}': controller '${server.name}' serves OPC UA from a CODESYS runtime " +
          "but has no OPC UA device name; set it in its connection data"))
      ScadaAddresses.nodeId(b, device, IecInterfaceGvl, block, variable)
    case b => ScadaAddresses.nodeId(b, "", "", block, variable)

  /** The serving controller's OPC UA endpoint, as [[it.grypho.scala.sigma.persistence.OpcUaServers.endpoint OpcUaServers.endpoint]] reads it. */
  def endpoint: String = OpcUaServers.endpoint(server.conn, server.plc)
    .getOrElse(throw IllegalArgumentException(s"interface '${iface.name}': controller '${server.name}' has " +
      "neither an OPC UA endpoint nor an address; set one"))

  /** The namespace the server publishes the block in, as [[it.grypho.scala.sigma.persistence.OpcUaServers.namespaceUri OpcUaServers.namespaceUri]] reads it. */
  def namespaceUri: String = OpcUaServers.namespaceUri(server.conn, serverBrand)
    .getOrElse(throw IllegalArgumentException(s"interface '${iface.name}': controller '${server.name}' " +
      "has no OPC UA namespace URI and its brand publishes none SIGMA knows; set it in its connection data"))

  /** `<SRC>_<DST>_<iface>`, the block's name on both ends — identifier-safe already, as
    * validation holds IDs and interface names to identifier rules. */
  def block: String = Interfaces.blockName(src.id.getOrElse(src.name), dst.id.getOrElse(dst.name), iface.name)

  /** The bytes the block occupies, rounded up to an even count as S7 lays out a DB. */
  def sizeBytes: Int =
    val end = members.map(m => if m.analog then m.byte + 4 else m.byte + 1).maxOption
      .getOrElse(if header then HeaderBytes else 0)
    end + (end % 2)

  /** The first byte a remote read or write moves: 0, or a device's first point (SIGMA F_0063). */
  def firstByte: Int = if header then 0 else members.map(_.byte).minOption.fold(0)(b => b - b % 2)

  /** The layout's checksum, a positive DInt both ends compile in: a consumer downloaded
    * from an older project sees a different one and raises its version alarm. */
  def version: Int =
    val text = members.map(m => s"${m.tag}:${if m.analog then "REAL" else "BOOL"}@${m.byte}.${m.bit}").mkString(";")
    Integer.parseUnsignedInt(GenerationStore.hash(text).take(8), 16) & 0x7fffffff

  /** The block cut into consecutive slices of at most `limit` bytes, one remote read each:
    * (offset, length). */
  def slices(limit: Int): Vector[(Int, Int)] =
    val step = math.max(2, limit - limit % 2)
    (firstByte until sizeBytes by step).toVector.map(o => o -> math.min(step, sizeBytes - o))

  /** The received name of a member on the consumer, as an identifier. */
  def receivedIdent(m: Member): String =
    PlcIdentifiers.ident(Interfaces.receivedName(src.id.getOrElse(src.name), m.tag))

private[generators] object InterfaceLayout:

  /** `Heartbeat` and `Version`, a DInt each. */
  val HeaderBytes = 8

  /** The same two, as Modbus registers. */
  val HeaderWords = 4

  /** Four groups of digits, whose range [[InterfaceLayout.ipv4]] checks. */
  private val Ipv4 = raw"(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})".r

  /** [[it.grypho.scala.sigma.core.behavior.ScadaAddresses.SiemensNamespaceUri ScadaAddresses.SiemensNamespaceUri]], one definition for the interfaces and the SCADA. */
  val SiemensNamespaceUri: String = ScadaAddresses.SiemensNamespaceUri

  /** The global variable list the ST backend's interface blocks are declared in, which a
    * CODESYS node id names. */
  val IecInterfaceGvl = "GVL_Interfaces"

  /** The largest payload one `GET` is assumed to carry when the producer's connection data
    * gives none. **Not measured**: a conservative figure for a small CPU, to be confirmed
    * against the CPU's documentation — a larger CPU takes a larger limit in its connection
    * data, which this never overrides. */
  val DefaultPutGetLimitBytes = 160

  /** One member of the block. `byte` and `bit` place it in the S7 block; `word`, when not
    * negative, is a device point's own register, `bit` its bit there, and `node` a device
    * point's own OPC UA node (SIGMA F_0063). */
  final case class Member(tag: String, analog: Boolean, byte: Int, bit: Int, word: Int = -1,
                          node: Option[String] = None):
    def ident: String = PlcIdentifiers.ident(tag)

  /** `iface` from `src` to `dst`, its members resolved among `cells`. */
  def of(
      iface: Interface, src: Controller, dst: Controller, cells: Vector[ProcessCell],
      srcBrand: Option[PlcBrand] = None, dstBrand: Option[PlcBrand] = None
  ): InterfaceLayout =
    val (reals, bools) = Interfaces.members(iface, cells).partition(Interfaces.isAnalog)
    val realMembers = reals.zipWithIndex.map((s, i) => Member(s.tag.value, analog = true, HeaderBytes + 4 * i, 0))
    val boolBase    = HeaderBytes + 4 * reals.size
    val boolMembers = bools.zipWithIndex.map((s, i) => Member(s.tag.value, analog = false, boolBase + i / 8, i % 8))
    InterfaceLayout(iface, src, dst, realMembers ++ boolMembers, srcBrand, dstBrand)

  /** Every producer–consumer pair of `project`'s interfaces, in interface then consumer
    * order, each end with the PLC family it resolves to. A pair whose end is not a declared
    * controller is skipped: validation refuses it. */
  def all(project: SigmaProject): Vector[InterfaceLayout] =
    val byName = project.controllers.map(c => c.name -> c).toMap
    val brands = project.controllerDecls.map(d => d.name -> d.brand).toMap
    val between = for
      i   <- project.interfaces
      src <- byName.get(i.producer).toVector
      d   <- i.consumers
      dst <- byName.get(d).toVector
    yield of(i, src, dst, project.cells, brands.getOrElse(src.name, None), brands.getOrElse(dst.name, None))
    // SIGMA F_0063 — then every device interface, each as one more pair.
    between ++ project.deviceInterfaces.flatMap(d =>
      byName.get(d.controller).map(ofDevice(d, _, project.cells, brands.getOrElse(d.controller, None))))

  /** The name of a device's synthetic end: no controller is named so, since validation
    * keeps a device ID off every controller's. */
  def deviceName(d: DeviceInterface): String = s"device ${d.device.id}"

  /** Device interface `d` of controller `plc` as a pair (SIGMA F_0063): the device a synthetic
    * controller holding its connection data, the controller's connection id to it added to
    * its own, the members at the points' addresses. Who initiates follows the controller's
    * role: the client initiates. */
  def ofDevice(d: DeviceInterface, plc: Controller, cells: Vector[ProcessCell], brand: Option[PlcBrand]): InterfaceLayout =
    val e = d.device
    val dev = Controller(deviceName(d), Some(PlcConfig("", e.address)), Some(e.id),
      Connection(rack = e.rack, slot = e.slot, modbusPort = e.port, modbusUnitId = e.unitId,
        opcUaEndpoint = e.endpoint, opcUaNamespaceUri = e.namespaceUri))
    val me = plc.copy(conn = plc.conn.copy(connectionIds = plc.conn.connectionIds ++ e.connectionId.map(deviceName(d) -> _)))
    val (src, dst) = if d.receives then (dev, me) else (me, dev)
    val plcInitiates = d.plcRole == Role.Client
    val initiator = if plcInitiates == d.receives then Initiator.Consumer else Initiator.Producer
    val iface = Interface(d.name, src.name, Vector(dst.name), d.protocol, d.updatePeriodMs, d.timeoutS, Vector.empty,
      initiator, d.wordOrder)
    val members = Devices.resolved(d, cells).map { p =>
      p.address match
        case DeviceAddress.Register(w, b) => Member(p.name, p.analog, 0, b, word = w)
        case DeviceAddress.Bytes(byte, b) => Member(p.name, p.analog, byte, b)
        case DeviceAddress.Node(id)       => Member(p.name, p.analog, 0, 0, node = Some(id))
    }
    val ordered = if d.protocol == Protocol.PutGet then members.sortBy(m => (m.byte, m.bit)) else members
    val (sb, db) = if d.receives then (None, brand) else (brand, None)
    InterfaceLayout(iface, src, dst, ordered, sb, db, Some(d))

  /** The first holding register of `layout`'s image on the controller serving it: its
    * register base plus the words of every Modbus image it serves before this one, by block
    * name — one rule for both ends, as [[dbNumber]] is. */
  def registerOffset(all: Vector[InterfaceLayout], layout: InterfaceLayout): Int =
    // SIGMA F_0063 — a device's registers are where its points say: absolute.
    if layout.isDevice(layout.server) then return 0
    val server = layout.server.name
    val served = all.filter(l => l.iface.protocol == Protocol.ModbusTcp && l.server.name == server)
      .distinctBy(_.block).sortBy(_.block)
    layout.server.conn.registerBase.getOrElse(0) + served.takeWhile(_.block != layout.block).map(_.wordCount).sum

  /** The first TCP port a controller accepts `TSEND_C`/`TRCV_C` connections on (SIGMA F_0064). */
  val TcpPortBase = 2000

  /** The TCP port `l`'s connection is accepted on, by its passive end — the end that does not
    * initiate: [[TcpPortBase]] plus the block's index among those that end accepts, by name.
    * One rule for both ends, as [[registerOffset]] is (SIGMA F_0064). */
  def tcpPort(all: Vector[InterfaceLayout], l: InterfaceLayout): Int =
    val passive = l.server.name
    val accepted = all.filter(x => x.iface.protocol == Protocol.TsendTrcv && x.server.name == passive)
      .map(_.block).distinct.sorted
    TcpPortBase + accepted.indexOf(l.block)

  /** SIGMA F_0063 — where a device, as Modbus master of a controller that serves, finds each point:
    * a `SIGMA:TODO` comment, the same in every backend, since the device adopts SIGMA's image
    * and its integrator configures it by hand. */
  def registerMap(all: Vector[InterfaceLayout], l: InterfaceLayout): String =
    val first = registerOffset(all, l)
    val verb  = if l.producerInitiates then "write" else "read"
    val order = if l.iface.wordOrder == WordOrder.HighFirst then "high word first" else "low word first"
    val lines = l.members.map { m =>
      if m.analog then s"   ${m.tag}: registers ${first + l.realWord(m)}-${first + l.realWord(m) + 1}, REAL, $order"
      else
        val (w, b) = l.boolBit(m)
        s"   ${m.tag}: register ${first + w}, bit $b"
    }
    s"(* SIGMA:TODO configure ${GeneratedText.comment(l.deviceEnd.fold("the device")(_.name))} to $verb these holding registers:\n" +
      lines.mkString("\n") + " *)\n"

  /** The DB number of `layout`'s block on controller `on`: the controller's interface DB
    * base plus the block's index among every interface block it holds, sent or received,
    * by name. One rule for both ends, so the consumer addresses the producer's block by
    * the number the producer's own generation gives it. */
  def dbNumber(all: Vector[InterfaceLayout], on: Controller, layout: InterfaceLayout): Int =
    // SIGMA F_0063 — on a third-party S7, the DB its device end names.
    if layout.isDevice(on) then
      return layout.device.flatMap(_.device.dbNumber).getOrElse(throw IllegalArgumentException(
        s"interface '${layout.iface.name}': PUT/GET needs the DB number on device '${on.id.getOrElse(on.name)}'"))
    val base = on.conn.interfaceDbBase.getOrElse(throw IllegalArgumentException(
      s"interface '${layout.iface.name}': controller '${on.name}' has no first interface DB number; " +
        "set it in its connection data"))
    val held = all.filter(l => l.src.name == on.name || l.dst.name == on.name).map(_.block).distinct.sorted
    base + held.indexOf(layout.block)
