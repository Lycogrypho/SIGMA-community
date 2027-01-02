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
/** Equipment-module detail: control modules, live values and force column, the
  * CM config panel (M25.6), the grammar matrix (M22) and nested inner EMs (M26).
  *
  * Extracted verbatim from `App.emDetailEl` in SIGMA §2.13.6 — body unchanged. */
private[hmifrontend] object EmDetail:

  /** SIGMA F_0074 (SIGMA DesignNotes §5.60) — a row per direct child, a column per state of `em`: the state
    * each of `em`'s states puts the child in, "—" leaving it in its last one; and, once
    * assigned, `em`'s parameters wired into the child's. Command flows down one level: this is
    * the only place an inner module's state is set. */
  private def childStates(
      cellName: String, unitId: String, at: String, em: EmNode, boundOk: String => Boolean
  ): HtmlElement =
    if em.innerEms.isEmpty || em.states.isEmpty then div()
    else div(cls := "child-state-section",
      h4(cls := "section-sub", "Child states (inner EM × State)"),
      table(cls := "grammar-table child-state-table",
        thead(tr(th("Inner EM") +: em.states.map(st => th(st.name)))),
        tbody(em.innerEms.map { child =>
          tr(td(child.id) +: em.states.map { st =>
            val assigned = st.children.find(_.em == child.id)
            val what     = s"The state '${st.name}' of '${em.id}'"
            def save(state: String, params: Map[String, String]): Unit =
              commit(ProjectService.setChildState(
                SetChildStateRequest(cellName, unitId, at, st.name, child.id, state, params)))
            td(cls := "child-state-cell",
              select(cls := "child-state-sel",
                option(value := "", selected := assigned.isEmpty, "—") +:
                  child.states.map(s => option(value := s.name, selected := assigned.exists(_.status == s.name), s.name)),
                inContext { el => onChange.mapToValue --> { v =>
                  if !boundOk(what) then el.ref.value = assigned.fold("")(_.status)
                  else if v.isEmpty then
                    commit(ProjectService.clearChildState(ClearChildStateRequest(cellName, unitId, at, st.name, child.id)))
                  else save(v, assigned.fold(Map.empty[String, String])(_.params))
                } }),
              assigned.filter(_ => em.parameters.nonEmpty && child.parameters.nonEmpty).fold(emptyNode) { a =>
                div(em.parameters.map { pp =>
                  val wired = a.params.get(pp.name)
                  div(cls := "wiring-row",
                    span(cls := "wiring-from", pp.name),
                    span(cls := "wiring-arrow", "→"),
                    select(cls := "wiring-sel",
                      option(value := "", selected := wired.isEmpty, "—") +:
                        child.parameters.map(cp => option(value := cp.name, selected := wired.contains(cp.name), cp.name)),
                      inContext { el => onChange.mapToValue --> { target =>
                        if !boundOk(what) then el.ref.value = wired.getOrElse("")
                        else save(a.status, if target.isEmpty then a.params - pp.name else a.params.updated(pp.name, target))
                      } }))
                })
              })
          })
        })))
  /** @param emPath where the module is: its id at the top level, the slash path of an
    *               inner module (SIGMA F_0055). Every request addresses the module by it — the
    *               bare id of an inner module named nothing the server could find. */
  def render(cellName: String, unitId: String, emNode: EmNode, h: HierarchyResponse,
             emPath: Option[String] = None): HtmlElement =
    val at               = emPath.getOrElse(emNode.id)
    val emKey            = s"em:$cellName/$unitId/${at}"
    // 1.24f2b — a structural edit on a class-bound module lands on its EM class and so
    // reaches every module bound to it. The count comes from the server: a bound EM's
    // `classRef` never reaches the wire (`ProjectDto.toEm` passes `orig = None` for the
    // EMs of a bound unit), so the browser cannot count them itself.
    // SIGMA F_0050 — the shared check, so the add forms and the CM configuration panel ask the
    // same question this view does.
    def boundOk(what: String): Boolean = Shared.confirmEmEdit(Some(h), cellName, unitId, at, what)
    // The nine add-form Vars that lived here went with the forms (M30.6): each
    // form now builds its own inside the inspector, so one opened twice starts
    // empty both times instead of remembering a half-typed entry.
    div(cls := "em-block", idAttr := s"em-block-${at}",
      div(cls := "em-header",
        span(cls := "fold-toggle",
          child.text <-- Fold.isFolded(emKey).map(f => if f then "▸ " else "▾ "),
          onClick --> { _ => Fold.toggle(emKey) }
        ),
        span(cls := "em-id", emNode.id),
        input(cls := "desc-input", typ := "text", defaultValue := emNode.role, placeholder := "Role",
          onBlur.mapToValue --> { desc =>
            if desc != emNode.role then
              commit(ProjectService.setDescription(
                DescriptionRequest("em", cellName, Some(unitId), Some(at), text = desc)
              ))
          }
        ),
        // SIGMA F_0055 — top level only: the rename repoints the unit's references to a top-level
        // module, and offering it on an inner one would send a request the server refuses.
        Option.when(!at.contains('/'))(button(cls := "btn btn-sm", "Rename EM",
          onClick --> { _ =>
            Option(dom.window.prompt(s"New name for ${at}:", at)).filter(_.nonEmpty).foreach { n =>
              if n != at then
                commit(ProjectService.rename(
                  RenameRequest("em", cellName, unit = Some(unitId), em = Some(at), newName = n)
                ))
            }
          }
        )),
        button(cls := "btn btn-sm btn-del", "Remove EM",
          onClick --> { _ =>
            if dom.window.confirm(s"Remove EM '${at}'? All CMs inside will be removed too.") then
              commit(ProjectService.removeEm(RemoveEmRequest(cellName, unitId, at)))
          }
        ),
        // M41.6 — a destination picker rather than drag-and-drop in the tree.
        // Measured first, as the plan required: the frontend has no HTML5 drag
        // infrastructure (PidTab drags with raw mouse events on a canvas, which a
        // tree cannot reuse), so dragging would be built from scratch and need its
        // own browser coverage. A prompt matches Rename EM and Promote to class,
        // which sit next to it.
        button(cls := "btn btn-sm", "Move EM",
          title := "Move this equipment module to another unit, or inside another module",
          onClick --> { _ =>
            Option(dom.window.prompt(
              s"Move '${at}' to which unit? Enter cell/unit, optionally cell/unit/parentEm:",
              s"$cellName/$unitId"
            )).map(_.trim).filter(_.nonEmpty).foreach { dest =>
              dest.split('/').toList match
                case c :: u :: rest =>
                  commitMove(ProjectService.moveEm(MoveEmRequest(
                    cellName, unitId, at, c, u,
                    Option.when(rest.nonEmpty)(rest.mkString("/")))))
                case _ =>
                  errorVar.set(Some(s"'$dest' is not a destination — expected cell/unit"))
            }
          }
        ),
        // M40.8 — promote / unbind. One button, because the two are the same
        // operation in opposite directions and an EM is only ever in one of the
        // two states; showing both would leave one always inapplicable.
        emNode.classRef match
          case Some(className) =>
            span(cls := "em-class-badge", title := s"Structure comes from EM class '$className'",
              s"class: $className")
          case None =>
            span(cls := "em-class-badge is-inline", "inline"),
        emNode.classRef match
          case Some(_) =>
            button(cls := "btn btn-sm", "Unbind",
              title := "Copy the class's structure back into this module and detach it",
              onClick --> { _ =>
                commit(ProjectService.unbindEm(UnbindEmRequest(cellName, unitId, at)))
              }
            )
          case None =>
            button(cls := "btn btn-sm", "Promote to class",
              title := "Move this module's structure into a reusable EM class and bind it here",
              onClick --> { _ =>
                Option(dom.window.prompt(s"New EM class name for '${at}':", emNode.id))
                  .map(_.trim).filter(_.nonEmpty).foreach { name =>
                    commit(ProjectService.promoteEmToClass(
                      PromoteEmToClassRequest(cellName, unitId, at, name)))
                  }
              }
            )
      ),
      // Foldable body — collapsed when emKey is in foldVar
      child.maybe <-- Fold.isFolded(emKey).map { folded =>
        if folded then None
        else
          // M22.8: output-only filter — an input cannot be commanded; SIGMA F_0010 — the server says
          // which can, an internal module being reset.
          val outputCms = emNode.cms.filter(_.commandable)
          Some(div(
            // Parameters section (M22.2 — before CM list)
            CreateForms.subSection(s"$emKey/params", "Parameters",
              Inspector.NewParam(cellName, unitId, at), emNode.parameters.size)(
            if emNode.parameters.isEmpty then
              p(cls := "empty-msg", "No parameters defined.")
            else
              table(cls := "param-table",
                thead(tr(th("Name"), th("Unit"), th("Min"), th("Max"), th("Start"), th(""))),
                tbody(
                  emNode.parameters.map { param =>
                    val pUnitVar = Var(param.unit)
                    val pMinVar  = Var(Doubles.render(param.min))
                    val pMaxVar  = Var(Doubles.render(param.max))
                    // SIGMA F_0004 step 6 — the starting value. On a bound module it is the
                    // instance's own (SIGMA DesignNotes §5.48): the field holds the override and
                    // the class default shows as its placeholder; clearing it removes the
                    // override. Instance wiring, so it asks nothing.
                    val own = if param.instance && !param.overridden then None else param.initial
                    val fallback =
                      if param.instance then s"class: ${Doubles.render(param.classInitial.getOrElse(param.min))}"
                      else s"min: ${Doubles.render(param.min)}"
                    def setStart(text: String): Unit =
                      val t = text.trim
                      val next = if t.isEmpty then Some(None) else t.toDoubleOption.map(Some(_))
                      next match
                        case None => errorVar.set(Some(s"'$t' is not a number"))
                        case Some(v) if v != own =>
                          commit(ProjectService.setParamStart(
                            SetParamStartRequest(cellName, unitId, at, param.name, v)))
                        case Some(_) => ()
                    // SIGMA F_0014 — a Bool starts off or on and a Str from a text; neither has a range.
                    val real = param.paramKind == "Real"
                    def setText(text: String): Unit =
                      val next = Option(text).filter(_.nonEmpty)
                      if next != param.initialText then
                        commit(ProjectService.setParamStart(
                          SetParamStartRequest(cellName, unitId, at, param.name, None, next)))
                    val start: HtmlElement = param.paramKind match
                      case "Bool" =>
                        val shown = own.fold("")(v => if v != 0.0 then "on" else "off")
                        select(cls := "param-input param-bool",
                          onChange.mapToValue --> { v => setStart(v match { case "on" => "1"; case "off" => "0"; case _ => "" }) },
                          option(value := "", selected := shown.isEmpty,
                            if param.instance then s"class: ${if param.classInitial.exists(_ != 0.0) then "on" else "off"}" else "off"),
                          option(value := "off", selected := (shown == "off"), "off"),
                          option(value := "on", selected := (shown == "on"), "on"))
                      case "Str" =>
                        input(cls := "param-input param-text", typ := "text", defaultValue := param.initialText.getOrElse(""),
                          disabled := param.instance,
                          title := (if param.instance then "A text's start belongs to the class" else "The text a run starts from"),
                          onBlur.mapToValue --> setText)
                      case _ =>
                        input(cls := "param-input param-num", typ := "number", stepAttr := "any",
                          defaultValue := own.fold("")(Doubles.render), placeholder := fallback,
                          title := (if param.instance then "This module's own starting value; empty uses the class default"
                                    else "The value a run starts from; empty starts from the minimum"),
                          onBlur.mapToValue --> setStart)
                    def range(v: Var[String], init: Double): HtmlElement =
                      if real then td(input(cls := "param-input param-num", typ := "number", stepAttr := "any",
                        defaultValue := Doubles.render(init), onInput.mapToValue --> v.writer))
                      else td(cls := "param-none", "—")
                    tr(
                      td(param.name, Option.when(!real)(span(cls := "param-kind", s" ${param.paramKind}"))),
                      td(input(cls := "param-input param-unit", typ := "text", defaultValue := param.unit,
                        onInput.mapToValue --> pUnitVar.writer)),
                      range(pMinVar, param.min),
                      range(pMaxVar, param.max),
                      td(start),
                      td(
                        button(cls := "btn btn-sm", "Save",
                          onClick --> { _ =>
                            // SIGMA F_0050 — a range or unit change reaches the class like ✕ does.
                            for
                              mn <- pMinVar.now().toDoubleOption
                              mx <- pMaxVar.now().toDoubleOption
                              if boundOk(s"The parameter '${param.name}'")
                            do
                              commit(ProjectService.updateParameter(
                                ParameterMutationRequest(cellName, unitId, at, param.name, pUnitVar.now(), mn, mx)
                              ))
                          }
                        ),
                        button(cls := "btn-icon btn-del", "✕",
                          onClick --> { _ =>
                            if boundOk(s"The parameter '${param.name}'") then
                            commit(ProjectService.removeParameter(
                              RemoveParameterRequest(cellName, unitId, at, param.name)
                            ))
                          }
                        )
                      )
                    )
                  }
                )
              ),
            // Inner EMs section (M26.6)
            ),
            CreateForms.subSection(s"$emKey/inner", "Inner EMs",
              Inspector.NewInnerEm(cellName, unitId, at), emNode.innerEms.size)(
            if emNode.innerEms.isEmpty then
              p(cls := "empty-msg", "No inner EMs.")
            else
              table(cls := "param-table",
                thead(tr(th("Id"), th("Role"), th(""))),
                tbody(
                  emNode.innerEms.map { inner =>
                    tr(
                      td(inner.id),
                      td(
                        input(cls := "desc-input", typ := "text", defaultValue := inner.role, placeholder := "Role",
                          onBlur.mapToValue --> { desc =>
                            if desc != inner.role then
                              commit(ProjectService.setInnerEmRole(
                                SetInnerEmRoleRequest(cellName, unitId, at, inner.id, desc)
                              ))
                          }
                        )
                      ),
                      td(button(cls := "btn-icon btn-del", "✕",
                        title := s"Remove inner EM '${inner.id}'",
                        onClick --> { _ =>
                          // SIGMA F_0050 — on a bound module this removes the class's slot from every instance.
                          if dom.window.confirm(s"Remove inner EM '${inner.id}'?")
                             && boundOk(s"The inner equipment module '${inner.id}'") then
                            commit(ProjectService.removeInnerEm(
                              RemoveInnerEmRequest(cellName, unitId, at, inner.id)
                            ))
                        }
                      ))
                    )
                  }
                )
              ),
            // CM list (M22.2 — after parameters). Its header carries the (+)
            // that opens the add-CM form in the inspector (M30.6).
            ),
            CreateForms.subSection(s"$emKey/cms", "Control Modules",
              Inspector.NewCm(cellName, unitId, at), emNode.cms.size)(
            table(cls := "cm-table",
              thead(tr(th("Kind"), th("Tags"), th("Description"), th("Live"), th("Force"), th(""))),
              tbody(
                emNode.cms.map { cm =>
                  val tag    = cm.tags.headOption.getOrElse("")
                  // SIGMA F_0048 — under the unit's controller, from the hierarchy.
                  val pathId = s"${Shared.nodeRoot(Some(h), cellName, unitId)}/${at}/${normalizeTag(tag)}"
                  val forceInputVar = Var("")
                  tr(
                    cls <-- inspectorVar.signal.combineWith(forcedVar.signal).map { (insp, forced) =>
                      val base = if forced.contains(tag) then "cm-row forced" else "cm-row"
                      if insp.isCm(cellName, unitId, at, tag) then s"$base cm-row-selected" else base
                    },
                    td(cm.kind),
                    td(cm.tags.mkString(", ")),
                    td(cm.description),
                    td(cls := "live-cell",
                      child <-- MonitoringService.connected.signal
                        .combineWith(MonitoringService.values.signal).map { (conn, live) =>
                          if !conn then span(cls := "live-off", "—")
                          else MonitoringService.valueFor(live, pathId) match
                            case Some(d) => span(cls := "live-ok", fmtLive(d))
                            case None    => span(cls := "live-unknown", "n/a")
                        }
                    ),
                    td(cls := "force-cell",
                      input(
                        typ := "number", cls := "force-input", placeholder := "—",
                        onInput.mapToValue --> forceInputVar.writer,
                        onKeyDown --> { e =>
                          if e.key == "Enter" then
                            forceInputVar.now().toDoubleOption.foreach { v =>
                              if simRunningVar.now() then
                                SimulationService.inject(tag, v).foreach {
                                  case Right(_) => errorVar.set(None); forcedVar.update(_ + (tag -> v))
                                  case Left(err) => errorVar.set(Some(err.error))
                                }
                              else if MonitoringService.connected.now() then
                                // SIGMA F_0153 — marked forced only once the server has taken it.
                                MonitoringService.writeValue(pathId, v).onComplete {
                                  case scala.util.Success(true)  => errorVar.set(None); forcedVar.update(_ + (tag -> v))
                                  case scala.util.Success(false) => errorVar.set(Some(MonitoringService.NotYetConnected))
                                  case scala.util.Failure(e)     => errorVar.set(Some(e.getMessage))
                                }
                            }
                        }
                      ),
                      child.maybe <-- forcedVar.signal.map(m =>
                        if !m.contains(tag) then None
                        else Some(
                          button(cls := "btn-icon btn-force-clear", "✕",
                            title := "Removes the mark only: the value stays until something writes the tag",
                            onClick --> { _ => forcedVar.update(_ - tag) }
                          )
                        )
                      )
                    ),
                    td(
                      if cm.configurable then
                        button(
                          cls <-- inspectorVar.signal.map { insp =>
                            if insp.isCm(cellName, unitId, at, tag) then "btn-icon btn-config btn-config-active"
                            else "btn-icon btn-config"
                          },
                          title := "Config parameters",
                          "⚙",
                          // Toggles: pressing ⚙ on the open CM closes the inspector,
                          // which is how it behaved when the panel was inline.
                          onClick --> { _ =>
                            inspectorVar.update { insp =>
                              if insp.isCm(cellName, unitId, at, tag) then Inspector.Empty
                              else Inspector.Cm(cellName, unitId, at, tag)
                            }
                          }
                        )
                      else span(),
                      button(cls := "btn-icon btn-move", "⇄",
                        title := "Move this control module to another equipment module",
                        onClick --> { _ =>
                          Option(dom.window.prompt(
                            s"Move '$tag' to which equipment module? Enter cell/unit/em:",
                            s"$cellName/$unitId/${at}"
                          )).map(_.trim).filter(_.nonEmpty).foreach { dest =>
                            dest.split('/').toList match
                              case c :: u :: e :: Nil =>
                                commitMove(ProjectService.moveCm(
                                  MoveCmRequest(cellName, unitId, at, c, u, e, tag)))
                              case _ =>
                                errorVar.set(Some(s"'$dest' is not a destination — expected cell/unit/em"))
                          }
                        }
                      ),
                      button(cls := "btn btn-del", "✕",
                        onClick --> { _ =>
                          if boundOk(s"The control module '$tag'") then
                          commit(ProjectService.removeCm(
                            RemoveCmRequest(cellName, unitId, at, tag)
                          ))
                        }
                      )
                    )
                  )
                }
              )
            ),
            ),
            // The CM config panel moved to the inspector column in M30.5: rendered
            // here it sat *between* the CM table and everything below, so opening one
            // pushed the rest of the workspace down and the reader lost their place.
            // Grammar matrix (CM × State) — M22.4: inline state management; M22.8: output CMs only
            if emNode.states.isEmpty && outputCms.isEmpty then div()
            else div(cls := "grammar-section",
              h4(cls := "section-sub", "Grammar (CM × State)"),
              table(cls := "grammar-table",
                thead(tr(
                  th("CM tag") +:
                  emNode.states.map { st =>
                    th(
                      span(st.name),
                      button(cls := "btn-icon", "✎",
                        title := s"Rename '${st.name}'",
                        onClick --> { _ =>
                          Option(dom.window.prompt(s"Rename '${st.name}':", st.name))
                            .map(_.trim).filter(n => n.nonEmpty && n != st.name)
                            .filter(_ => boundOk(s"The state '${st.name}'")).foreach { newName =>
                              commit(ProjectService.renameState(
                                RenameStateRequest(cellName, unitId, at, st.name, newName)
                              ))
                            }
                        }
                      ),
                      button(cls := "btn-icon btn-del", "✕",
                        title := s"Remove '${st.name}'",
                        onClick --> { _ =>
                          if dom.window.confirm(s"Remove state '${st.name}'? Phase assignments using it will also be removed.")
                             && boundOk(s"The state '${st.name}'") then
                            commit(ProjectService.removeState(
                              RemoveStateRequest(cellName, unitId, at, st.name)
                            ))
                        }
                      )
                    )
                  } :+
                  th(button(cls := "btn-icon", "+",
                    title := "Add state",
                    onClick --> { _ =>
                      Option(dom.window.prompt("New state name:", "")).map(_.trim).filter(_.nonEmpty)
                        .filter(n => boundOk(s"The state '$n'")).foreach { name =>
                        commit(ProjectService.addState(AddStateRequest(cellName, unitId, at, name)))
                      }
                    }
                  ))
                )),
                tbody(
                  outputCms.map { cm =>
                    val cmTag = cm.tags.headOption.getOrElse("")
                    tr(
                      td(cmTag) +:
                      emNode.states.map { st =>
                        val existing = st.commands.find(_.cmTag == cmTag)
                        val cellText = existing.fold("")(grammarCellText)
                        td(input(
                          cls := "grammar-cell", typ := "text",
                          defaultValue := cellText, placeholder := "—",
                          inContext { el =>
                            onBlur.mapToValue --> { text =>
                              val trimmed = text.trim
                              // SIGMA F_0051 — a command on a bound module is its class's, so a change
                              // asks first (SIGMA F_0050's check); a blur that changed nothing posts
                              // nothing, and a declined change puts the cell back.
                              if trimmed != cellText then
                                if !boundOk(s"The command of '$cmTag' in state '${st.name}'") then
                                  el.ref.value = cellText
                                else if trimmed.isEmpty then
                                  commit(ProjectService.clearCommand(
                                    ClearCommandRequest(cellName, unitId, at, st.name, cmTag)
                                  ))
                                else
                                  val g = parseGrammarCell(trimmed)
                                  commit(ProjectService.setCommand(
                                    SetCommandRequest(cellName, unitId, at, st.name, cmTag, g.action, g.valueKind,
                                      g.valueParam, g.valueLiteral, controller = g.controller, controllerOutput = g.controllerOutput)
                                  ))
                            }
                          }
                        ))
                      } :+ td() // empty cell under the "+" add-state column
                    )
                  }
                )
              )
            ),
            // SIGMA F_0074 — the states this module's states put its direct children in.
            childStates(cellName, unitId, at, emNode, boundOk)
          ))
      }
    )