package it.grypho.scala.sigma.hmifrontend

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.PhaseCommandNames
import org.scalajs.dom

import scala.concurrent.{ExecutionContext, Future}
import scala.scalajs.js
import scala.scalajs.js.Thenable.Implicits.*

/** Client-side transport seam for the live channel (SIGMA §3.10.5).
  *
  * This is the **only** code in the frontend that touches `EventSource`.  It
  * connects to the existing `GET /api/events` Server-Sent-Events stream, parses
  * `{nodeId, value}` frames, and republishes them as a reactive
  * `Var[Map[String, Double]]` keyed by the full OPC UA node-id string
  * (`ns=<idx>;s=<path>`).  Command writes go back through the existing
  * `POST /api/write` endpoint.  Swapping SSE for WebSocket later means rewriting
  * only this object — no UI component references `EventSource` directly.
  *
  * Boolean signals are surfaced as `1.0` / `0.0`; numeric signals pass through;
  * `null` / string frames are ignored.
  */
object MonitoringService:

  /** Live node values keyed by full node-id string (`ns=…;s=…`). */
  val values: Var[Map[String, Double]] = Var(Map.empty)

  /** True while an SSE connection is open: set when the stream opens, not when it is asked for
    * (SIGMA F_0155), so a stream refused at the start never shows as monitoring. */
  val connected: Var[Boolean] = Var(false)

  /** What the operator is told when the browser closes the stream for good: refused (a 401 on
    * a guarded HMI), never opened, or ended with nothing running (a 204, F_0027). A dropped stream that the browser is retrying is not this. */
  val StreamLost: String = "Live values stopped: the server refused the event stream or has nothing to show. Start a simulation, or press Monitor to try again."

  /** The SIGMA namespace index, learned from the first frame of each stream.  Needed to
    * address WRITE_ONLY command nodes that never appear in the stream. */
  val nsIndex: Var[Option[Int]] = Var(None)

  private var source: Option[dom.EventSource] = None

  /** Whether this stream has given [[nsIndex]]: another server's may be another (F_0027). */
  private var nsLearnt: Boolean = false

  /** Open the SSE stream.  Idempotent — a second call while connected is a no-op. */
  def connect(): Unit =
    if source.isEmpty then
      nsLearnt = false
      val es = new dom.EventSource("/api/events")
      es.onmessage = (e: dom.MessageEvent) => onFrame(e.data.asInstanceOf[String])
      es.onopen = (_: dom.Event) => { nsLearnt = false; connected.set(true) }
      // SIGMA F_0155 — while the browser retries (CONNECTING) the source is kept; once it has given up
      // (CLOSED: a refusal such as a 401) the source is dropped and the operator told, so the
      // next connect() opens a new one rather than doing nothing.
      es.onerror = (_: dom.Event) =>
        if es.readyState == MonitoringService.Closed then lost()
        else connected.set(false)
      source = Some(es)

  /** The `readyState` of an `EventSource` the browser has given up on. */
  private val Closed: Int = 2

  /** The stream is gone for good: forget it, so a new connect() can open another, and say so. */
  private def lost(): Unit =
    disconnect()
    AppState.errorVar.set(Some(StreamLost))

  /** Close the SSE stream and clear all live values. */
  def disconnect(): Unit =
    source.foreach(_.close())
    source = None
    connected.set(false)
    values.set(Map.empty)

  /** Look up a live value by matching any node-id whose `s=` identifier equals
    * `pathId`, ignoring the namespace index. */
  def valueFor(live: Map[String, Double], pathId: String): Option[Double] =
    live.collectFirst { case (nid, v) if nid.endsWith(s";s=$pathId") => v }

  /** A write the server answered with an error status (SIGMA F_0153): its message is the server's
    * reason, or the status when the answer gives none. `fetch` fails only when nothing came
    * back, so without this a 400 or a 500 read as success. */
  final class WriteRefused(message: String) extends Exception(message)

  /** What the operator is told when a write could not be sent: no frame has given the
    * namespace index yet. */
  val NotYetConnected: String = "No live data yet, so nothing was sent; try again in a moment."

  /** Write `value` to `pathId` on the SIGMA namespace via `POST /api/write`, saying whether
    * anything was sent and resolving once the server has answered: `false` while the
    * namespace index is still unknown, so a caller can tell the operator rather than drop the
    * value silently (SIGMA F_0004 step 6); failed with [[WriteRefused]] when the server refuses it. */
  def writeValue(pathId: String, value: Double)(using ExecutionContext): Future[Boolean] =
    nsIndex.now() match
      case None     => Future.successful(false)
      case Some(ns) => post(ns, pathId, value.toString).map(_ => true)

  /** As [[writeValue]], a text — a `Str` parameter's, whose node takes it as typed (SIGMA F_0014). */
  def writeText(pathId: String, text: String)(using ExecutionContext): Future[Boolean] =
    nsIndex.now() match
      case None     => Future.successful(false)
      case Some(ns) => post(ns, pathId, text).map(_ => true)

  /** A PackML command through the unit's PackTags (M42.18): the command's number
    * into `packml/Command/CntrlCmd`, then `packml/Command/CmdChangeRequest` once
    * the server has taken the first. Ordered, not fired together: a browser may
    * deliver two requests in either order, and the request arriving before its
    * command is a command of 0. When the first is refused the second is not sent
    * and the future fails (SIGMA F_0153): the runtime keeps the last command, so a
    * request after a refused Abort would re-run the previous one. Resolves at once,
    * sending nothing, for a command the vocabulary lacks or while the namespace
    * index is unknown. */
  def sendPackMlCommand(unitPath: String, command: String)(using ExecutionContext): Future[Unit] =
    PhaseCommandNames.cntrlCmd.get(command).fold(Future.unit) { n =>
      ordered(s"$unitPath/packml/Command/CntrlCmd" -> n.toDouble,
              s"$unitPath/packml/Command/CmdChangeRequest" -> 1.0)
    }

  /** A mode selection through the unit's PackTags (M42.18): the number into
    * `packml/Command/UnitMode`, then `packml/Command/UnitModeChangeRequest`. */
  def sendPackMlMode(unitPath: String, number: Int)(using ExecutionContext): Future[Unit] =
    ordered(s"$unitPath/packml/Command/UnitMode" -> number.toDouble,
            s"$unitPath/packml/Command/UnitModeChangeRequest" -> 1.0)

  private def ordered(first: (String, Double), second: (String, Double))(using ExecutionContext): Future[Unit] =
    nsIndex.now() match
      case None     => Future.unit
      case Some(ns) =>
        post(ns, first._1, first._2.toString).flatMap(_ => post(ns, second._1, second._2.toString))

  /** One write, failed with [[WriteRefused]] unless the server answered it with success. */
  private def post(ns: Int, pathId: String, value: String)(using ExecutionContext): Future[Unit] =
    postRaw(ns, pathId, value).flatMap { resp =>
      if resp.ok then Future.unit
      else resp.text().toFuture.flatMap(body => Future.failed(WriteRefused(reason(resp.status, body))))
    }

  /** The server's `{"error": …}`, or the status when the body carries none. */
  private def reason(status: Int, body: String): String =
    val said = scala.util.Try(js.JSON.parse(body).selectDynamic("error")).toOption
      .filter(e => js.typeOf(e) == "string").map(_.asInstanceOf[String]).filter(_.nonEmpty)
    said.getOrElse(s"the server refused the write (HTTP $status)")

  private def postRaw(ns: Int, pathId: String, value: String)(using ExecutionContext): Future[dom.Response] =
    val nodeId = s"ns=$ns;s=$pathId"
    val body   =
      s"nodeId=${js.URIUtils.encodeURIComponent(nodeId)}&value=${js.URIUtils.encodeURIComponent(value)}"
    val init = js.Dynamic.literal(
      "method"  -> "POST",
      "headers" -> js.Dictionary("Content-Type" -> "application/x-www-form-urlencoded"),
      "body"    -> body
    )
    Http.fetch("/api/write", init.asInstanceOf[dom.RequestInit])

  private def onFrame(data: String): Unit =
    try
      val obj    = js.JSON.parse(data)
      val nodeId = obj.nodeId.asInstanceOf[String]
      if !nsLearnt then parseNs(nodeId).foreach { n => nsIndex.set(Some(n)); nsLearnt = true }
      toDouble(obj.value) match
        case Some(d) => values.update(_ + (nodeId -> d))
        case None    => ()
    catch case _: Throwable => () // malformed frame — skip

  private def parseNs(nodeId: String): Option[Int] =
    // nodeId = "ns=<n>;s=<path>"
    if nodeId.startsWith("ns=") then
      val semi = nodeId.indexOf(';')
      val n    = if semi > 3 then nodeId.substring(3, semi) else nodeId.substring(3)
      n.toIntOption
    else None

  private def toDouble(v: js.Any): Option[Double] =
    (v: Any) match
      case b: Boolean => Some(if b then 1.0 else 0.0)
      case n: Double  => Some(n)
      case _          => None
