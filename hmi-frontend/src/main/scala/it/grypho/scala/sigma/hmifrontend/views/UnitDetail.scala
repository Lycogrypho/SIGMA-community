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
/** Unit detail: the phase/state selectors, the ISA-88 phase-status matrix, the
  * live command and simulation panels, and the unit's equipment modules.
  *
  * Extracted verbatim from `App.unitDetailEl` in SIGMA §2.13.6 — body unchanged.
  * At ~740 lines this is the largest view; SIGMA §2.13.7 assesses splitting the
  * phase-matrix and device-status blocks out of it. */
private[hmifrontend] object UnitDetail:
  def render(cellName: String, u: UnitNode, h: HierarchyResponse): HtmlElement =
    val assignClassVar = Var(h.classes.unitClasses.headOption.map(_.name).getOrElse(""))
    val cmdVar     = Var(commandNames.head)
    val simPhaseVar = Var(u.phases.headOption.map(_.name).getOrElse(""))
    val injTagVar  = Var("")
    val injValVar  = Var("")
    // 1.24f2 — a structural edit on a bound unit lands on its class and so reaches every
    // instance. `Shared.confirmUnitEdit` stays silent for an unbound unit and for a class
    // with a single instance; it asks, once, when the edit is genuinely shared.
    def boundOk(what: String): Boolean = Shared.confirmUnitEdit(Some(h), cellName, u.id, what)
    // add-condition form state
    // add-timer form state
    div(cls := "unit-detail",
      div(cls := "unit-header",
        span(cls := "section-title", s"Unit: ${u.id}"),
        input(cls := "desc-input", typ := "text", defaultValue := u.role, placeholder := "Role / description",
          onBlur.mapToValue --> { desc =>
            if desc != u.role then
              commit(ProjectService.setDescription(DescriptionRequest("unit", cellName, Some(u.id), text = desc)))
          }
        ),
        // SIGMA F_0048 — instance identity, so a class-bound unit chooses its own too.
        Shared.controllerPicker(h, cellName, Some(u.id), u.controller,
          s"its cell's (${h.cells.find(_.name == cellName).flatMap(_.controller).getOrElse(cellName)})"),
        button(cls := "btn btn-sm", "Rename",
          onClick --> { _ =>
            Option(dom.window.prompt(s"New ID for ${u.id}:", u.id)).filter(_.nonEmpty).foreach { n =>
              if n != u.id then
                ProjectService.rename(RenameRequest("unit", cellName, unit = Some(u.id), newName = n)).foreach {
                  case Right(h) =>
                    hierVar.set(Some(h)); errorVar.set(None)
                    selectionVar.update { case Selection.Unit(c, _) => Selection.Unit(c, n); case o => o }
                  case Left(e) => errorVar.set(Some(e.error))
                }
            }
          }
        ),
        button(cls := "btn btn-sm", "Promote to Class",
          title := "Extract this unit's inline structure into a reusable class",
          onClick --> { _ =>
            Option(dom.window.prompt("Class name for this unit:", s"${u.id}_class"))
              .map(_.trim).filter(_.nonEmpty).foreach { name =>
                commit(ProjectService.promoteToClass(PromoteToClassRequest(cellName, u.id, name)))
              }
          }
        ),
        // M41.6 — a unit is self-contained, so this move carries everything except
        // its scenarios' cell name, which the server repoints and reports.
        button(cls := "btn btn-sm", "Move Unit",
          title := "Move this unit to another cell",
          onClick --> { _ =>
            Option(dom.window.prompt(s"Move '${u.id}' to which cell?", cellName))
              .map(_.trim).filter(_.nonEmpty).filter(_ != cellName).foreach { dest =>
                commitMove(ProjectService.moveUnit(MoveUnitRequest(cellName, dest, u.id)))
                selectionVar.set(Selection.Unit(dest, u.id))
              }
          }
        ),
        // ── bound to a class (1.24f2) ──────────────────────────────────────────
        // Until 1.24f2 a bound unit got a separate, read-only view. It is one view
        // again: the structural controls below now route to the class, so a second
        // stripped-down copy of them was both a duplicate and a lie.
        u.classRef.map(cn => span(cls := "class-badge", s"Class: $cn")),
        u.classRef.map { cn =>
          button(cls := "btn btn-sm", s"Edit class '$cn'",
            title := "Open the class itself — the same edits, without going through this instance",
            onClick --> { _ => setSelection(Selection.UnitClass(cn)) }
          )
        },
        u.classRef.map { cn =>
          button(cls := "btn btn-sm", "Fork Class",
            title := "Create a private copy of this class for this unit alone, so edits stop being shared",
            onClick --> { _ =>
              Option(dom.window.prompt("New class name for this unit:", s"${cn}_fork"))
                .map(_.trim).filter(_.nonEmpty).foreach { name =>
                  commit(ProjectService.forkClass(ForkClassRequest(cellName, u.id, name)))
                }
            }
          )
        },
        if u.ems.isEmpty && u.conditions.isEmpty && u.phases.isEmpty && h.classes.unitClasses.nonEmpty then
          span(cls := "assign-class-row",
            select(cls := "assign-class-sel",
              onChange.mapToValue --> assignClassVar.writer,
              h.classes.unitClasses.map(uc => option(value := uc.name, uc.name))
            ),
            button(cls := "btn btn-sm", "Assign to Class",
              title := "Bind this empty unit to an existing unit class",
              onClick --> { _ =>
                commit(ProjectService.assignUnitToClass(AssignUnitClassRequest(cellName, u.id, assignClassVar.now())))
              }
            )
          )
        else span()
      ),
      // ── Implementation View: the per-instance wiring (1.24f2) ────────────────
      // Only a bound unit has one. Moved here verbatim from `BoundUnitDetail`, which
      // this view replaced: the structure below is shared with every other instance of
      // the class, and *this* section is the part that is this unit's alone.
      u.classRef.map { cn =>
        div(cls := "bindings",
          h3(cls := "section-title", "Implementation View — slot bindings"),
          p(cls := "class-info", s"Unit bound to class '$cn'. Map each CM slot tag to a physical instrument tag."),
          if u.emBindings.isEmpty then
            p(cls := "empty-msg", "No EM slots to bind (class has no slots).")
          else
            div(
              u.emBindings.map { b =>
                val tagVars: Map[String, Var[String]] = b.tagBindings.map { case (k, v) => k -> Var(v) }
                div(cls := "binding-block",
                  h4(cls := "section-sub", s"Slot '${b.slotName}' → ${b.instanceId} (${b.instanceRole})"),
                  if tagVars.isEmpty then p(cls := "empty-msg", "No CM tags in this slot.")
                  else
                    table(cls := "binding-table",
                      thead(tr(th("CM slot tag"), th("Physical tag"))),
                      tbody(tagVars.toVector.sortBy(_._1).map { case (slotTag, tagVar) =>
                        tr(
                          td(slotTag),
                          td(input(cls := "binding-input", typ := "text", defaultValue := tagVar.now(),
                            onInput.mapToValue --> tagVar.writer))
                        )
                      })
                    ),
                  // "EM binding", not "binding": this saves the class-instance slot
                  // wiring, which is a different thing from the project's I/O map.
                  // Disambiguating in the UI is the reason M36 renamed the type.
                  button(cls := "btn btn-sm", "Save EM Binding",
                    onClick --> { _ =>
                      val updated = b.tagBindings.keys.map(k => k -> tagVars.getOrElse(k, Var("")).now()).toMap
                      commit(ProjectService.updateEmBinding(
                        UpdateBindingRequest(cellName, u.id, b.slotName, updated, b.paramOverrides)
                      ))
                    }
                  )
                )
              }
            ),
          // SIGMA F_0062 — this instance's wiring of each interface its class declares.
          h4(cls := "section-sub", "Interfaces"),
          h.classes.unitClasses.find(_.name == cn).map(_.interfaces).filter(_.nonEmpty) match {
            case None => p(cls := "empty-msg", "Its class declares no interface.")
            case Some(declared) =>
              table(cls := "binding-table",
                thead(tr(th("Interface"), th("Consumers"), th("Protocol"), th(""))),
                tbody(declared.map { ci =>
                  val b = u.interfaceBindings.find(_.name == ci.name)
                  tr(
                    td(ci.name),
                    td(b.filter(_.consumers.nonEmpty).fold("not offered")(_.consumers.mkString(", "))),
                    td(b.fold("")(_.protocol)),
                    td(button(cls := "btn-icon", "✎", title := s"Wire interface '${ci.name}'",
                      onClick --> { _ => inspectorVar.set(Inspector.InterfaceWiring(cellName, u.id, ci.name)) }))
                  )
                })
              )
          }
        )
      },
      // Live command panel — visible only while monitoring is connected
      child.maybe <-- MonitoringService.connected.signal.map { conn =>
        if !conn then None
        else Some(
          div(cls := "cmd-panel",
            span(cls := "label", "Command:"),
            select(cls := "cmd-sel",
              onChange.mapToValue --> cmdVar.writer,
              commandNames.map(c => option(value := c, c))
            ),
            // M42.18 — through the unit's PackTags: CntrlCmd, then CmdChangeRequest.
            // The private runtime/phase_cmd nodes remain, but nothing here writes them.
            button(cls := "btn btn-cmd", "Send",
              onClick --> { _ =>
                // SIGMA F_0153 — a refused command says why; its request was not sent.
                MonitoringService.sendPackMlCommand(u.nodePath, cmdVar.now())
                  .failed.foreach(e => AppState.errorVar.set(Some(e.getMessage)))
              }
            ),
            // The mode in force, from Status.UnitModeCurrent over the live stream —
            // the proof that the structure is populated, not merely declared.
            span(cls := "cmd-mode",
              child.text <-- MonitoringService.values.signal.map { live =>
                MonitoringService.valueFor(live, s"${u.nodePath}/packml/Status/UnitModeCurrent")
                  .fold("")(n => s"Mode ${n.toInt}")
              }
            ),
            span(cls := "cmd-note",
              child.text <-- MonitoringService.nsIndex.signal.map {
                case Some(_) => ""
                case None    => "(waiting for live data…)"
              }
            )
          )
        )
      },
      // Simulation panel — start/stop an in-process M1 runtime for one phase
      div(cls := "sim-panel",
        span(cls := "label", "Simulate:"),
        child <-- simRunningVar.signal.map {
          case false =>
            div(cls := "sim-controls",
              select(cls := "sim-phase-sel",
                onChange.mapToValue --> simPhaseVar.writer,
                u.phases.map(ph => option(value := ph.name, ph.name))
              ),
              button(cls := "btn btn-sim", "▶ Start Sim",
                // SIGMA F_0047 — a run is the whole cell; the selector chooses this unit's phase.
                title := s"Simulates every unit of cell '$cellName' on one clock; this one starts in the chosen phase",
                onClick --> { _ =>
                  val ph = simPhaseVar.now()
                  if ph.nonEmpty then
                    SimulationService.start(cellName, u.id, ph).foreach {
                      case Right(st) =>
                        errorVar.set(None)
                        simulationRunning(st.running)
                        if st.running then MonitoringService.connect()
                      case Left(e) => errorVar.set(Some(e.error))
                    }
                }
              )
            )
          case true =>
            div(cls := "sim-controls",
              span(cls := "sim-active", "● running"),
              button(cls := "btn btn-sim-stop", "■ Stop Sim",
                onClick --> { _ =>
                  SimulationService.stop().foreach {
                    case Right(_) =>
                      errorVar.set(None); simulationRunning(false); MonitoringService.disconnect()
                    case Left(e) => errorVar.set(Some(e.error))
                  }
                }
              ),
              input(cls := "inj-tag", typ := "text", placeholder := "instrument tag",
                onInput.mapToValue --> injTagVar.writer),
              input(cls := "inj-val", typ := "number", placeholder := "value",
                onInput.mapToValue --> injValVar.writer),
              button(cls := "btn btn-add", "Inject",
                onClick --> { _ =>
                  val tag = injTagVar.now()
                  injValVar.now().toDoubleOption match
                    case Some(v) if tag.nonEmpty =>
                      SimulationService.inject(tag, v).foreach {
                        case Right(_) => errorVar.set(None)
                        case Left(e)  => errorVar.set(Some(e.error))
                      }
                    case _ => errorVar.set(Some("enter an instrument tag and a numeric value to inject"))
                }
              )
            )
        }
      ),
      // Phase selector
      div(cls := "phase-sel-row",
        span(cls := "label", "Phase:"),
        u.phases.flatMap { ph =>
          List(
            button(
              cls <-- selPhaseVar.signal.map(s => if s.contains(ph.name) then "tab active" else "tab"),
              ph.name,
              onClick --> { _ => selPhaseVar.set(Some(ph.name)) }
            ),
            // SIGMA F_0002 — the rename follows the name into every `ToPhase` arc and every
            // scenario, so it is safe to offer beside the delete rather than making the
            // user delete and rebuild the phase body.
            button(cls := "btn-icon", "✎",
              title := s"Rename phase '${ph.name}'",
              onClick --> { _ =>
                Option(dom.window.prompt(s"New name for phase '${ph.name}':", ph.name))
                  .map(_.trim).filter(n => n.nonEmpty && n != ph.name).foreach { n =>
                    if boundOk(s"The phase '${ph.name}'") then
                      commit(ProjectService.renamePhase(RenamePhaseRequest(cellName, u.id, ph.name, n)))
                  }
              }
            ),
            button(cls := "btn-icon btn-del", "−",
              title := s"Remove phase '${ph.name}'",
              onClick --> { _ =>
                if dom.window.confirm(s"Remove phase '${ph.name}'?") && boundOk(s"The phase '${ph.name}'") then
                  commit(ProjectService.removePhase(RemovePhaseRequest(cellName, u.id, ph.name)))
              }
            )
          )
        },
        button(cls := "btn btn-sm", "+ Phase",
          onClick --> { _ =>
            Option(dom.window.prompt("New phase name:", "")).map(_.trim).filter(_.nonEmpty).foreach { name =>
              if boundOk(s"The phase '$name'") then
                commit(ProjectService.addPhase(AddPhaseRequest(cellName, u.id, name)))
            }
          }
        )
      ),
      // Outer state selector
      div(cls := "state-sel-row",
        span(cls := "label", "State:"),
        PhaseOuterState.allKeys.map { key =>
          button(
            cls <-- selStateVar.signal.map(s => if s == key then "tab active" else "tab"),
            key,
            onClick --> { _ => selStateVar.set(key) }
          )
        }
      ),
      // Slot section (Flat or Machine) — reactive to phase + outer-state selection
      child <-- selPhaseVar.signal.combineWith(selStateVar.signal).map { (phOpt, outerKey) =>
        PhaseMatrix.slotSection(cellName, u, phOpt, outerKey)
      },
      // Phase Timer panel
      child <-- selPhaseVar.signal.map { phOpt =>
        PhaseMatrix.timerPanel(cellName, u, phOpt)
      },
      // Phase parameters (M37.7)
      child <-- selPhaseVar.signal.map { phOpt =>
        PhaseMatrix.paramPanel(cellName, u, phOpt)
      },
      // What the simulation is doing, and the scenarios it can be captured as
      // (M38). Below the tables it is used to debug, so a fix and its effect are
      // on one screen — the loop P20 is about.
      SimPanel.render,
      // Conditions catalog
      CreateForms.section(s"sec:$cellName/${u.id}/conditions", "Conditions", Inspector.NewCondition(cellName, u.id), u.conditions.size)(
      if u.conditions.isEmpty then p(cls := "empty-msg", "No conditions defined.")
      else table(cls := "cond-table",
        thead(tr(th("#"), th("Name"), th("Kind"), th("Detail"), th(""))),
        tbody(
          u.conditions.map { cn =>
            tr(
              td(cn.index.toString),
              td(cn.name),
              td(cn.kind),
              td(Shared.conditionDetail(cn)),
              td(
                // 1.24f2c — reorder was reachable from neither side: the service wrapper
                // existed and no view called it. The class table gained the same pair.
                Shared.reorderButtons(cn.index, u.conditions.size)(to =>
                  if boundOk("The condition order") then
                    commit(ProjectService.reorderCondition(
                      ReorderConditionRequest(cellName, u.id, cn.index, to)))),
                // SIGMA F_0026 — opens the same form that creates one, seeded from this entry.
                button(cls := "btn-icon", "✎", title := s"Edit condition '${cn.name}'",
                  onClick --> { _ =>
                    inspectorVar.set(Inspector.EditCondition(cellName, u.id, cn.name))
                  }
                ),
                button(cls := "btn-icon btn-del", "✕",
                  onClick --> { _ =>
                    if boundOk(s"The condition '${cn.name}'") then
                      commit(ProjectService.removeCondition(
                        RemoveConditionRequest(cellName, u.id, cn.name)))
                  }
                )
              )
            )
          }
        )
      )),
      // M31.1 — a *list* of the unit's EMs, not the EMs themselves. Rendering
      // every EM here is what made the unit page stack conditions, every EM,
      // every EM's CMs, parameters, inner EMs and grammar matrices in one scroll
      // (P15). Each row opens that EM's own workspace.
      CreateForms.section(s"sec:$cellName/${u.id}/ems", "Equipment Modules",
        Inspector.NewEm(cellName, u.id), u.ems.size)(
        if u.ems.isEmpty then p(cls := "empty-msg", "No equipment modules.")
        else table(cls := "em-list-table",
          thead(tr(th("Id"), th("Role"), th("CMs"), th("States"), th(""))),
          tbody(
            Shared.allEmPairs(u.ems).map { (path, em) =>
              tr(
                td(cls := "matrix-em-cell",
                  span(cls := "link-like",
                    if path.contains('/') then s"↳ ${em.id}" else em.id,
                    onClick --> { _ => setSelection(Selection.Em(cellName, u.id, path)) }
                  )
                ),
                td(em.role),
                td(em.cms.size.toString),
                td(em.states.map(_.name).mkString(", ")),
                td(button(cls := "btn btn-sm", "Open",
                  onClick --> { _ => setSelection(Selection.Em(cellName, u.id, path)) }
                ))
              )
            }
          )
        )
      ),
    )