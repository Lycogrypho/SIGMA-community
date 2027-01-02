package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.OpcClient

import com.sun.net.httpserver.{HttpExchange, HttpHandler}
import it.grypho.scala.sigma.core.behavior.{
  Interfaces, NodePaths, RealSignal, Scenario, ScenarioExpectation, ScenarioInjection, ScenarioStart, Tag}
import it.grypho.scala.sigma.hmi.project.ScenarioCodec
import it.grypho.scala.sigma.hmi.HttpSupport.{errorJson, read, readBody, respondJson as respond, respondThrowable}
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.opc.{OpcServer, OpcServerConfig}
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.runtime.{CellRun, ParamKey, PhaseState, RuntimeValueSource}
import upickle.default.*

import scala.util.control.NonFatal

/** Simulation-mode controller (SIGMA §3.10.6): owns the optional in-process run and exposes it
  * over the `/api/sim` REST context of [[it.grypho.scala.sigma.hmi.HmiApi]].
  *
  * **A run is every phased unit of a cell** (SIGMA F_0047, SIGMA DesignNotes §5.50): a
  * [[it.grypho.scala.sigma.runtime.CellRun CellRun]],
  * one runtime per unit on one clock, field signals shared. Each unit starts in the phase
  * asked for it, or its first, and is commanded on its own — through its PackTags, its
  * runtime nodes, or the HMI. The unit's other phases are its own, so a `ToPhase` arc
  * (M28) passes control between them.
  *
  * On [[start]] it builds the run, starts an [[it.grypho.scala.sigma.opc.OpcServer OpcServer]]
  * at `client`'s endpoint binding every unit of the cell, and connects `client` so the
  * `/api/events` SSE bridge streams live values. [[stop]] tears everything down.
  *
  * Routes (all answer with [[it.grypho.scala.sigma.hmicore.SimStatusResponse SimStatusResponse]] JSON, or 400 `{"error":…}`):
  *   - `GET  /api/sim[?unit=U]` → the status of unit `U`, or of the run's first unit
  *   - `POST /api/sim/start`    → `SimStartRequest`
  *   - `POST /api/sim/stop`     → stop
  *   - `POST /api/sim/inject`   → `SimInjectRequest`, a field signal every unit sees
  *
  * @param client         the OPC UA client shared with the SSE bridge; its
  *                        endpoint gives the in-process server its port and name
  * @param currentProject supplier of the live in-memory project (from `ProjectApi`)
  * @param opcHost        the in-process server's bind address — loopback unless
  *                        `sigma ui --opc-host` widens it (SIGMA F_0078)
  * @param nodesChanged   called once a run has started, stopped or reloaded: the server's
  *                        nodes are not the ones before it (SIGMA F_0113)
  * @param monitoring     the external endpoint `client` monitors, if any: no run starts then,
  *                        since `client` would read and write that endpoint, not the run (SIGMA F_0134)
  */
