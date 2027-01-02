package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

/** The interfaces one IEC controller takes part in (SIGMA F_0061; SIGMA DesignNotes §5.54), over Modbus
  * TCP or OPC UA, with the two halves every backend's interfaces have: on the
  * sender the block and an output-copy program the configuration runs last, on the receiver
  * the mirror and an input program it runs first, with the watchdog, the version check and
  * the copy that only writes a changed value.
  *
  * The transports, which IEC 61131-3 does not standardise (decided 2026-10-21):
  *
  *  - **Modbus TCP** through CODESYS's `ModbusFB` — `ClientTCP` with
  *    `ClientRequestReadHoldingRegisters` / `ClientRequestWriteMultipleRegisters` per slice on
  *    the initiator, `ServerTCP` on the other end — over the backend-neutral register image,
  *    a REAL packed through a pointer since `REAL_TO_DWORD` converts numerically there;
  *  - **OPC UA** through the **PLCopen** client blocks: `UA_Connect`, `UA_NamespaceGetIndexList`,
  *    `UA_NodeGetHandleList`, then `UA_ReadList` or `UA_WriteList` with the block as its
  *    variable list; after an error, `UA_Disconnect`, a pause and `UA_Connect` again. The other
  *    end's block is what its symbol configuration exposes.
  *
  * The blocks and images are declared in a global variable list a CODESYS node id names
  * ([[InterfaceLayout.IecInterfaceGvl]]). What SIGMA does not generate is stated as
  * `SIGMA:TODO`: the libraries, `ServerTCP`'s data model, the symbol configuration, licences.
  * **Written from the library and PLCopen references, not yet compiled in CODESYS.**
  */
