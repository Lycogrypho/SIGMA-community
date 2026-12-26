package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.*
import it.grypho.scala.sigma.hmifrontend.AppState.*
import it.grypho.scala.sigma.hmifrontend.views.Shared.*
import org.scalajs.dom

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.scalajs.js

/** The two phase-scoped panels of the unit detail: the slot section (slot-kind
  * badge, Flat device-status list, the M23 EM x sub-status matrix and its
  * transitions) and the M24 phase-timer panel.
  *
  * Split out of [[UnitDetail]] in SIGMA §2.13.7, which at ~760 lines was well over the
  * per-view ceiling in SIGMA DesignNotes.md §5.16. Both were already self-contained reactive
  * blocks, so each moved as one piece and the `child <--` subscriptions stayed
  * where they were in [[UnitDetail]] — only the mapped bodies live here.
  *
  * The three add-timer `Var`s are parameters rather than locals on purpose: they
  * belong to `UnitDetail`'s scope and so survive a phase switch. Creating them
  * here would reset the add-timer form whenever the selection changed, which
  * would be a behaviour change — and this split must not make one.
  *
  * Both bodies are brace-delimited so the moved lines keep their original
  * indentation byte-for-byte.
  */
private[hmifrontend] object PhaseMatrix:

  /** SIGMA F_0054 — every edit in these panels is structural, so on a class-bound unit the
    * server lands it on the class and it reaches every unit bound to it. Ask first, as
    * the phase tabs do; a declined select is put back to what it showed. */
  private def unitOk(cellName: String, u: UnitNode, what: String): Boolean =
    Shared.confirmUnitEdit(hierVar.now(), cellName, u.id, what)

  /** Slot section for `phOpt` / `outerKey`; redraws on phase or outer-state change. */
  def slotSection(
      cellName: String,
      u:        UnitNode,
      phOpt:    Option[String],
      outerKey: String
  ): HtmlElement = {
        phOpt.flatMap(pname => u.phases.find(_.name == pname)) match
          case None => div()
          case Some(ph) =>
            val slot = ph.slots.getOrElse(outerKey, PhaseSlotNode("Flat", Vector.empty, Vector.empty, Vector.empty))
            div(cls := "status-section",
              h4(cls := "section-sub", s"${ph.name} / $outerKey"),
              // Slot-kind badge + convert button
              div(cls := "slot-kind-row",
                span(cls := "slot-kind-badge", slot.kind),
                if slot.kind == "Machine" then
                  button(cls := "btn btn-sm", "→ Flat",
                    onClick --> { _ =>
                      if unitOk(cellName, u, s"The phase '${ph.name}'") then commit(ProjectService.convertToFlat(
                        ConvertToFlatRequest(cellName, u.id, ph.name, outerKey)))
                    }
                  )
                else
                  button(cls := "btn btn-sm", "→ Machine",
                    onClick --> { _ =>
                      if unitOk(cellName, u, s"The phase '${ph.name}'") then commit(ProjectService.convertToMachine(
                        ConvertToMachineRequest(cellName, u.id, ph.name, outerKey)))
                    }
                  )
              ),
              // ── Flat content ──────────────────────────────────────────────
              if slot.kind != "Machine" then
                // M29.2 (P16) — every EM is already a row, so the engineer picks a
                // state instead of adding the EM by hand. "—" means "not commanded
                // in this phase state", exactly as in the Machine matrix below,
                // which has worked this way since M23; the two now match.
                //
                // Rows come from the EM tree rather than from `slot.statuses`, so
                // an assignment naming an EM that does not exist would not render.
                // It cannot occur: every mutation is gated on `Validate`, which
                // rejects an unresolvable `EmRef`.
                // SIGMA F_0074 — a phase commands the unit's top-level modules only; an inner one
                // is its parent's to command (SIGMA DesignNotes §5.60).
                val emPairs = u.ems.map(e => e.id -> e)
                if emPairs.isEmpty then p(cls := "empty-msg", "No equipment modules in this unit.")
                else table(cls := "status-table",
                  // The wiring column appears only once the phase declares a
                  // parameter: an always-present column would be dead width on
                  // the great majority of phases, which declare none (M37.7).
                  thead(tr(th("EM"), th("State")) ::
                        (if ph.parameters.isEmpty then Nil else List(th("Parameters")))*),
                  tbody(
                    emPairs.map { (path, em) =>
                      val assignment = slot.statuses.find(_.em == path)
                      val current    = assignment.map(_.status)
                      tr(
                        td(cls := "matrix-em-cell",
                          if path.contains('/') then s"↳ ${em.id}" else em.id
                        ),
                        td(cls := "matrix-state-cell",
                          select(
                            option(value := "", selected := current.isEmpty, "—") +:
                            em.states.map(s => option(value := s.name, selected := current.contains(s.name), s.name)),
                            inContext { el => onChange.mapToValue --> { newStatus =>
                              if !unitOk(cellName, u, s"The phase '${ph.name}'") then
                                el.ref.value = current.getOrElse("")
                              else if newStatus.isEmpty then
                                if current.isDefined then
                                  commit(ProjectService.removeDeviceStatus(
                                    RemoveDeviceStatusRequest(cellName, u.id, ph.name, outerKey, path)
                                  ))
                              else
                                // `setDeviceStatus` is an upsert server-side, so the
                                // one call covers both "assign" and "change" — which
                                // is what lets the add-form go away entirely.
                                commit(ProjectService.setStatus(
                                  StatusMutationRequest(cellName, u.id, ph.name, outerKey, path, newStatus)
                                ))
                            } }
                          )
                        ),
                        // M37.7 — one select per phase parameter, choosing which of
                        // this EM's parameters it feeds. Only for an EM that is
                        // actually commanded here: wiring a value into a device the
                        // state does not command would never be written.
                        if ph.parameters.isEmpty then emptyNode
                        else td(cls := "wiring-cell",
                          if current.isEmpty then span(cls := "empty-msg", "—")
                          else div(
                            ph.parameters.map { pp =>
                              val wired = assignment.flatMap(_.params.get(pp.name))
                              div(cls := "wiring-row",
                                span(cls := "wiring-from", pp.name),
                                span(cls := "wiring-arrow", "→"),
                                select(cls := "wiring-sel",
                                  option(value := "", selected := wired.isEmpty, "—") +:
                                  em.parameters.map(ep =>
                                    option(value := ep.name, selected := wired.contains(ep.name), ep.name)),
                                  inContext { el => onChange.mapToValue --> { target =>
                                    if !unitOk(cellName, u, s"The phase '${ph.name}'") then
                                      el.ref.value = wired.getOrElse("")
                                    else
                                      commit(ProjectService.setStatusWiring(SetStatusWiringRequest(
                                        cellName, u.id, ph.name, outerKey, path, pp.name, target)))
                                  } }
                                )
                              )
                            }
                          )
                        )
                      )
                    }
                  )
                )
              // ── Machine content (M23 — EM × substatus matrix) ────────────────
              else
                val showTransVar   = Var(false)
                val renamingSubVar = Var[Option[String]](None)
                val renameValVar   = Var("")
                val addSubShowVar  = Var(false)
                val addSubInputVar = Var("")
                div(
                  // ── EM × substatus matrix ───────────────────────────────────
                  div(cls := "machine-matrix-wrap",
                    table(cls := "machine-matrix",
                      thead(
                        tr(
                          th(cls := "matrix-corner", "EM \\ Step"),
                          slot.subStatuses.map { ss =>
                            th(cls := "matrix-sub-header",
                              child <-- renamingSubVar.signal.map { renaming =>
                                if renaming.contains(ss.name) then
                                  div(cls := "rename-sub-wrap",
                                    input(cls := "rename-sub-input", typ := "text",
                                      defaultValue := ss.name,
                                      onInput.mapToValue --> renameValVar.writer,
                                      onKeyDown --> { e =>
                                        if e.key == "Enter" then
                                          val newN = renameValVar.now().trim
                                          if newN.nonEmpty && newN != ss.name && unitOk(cellName, u, s"The phase '${ph.name}'") then
                                            commit(ProjectService.renameSubStatus(
                                              RenameSubStatusRequest(cellName, u.id, ph.name, outerKey, ss.name, newN)))
                                          renamingSubVar.set(None)
                                        else if e.key == "Escape" then
                                          renamingSubVar.set(None)
                                      }
                                    ),
                                    button(cls := "btn-icon", "✓",
                                      onClick --> { _ =>
                                        val newN = renameValVar.now().trim
                                        if newN.nonEmpty && newN != ss.name && unitOk(cellName, u, s"The phase '${ph.name}'") then
                                          commit(ProjectService.renameSubStatus(
                                            RenameSubStatusRequest(cellName, u.id, ph.name, outerKey, ss.name, newN)))
                                        renamingSubVar.set(None)
                                      }
                                    )
                                  )
                                else
                                  div(cls := "sub-header-label",
                                    span(ss.name),
                                    button(cls := "btn-icon", "✎",
                                      title := s"Rename '${ss.name}'",
                                      onClick --> { _ =>
                                        renameValVar.set(ss.name)
                                        renamingSubVar.set(Some(ss.name))
                                      }
                                    ),
                                    button(cls := "btn-icon btn-del", "✕",
                                      title := (if slot.subStatuses.size <= 1 then "Cannot delete the only sub-status" else s"Delete '${ss.name}'"),
                                      disabled := (slot.subStatuses.size <= 1),
                                      onClick --> { _ =>
                                        if slot.subStatuses.size > 1 && unitOk(cellName, u, s"The phase '${ph.name}'") then
                                          commit(ProjectService.removeSubStatus(
                                            RemoveSubStatusRequest(cellName, u.id, ph.name, outerKey, ss.name)))
                                      }
                                    )
                                  )
                              }
                            )
                          },
                          // "+" add-substatus column header
                          th(cls := "matrix-add-col",
                            child <-- addSubShowVar.signal.map { show =>
                              if show then
                                div(cls := "add-sub-wrap",
                                  input(cls := "add-sub-input", typ := "text", placeholder := "name",
                                    onInput.mapToValue --> addSubInputVar.writer,
                                    onKeyDown --> { e =>
                                      if e.key == "Enter" then
                                        val nm = addSubInputVar.now().trim
                                        if nm.nonEmpty && unitOk(cellName, u, s"The phase '${ph.name}'") then
                                          commit(ProjectService.addSubStatus(
                                            AddSubStatusRequest(cellName, u.id, ph.name, outerKey, nm)))
                                        addSubShowVar.set(false)
                                      else if e.key == "Escape" then addSubShowVar.set(false)
                                    }
                                  ),
                                  button(cls := "btn-icon", "✓",
                                    onClick --> { _ =>
                                      val nm = addSubInputVar.now().trim
                                      if nm.nonEmpty && unitOk(cellName, u, s"The phase '${ph.name}'") then
                                        commit(ProjectService.addSubStatus(
                                          AddSubStatusRequest(cellName, u.id, ph.name, outerKey, nm)))
                                      addSubShowVar.set(false)
                                    }
                                  )
                                )
                              else
                                button(cls := "btn-icon", "+",
                                  title := "Add sub-status",
                                  onClick --> { _ => addSubInputVar.set(""); addSubShowVar.set(true) }
                                )
                            }
                          )
                        )
                      ),
                      tbody(
                        u.ems.map(e => e.id -> e).map { (path, em) =>   // SIGMA F_0074 — top level only
                          tr(
                            td(cls := "matrix-em-cell",
                              if path.contains('/') then s"↳ ${em.id}" else em.id
                            ),
                            slot.subStatuses.map { ss =>
                              val current = ss.statuses.find(_.em == path).map(_.status)
                              td(cls := "matrix-state-cell",
                                select(
                                  option(value := "", selected := current.isEmpty, "—") +:
                                  em.states.map(s => option(value := s.name, selected := current.contains(s.name), s.name)),
                                  inContext { el => onChange.mapToValue --> { newStatus =>
                                    if !unitOk(cellName, u, s"The phase '${ph.name}'") then
                                      el.ref.value = current.getOrElse("")
                                    else if newStatus.isEmpty then
                                      if current.isDefined then
                                        commit(ProjectService.removeSubStatusDeviceStatus(
                                          RemoveSubStatusDeviceStatusRequest(cellName, u.id, ph.name, outerKey, ss.name, path)))
                                    else
                                      commit(ProjectService.setSubStatusDeviceStatus(
                                        SetSubStatusDeviceStatusRequest(cellName, u.id, ph.name, outerKey, ss.name, path, newStatus)))
                                  } }
                                )
                              )
                            } :+ td()
                          )
                        }
                      )
                    )
                  ),
                  // ── Transitions (foldable) ──────────────────────────────────
                  div(cls := "transitions-toggle",
                    // (+) beside the fold toggle rather than under the table: the
                    // panel is collapsed most of the time, and a form inside a
                    // collapsed panel is unreachable (M30.6).
                    CreateForms.addTo("transition",
                      Inspector.NewTransition(cellName, u.id, ph.name, outerKey)),
                    button(
                      cls <-- showTransVar.signal.map(s => if s then "btn btn-sm active" else "btn btn-sm"),
                      child.text <-- showTransVar.signal.map(s => if s then "▾ Transitions" else "▸ Transitions"),
                      onClick --> { _ => showTransVar.update(!_) }
                    )
                  ),
                  child.maybe <-- showTransVar.signal.map { show =>
                    Option.when(show)(
                      div(cls := "transitions-panel",
                        if slot.transitions.isEmpty then p(cls := "empty-msg", "No transitions defined.")
                        else table(cls := "trans-table",
                          thead(tr(th("Condition"), th("Target"), th(""))),
                          tbody(
                            slot.transitions.map { t =>
                              tr(
                                // Sentinels are shown by their label: nobody should
                                // read `__always_true__` in a table (M32.3).
                                td(Sentinels.label(t.condition).map(l => em(l)).getOrElse(span(t.condition))),
                                td(s"${t.targetKind}: ${t.targetName}"),
                                td(button(cls := "btn-icon btn-del", "✕",
                                  onClick --> { _ =>
                                    if unitOk(cellName, u, s"The phase '${ph.name}'") then commit(ProjectService.removeTransition(
                                      RemoveTransitionRequest(cellName, u.id, ph.name, outerKey, t.condition)))
                                  }
                                ))
                              )
                            }
                          )
                        ),
                      )
                    )
                  }
                )
            )
  }

  /** M24 phase-timer panel for `phOpt`; redraws on phase change. */
  /** The phase's own parameters (M37.7) — the values an operator sets for a run.
    *
    * Beside the timer panel rather than with the EM parameters, because they
    * belong to the *phase*: the wiring in the assignment table is what connects
    * them to an EM, and that is the relationship worth keeping visible. */
  def paramPanel(cellName: String, u: UnitNode, phOpt: Option[String]): HtmlElement =
    phOpt.flatMap(pname => u.phases.find(_.name == pname)) match
      case None => div()
      case Some(ph) =>
        div(cls := "phase-param-panel",
          CreateForms.subSection(
            s"sec:$cellName/${u.id}/${ph.name}/params",
            s"Phase parameters — ${ph.name}",
            Inspector.NewPhaseParam(cellName, u.id, ph.name),
            ph.parameters.size
          )(
            if ph.parameters.isEmpty then
              p(cls := "empty-msg", "No phase parameters. One entry here can reach several EMs.")
            else table(cls := "param-table",
              thead(tr(th("Name"), th("Unit"), th("Min"), th("Max"), th("Start"), th(""))),
              tbody(ph.parameters.map { pm =>
                // SIGMA F_0004 step 6 — editable like an EM parameter's row; phase parameters
                // could only be added and removed before.
                val unitV  = Var(pm.unit)
                val minV   = Var(Doubles.render(pm.min))
                val maxV   = Var(Doubles.render(pm.max))
                // SIGMA F_0014 — a Bool's start is off or on, a Str's a text; neither has a range.
                val real   = pm.paramKind == "Real"
                val startV = Var(pm.paramKind match
                  case "Str"  => pm.initialText.getOrElse("")
                  case "Bool" => pm.initial.fold("")(v => if v != 0.0 then "on" else "off")
                  case _      => pm.initial.fold("")(Doubles.render))
                def num(v: Var[String], placeholderText: String) =
                  input(cls := "param-input param-num", typ := "number", stepAttr := "any",
                    defaultValue := v.now(), placeholder := placeholderText, onInput.mapToValue --> v.writer)
                val startField: HtmlElement = pm.paramKind match
                  case "Bool" => select(cls := "param-input param-bool", onChange.mapToValue --> startV.writer,
                    Vector("off", "on").map(o => option(value := o, selected := (startV.now() == o), o)))
                  case "Str"  => input(cls := "param-input param-text", typ := "text", defaultValue := startV.now(),
                    onInput.mapToValue --> startV.writer)
                  case _      => num(startV, s"min: ${Doubles.render(pm.min)}")
                tr(
                  td(pm.name, Option.when(!real)(span(cls := "param-kind", s" ${pm.paramKind}"))),
                  td(input(cls := "param-input param-unit", typ := "text", defaultValue := pm.unit,
                    onInput.mapToValue --> unitV.writer)),
                  if real then td(num(minV, "")) else td(cls := "param-none", "—"),
                  if real then td(num(maxV, "")) else td(cls := "param-none", "—"),
                  td(startField),
                  td(button(cls := "btn btn-sm", "Save",
                    onClick --> { _ =>
                      val start = startV.now().trim
                      val parsed: Option[(Option[Double], Option[String])] = pm.paramKind match
                        case "Bool" => Some((Some(if start == "on" then 1.0 else 0.0), None))
                        case "Str"  => Some((None, Option(startV.now()).filter(_.nonEmpty)))
                        case _      => (if start.isEmpty then Some(None) else start.toDoubleOption.map(Some(_))).map((_, None))
                      for
                        mn        <- minV.now().toDoubleOption
                        mx        <- maxV.now().toDoubleOption
                        (st, txt) <- parsed
                        if unitOk(cellName, u, s"The phase parameter '${pm.name}'")
                      do commit(ProjectService.updatePhaseParam(UpdatePhaseParamRequest(
                        cellName, u.id, ph.name, pm.name, unitV.now(), mn, mx, st, txt)))
                    }
                  )),
                  td(button(cls := "btn-icon btn-del", "✕",
                    // Removing also drops every wiring that reads it — the server
                    // does that, so the table cannot be left showing a dangling one.
                    title := "Remove, and unwire it everywhere",
                    onClick --> { _ =>
                      if unitOk(cellName, u, s"The phase parameter '${pm.name}'") then commit(ProjectService.removePhaseParam(
                        RemovePhaseParamRequest(cellName, u.id, ph.name, pm.name)
                      ))
                    }
                  ))
                )
              })
            )
          )
        )

  def timerPanel(cellName: String, u: UnitNode, phOpt: Option[String]): HtmlElement = {
        phOpt.flatMap(pname => u.phases.find(_.name == pname)) match
          case None => div()
          case Some(ph) =>
            div(cls := "timer-panel",
              CreateForms.subSection(s"sec:$cellName/${u.id}/${ph.name}/timers", s"Timers — ${ph.name}", Inspector.NewTimer(cellName, u.id, ph.name), ph.timers.size)(
              if ph.timers.isEmpty then p(cls := "empty-msg", "No timers defined.")
              else table(cls := "timer-table",
                thead(tr(th("Name"), th("Kind"), th("State Key"), th(""))),
                tbody(ph.timers.map { t =>
                  tr(
                    td(t.name), td(t.kind), td(t.stateKey.getOrElse("")),
                    td(button(cls := "btn-icon btn-del", "✕",
                      onClick --> { _ =>
                        if unitOk(cellName, u, s"The timer '${t.name}'") then commit(ProjectService.removePhaseTimer(
                          RemovePhaseTimerRequest(cellName, u.id, ph.name, t.name)
                        ))
                      }
                    ))
                  )
                })
              )),
            )
  }