final class SimController(
    client: OpcClient,
    currentProject: () => SigmaProject,
    opcHost: String = OpcServerConfig.Loopback,
    nodesChanged: () => Unit = () => (),
    monitoring: Option[String] = None
):

  private val lock                                     = new AnyRef
  private var running: Option[(OpcServer, CellRun)]    = None
  /** Where the run was started from, so it can be rebuilt in place (M38.4) and compared against
    * the live project. */
  private var startedFrom: Option[SimController.Started] = None
  /** Injections made during this run, in tick order, each with the tick that first reads it: the
    * one after the last run (F_0017) — the raw material a scenario is recorded from (M38.8). One more
    * than [[SimController.MaxInjections]] at most, which is how [[record]] knows there were more (F_0033). */
  private var injections: Vector[(Int, String, Double)] = Vector.empty
  /** True once this run was rebuilt by [[reload]]: [[record]] refuses it (F_0051). */
  private var reloaded = false

  /** True while a simulation is active. */
  def isRunning: Boolean = lock.synchronized(running.isDefined)

  // ── lifecycle ─────────────────────────────────────────────────────────────────────────────

  /** Start the run of `cellId` with `unitId` in `phaseName` and every other unit in its
    * first phase — the form before SIGMA F_0047. */
  def start(cellId: String, unitId: String, phaseName: String): Either[String, Unit] =
    start(cellId, Map(unitId -> phaseName))

  /** Start the run of every phased unit of `cellId`, each in the phase `phases` gives for
    * it or its first. */
  def start(cellId: String, phases: Map[String, String]): Either[String, Unit] =
    lock.synchronized {
      if monitoring.isDefined then
        Left(s"this HMI monitors ${monitoring.mkString}: a simulation started here would read and write " +
          "that endpoint, not the simulation. Start the HMI without an external endpoint to simulate.")
      else if running.isDefined then Left("a simulation is already running — stop it first")
      else
        // SIGMA F_0120 — read once: the run, the server's nodes and the record of what it started
        // from are the same project, whatever is edited meanwhile.
        val raw  = currentProject()
        val proj = raw.flattenAll.getOrElse(raw)
        CellRun.of(proj.cells, cellId, proj.modes, proj.wiring, phases).flatMap { run =>
          val config = SimController.configFor(client.endpointUrl, opcHost)
          val server = new OpcServer(config)
          try
            server.start()
            // SIGMA F_0046/SIGMA F_0047 — every unit of the run is bound; other cells' units are not.
            server.loadProject(proj, run, run.units.map((u, _) => cellId -> u).toSet)
            client.connect()
            // Drive simulated time so timers and Clock/PeriodicPulse guards advance
            // without operator input (SIGMA §5.15) — one clock for the whole run.
            run.startTicking()
            running     = Some((server, run))
            startedFrom = Some(SimController.Started(raw, proj, cellId, run.units.map((u, vs) => u -> vs.phase.name).toMap))
            injections  = Vector.empty
            reloaded    = false
            nodesChanged()
            Right(())
          catch
            case e: Exception =>
              try run.stopTicking()   catch case _: Exception => ()
              try server.stop()       catch case _: Exception => ()
              try client.disconnect() catch case _: Exception => ()
              // F_0027 — a port already taken is the user's to free, not a failure in here.
              SimController.bindFailure(e) match
                case Some(why) =>
                  Left(s"the simulation's OPC UA server cannot listen on ${config.host}:${config.port} ($why): " +
                    "stop whatever else uses that port, such as another simulation, and start again")
                case None => throw e
        }
    }

  def stop(): Either[String, Unit] =
    lock.synchronized {
      running match
        case None => Left("no simulation is running")
        case Some((server, run)) =>
          run.stopTicking()
          client.disconnect()
          SimController.ended(() => server.stop(), () => { running = None; nodesChanged() })
    }

  /** A field signal, seen by every unit of the run (SIGMA DesignNotes §5.50). */
  def inject(tag: String, value: Double): Either[String, Unit] = withRun { (_, run) =>
    val readAt = run.inject(Tag(tag), RealSignal(value.toFloat))
    if injections.sizeIs <= SimController.MaxInjections then injections = injections :+ (readAt, tag, value)
  }

  // ── clock control (M38.2) — the whole run's ───────────────────────────────────────────────────────

  /** Stop the free-running clock without ending the run, so a transition can be
    * watched rather than inferred. */
  def pause(): Either[String, Unit] = withRun((_, run) => run.stopTicking())

  def resume(): Either[String, Unit] = withRun((_, run) => run.startTicking())

  /** Advance every unit exactly one tick. Allowed while free-running too — it simply
    * inserts a tick — but the reason it exists is stepping a paused run. */
  def step(): Either[String, Unit] = withRun((_, run) => run.stepOnce())

  private def withRun(f: (OpcServer, CellRun) => Unit): Either[String, Unit] =
    lock.synchronized {
      running match
        case None           => Left("no simulation is running")
        case Some((s, run)) => Right(f(s, run))
    }

  // ── reload (M38.4) ──────────────────────────────────────────────────────────────────────

  /** True when the project has been edited since this run started (M38.4).
    *
    * Compared by value against the project captured at `start`. The reload is
    * **offered, not applied**: a project mid-keystroke is often momentarily
    * nonsensical even though it passes `Validate`, and silently restarting the
    * run on it destroys the very context P20 exists to protect.
    */
  def modelChanged: Boolean = lock.synchronized {
    startedFrom.exists(_.raw != currentProject())
  }

  /** Rebuild the run from the current project, keeping it going.
    *
    * Preserves every unit's signals, outer state and parameter values, so the fix is
    * visible *in the run being debugged* rather than in a fresh one. Timers and the tick
    * count restart: they are properties of the phases that just changed, and carrying them
    * across an edit would report a duration the new model never ran for.
    *
    * Refuses when the edit removed what the run is about — that is not a reload, it is a
    * different simulation, and resuming would quietly test something the user did not ask
    * about.
    */
  def reload(): Either[String, Unit] =
    lock.synchronized {
      (running, startedFrom) match
        case (Some((server, old)), Some(SimController.Started(_, oldProj, cellId, phases))) =>
          val raw     = currentProject()
          val proj    = raw.flattenAll.getOrElse(raw)
          val carried = old.atBoundary(old.units.map((u, vs) => u -> CellRun.Carried(vs.snapshot, vs.params)).toMap)
          for
            cell <- proj.cells.find(_.name == cellId).toRight(s"unknown cell '$cellId'")
            // A unit the edit removed is dropped from what was asked, not refused: the
            // run is the cell, and the cell now has one unit fewer.
            asked = phases.filter((u, _) => cell.units.exists(_.id == u))
            run  <- CellRun.of(proj.cells, cellId, proj.modes, proj.wiring, asked, carried)
            _    <- SimController.swap(old, run,
                      bindNext = () => server.loadProject(proj, run, run.units.map((u, _) => cellId -> u).toSet),
                      bindOld  = () => server.loadProject(oldProj, old, old.units.map((u, _) => cellId -> u).toSet),
                      nodesChanged)
          yield
            running     = Some((server, run))
            startedFrom = Some(SimController.Started(raw, proj, cellId, run.units.map((u, vs) => u -> vs.phase.name).toMap))
            reloaded    = true
        case _ => Left("no simulation is running")
    }

  // ── recording (M38.8) ──────────────────────────────────────────────────────────────────

  /** Turn what has been done by hand into a [[it.grypho.scala.sigma.core.behavior.Scenario Scenario]].
    *
    * The injections an engineer made while chasing a problem *are* the scenario
    * they were building; capturing them turns a manual run that finally worked
    * into a regression test at the moment it is proven, rather than asking them
    * to retype it.
    *
    * Every unit that has left Stopped is a start, in the phase it started in, and its
    * state **now** is one expectation at the current tick (SIGMA F_0047). A unit still stopped
    * was never started, and a replay must not start it either. More expectations would be
    * guesswork about which intermediate states were meant.
    *
    * Refused past [[SimController.MaxInjections]]: a scenario without all of them would not replay the
    * run (F_0033). Refused after a [[reload]] too: the run went on from the states it had, with its ticks
    * counted again from 0, while a replay starts every unit from Stopped (F_0051).
    */
  def record(name: String): Either[String, Scenario] =
    lock.synchronized {
      (running, startedFrom) match
        // Between two ticks, so that the states expected are those of the tick they are expected at.
        case (Some((_, run)), Some(SimController.Started(_, _, cellId, phases))) => run.atBoundary {
          val started = run.units.filter((_, vs) => vs.snapshot.phaseState != PhaseState.Stopped)
          if name.trim.isEmpty then Left("scenario name must not be blank")
          else if started.isEmpty then Left("no unit has been started, so there is nothing to record")
          else if reloaded then
            Left("this run was reloaded after an edit, and a scenario cannot start from the states it had then: " +
              "stop it, start again and record the new run")
          else if injections.sizeIs > SimController.MaxInjections then
            Left(s"this run has had more than ${SimController.MaxInjections} injections, too many for a scenario: " +
              "stop it, start again and record a shorter one")
          else
            val at = run.tickCount
            Right(Scenario(
              name         = name.trim,
              cell         = cellId,
              starts       = started.map((u, vs) => ScenarioStart(u, phases.getOrElse(u, vs.phase.name))),
              // At least one tick, and never fewer than the last injection needs.
              ticks        = injections.map(_._1).foldLeft(math.max(1, at))(math.max),
              injections   = injections.map((t, tag, v) => ScenarioInjection(t, Tag(tag), v)),
              expectations = started.map((u, vs) =>
                ScenarioExpectation(at, vs.snapshot.phaseState.toString, unit = Some(u)))
            ))
        }
        case _ => Left("no simulation is running")
    }

  // ── HTTP handler ─────────────────────────────────────────────────────────────────────────

  /** The status of the run's first unit. */
  private[hmi] def status: SimStatusResponse = status(None)

  /** The status of `unit`, or of the run's first unit; the run-wide fields — the clock,
    * the cell, its units, whether the model changed — are the same for every unit. All of one tick
    * (F_0035). */
  private[hmi] def status(unit: Option[String]): SimStatusResponse = lock.synchronized {
    running match
      case None => SimStatusResponse(running = false)
      case Some((_, run)) =>
        val (unitId, vs) = unit.flatMap(u => run.source(u).map(u -> _)).getOrElse(run.units.head)
        val edited = modelChanged   // compares two projects, so before the clock is held
        run.atBoundary(statusOf(run, unitId, vs, edited))
  }

  private def statusOf(run: CellRun, unitId: String, vs: RuntimeValueSource, edited: Boolean): SimStatusResponse =
    val snap = vs.snapshot
    SimStatusResponse(
      running      = true,
      // The *active* phase, not the one started: a `ToPhase` hand-off (M28)
      // changes it, and reporting the operator's original choice would make
      // the sequencer's own behaviour invisible.
      phase        = Some(vs.activePhaseName),
      ticking      = run.isTicking,
      tickCount    = run.tickCount,
      elapsedMs    = vs.elapsedMs,
      outerState   = Some(snap.phaseState.toString),
      subStatuses  = snap.activeSubStatuses,
      // Idle EMs are omitted rather than sent as empty: the question the
      // panel asks is "what is commanded now".
      activations  = snap.activations.flatMap(a => a.activeState.map(a.emId -> _)).toMap,
      conditions   = vs.conditionTruths,
      timeline     = vs.history.map(e =>
        SimTransitionNode(e.tickIndex, e.elapsedMs, e.phase, e.from, e.to, e.subStatus)),
      modelChanged = edited,
      // M42.12 — the mode in force, the vocabulary to choose from, and what
      // the run last refused. The modes come from the project rather than a
      // frontend copy: a project may declare its own beyond the standard three.
      mode         = Some(snap.mode),
      // SIGMA F_0120 — the modes the run was built with, which its mode commands are checked against.
      modes        = startedFrom.fold(currentProject().modes)(_.flat.modes).map(m => SimModeNode(m.name, m.number)),
      refusal      = snap.refusal.map(r => s"${r.what} refused — ${r.reason}"),
      requestedMode = vs.requestedMode,
      params       = paramNodes(run.cell, unitId, vs),
      cell         = Some(run.cell),
      units        = run.units.map(_._1),
      unit         = Some(unitId),
      received     = startedFrom.fold(Vector.empty[String])(s =>
                       Interfaces.cellExchange(s.flat.cells, s.flat.wiring, run.cell).forced),
      controllers  = AcFaceplate.nodes(vs.acRecords),
      scanFailures = run.scanFailures._1,
      scanFailure  = run.scanFailures._2
    )

  /** A unit's parameters for the panel (SIGMA F_0004 step 6), each with the node path the OPC
    * namespace built for it — one definition, `NodePaths`, under the unit's controller.
    *
    * SIGMA F_0120 — from the flattened project the run was started from, the one the server built
    * its nodes from: a cell renamed or a controller reassigned during the run moves no node
    * until a reload. A unit that project does not hold has no parameters to show, rather than
    * a guessed path. */
  private def paramNodes(cell: String, unit: String, vs: RuntimeValueSource): Vector[SimParamNode] =
    val root = startedFrom.flatMap(_.flat.cells.find(_.name == cell))
      .flatMap(c => c.units.find(_.id == unit).map(u => NodePaths.unit(c, u)))
    // SIGMA F_0014 — a Str's text beside a number of 0, every node with its kind.
    root.fold(Vector.empty[SimParamNode])(root => vs.paramRows.map { (key, p, v) =>
      val (value, text) = v.fold(t => (0.0, t), n => (n, ""))
      key match
        case ParamKey.OfPhase(ph, n) =>
          SimParamNode("phase", ph, n, p.unit, p.min, p.max, value, NodePaths.phaseParam(root, ph, n), p.kind.toString, text)
        case ParamKey.OfEm(em, n) =>
          SimParamNode("em", em, n, p.unit, p.min, p.max, value, NodePaths.emParam(root, em, n), p.kind.toString, text)
    })

  /** The single dispatch handler for the `/api/sim` context. */
  val handler: HttpHandler = (exchange: HttpExchange) =>
    try route(exchange)
    catch case e: Exception => respondThrowable(exchange, 500, e)

  private def route(exchange: HttpExchange): Unit =
    val method = exchange.getRequestMethod
    val path   = exchange.getRequestURI.getPath
    (method, path) match
      case ("GET", "/api/sim") =>
        respond(exchange, 200, write(status(SimController.unitParam(exchange.getRequestURI.getRawQuery))))

      case ("POST", "/api/sim/start") =>
        val req = read[SimStartRequest](readBody(exchange))
        complete(exchange, start(req.cell, req.startPhases), Option.when(req.unit.nonEmpty)(req.unit))

      case ("POST", "/api/sim/stop") =>
        complete(exchange, stop())

      case ("POST", "/api/sim/inject") =>
        val req = read[SimInjectRequest](readBody(exchange))
        complete(exchange, inject(req.tag, req.value))

      // Clock control (M38.2) and reload (M38.4).
      case ("POST", "/api/sim/pause")  => complete(exchange, pause())
      case ("POST", "/api/sim/resume") => complete(exchange, resume())
      case ("POST", "/api/sim/step")   => complete(exchange, step())
      case ("POST", "/api/sim/reload") => complete(exchange, reload())

      // Returns the scenario rather than saving it: this controller reads the
      // project and never writes it, so adding it is `ProjectApi`'s business and
      // the caller posts it there (M38.8).
      case ("POST", "/api/sim/record") =>
        val req = read[SimRecordRequest](readBody(exchange))
        record(req.name) match
          case Right(sc) => respond(exchange, 200, write(ScenarioCodec.of(sc)))
          case Left(err) => respond(exchange, 400, errorJson(err))

      case _ =>
        respond(exchange, 404, errorJson(s"no route for $method $path"))

  private def complete(exchange: HttpExchange, result: Either[String, Unit], unit: Option[String] = None): Unit =
    result match
      case Right(_)  => respond(exchange, 200, write(status(unit)))
      case Left(err) => respond(exchange, 400, errorJson(err))

