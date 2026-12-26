package it.grypho.scala.sigma.hmifrontend

import scala.scalajs.js

/** Stands in for the browser `EventSource` that jsdom does not provide.
  *
  * `MonitoringService` is the only code in the frontend that touches
  * `EventSource`, so that global is the transport seam — replacing it lets a
  * test push exact SSE frames and assert what reaches the reactive Vars, with
  * no server, no OPC session and no timing.
  *
  * The constructor is installed with `js.eval` rather than a Scala.js JS class:
  * `new dom.EventSource(url)` resolves the *global* binding, and a plain JS
  * constructor function is the most predictable thing to put there.
  */
object EventSourceStub:

  private var installed = false

  def install(): Unit =
    js.eval(
      """
      globalThis.__sseInstances = [];
      globalThis.EventSource = function (url) {
        this.url        = url;
        this.onmessage  = null;
        this.onopen     = null;
        this.onerror    = null;
        this.closed     = false;
        this.readyState = 0;
        var self = this;
        this.close = function () { self.closed = true; self.readyState = 2; };
        globalThis.__sseInstances.push(this);
      };
      """
    )
    installed = true

  def uninstall(): Unit =
    if installed then
      js.eval("delete globalThis.EventSource; globalThis.__sseInstances = [];")
      installed = false

  /** Every `EventSource` constructed since `install`. */
  def instances: js.Array[js.Dynamic] =
    js.Dynamic.global.__sseInstances.asInstanceOf[js.Array[js.Dynamic]]

  def instanceCount: Int = instances.length

  def lastUrl: Option[String] =
    instances.lastOption.map(_.url.asInstanceOf[String])

  def lastClosed: Boolean =
    instances.lastOption.exists(_.closed.asInstanceOf[Boolean])

  /** The most recent stream opens, as the browser reports it (SIGMA F_0155): OPEN, then `onopen`. */
  def open(): Unit =
    val es = last("open")
    es.readyState = 1
    call(es.onopen, "open")

  /** The most recent stream fails, left in `readyState` (0, CONNECTING: the browser retries;
    * 2, CLOSED: it has given up), then `onerror`, in the browser's order. */
  def error(readyState: Int): Unit =
    val es = last("error")
    es.readyState = readyState
    call(es.onerror, "error")

  private def last(what: String): js.Dynamic =
    instances.lastOption.getOrElse(throw new IllegalStateException(s"$what: no EventSource has been opened"))

  private def call(handler: js.Dynamic, what: String): Unit =
    if js.isUndefined(handler) || handler == null then
      throw new IllegalStateException(s"$what: the EventSource has no on$what handler")
    handler.asInstanceOf[js.Function1[js.Dynamic, Unit]](js.Dynamic.literal())

  /** Deliver one SSE frame body to the most recently opened stream. */
  def emit(data: String): Unit =
    instances.lastOption match
      case None     => throw new IllegalStateException("emit: no EventSource has been opened")
      case Some(es) =>
        val handler = es.onmessage
        if js.isUndefined(handler) || handler == null then
          throw new IllegalStateException("emit: the EventSource has no onmessage handler")
        handler.asInstanceOf[js.Function1[js.Dynamic, Unit]](js.Dynamic.literal(data = data))

  /** The exact frame body `HmiApi.toSseEvent` writes, minus the `data: ` prefix
    * and trailing blank line that `EventSource` itself strips. */
  def frame(nodeId: String, valueJson: String): String =
    s"""{"nodeId":"$nodeId","value":$valueJson}"""
