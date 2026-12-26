package it.grypho.scala.sigma.cli

import it.grypho.scala.sigma.comm.{BrowsedNode, ModbusValueSource, OpcClient, OpcSecurity}
import it.grypho.scala.sigma.signals.{IntSignal, ModbusRegister, SignalValue, Tag}
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.eclipse.milo.opcua.stack.core.types.enumerated.NodeClass

/** Standalone PLC connectivity check.
  *
  * Connects to a soft PLC via OPC UA or Modbus TCP and prints `PASS` or `FAIL` with detail.
  * It leaves the device as it found it (SIGMA F_0135): Modbus reads a holding register, and writes
  * one only when `--register` names it, then puts the original value back; OPC UA browses for
  * variables outside namespace 0 and the Server object, which every server has. Requires no SIGMA project — only
  * `sigma-comm`'s clients (SIGMA F_0093).
  */
object SmokeCheck:

  /** Returns the process exit code: 0 for PASS (or `--help`), 1 for FAIL or a
    * usage error. A connectivity *check* that exits 0 when it fails is a check
    * nothing can consume — which it was until SIGMA F_0037. */
  def run(args: Array[String]): Int =
    if args.contains("--help") || args.contains("-h") then
      println(smokeHelpText)
      return 0
    parseArgs(args) match
      case Left(why) =>
        println(s"[smoke-check] ERROR: $why")
        1
      case Right(p) =>
        p.protocol match
          case "modbus" => runModbus(p)
          case "opc-ua" => runOpcUa(p)
          case other    =>
            println(s"[smoke-check] ERROR: unknown protocol '$other'. Use opc-ua or modbus.")
            1

  private case class Params(
    host:     String      = "127.0.0.1",
    port:     Int         = -1,
    protocol: String      = "opc-ua",
    register: Option[Int] = None
  )

  /** The options, or why they cannot be used: a port that is not 0–65535, or a register that is
    * not a holding-register address, is a usage error, not a stack trace (SIGMA F_0135). */
  private def parseArgs(raw: Array[String]): Either[String, Params] =
    import CliArgs.wholeNumber as number
    def go(i: Int, p: Params): Either[String, Params] =
      if i >= raw.length then Right(p)
      else raw(i) match
        case "--host"     if i + 1 < raw.length => go(i + 2, p.copy(host = raw(i + 1)))
        case "--protocol" if i + 1 < raw.length => go(i + 2, p.copy(protocol = raw(i + 1)))
        case "--port"     if i + 1 < raw.length =>
          number("--port", raw(i + 1), CliArgs.MaxPort).flatMap(n => go(i + 2, p.copy(port = n)))
        // The probe takes this register and the next, so the last address is 65534.
        case "--register" if i + 1 < raw.length =>
          number("--register", raw(i + 1), 65534).flatMap(n => go(i + 2, p.copy(register = Some(n))))
        case _ => go(i + 1, p)
    go(0, Params())

  private def runModbus(p: Params): Int =
    val port     = if p.port < 0 then 502 else p.port
    val address  = p.register.getOrElse(0)
    val probeTag = Tag("__smoke_probe__")
    // SIGMA F_0184 — the two registers as a DINT: its 32 bits come back as they were, whatever they
    // mean on the device. Read as a REAL, every NaN pattern was put back as 0x7FC00000.
    val mapping  = Map(probeTag -> ModbusRegister.HoldingDint(address))
    println(s"[smoke-check] protocol=modbus  host=${p.host}  port=$port")
    println(s"[smoke-check] reading holding registers $address–${address + 1} ...")
    try
      val vs = ModbusValueSource(p.host, port, mapping)
      try
        vs.read(probeTag) match
          case None =>
            println(s"[smoke-check] FAIL — read returned None (no holding registers at $address–${address + 1}?)")
            1
          case Some(original) =>
            println(s"[smoke-check] read=$original")
            if p.register.isEmpty then
              println("[smoke-check] read only: nothing was written. Give --register <n> for a write")
              println("[smoke-check] round trip on registers n and n+1, which are put back afterwards.")
              println("PASS")
              0
            else roundTrip(vs, probeTag, original)
      finally vs.disconnect()
    catch
      case e: Exception =>
        println(s"[smoke-check] FAIL — ${e.getClass.getSimpleName}: ${e.getMessage}")
        1

  /** Writes a value other than `original`, reads it back, and writes `original` again whatever
    * happened: the register is the device's, not the check's. */
  private def roundTrip(vs: ModbusValueSource, tag: Tag, original: SignalValue): Int =
    val probe = if original == IntSignal(42) then IntSignal(43) else IntSignal(42)
    println(s"[smoke-check] writing $probe, then putting $original back ...")
    val seen     = try { vs.write(tag, probe); vs.read(tag) } finally vs.write(tag, original)
    val restored = vs.read(tag).contains(original)
    if !restored then println(s"[smoke-check] FAIL — could not put $original back: check the register")
    seen match
      case Some(v) if v == probe =>
        println(s"[smoke-check] read=$v")
        if restored then
          println("PASS")
          0
        else 1
      case Some(v) =>
        println(s"[smoke-check] FAIL — expected $probe but got $v (register encoding mismatch?)")
        1
      case None =>
        println("[smoke-check] FAIL — read back returned None")
        1

  private def runOpcUa(p: Params): Int =
    val port = if p.port < 0 then 4840 else p.port
    val url  = s"opc.tcp://${p.host}:$port/sigma"
    println(s"[smoke-check] protocol=opc-ua  endpoint=$url")
    println("[smoke-check] connecting and browsing variables ...")
    val client = OpcClient(url, OpcSecurity.anonymous)
    try
      client.connect()
      val vars = applicationVariables(client.browse(_))
      println(s"[smoke-check] discovered ${vars.size} variable(s) outside namespace 0")
      if vars.nonEmpty then
        vars.take(5).foreach(n => println(s"  - ${n.browseName}  (${n.nodeId})"))
        if vars.size > 5 then println(s"  ... and ${vars.size - 5} more")
        println("PASS")
        0
      else
        println("[smoke-check] FAIL — the server answers, but serves no variable of its own: is the")
        println("[smoke-check]        PLC's application downloaded and its namespace published?")
        1
    catch
      case e: Exception =>
        println(s"[smoke-check] FAIL — ${e.getClass.getSimpleName}: ${e.getMessage}")
        1
    finally client.disconnect()

  /** The variables of the server's application, through `browse` (a node's direct children):
    * every one under Objects outside namespace 0, except under the Server object. Namespace 0
    * is the server's own (~170 diagnostics) and the Server object holds the rest of them,
    * Milo's per-session diagnostics in the server's local namespace included: both prove the
    * connection, not the application (SIGMA F_0135, SIGMA F_0142). */
  private[cli] def applicationVariables(browse: NodeId => Vector[BrowsedNode]): Vector[BrowsedNode] =
    def walk(id: NodeId): Vector[BrowsedNode] = browse(id).flatMap { n =>
      if n.nodeId == ServerObject then Vector.empty
      else n.nodeClass match
        case NodeClass.Variable => Vector(n)
        case NodeClass.Object   => walk(n.nodeId)
        case _                  => Vector.empty
    }
    walk(ObjectsFolder).filter(_.nodeId.getNamespaceIndex.intValue != 0)

  private val ObjectsFolder = new NodeId(0, 85)
  private val ServerObject  = new NodeId(0, 2253)

  val smokeHelpText: String =
    """|Usage: sigma smoke-check [options]
       |
       |Connects to a running soft PLC and checks that it answers.
       |No SIGMA project file required. Nothing is left changed on the device.
       |
       |Options:
       |  --host <address>            PLC hostname or IP address (default: 127.0.0.1)
       |  --port <port>               TCP port (default: 4840 for opc-ua, 502 for modbus)
       |  --protocol [opc-ua|modbus]  Connection protocol (default: opc-ua)
       |  --register <n>              Modbus only: also write holding registers n and n+1,
       |                              read them back, and put the original value back
       |  -h, --help                  Show this help message
       |
       |OPC UA behaviour:
       |  Connects to <host>:<port>/sigma, browses the Variable nodes, and prints
       |  PASS if at least one lies outside namespace 0 and outside the Server
       |  object (the server's own diagnostics, which every server has).
       |
       |Modbus behaviour:
       |  Reads holding registers 0 and 1 and prints PASS if they answer; nothing
       |  is written. With --register <n> it writes the 32-bit integer 42 (43 if
       |  they already hold 42) to registers n and n+1, reads it back, writes the
       |  original 32 bits again, and prints PASS if both the round trip and the
       |  restore succeed.
       |
       |Examples:
       |  sigma smoke-check --protocol opc-ua  --host 192.168.1.10 --port 4840
       |  sigma smoke-check --protocol modbus  --host 192.168.1.10 --port 502
       |  sigma smoke-check --protocol modbus  --host localhost     --port 5020 --register 100
       |""".stripMargin