object SimController:

  /** The injections of a run that can be recorded (F_0033): about 1 MB of memory, and 0.5 MB in the
    * project's file once the scenario is saved. */
  private[hmi] val MaxInjections = 10000

  /** Replace the running `old` by `next` on the server: stop `old`'s clock, bind `next`, and
    * start `next`'s clock if `old`'s was running.
    *
    * When binding `next` fails, `old` goes on as it was (SIGMA F_0152): bound again and ticking if it
    * was. Before, the run stayed "running" on a stopped clock, with no way back but a stop.
    *
    * `nodesChanged` is called either way (F_0023): binding `next` takes `old`'s nodes down before
    * it can fail, so what is bound again is new nodes too. */
  private[hmi] def swap(
      old: CellRun, next: CellRun, bindNext: () => Unit, bindOld: () => Unit, nodesChanged: () => Unit
  ): Either[String, Unit] =
    val wasTicking = old.isTicking
    old.stopTicking()
    try
      bindNext()
      if wasTicking then next.startTicking()
      nodesChanged()
      Right(())
    catch
      case NonFatal(e) =>
        try bindOld() catch case NonFatal(_) => ()
        if wasTicking then old.startTicking()
        nodesChanged()
        Left(s"reload failed: ${e.getMessage}")

  /** Close a run whose clock is stopped: its server, then `done`, whether the server closed or not
    * (F_0035). A failure left the run "running" on a server that was gone, with no way back. */
  private[hmi] def ended(stopServer: () => Unit, done: () => Unit): Either[String, Unit] =
    try
      stopServer()
      Right(())
    catch
      case NonFatal(e) =>
        Left("the simulation ended, but its OPC UA server did not close in order: " +
          Option(e.getMessage).getOrElse(e.getClass.getSimpleName))
    finally done()

  /** The system's reason when `e` comes of an address or port that could not be bound (F_0027). */
  private[hmi] def bindFailure(e: Throwable): Option[String] =
    Iterator.iterate(Option(e))(_.flatMap(t => Option(t.getCause))).takeWhile(_.isDefined).take(20).flatten
      .collectFirst { case b: java.net.BindException => b.getMessage }

  /** What a run was started from (SIGMA F_0120): the project as edited, to tell when it changed;
    * the flattened project the run and its server's nodes were built from, which the panel
    * reads; the cell; and each unit's starting phase, to rebuild it in place (M38.4). */
  private[hmi] final case class Started(
      raw: SigmaProject, flat: SigmaProject, cell: String, phases: Map[String, String])

  /** The `unit` of a query string `unit=U-01&…`, decoded by [[HttpSupport.parseQuery]]; `None`
    * when absent, empty or not decodable (SIGMA F_0123: its own decoder answered 500 to `%zz`). */
  private[hmi] def unitParam(rawQuery: String): Option[String] =
    HttpSupport.parseQuery(rawQuery).get("unit").filter(_.nonEmpty)

  /** Derive the [[OpcServerConfig]] (port + server name) from an
    * `opc.tcp://host:port/serverName` endpoint, bound to `host`, so the in-process
    * simulation server listens where `client` will connect. The host was left at the
    * config's default until SIGMA F_0078 — every interface, anonymously. */
  private[hmi] def configFor(endpointUrl: String, host: String): OpcServerConfig =
    val afterScheme = endpointUrl.stripPrefix("opc.tcp://")
    val slash       = afterScheme.indexOf('/')
    val hostPort    = if slash >= 0 then afterScheme.substring(0, slash) else afterScheme
    val serverName  = if slash >= 0 then afterScheme.substring(slash + 1) else "sigma"
    // The last colon: an IPv6 address, in brackets, has colons of its own (F_0035).
    val port        = hostPort.substring(hostPort.lastIndexOf(':') + 1).toIntOption.getOrElse(4840)
    OpcServerConfig(host = host, port = port, serverName = serverName)
