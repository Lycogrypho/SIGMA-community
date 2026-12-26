package it.grypho.scala.sigma.hmifrontend

import it.grypho.scala.sigma.hmicore.*
import org.scalajs.dom
import upickle.default.*

import scala.concurrent.{ExecutionContext, Future}
import scala.scalajs.js
import scala.scalajs.js.Thenable.Implicits.*

/** Typed HTTP client over the `/api/sim` REST endpoints (SIGMA §3.10.6).
  *
  * Drives the server-side in-process M1 simulation: `start` a phase, `inject`
  * raw instrument values, `stop`.  Every call resolves to the server's
  * [[it.grypho.scala.sigma.hmicore.SimStatusResponse SimStatusResponse]] on success or [[Left]]([[it.grypho.scala.sigma.hmicore.MutationError MutationError]]) on failure.
  * Live runtime values reach the browser through [[MonitoringService]] (the SSE
  * seam), which the UI activates when a simulation starts.
  */
object SimulationService:

  /** Through [[Http.fetch]]: a server that cannot be reached answers as a refusal (SIGMA F_0155). */
  private def post(path: String, body: Option[String])(using ExecutionContext): Future[dom.Response] =
    val init = js.Dynamic.literal("method" -> "POST")
    body.foreach { b =>
      init.updateDynamic("headers")(js.Dictionary("Content-Type" -> "application/json").asInstanceOf[js.Any])
      init.updateDynamic("body")(b.asInstanceOf[js.Any])
    }
    Http.fetch(path, init.asInstanceOf[dom.RequestInit])

  private def statusOrError(resp: dom.Response)(using ExecutionContext): Future[Either[MutationError, SimStatusResponse]] =
    resp.text().toFuture.map { text =>
      if resp.ok then
        try Right(read[SimStatusResponse](text))
        catch case e: Exception => Left(MutationError(s"Parse error: ${e.getMessage}"))
      else
        try Left(read[MutationError](text))
        catch case _ => Left(MutationError(s"HTTP ${resp.status}"))
    }

  /** The run's status as seen from `unit` (SIGMA F_0047): a run is a whole cell, and each unit
    * has its own state, phase and parameters. Without a unit, the run's first. */
  def status(unit: Option[String] = None)(using ExecutionContext): Future[Either[MutationError, SimStatusResponse]] =
    val query = unit.fold("")(u => "?unit=" + js.URIUtils.encodeURIComponent(u))
    Http.fetch("/api/sim" + query, js.Dynamic.literal("method" -> "GET").asInstanceOf[dom.RequestInit])
      .flatMap(statusOrError)

  def start(cell: String, unit: String, phase: String)(using ExecutionContext): Future[Either[MutationError, SimStatusResponse]] =
    post("/api/sim/start", Some(write(SimStartRequest(cell, unit, phase)))).flatMap(statusOrError)

  def stop()(using ExecutionContext): Future[Either[MutationError, SimStatusResponse]] =
    post("/api/sim/stop", None).flatMap(statusOrError)

  // ── clock control and reload (M38.2 / M38.4) ───────────────────────────────

  def pause()(using ExecutionContext): Future[Either[MutationError, SimStatusResponse]] =
    post("/api/sim/pause", None).flatMap(statusOrError)

  def resume()(using ExecutionContext): Future[Either[MutationError, SimStatusResponse]] =
    post("/api/sim/resume", None).flatMap(statusOrError)

  def step()(using ExecutionContext): Future[Either[MutationError, SimStatusResponse]] =
    post("/api/sim/step", None).flatMap(statusOrError)

  def reload()(using ExecutionContext): Future[Either[MutationError, SimStatusResponse]] =
    post("/api/sim/reload", None).flatMap(statusOrError)

  /** Capture the run as a scenario. Returns it rather than saving it — the sim
    * controller never writes the project, so the caller posts it (M38.8). */
  def record(name: String)(using ExecutionContext): Future[Either[MutationError, ScenarioDto]] =
    post("/api/sim/record", Some(write(SimRecordRequest(name)))).flatMap { resp =>
      resp.text().toFuture.map { text =>
        if resp.ok then
          try Right(read[ScenarioDto](text))
          catch case e: Exception => Left(MutationError(s"Parse error: ${e.getMessage}"))
        else
          try Left(read[MutationError](text))
          catch case _ => Left(MutationError(s"HTTP ${resp.status}"))
      }
    }

  def inject(tag: String, value: Double)(using ExecutionContext): Future[Either[MutationError, SimStatusResponse]] =
    post("/api/sim/inject", Some(write(SimInjectRequest(tag, value)))).flatMap(statusOrError)
