package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.*
import it.grypho.scala.sigma.hmifrontend.AppState.*
import org.scalajs.dom

import scala.concurrent.ExecutionContext.Implicits.global
import scala.scalajs.js.timers

/** What the simulation is doing, and the controls for driving it (M38).
  *
  * The milestone's premise is that "spot a problem" was the hard part: the run's
  * state was computed and none of it left the server, so a phase either arrived
  * where expected or did not, with nothing visible in between. This panel is the
  * middle — outer state, tick count, which conditions are true, and a timeline
  * of what changed — plus the controls that make the loop short: step the clock,
  * reload after a fix, and capture a proven run as a scenario.
  */
private[hmifrontend] object SimPanel:

  private val statusVar = Var[Option[SimStatusResponse]](None)
  private val recordVar = Var("")
  private val resultVar = Var[Option[ScenarioResultDto]](None)
  private var poller: Option[timers.SetIntervalHandle] = None

  /** Poll while a run is live. One second matches the tick period, so the panel
    * moves with the simulated clock rather than ahead of it. */
  private def startPolling(): Unit =
    if poller.isEmpty then
      poller = Some(timers.setInterval(1000.0) { refresh() })

  private def stopPolling(): Unit =
    poller.foreach(timers.clearInterval)
    poller = None

  def refresh(): Unit =
    SimulationService.status(selectionVar.now().unitId).foreach(polled)

  /** Why the last poll did not answer, while it has not (SIGMA F_0155): the status below it is the
    * last one received, no longer the run's. A failed poll was dropped, so a server that had
    * gone left a frozen "running" on the panel. */
  private val staleVar = Var[Option[String]](None)

  /** What the operator is told above a status the poll could not renew. */
  val StaleStatus: String = "Status not updated: "

  /** One poll's answer. The poller keeps running on a failure, so the panel recovers by
    * itself when the server answers again. */
  private[hmifrontend] def polled(r: Either[MutationError, SimStatusResponse]): Unit =
    r match
      case Right(st) =>
        staleVar.set(None)
        statusVar.set(Some(st))
        simulationRunning(st.running)
        if st.running then startPolling() else stopPolling()
      case Left(e) => staleVar.set(Some(e.error))

  /** Put `st` in front of the panel as a poll would. The render tests drive the panel
    * through this rather than a fetch, whose answer jsdom delivers after the test. */
  private[hmifrontend] def show(st: SimStatusResponse): Unit = statusVar.set(Some(st))

  private def act(f: => scala.concurrent.Future[Either[MutationError, SimStatusResponse]]): Unit =
    f.foreach {
      case Right(st) => statusVar.set(Some(st)); simulationRunning(st.running); errorVar.set(None)
      case Left(e)   => errorVar.set(Some(e.error))
    }

  def render: HtmlElement =
    div(cls := "sim-panel-detail",
      // No I/O on mount: every other view renders from `hierVar`, and the jsdom
      // render tests mount views with no `fetch` at all. Polling starts only
      // once a run is known to exist, which `App` establishes at boot.
      simRunningVar.signal --> { running => if running then startPolling() else stopPolling() },
      // SIGMA F_0047 — the status is the viewed unit's, so moving to another unit asks again.
      selectionVar.signal.map(_.unitKey).distinct --> { _ => if simRunningVar.now() then refresh() },
      onUnmountCallback { _ => stopPolling() },

      child.maybe <-- staleVar.signal.map(_.map(why => p(cls := "sim-stale", StaleStatus + why))),
      child.maybe <-- shown.map(_.map(runView)),
      // SIGMA F_0052 — built once per run and fed by signals: `runView` above is rebuilt on
      // every one-second poll, which took the focus out of any input in it and closed an
      // open dropdown before a choice could be made.
      child.maybe <-- shown.map(_.isDefined).distinct.map(r => Option.when(r)(controls)),
      child.maybe <-- statusVar.signal.combineWith(selectionVar.signal).map { (st, sel) =>
        st.filter(s => s.running && !ofViewed(s, sel)).map(elsewhere)
      },
      scenarioSection
    )

  /** Whether `st` is the status of the unit being viewed (SIGMA F_0047). A run is a whole cell,
    * so a unit of another cell — or one the run has no runtime for — is not in it, and
    * showing the run's first unit there would put another unit's state on this page. */
  private def ofViewed(st: SimStatusResponse, sel: Selection): Boolean =
    st.cell.forall(c => sel.cellName.contains(c)) && st.unit.forall(u => sel.unitId.contains(u))

  private val shown: Signal[Option[SimStatusResponse]] =
    statusVar.signal.combineWith(selectionVar.signal).map((st, sel) => st.filter(s => s.running && ofViewed(s, sel)))

  private def elsewhere(st: SimStatusResponse): HtmlElement =
    p(cls := "create-note",
      s"A simulation of cell '${st.cell.getOrElse("")}' is running (${st.units.mkString(", ")}); " +
        "this unit is not part of it.")

  // ── the live run ───────────────────────────────────────────────────────────

  private def runView(st: SimStatusResponse): HtmlElement =
    div(
      // SIGMA F_0047 — the run is the cell; say so when it is more than this unit.
      if st.units.size > 1 then
        p(cls := "create-note",
          s"Every unit of cell '${st.cell.getOrElse("")}' runs on one clock: ${st.units.mkString(", ")}.")
      else emptyNode,
      // M38.4 — offered, never applied: a project mid-keystroke often passes
      // Validate while being momentarily nonsensical, and silently restarting
      // the run on it destroys the context being debugged.
      if st.modelChanged then
        div(cls := "reload-banner",
          span("The model changed since this run started."),
          button(cls := "btn btn-sm", "Reload simulation",
            onClick --> { _ => act(SimulationService.reload()) })
        )
      else emptyNode,

      div(cls := "sim-readout",
        readout("State",  st.outerState.getOrElse("—")),
        // M42.12 — beside the state, because the state alone no longer says what
        // the machine may do next: the mode decides which commands it will take.
        // SIGMA F_0003 16c — a mode asked for mid-sequence is held, not refused, so the
        // readout shows both until the machine reaches a state that permits it.
        readout("Mode",   st.mode.getOrElse("—") +
          st.requestedMode.fold("")(r => s" → $r (pending)")),
        readout("Tick",   st.tickCount.toString),
        readout("Phase",  st.phase.getOrElse("—")),
        readout("Clock",  if st.ticking then "running" else "paused")
      ),

      // M42.12 — a mode guard refuses by design, so a command that does nothing
      // is the normal case rather than a fault. Saying which condition is holding
      // it is the difference between a gated machine and one that looks broken.
      st.refusal.fold(emptyNode)(r => div(cls := "sim-refusal", r)),

      // SIGMA F_0121 — a scan that throws is a defect of the simulation, not of the model being
      // tested: the clock keeps moving and the state does not, so it must be said.
      if st.scanFailures == 0 then emptyNode
      else div(cls := "sim-refusal sim-scan-failure",
        s"The simulation failed ${st.scanFailures} scan(s)" + st.scanFailure.fold("")(m => s": $m")),

      div(cls := "sim-clock-controls",
        // Pause/resume is one button: the two are the same decision, and two
        // buttons would leave one of them always disabled and meaningless.
        button(cls := "btn btn-sm",
          if st.ticking then "⏸ Pause" else "▶ Resume",
          onClick --> { _ => act(if st.ticking then SimulationService.pause() else SimulationService.resume()) }),
        button(cls := "btn btn-sm", "⏭ Step",
          title := "Advance exactly one tick",
          onClick --> { _ => act(SimulationService.step()) })
      ),

      if st.controllers.isEmpty then emptyNode
      else div(cls := "sim-controllers",
        h4(cls := "section-sub", "Advanced controllers"),
        st.controllers.map(acFaceplate)
      ),

      if st.activations.isEmpty then emptyNode
      else div(cls := "sim-activations",
        h4(cls := "section-sub", "Commanded now"),
        table(cls := "status-table",
          thead(tr(th("EM"), th("State"))),
          tbody(st.activations.toVector.sortBy(_._1).map((em, s) => tr(td(em), td(s))))
        )
      ),

      if st.conditions.isEmpty then emptyNode
      else div(cls := "sim-conditions",
        h4(cls := "section-sub", "Conditions this tick"),
        div(cls := "cond-chips",
          st.conditions.toVector.sortBy(_._1).map { (name, truth) =>
            span(cls := (if truth then "cond-chip cond-true" else "cond-chip cond-false"), name)
          }
        )
      ),

      // M38.3 — newest first here, though the runtime records oldest first: the
      // question being asked is "what just happened".
      if st.timeline.isEmpty then emptyNode
      else div(cls := "sim-timeline",
        h4(cls := "section-sub", "Timeline"),
        table(cls := "trans-table",
          thead(tr(th("Tick"), th("Phase"), th("From"), th("To"), th("Sub-status"))),
          tbody(st.timeline.reverse.take(12).map { e =>
            tr(td(e.tickIndex.toString), td(e.phase), td(e.from), td(e.to), td(e.subStatus.getOrElse("")))
          })
        )
      )
    )

  /** SIGMA F_0097 — one `CM_AC`'s faceplate: whether the ACA drives its outputs, the mode and station
    * commanded and those the ACA reports, its phase, refusal and readiness, the model and best
    * versions with their fitness, each request with its answer, the last event and the faults.
    * Every code arrives as its label, from the contract's lists on the server. An action from
    * the ACA's own page is called out: it bypassed the PLC, and stays until acknowledged. */
  private def acFaceplate(c: SimAcNode): HtmlElement =
    def fitness(x: Double) = Doubles.render(x)
    def request(name: String, r: SimAcRequest) =
      tr(td(name), td(r.requested.toString), td(r.answered.toString),
        td(if r.answered == r.requested then r.result else s"${r.result} (pending)"))
    div(cls := (if c.active then "sim-ac sim-ac-active" else "sim-ac"),
      div(cls := "sim-readout",
        readout("Controller", c.tag),
        readout("Active", if c.active then "yes" else "no"),
        readout("Mode", s"${c.mode} / ACA ${c.acaMode}"),
        readout("Station", s"${c.station} / ACA ${c.acaStation}"),
        readout("ACA phase", c.phase),
        readout("Refusal", c.refusal),
        readout("Ready", if c.ready then "yes" else "no")
      ),
      table(cls := "status-table sim-ac-models",
        thead(tr(th("Model"), th("Version"), th("Fitness"))),
        tbody(
          tr(td("in use"), td(c.modelVersion.toString), td(fitness(c.modelFitness))),
          tr(td("best"), td(c.bestVersion.toString), td(fitness(c.bestFitness))))
      ),
      table(cls := "status-table sim-ac-requests",
        thead(tr(th("Request"), th("Asked"), th("Answered"), th("Result"))),
        tbody(request("autotune", c.autotune), request("restore", c.restore))
      ),
      p(cls := "sim-ac-event", s"Last event: ${c.event} (${c.eventCount} so far)"),
      if c.pageAction then
        div(cls := "sim-refusal sim-ac-page", "An action was taken from the ACA's own page, bypassing the PLC.")
      else emptyNode,
      if c.faults.isEmpty then emptyNode
      else div(cls := "cond-chips sim-ac-faults", c.faults.map(f => span(cls := "cond-chip cond-true", f)))
    )

  // ── the run's inputs (SIGMA F_0052) ────────────────────────────────────────────────────────────────

  /** Everything an operator types into or picks from while the run goes on. Built once
    * per run, each part bound to the status signal, so a poll updates values without
    * replacing the element being typed into. */
  private def controls: HtmlElement =
    div(
      modeSelect,
      paramSection,
      receivedSection,
      recordRow
    )

  /** SIGMA F_0056 — signals received from a controller in another cell. No run carries their
    * producer, so each is set here, as an injection on its received name, and holds until
    * set again; one row per name, kept across polls. */
  private def receivedSection =
    val names = statusVar.signal.map(_.map(_.received).getOrElse(Vector.empty))
    child.maybe <-- names.map(_.nonEmpty).distinct.map { any =>
      Option.when(any)(div(cls := "sim-received",
        h4(cls := "section-sub", "Received from other cells"),
        table(cls := "status-table",
          thead(tr(th("Signal"), th("Set"))),
          tbody(children <-- names.split(identity)((name, _, _) => receivedRow(name)))
        )
      ))
    }

  private def receivedRow(name: String): HtmlElement =
    val draft = Var("")
    def submit(): Unit =
      draft.now().trim.toDoubleOption.foreach { v =>
        SimulationService.inject(name, v).foreach {
          case Right(_) => draft.set(""); errorVar.set(None); refresh()
          case Left(e)  => errorVar.set(Some(e.error))
        }
      }
    tr(cls := "sim-received-row",
      td(name),
      td(
        input(cls := "form-input sim-received-input", typ := "number", stepAttr := "any",
          placeholder := "value (1 = true)",
          controlled(value <-- draft.signal, onInput.mapToValue --> draft),
          onKeyDown.filter(_.key == "Enter") --> { _ => submit() }),
        button(cls := "btn btn-sm", "Set", onClick --> { _ => submit() })
      )
    )

  // The selector sits with the run rather than with the command buttons: a mode change
  // waits for a resting state, so it is a property of the run's state, not another
  // command. The write goes through the same OPC seam the commands do — the unit's
  // PackTags Command (M42.18), where it used to be the private `runtime/phase_mode`
  // node (M42.12). Rebuilt only when the declared modes change.
  private def modeSelect =
    child.maybe <-- statusVar.signal.map(_.map(_.modes).getOrElse(Vector.empty)).distinct.map { modes =>
      Option.when(modes.nonEmpty)(div(cls := "sim-mode-select",
        span(cls := "label", "Mode"),
        select(cls := "form-input",
          modes.map(m => option(value := m.number.toString, m.name)),
          value <-- statusVar.signal.map(_.flatMap(st => st.mode.flatMap(n => st.modes.find(_.name == n)))
            .fold("")(_.number.toString)).distinct,
          onChange.mapToValue --> { v =>
            val sel = selectionVar.now()
            for
              cell <- sel.cellName
              unit <- sel.unitId
              root  = Shared.nodeRoot(hierVar.now(), cell, unit)   // SIGMA F_0048 — under its controller
              if root.nonEmpty
              n    <- v.toIntOption
            do
              // Refresh once the request has landed: it may be held or refused,
              // and the readout shows what stuck; a refused write says why (SIGMA F_0153).
              MonitoringService.sendPackMlMode(root, n).onComplete { result =>
                result match
                  case scala.util.Failure(e) => errorVar.set(Some(e.getMessage))
                  case _                     => ()
                refresh()
              }
          })
      ))
    }

  /** SIGMA F_0004 step 6 — every parameter's current value, settable while the run goes on.
    * One row per parameter, kept across polls (`split` on the node path), so a value
    * being typed survives the next refresh. */
  private def paramSection =
    val params = statusVar.signal.map(_.map(_.params).getOrElse(Vector.empty))
    child.maybe <-- params.map(_.nonEmpty).distinct.map { any =>
      Option.when(any)(div(cls := "sim-params",
        h4(cls := "section-sub", "Parameters"),
        table(cls := "status-table",
          thead(tr(th("Of"), th("Parameter"), th("Value"), th("Range"), th("Set"))),
          tbody(children <-- params.split(_.node)((_, first, row) => paramRow(first, row)))
        )
      ))
    }

  /** One parameter. The range is checked here, before anything is sent: the simulation
    * refuses an out-of-range value too, but its refusal lives only until the next tick,
    * so the operator might never see it (SIGMA DesignNotes §5.48). The write goes through the
    * parameter's OPC node, the interface an external client uses. */
  private def paramRow(first: SimParamNode, row: Signal[SimParamNode]): HtmlElement =
    val draft = Var("")
    // SIGMA F_0153 — what was typed is cleared only once the server has taken it.
    def sent(result: scala.util.Try[Boolean]): Unit =
      result match
        case scala.util.Success(true)  => draft.set(""); errorVar.set(None)
        case scala.util.Success(false) => errorVar.set(Some("Not connected to the simulation's OPC server yet; try again in a moment."))
        case scala.util.Failure(e)     => errorVar.set(Some(e.getMessage))
      refresh()
    // SIGMA F_0014 — a Bool is set off or on, a Str to a text; only a Real has a range to check.
    def submit(): Unit =
      val text = draft.now().trim
      first.paramKind match
        // The server refuses too long a text; its limit has one definition, there.
        case "Str" => MonitoringService.writeText(first.node, draft.now()).onComplete(sent)
        case "Bool" =>
          if text.nonEmpty then MonitoringService.writeValue(first.node, if text == "on" then 1.0 else 0.0).onComplete(sent)
        case _ => text.toDoubleOption match
          case None if text.isEmpty => ()
          case None => errorVar.set(Some(s"'$text' is not a number"))
          case Some(v) if v < first.min || v > first.max =>
            errorVar.set(Some(s"${first.name} must be within ${Doubles.render(first.min)}..${Doubles.render(first.max)} ${first.unit}".trim))
          case Some(v) => MonitoringService.writeValue(first.node, v).onComplete(sent)
    val shown: SimParamNode => String = p => p.paramKind match
      case "Str"  => p.text
      case "Bool" => if p.value != 0.0 then "on" else "off"
      case _      => s"${Doubles.render(p.value)} ${p.unit}".trim
    val setter: HtmlElement = first.paramKind match
      case "Bool" =>
        select(cls := "form-input sim-param-input",
          controlled(value <-- draft.signal, onChange.mapToValue --> draft),
          option(value := "", "—"), option(value := "off", "off"), option(value := "on", "on"))
      case kind =>
        input(cls := "form-input sim-param-input",
          if kind == "Str" then typ := "text" else typ := "number", stepAttr := "any",
          placeholder := (if kind == "Str" then "new text" else "new value"),
          controlled(value <-- draft.signal, onInput.mapToValue --> draft),
          onKeyDown.filter(_.key == "Enter") --> { _ => submit() })
    tr(
      td(if first.kind == "phase" then s"phase ${first.owner}" else first.owner),
      td(first.name),
      td(child.text <-- row.map(shown)),
      td(cls := "sim-param-range", first.paramKind match
        case "Real" => s"${Doubles.render(first.min)}..${Doubles.render(first.max)}"
        case "Bool" => "off/on"
        case _      => "text"),
      td(setter, button(cls := "btn btn-sm", "Set", onClick --> { _ => submit() }))
    )

  // M38.8 — the injections already made *are* the scenario; capturing them
  // turns a run that finally worked into a regression test on the spot.
  private def recordRow: HtmlElement =
      div(cls := "sim-record",
        input(cls := "form-input", placeholder := "name this run as a scenario",
          controlled(value <-- recordVar.signal, onInput.mapToValue --> recordVar)),
        button(cls := "btn btn-sm", "⤓ Record",
          onClick --> { _ =>
            val name = recordVar.now().trim
            if name.nonEmpty then
              SimulationService.record(name).foreach {
                case Right(sc) =>
                  // Two calls on purpose: the sim controller reads the project
                  // and never writes it, so saving is the project API's job.
                  ProjectService.addScenario(sc).foreach {
                    case Right(h) => hierVar.set(Some(h)); errorVar.set(None); recordVar.set("")
                    case Left(e)  => errorVar.set(Some(e.error))
                  }
                case Left(e) => errorVar.set(Some(e.error))
              }
          })
      )

  private def readout(label: String, value: String): HtmlElement =
    span(cls := "sim-readout-item", span(cls := "label", label), span(cls := "sim-readout-value", value))

  // ── saved scenarios ────────────────────────────────────────────────────────

  private def scenarioSection: HtmlElement =
    div(cls := "scenario-section",
      h4(cls := "section-sub", "Scenarios"),
      child <-- hierVar.signal.map { h =>
        val list = h.map(_.scenarios).getOrElse(Vector.empty)
        if list.isEmpty then
          p(cls := "empty-msg", "No scenarios. Record a run to turn it into a repeatable test.")
        else table(cls := "scenario-table",
          thead(tr(th("Name"), th("Starts"), th("Ticks"), th("Checks"), th(""))),
          tbody(list.map { sc =>
            tr(
              // SIGMA F_0047 — a scenario starts units of a cell, each in its phase.
              td(sc.name), td(sc.starts.map(s => s"${s.unit}: ${s.phase}").mkString(", ")), td(sc.ticks.toString),
              td(sc.expectations.size.toString),
              td(
                button(cls := "btn-sm btn", "Run",
                  onClick --> { _ =>
                    ProjectService.runScenario(sc.name).foreach {
                      case Right(r) => resultVar.set(Some(r)); errorVar.set(None)
                      case Left(e)  => errorVar.set(Some(e.error))
                    }
                  }),
                button(cls := "btn-del", "✕",
                  onClick --> { _ =>
                    ProjectService.removeScenario(sc.name).foreach {
                      case Right(h) => hierVar.set(Some(h)); resultVar.set(None)
                      case Left(e)  => errorVar.set(Some(e.error))
                    }
                  })
              )
            )
          })
        )
      },
      child.maybe <-- resultVar.signal.map(_.map(resultView))
    )

  private def resultView(r: ScenarioResultDto): HtmlElement =
    div(cls := "scenario-result",
      r.error match
        // "Could not run" is not "ran and disagreed": one is a mistake in the
        // scenario, the other a finding about the logic.
        case Some(why) => div(cls := "scenario-error", s"${r.name}: $why")
        case None =>
          div(
            div(cls := (if r.passed then "scenario-pass" else "scenario-fail"),
              s"${r.name}: ${if r.passed then "passed" else "failed"} " +
              s"(${r.results.count(_.passed)}/${r.results.size} assertions)"),
            table(cls := "trans-table",
              thead(tr(th("Tick"), th("Expected"), th("Actual"))),
              tbody(r.results.map { a =>
                tr(cls := (if a.passed then "assert-pass" else "assert-fail"),
                  td(a.tick.toString), td(a.expected), td(a.actual))
              })
            )
          )
    )