private[generators] final case class StInterfaces(controller: String, all: Vector[InterfaceLayout]):

  val outgoing: Vector[InterfaceLayout] = all.filter(_.src.name == controller)
  val incoming: Vector[InterfaceLayout] = all.filter(_.dst.name == controller)

  def isEmpty: Boolean = outgoing.isEmpty && incoming.isEmpty

  /** Program instances and their types, run first (input copies) and last (output copies). */
  def inputPrograms: Vector[(String, String)]  =
    Vector((s"${serverImage}_Server", serverProgram)).filter(_ => served.nonEmpty) ++
      incoming.map(l => (s"${l.block}_In", s"PRG_${l.block}_In"))
  def outputPrograms: Vector[(String, String)] = outgoing.map(l => (s"${l.block}_Out", s"PRG_${l.block}_Out"))

  /** The tags this controller receives, under their received names: declared by
    * [[receivedDecls]], so not again as condition-only tags. */
  def receivedTags: Set[String] =
    incoming.flatMap(l => l.members.map(m => Interfaces.receivedName(l.src.id.getOrElse(l.src.name), m.tag))).toSet

  /** The received variables, as globals: `(name, type, comment)`. */
  def receivedDecls: Vector[(String, String, String)] =
    incoming.flatMap(l => l.members.map(m =>
      (l.receivedIdent(m), stType(m), s"'${m.tag}' from ${l.src.name}, interface ${l.iface.name}")))

  private def stType(m: InterfaceLayout.Member) = if m.analog then "REAL" else "BOOL"

  private def served: Vector[InterfaceLayout] =
    (outgoing ++ incoming).filter(l => l.iface.protocol == Protocol.ModbusTcp && l.server.name == controller)

  private def me: Option[Controller] = (outgoing ++ incoming).headOption.map(l =>
    if l.src.name == controller then l.src else l.dst)

  private def serverImage: String = s"${me.flatMap(_.id).getOrElse(controller)}_Modbus"

  /** SIGMA F_0177 — the one program that serves [[serverImage]]: a controller listens on one Modbus
    * port, so one `ServerTCP` serves every image it holds, run before the input programs. */
  private def serverProgram: String = s"PRG_${serverImage}_Server"

  private def isClient(l: InterfaceLayout): Boolean = l.server.name != controller

  /** `interfaces.st`: the block types, the global variable list, and every program above.
    * `io` gives what a field tag is read as, as `StGenerator`'s reads do (SIGMA F_0070). */
  def file(io: Map[String, String]): String =
    val sb = StringBuilder()
    sb ++= "(* SIGMA:BEGIN interfaces *)\n(* SIGMA F_0061 - interfaces with other controllers. *)\n"
    if (outgoing ++ incoming).exists(_.iface.protocol == Protocol.ModbusTcp) then
      sb ++= "(* SIGMA:TODO add the CODESYS library ModbusFB to the project. *)\n"
    if (outgoing ++ incoming).exists(l => l.iface.protocol == Protocol.OpcUa && isClient(l)) then
      sb ++= "(* SIGMA:TODO add a PLCopen OPC UA client library, and its licence, to the project. *)\n"
    sb ++= "\n"
    (outgoing ++ incoming).distinctBy(_.block).foreach { l =>
      sb ++= s"TYPE ${l.block}_T :\nSTRUCT\n"
      if l.header then sb ++= "    Heartbeat : DINT;\n    Version : DINT;\n"
      l.members.foreach(m => sb ++= s"    ${m.ident} : ${stType(m)};  (* '${GeneratedText.comment(m.tag)}' *)\n")
      sb ++= "END_STRUCT\nEND_TYPE\n\n"
    }
    sb ++= s"(* SIGMA:TODO declare these globals in a global variable list named ${InterfaceLayout.IecInterfaceGvl}: " +
      "OPC UA node ids name it. *)\nVAR_GLOBAL\n"
    (outgoing ++ incoming).distinctBy(_.block).foreach { l =>
      sb ++= s"    ${l.block} : ${l.block}_T;\n"
      if l.iface.protocol == Protocol.ModbusTcp && isClient(l) then
        l.registerSlices.zipWithIndex.foreach { case ((_, n), k) =>
          sb ++= s"    ${l.block}_Img_S${k + 1} : ARRAY[0..${n - 1}] OF UINT;\n" }
    }
    if served.nonEmpty then
      val top = served.map(l => InterfaceLayout.registerOffset(all, l) + l.wordCount).max
      sb ++= s"    $serverImage : ARRAY[0..${top - 1}] OF UINT;  (* the holding registers this controller serves *)\n"
    sb ++= "END_VAR\n\n"
    if served.nonEmpty then server(sb)
    outgoing.foreach(l => sender(sb, l, io))
    incoming.foreach(l => receiver(sb, l))
    sb ++= "(* SIGMA:END interfaces *)\n"
    sb.toString

  // ── the register image ──────────────────────────────────────────────────────────────────────────

  private def word(l: InterfaceLayout, w: Int): String =
    if !isClient(l) then s"$serverImage[${InterfaceLayout.registerOffset(all, l) + w}]"
    else
      val (k, i) = l.sliceOf(w)
      s"${l.block}_Img_S${k + 1}[$i]"

  private def pack(sb: StringBuilder, l: InterfaceLayout): Unit =
    def split(at: Int, dw: String): Unit =
      val (hi, lo) = l.halves(at)
      sb ++= s"Dw := $dw;\n${word(l, hi)} := DWORD_TO_UINT(SHR(Dw, 16));\n${word(l, lo)} := DWORD_TO_UINT(Dw);\n"
    sb ++= "(* Into the register image, in the interface's word order (SIGMA F_0061). *)\n"
    if l.header then
      split(0, s"DINT_TO_DWORD(${l.block}.Heartbeat)")
      split(2, s"DINT_TO_DWORD(${l.block}.Version)")
    l.members.filter(_.analog).foreach { m =>
      sb ++= s"pDw := ADR(${l.block}.${m.ident});\n"
      split(l.realWord(m), "pDw^")
    }
    l.boolWords.foreach { (w, bits) =>
      sb ++= "W := 0;\n"
      bits.foreach((m, bit) => sb ++= s"IF ${l.block}.${m.ident} THEN W := W OR SHL(WORD#1, $bit); END_IF;\n")
      sb ++= s"${word(l, w)} := WORD_TO_UINT(W);\n"
    }

  private def unpack(sb: StringBuilder, l: InterfaceLayout): Unit =
    def joined(at: Int): String =
      val (hi, lo) = l.halves(at)
      s"SHL(UINT_TO_DWORD(${word(l, hi)}), 16) OR UINT_TO_DWORD(${word(l, lo)})"
    sb ++= "(* From the register image, in the interface's word order (SIGMA F_0061). *)\n"
    if l.header then
      sb ++= s"${l.block}.Heartbeat := DWORD_TO_DINT(${joined(0)});\n"
      sb ++= s"${l.block}.Version := DWORD_TO_DINT(${joined(2)});\n"
    l.members.filter(_.analog).foreach { m =>
      sb ++= s"pDw := ADR(${l.block}.${m.ident});\npDw^ := ${joined(l.realWord(m))};\n"
    }
    l.boolWords.foreach { (w, bits) =>
      bits.foreach((m, bit) => sb ++= s"${l.block}.${m.ident} := (UINT_TO_WORD(${word(l, w)}) AND SHL(WORD#1, $bit)) <> 0;\n")
    }

  // ── transports ─────────────────────────────────────────────────────────────────────────────────────

  private def statics(l: InterfaceLayout): String = l.iface.protocol match
    case Protocol.ModbusTcp if isClient(l) =>
      val request = if l.producerInitiates then "ClientRequestWriteMultipleRegisters" else "ClientRequestReadHoldingRegisters"
      s"    Client : ModbusFB.ClientTCP;\n    Request : ModbusFB.$request;\n    Slice : INT := 1;\n" + packVars
    case Protocol.ModbusTcp => packVars
    case Protocol.OpcUa if isClient(l) =>
      val n = l.nodeIds.size
      s"""    UaStep : INT;
         |    UaHdl : DWORD;
         |    Retry : TON;
         |    Connect : UA_Connect;
         |    Disconnect : UA_Disconnect;
         |    NsIndex : UA_NamespaceGetIndexList;
         |    Handles : UA_NodeGetHandleList;
         |    Exchange : ${if l.producerInitiates then "UA_WriteList" else "UA_ReadList"};
         |    NsUris : ARRAY[0..0] OF STRING(255);
         |    NsIndexes : ARRAY[0..0] OF UINT;
         |    NodeIds : ARRAY[0..${n - 1}] OF UANodeID;
         |    NodeHdls : ARRAY[0..${n - 1}] OF DWORD;
         |""".stripMargin
    case _ => ""

  private val packVars = "    Dw : DWORD;\n    W : WORD;\n    pDw : POINTER TO DWORD;\n"

  /** SIGMA F_0177 — [[serverProgram]]: one `ServerTCP` on this controller's Modbus port over the
    * whole of [[serverImage]], every image it serves at its register offset. */
  private def server(sb: StringBuilder): Unit =
    val port = me.flatMap(_.conn.modbusPort).getOrElse(502)
    val top  = served.map(x => InterfaceLayout.registerOffset(all, x) + x.wordCount).max
    sb ++= s"(* The Modbus server of ${GeneratedText.comment(controller)}: one listener for every image it serves. *)\n"
    sb ++= s"PROGRAM $serverProgram\nVAR\n    Server : ModbusFB.ServerTCP;\nEND_VAR\n"
    sb ++= s"(* SIGMA:TODO map holding registers 0..${top - 1} of Server's data model onto $serverImage (ModbusFB TableDefinitions). *)\n"
    sb ++= s"Server(xEnable := TRUE, uiPort := $port);\nEND_PROGRAM\n\n"

  private def transport(sb: StringBuilder, l: InterfaceLayout): Unit = l.iface.protocol match
    case Protocol.ModbusTcp if isClient(l) =>
      val server = l.server
      l.ipv4(server).zipWithIndex.foreach((o, i) => sb ++= s"Client.aIPaddr[$i] := $o;\n")
      sb ++= s"Client(uiPort := ${server.conn.modbusPort.getOrElse(502)}, xConnect := TRUE);\n"
      val first = InterfaceLayout.registerOffset(all, l)
      sb ++= "(* One request a period, slice after slice. *)\nCASE Slice OF\n"
      l.registerSlices.zipWithIndex.foreach { case ((start, n), k) =>
        sb ++= s"    ${k + 1}: Request(rClient := Client, uiUnitId := ${server.conn.modbusUnitId.getOrElse(1)}, " +
          s"uiStartItem := ${first + start}, uiQuantity := $n, pData := ADR(${l.block}_Img_S${k + 1}), " +
          "xExecute := Period.Q);\n"
      }
      sb ++= "END_CASE\n"
      sb ++= s"IF Request.xDone OR Request.xError THEN Slice := Slice MOD ${l.registerSlices.size} + 1; END_IF\n"
    case Protocol.ModbusTcp =>
      sb ++= s"(* Served from $serverImage by $serverProgram (SIGMA F_0177). *)\n"
      if l.device.isDefined then sb ++= InterfaceLayout.registerMap(all, l)
    case Protocol.OpcUa if isClient(l) =>
      val n = l.nodeIds.size
      sb ++= "CASE UaStep OF\n"
      sb ++= s"    0: Connect(Execute := TRUE, ServerEndpointUrl := '${GeneratedText.iecString(l.endpoint)}', Timeout := T#5S);\n"
      sb ++= "       IF Connect.Done THEN UaHdl := Connect.ConnectionHdl; UaStep := 1;\n"
      sb ++= "       ELSIF Connect.Error THEN UaStep := 4; END_IF\n"
      sb ++= s"    1: NsUris[0] := '${GeneratedText.iecString(l.namespaceUri)}';\n"
      sb ++= "       NsIndex(Execute := TRUE, ConnectionHdl := UaHdl, NamespaceUrisCount := 1,\n"
      sb ++= "               NamespaceUris := NsUris, NamespaceIndexes := NsIndexes, Timeout := T#5S);\n"
      sb ++= "       IF NsIndex.Done THEN\n"
      l.nodeIds.zipWithIndex.foreach { (id, i) =>
        sb ++= s"           NodeIds[$i].NamespaceIndex := NsIndexes[0]; NodeIds[$i].IdentifierType := UAIdentifierType.String; " +
          s"NodeIds[$i].Identifier := '${GeneratedText.iecString(id)}';\n"
      }
      sb ++= "           UaStep := 2;\n       ELSIF NsIndex.Error THEN UaStep := 4; END_IF\n"
      sb ++= s"    2: Handles(Execute := TRUE, ConnectionHdl := UaHdl, NodeIDCount := $n,\n"
      sb ++= "               NodeIDs := NodeIds, NodeHdls := NodeHdls, Timeout := T#5S);\n"
      sb ++= "       IF Handles.Done THEN UaStep := 3;\n       ELSIF Handles.Error THEN UaStep := 4; END_IF\n"
      sb ++= s"    3: Exchange(Execute := Period.Q, ConnectionHdl := UaHdl, NodeHdlCount := $n,\n"
      sb ++= s"                NodeHdls := NodeHdls, Variables := ${l.block}, Timeout := T#5S);\n"
      sb ++= "       IF Exchange.Error THEN UaStep := 4; END_IF\n"
      // F_0070 — the blocks start on a rising edge (OPC 30001, 7.1), so each is called with FALSE
      // before it can run again. Disconnect releases the node handles too, even when it fails; it is
      // never started with a handle of 0, which some clients take for every connection they have.
      sb ++=
        s"""    4: (* After an error: the blocks are made ready to start again, the session is closed, then a pause. *)
           |       Connect(Execute := FALSE);
           |       NsIndex(Execute := FALSE);
           |       Handles(Execute := FALSE);
           |       Exchange(Execute := FALSE, Variables := ${l.block});
           |       Disconnect(Execute := UaHdl <> 0, ConnectionHdl := UaHdl, Timeout := T#5S);
           |       IF Disconnect.Done OR Disconnect.Error THEN UaHdl := 0; END_IF
           |       Retry(IN := UaHdl = 0, PT := T#2S);
           |       IF Retry.Q THEN Retry(IN := FALSE); UaStep := 0; END_IF
           |END_CASE
           |""".stripMargin.replace("\r", "")
    case Protocol.OpcUa =>
      sb ++= s"(* SIGMA:TODO expose ${l.block} through the symbol configuration of ${GeneratedText.comment(controller)}'s OPC UA server. *)\n"
    case p => throw IllegalArgumentException(s"interface '${l.iface.name}': ${p.label} is not generated for ST")

  // ── the two halves ──────────────────────────────────────────────────────────────────────────────────

  private def header(sb: StringBuilder, l: InterfaceLayout, direction: String): Unit =
    sb ++= s"(* Interface ${GeneratedText.comment(l.iface.name)}: $direction, over ${l.iface.protocol.label}, ${GeneratedText.comment(l.server.name)} serving. *)\n"

  // ── the device watchdog (SIGMA F_0063) ──

  private def okSignal(l: InterfaceLayout): Option[String] =
    if !isClient(l) then None
    else l.iface.protocol match
      case Protocol.ModbusTcp => Some("Request.xDone")
      case Protocol.OpcUa     => Some("Exchange.Done")
      case _                  => None

  private def heartbeatOf(l: InterfaceLayout): Option[InterfaceLayout.Member] =
    if l.dst.name != controller then None
    else l.device.flatMap(_.heartbeat).flatMap(h => l.members.find(_.tag == h))

  private def deviceStatics(l: InterfaceLayout): String =
    (if okSignal(l).isDefined then "    StaleSeconds : INT;\n    Ok : BOOL;\n" else "") +
      heartbeatOf(l).fold("")(m => s"    LastHb : ${stType(m)};\n    HbStale : INT;\n")

  private def deviceWatch(sb: StringBuilder, l: InterfaceLayout): Unit =
    val t  = l.iface.heartbeatS
    val ok = okSignal(l)
    val hb = heartbeatOf(l)
    ok.foreach(o => sb ++= s"IF $o THEN Ok := TRUE; END_IF\n")
    if ok.isEmpty && hb.isEmpty then
      sb ++= s"(* SIGMA:TODO nothing tells ${GeneratedText.comment(controller)} whether ${GeneratedText.comment((if l.src.name == controller then l.dst else l.src).name)} " +
        "is alive: it serves, and the interface names no heartbeat point. *)\nCommLost := FALSE;\n"
    else
      // F_0107 — every count stops at its limit: an INT that went on turned negative after 32 767 s, and
      // the alarm went away with the link still lost.
      sb ++= "IF Tick_1s THEN\n"
      if ok.isDefined then
        sb ++= s"    IF Ok THEN StaleSeconds := 0; ELSIF StaleSeconds < $t THEN StaleSeconds := StaleSeconds + 1; END_IF\n    Ok := FALSE;\n"
      hb.foreach { m =>
        val v = s"${l.block}.${m.ident}"
        sb ++= s"    IF $v <> LastHb THEN HbStale := 0; LastHb := $v; ELSIF HbStale < $t THEN HbStale := HbStale + 1; END_IF\n"
      }
      sb ++= "END_IF\n"
      val lost = ok.map(_ => s"StaleSeconds >= $t").toList ++ hb.map(_ => s"HbStale >= $t")
      sb ++= s"CommLost := ${lost.mkString(" OR ")};\n"

  private def sender(sb: StringBuilder, l: InterfaceLayout, io: Map[String, String]): Unit =
    header(sb, l, s"sent to ${l.dst.name}")
    sb ++= s"PROGRAM PRG_${l.block}_Out\n"
    if !l.header then sb ++= "VAR_OUTPUT\n    CommLost : BOOL;  (* alarm: the device stopped answering *)\nEND_VAR\n"
    sb ++= (if l.header then "VAR\n    HbSeconds : INT;\n    Period : TON;\n" else "VAR\n    Period : TON;\n")
    sb ++= statics(l)
    if !l.header then sb ++= deviceStatics(l)
    sb ++= "END_VAR\n"
    sb ++= s"Period(IN := NOT Period.Q, PT := T#${l.iface.updatePeriodMs}MS);\n"
    if l.header then
      sb ++= "IF Tick_1s THEN\n    HbSeconds := HbSeconds + 1;\n"
      sb ++= s"    IF HbSeconds >= ${l.iface.heartbeatS} THEN\n"
      sb ++= s"        HbSeconds := 0;\n        ${l.block}.Heartbeat := ${l.block}.Heartbeat + 1;\n    END_IF\nEND_IF\n"
      sb ++= s"${l.block}.Version := ${l.version};\n"
    l.members.foreach { m =>
      val source = io.getOrElse(m.tag, throw IllegalArgumentException(
        s"interface '${l.iface.name}': '${m.tag}' is not a signal of controller '${l.src.name}'"))
      sb ++= s"${l.block}.${m.ident} := $source;\n"
    }
    if l.iface.protocol == Protocol.ModbusTcp then pack(sb, l)
    transport(sb, l)
    if !l.header then deviceWatch(sb, l)
    sb ++= "END_PROGRAM\n\n"

  private def receiver(sb: StringBuilder, l: InterfaceLayout): Unit =
    header(sb, l, s"received from ${l.src.name}")
    sb ++= s"PROGRAM PRG_${l.block}_In\n"
    if l.header then
      sb ++= "VAR_OUTPUT\n    CommLost : BOOL;  (* alarm: the heartbeat stood still for twice its period *)\n"
      sb ++= "    VersionMismatch : BOOL;  (* alarm: the two ends were generated from different layouts *)\nEND_VAR\n"
    else sb ++= "VAR_OUTPUT\n    CommLost : BOOL;  (* alarm: the device stopped answering *)\nEND_VAR\n"
    sb ++= "VAR\n    Period : TON;\n"
    sb ++= statics(l)
    sb ++= (if l.header then "    LastHeartbeat : DINT;\n    StaleSeconds : INT;\n" else deviceStatics(l))
    l.members.foreach(m => sb ++= s"    Last_${m.ident} : ${stType(m)};\n")
    sb ++= "END_VAR\n"
    sb ++= s"Period(IN := NOT Period.Q, PT := T#${l.iface.updatePeriodMs}MS);\n"
    transport(sb, l)
    if l.iface.protocol == Protocol.ModbusTcp then unpack(sb, l)
    if l.header then
      val limit = 2 * l.iface.heartbeatS
      sb ++= "IF Tick_1s THEN\n"
      sb ++= s"    IF ${l.block}.Heartbeat <> LastHeartbeat THEN\n        StaleSeconds := 0;\n        LastHeartbeat := ${l.block}.Heartbeat;\n"
      // F_0107 — up to the limit only, as in `deviceWatch`.
      sb ++= s"    ELSIF StaleSeconds < $limit THEN StaleSeconds := StaleSeconds + 1;\n    END_IF\nEND_IF\n"
      sb ++= s"CommLost := StaleSeconds >= $limit;\n"
      sb ++= s"VersionMismatch := ${l.block}.Version <> ${l.version};\n"
    else deviceWatch(sb, l)
    sb ++= "(* Copied only while the link lives, and only what changed: a local write survives. *)\n"
    sb ++= "IF NOT CommLost THEN\n"
    l.members.foreach { m =>
      val src = s"${l.block}.${m.ident}"
      sb ++= s"    IF $src <> Last_${m.ident} THEN\n"
      sb ++= s"        ${l.receivedIdent(m)} := $src;\n        Last_${m.ident} := $src;\n    END_IF\n"
    }
    sb ++= "END_IF\nEND_PROGRAM\n\n"

private[generators] object StInterfaces:
  val empty: StInterfaces = StInterfaces("", Vector.empty)
