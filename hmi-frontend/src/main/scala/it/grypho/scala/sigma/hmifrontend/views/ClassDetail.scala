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
/** Logic View: a UnitClass catalog entry — its EM slots, phases, inner state
  * machines and conditions, all edited on the class rather than an instance.
  *
  * Extracted verbatim from `App.classDetailEl` in SIGMA §2.13.6 — body unchanged. */
private[hmifrontend] object ClassDetail:
  def render(ucNode: UnitClassNode, h: HierarchyResponse): HtmlElement =
    // condition form state
    // phase selection (local — class context, independent of global selPhaseVar/selStateVar)
    val classSelPhaseVar  = Var(ucNode.phases.headOption.map(_.name))
    val classSelStateVar  = Var("execute")
    // M30.3 — a class workspace and an instance workspace were the same markup
    // with a different title word. The accent is ambient rather than dismissible
    // because the mistake it prevents (editing the template thinking it is the
    // instance) is silent and propagates to every instance.
    div(cls := "unit-detail template",
      div(cls := "unit-header",
        span(cls := "template-chip", "TEMPLATE"),
        span(cls := "section-title", s"Class: ${ucNode.name}"),
        button(cls := "btn btn-sm", "Rename",
          onClick --> { _ =>
            Option(dom.window.prompt(s"Rename class '${ucNode.name}' to:", ucNode.name))
              .map(_.trim).filter(n => n.nonEmpty && n != ucNode.name).foreach { newName =>
                ProjectService.renameClass(RenameClassRequest("unit", ucNode.name, newName)).foreach {
                  case Right(h2) => hierVar.set(Some(h2)); errorVar.set(None); setSelection(Selection.UnitClass(newName))
                  case Left(e)   => errorVar.set(Some(e.error))
                }
              }
          }
        ),
        button(cls := "btn btn-sm btn-del", "Delete",
          onClick --> { _ =>
            if dom.window.confirm(s"Delete class '${ucNode.name}'?") then
              ProjectService.removeClass(RemoveClassRequest("unit", ucNode.name)).foreach {
                case Right(h2) => hierVar.set(Some(h2)); errorVar.set(None); setSelection(Selection.Empty)
                case Left(e)   => errorVar.set(Some(e.error))
              }
          }
        ),
        SaveToLibrary.controls("unit", ucNode.name)
      ),
      // ── Conditions ──────────────────────────────────────────────────────────
      CreateForms.section(s"sec:class/${ucNode.name}/conditions", "Conditions", Inspector.NewClassCondition(ucNode.name), ucNode.conditions.size)(
      if ucNode.conditions.isEmpty then p(cls := "empty-msg", "No conditions defined.")
      else table(cls := "cond-table",
        thead(tr(th("#"), th("Name"), th("Kind"), th("Detail"), th(""))),
        tbody(
          ucNode.conditions.map { cn =>
            tr(
              td(cn.index.toString), td(cn.name), td(cn.kind), td(Shared.conditionDetail(cn)),
              td(
                // 1.24f2c — order is semantic: a condition may reference an earlier one
                // by name, so where it sits in the catalog is part of what it means.
                Shared.reorderButtons(cn.index, ucNode.conditions.size)(to =>
                  commit(ProjectService.reorderClassCondition(
                    ReorderClassConditionRequest(ucNode.name, cn.index, to)))),
                // SIGMA F_0026 — the edit reaches every unit bound to this class.
                button(cls := "btn-icon", "✎", title := s"Edit condition '${cn.name}'",
                  onClick --> { _ =>
                    inspectorVar.set(Inspector.EditClassCondition(ucNode.name, cn.name))
                  }
                ),
                button(cls := "btn-icon btn-del", "✕",
                  onClick --> { _ =>
                    commit(ProjectService.removeClassCondition(RemoveClassConditionRequest(ucNode.name, cn.name)))
                  }
                )
              )
            )
          }
        )
      )),
      CreateForms.section(s"sec:class/${ucNode.name}/slots", "EM Slots", Inspector.NewClassEmSlot(ucNode.name), ucNode.emSlots.size)(
      if ucNode.emSlots.isEmpty then p(cls := "empty-msg", "No slots defined.")
      else
        table(cls := "slot-table",
          thead(tr(th("Slot name"), th("EM class"), th(""))),
          tbody(ucNode.emSlots.map { slot =>
            tr(
              td(slot.slotName),
              td(slot.emClassName),
              td(button(cls := "btn-icon btn-del", "✕",
                onClick --> { _ =>
                  commit(ProjectService.removeEmSlot(RemoveEmSlotRequest(ucNode.name, slot.slotName)))
                }
              ))
            )
          })
        )),
      // SIGMA F_0062 — what every instance offers other controllers; each instance wires its own.
      CreateForms.section(s"sec:class/${ucNode.name}/interfaces", "Interfaces",
        Inspector.NewClassInterface(ucNode.name), ucNode.interfaces.size)(
      if ucNode.interfaces.isEmpty then p(cls := "empty-msg", "No interfaces declared.")
      else
        table(cls := "slot-table",
          thead(tr(th("Interface"), th("Members"), th(""))),
          tbody(ucNode.interfaces.map { ci =>
            tr(
              td(ci.name),
              td(ci.members.map(InterfaceViews.describe).mkString(", ")),
              td(
                button(cls := "btn-icon", "✎", title := s"Edit interface '${ci.name}'",
                  onClick --> { _ => inspectorVar.set(Inspector.ClassInterface(ucNode.name, ci.name)) }),
                button(cls := "btn-icon btn-del", "✕", title := s"Remove interface '${ci.name}'",
                  onClick --> { _ =>
                    if dom.window.confirm(s"Remove interface '${ci.name}' from class '${ucNode.name}' and every instance?") then
                      commit(ProjectService.removeClassInterface(ucNode.name, ci.name))
                  })
              )
            )
          })
        )),
      h3(cls := "section-title", "Phases"),
      div(cls := "phase-sel-row",
        span(cls := "label", "Phase:"),
        ucNode.phases.flatMap { ph =>
          List(
            button(
              cls <-- classSelPhaseVar.signal.map(s => if s.contains(ph.name) then "tab active" else "tab"),
              ph.name,
              onClick --> { _ => classSelPhaseVar.set(Some(ph.name)) }
            ),
            button(cls := "btn-icon btn-del", "−",
              title := s"Remove phase '${ph.name}'",
              onClick --> { _ =>
                if dom.window.confirm(s"Remove phase '${ph.name}'?") then
                  commit(ProjectService.removeClassPhase(RemoveClassPhaseRequest(ucNode.name, ph.name)))
              }
            )
          )
        },
        button(cls := "btn btn-sm", "+ Phase",
          onClick --> { _ =>
            Option(dom.window.prompt("New phase name:", "")).map(_.trim).filter(_.nonEmpty).foreach { name =>
              commit(ProjectService.addClassPhase(AddClassPhaseRequest(ucNode.name, name)))
            }
          }
        )
      ),
      div(cls := "state-sel-row",
        span(cls := "label", "State:"),
        PhaseOuterState.allKeys.map { key =>
          button(
            cls <-- classSelStateVar.signal.map(s => if s == key then "tab active" else "tab"),
            key,
            onClick --> { _ => classSelStateVar.set(key) }
          )
        }
      ),
      child <-- classSelPhaseVar.signal.combineWith(classSelStateVar.signal).map { (phOpt, outerKey) =>
        phOpt.flatMap(pname => ucNode.phases.find(_.name == pname)) match
          case None => div()
          case Some(ph) =>
            val slot = ph.slots.getOrElse(outerKey, PhaseSlotNode("Flat", Vector.empty, Vector.empty, Vector.empty))
            div(cls := "status-section",
              h4(cls := "section-sub", s"${ph.name} / $outerKey"),
              // M29.2 (P16) — every EM *slot* is already a row, the class-level
              // counterpart of the instance table in `PhaseMatrix`. Kept in step
              // with it deliberately: a class and its instances are edited in the
              // same session, and a table that behaves differently in the two
              // views is exactly the class/instance confusion SIGMA §5.22 records.
              if ucNode.emSlots.isEmpty then p(cls := "empty-msg", "Add EM slots first.")
              else table(cls := "status-table",
                thead(tr(th("Slot"), th("State"))),
                tbody(
                  ucNode.emSlots.map { s =>
                    val current    = slot.statuses.find(_.em == s.slotName).map(_.status)
                    val slotStates = h.classes.statesOf(s.emClassName)
                    tr(
                      td(cls := "matrix-em-cell", s.slotName),
                      td(cls := "matrix-state-cell",
                        select(
                          option(value := "", selected := current.isEmpty, "—") +:
                          slotStates.map(st => option(value := st, selected := current.contains(st), st)),
                          onChange.mapToValue --> { newStatus =>
                            if newStatus.isEmpty then
                              if current.isDefined then
                                commit(ProjectService.removeClassDeviceStatus(
                                  RemoveClassDeviceStatusRequest(ucNode.name, ph.name, outerKey, s.slotName)
                                ))
                            else
                              // Upsert, like its instance-level twin — so assigning
                              // and changing are the same gesture.
                              commit(ProjectService.setClassDeviceStatus(
                                SetClassDeviceStatusRequest(ucNode.name, ph.name, outerKey, s.slotName, newStatus)
                              ))
                          }
                        )
                      )
                    )
                  }
                )
              )
            )
      },
      // The EM-class list that used to sit here has moved to the navigator and
      // its own workspace (M30.2). It was the only way to reach an EM class, so
      // seeing one meant first selecting a *unit* class it had nothing to do
      // with — backwards, since this workflow reaches for the EM class first.
    )