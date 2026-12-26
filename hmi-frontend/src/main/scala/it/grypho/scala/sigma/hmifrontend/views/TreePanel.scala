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
/** Left panel: the ISA-95 hierarchy tree (cells, units, EMs, inner EMs) plus
  * the class catalog, with the inline create forms for each level.
  *
  * Extracted verbatim from `App.treePanel` in SIGMA §2.13.4 — body unchanged. */
private[hmifrontend] object TreePanel:

  /** The plant's PLCs (SIGMA F_0048; SIGMA DesignNotes §5.51): each with its platform and ID, renamed or
    * removed here, and opened in the inspector for its PLC, ID and connection (SIGMA F_0056).
    * Which cell or unit runs on one is chosen where that cell or unit is edited; a project
    * that declares none runs every cell on its own. */
  private def controllersRegion: HtmlElement =
    Fold.region("nav:controllers", "Controllers",
      button(cls := "btn-icon", "+", title := "Add controller",
        onClick --> { _ =>
          Option(dom.window.prompt("New controller name:", "")).map(_.trim).filter(_.nonEmpty).foreach { n =>
            commit(ProjectService.addController(ControllerRequest(n)))
          }
        })
    )(
      children <-- hierVar.signal.map(_.map(_.controllers).getOrElse(Vector.empty)).map { cs =>
        if cs.isEmpty then
          List(div(cls := "tree-unit", span(cls := "empty-msg", "None: every cell runs on its own.")))
        else cs.toList.map { c =>
          div(cls := "tree-unit",
            span(cls := "tree-unit-label", title := s"Open '${c.name}' in the inspector",
              c.name + c.id.fold("")(i => s" [$i]") + c.brand.fold("")(b => s" · $b"),
              onClick --> { _ => inspectorVar.set(Inspector.Controller(c.name)) }),
            button(cls := "btn-icon", "✎", title := s"Rename controller '${c.name}'",
              onClick --> { _ =>
                Option(dom.window.prompt(s"Rename controller '${c.name}':", c.name)).map(_.trim)
                  .filter(n => n.nonEmpty && n != c.name)
                  .foreach(n => commit(ProjectService.renameController(RenameControllerRequest(c.name, n))))
              }),
            button(cls := "btn-icon btn-del", "✕", title := s"Remove controller '${c.name}'",
              onClick --> { _ =>
                if dom.window.confirm(s"Remove controller '${c.name}'?") then
                  commit(ProjectService.removeController(c.name))
              })
          )
        }
      }
    )

  /** The ACA instances (SIGMA F_0095): the application each edge device runs, and the `CM_AC`s it
    * runs, which name it in their configuration. Renaming one repoints them; removing one is
    * refused while any does. */
  private def acasRegion: HtmlElement =
    Fold.region("nav:acas", "ACAs",
      button(cls := "btn-icon", "+", title := "Add ACA",
        onClick --> { _ =>
          Option(dom.window.prompt("New ACA name:", "")).map(_.trim).filter(_.nonEmpty).foreach { n =>
            commit(ProjectService.addAca(AcaRequest(n)))
          }
        })
    )(
      children <-- hierVar.signal.map(_.map(_.acas).getOrElse(Vector.empty)).map { as =>
        if as.isEmpty then
          List(div(cls := "tree-unit", span(cls := "empty-msg", "None: no advanced controller runs.")))
        else as.toList.map { a =>
          val runs = if a.controllers.isEmpty then "runs nothing" else s"runs ${a.controllers.mkString(", ")}"
          div(cls := "tree-unit aca-row",
            span(cls := "tree-unit-label", title := s"'${a.name}' $runs. Click to describe it.",
              a.name + (if a.description.isEmpty then "" else s" · ${a.description}") + s" (${a.controllers.size})",
              onClick --> { _ =>
                Option(dom.window.prompt(s"Description of ACA '${a.name}':", a.description))
                  .filter(_ != a.description)
                  .foreach(d => commit(ProjectService.setAcaDescription(AcaRequest(a.name, d))))
              }),
            button(cls := "btn-icon", "✎", title := s"Rename ACA '${a.name}'",
              onClick --> { _ =>
                Option(dom.window.prompt(s"Rename ACA '${a.name}':", a.name)).map(_.trim)
                  .filter(n => n.nonEmpty && n != a.name)
                  .foreach(n => commit(ProjectService.renameAca(RenameAcaRequest(a.name, n))))
              }),
            button(cls := "btn-icon btn-del", "✕", title := s"Remove ACA '${a.name}'",
              onClick --> { _ =>
                if dom.window.confirm(s"Remove ACA '${a.name}'?") then commit(ProjectService.removeAca(a.name))
              })
          )
        }
      }
    )

  /** What crosses between controllers (SIGMA F_0056; SIGMA DesignNotes §5.52), each opened in the
    * inspector — where its ends, protocol and member tree are edited — or removed here. */
  private def interfacesRegion: HtmlElement =
    Fold.region("nav:interfaces", "Interfaces",
      button(cls := "btn-icon", "+", title := "Add interface",
        onClick --> { _ => inspectorVar.set(Inspector.NewInterface) })
    )(
      children <-- hierVar.signal.map(_.map(_.interfaces).getOrElse(Vector.empty)).map { is =>
        if is.isEmpty then
          List(div(cls := "tree-unit", span(cls := "empty-msg", "None: no signal crosses controllers.")))
        else is.toList.map { i => i.origin match
          // SIGMA F_0062 — declared by a unit class: read-only here, opened where it is wired.
          case Some(o) =>
            div(cls := "tree-unit",
              span(cls := "tree-unit-label", title := s"Declared by class '${o.unitClass}'; open unit '${o.unit}'",
                s"${i.name} · ${i.producer} → ${i.consumers.mkString(", ")} (class ${o.unitClass})",
                onClick --> { _ =>
                  setSelection(Selection.Unit(o.cell, o.unit))
                  inspectorVar.set(Inspector.InterfaceWiring(o.cell, o.unit, o.declared))
                }))
          case None =>
            div(cls := "tree-unit",
              span(cls := "tree-unit-label", title := s"Open '${i.name}' in the inspector",
                s"${i.name} · ${i.producer} → ${i.consumers.mkString(", ")}",
                onClick --> { _ => inspectorVar.set(Inspector.Interface(i.name)) }),
              button(cls := "btn-icon btn-del", "✕", title := s"Remove interface '${i.name}'",
                onClick --> { _ =>
                  if dom.window.confirm(s"Remove interface '${i.name}'?") then
                    commit(ProjectService.removeInterface(i.name))
                })
            )
        }
      }
    )

  /** What controllers exchange with devices outside the project (SIGMA F_0063; SIGMA DesignNotes §5.56),
    * each opened in the inspector — where its device, mechanism and points are edited — or
    * removed here. */
  private def devicesRegion: HtmlElement =
    Fold.region("nav:devices", "Devices",
      button(cls := "btn-icon", "+", title := "Add device interface",
        onClick --> { _ => inspectorVar.set(Inspector.NewDeviceInterface) })
    )(
      children <-- hierVar.signal.map(_.map(_.deviceInterfaces).getOrElse(Vector.empty)).map { ds =>
        if ds.isEmpty then
          List(div(cls := "tree-unit", span(cls := "empty-msg", "None: no controller talks to a device outside the project.")))
        else ds.toList.map { d =>
          val arrow = if d.direction == "FromDevice" then "←" else "→"
          div(cls := "tree-unit",
            span(cls := "tree-unit-label", title := s"Open '${d.name}' in the inspector",
              s"${d.name} · ${d.controller} $arrow ${d.device.id}",
              onClick --> { _ => inspectorVar.set(Inspector.DeviceInterface(d.name)) }),
            button(cls := "btn-icon btn-del", "✕", title := s"Remove device interface '${d.name}'",
              onClick --> { _ =>
                if dom.window.confirm(s"Remove device interface '${d.name}'?") then
                  commit(ProjectService.removeDeviceInterface(d.name))
              })
          )
        }
      }
    )

  def render: HtmlElement =
    val addCellShowVar = Var(false)
    div(cls := "tree-panel",
      // M30.1 (P7) — three separated, independently collapsible regions. The
      // complaint this answers is not that the tree is long: it is that
      // implementation and classes were four identically-styled labels in one
      // scroll, so nothing said where the plant ended and the catalog began.
      Fold.region("nav:plant", "Plant",
        button(cls := "btn-icon", "+",
          title := "Add cell",
          onClick --> { _ => addCellShowVar.update(!_) }
        )
      )(
      child.maybe <-- addCellShowVar.signal.combineWith(hierVar.signal).map { (show, hOpt) =>
        Option.when(show)(
          createEntityForm(
            idPlaceholder = "cell name",
            idDefault     = "cell_new",
            classes       = hOpt.map(_.classes.cellClasses.map(_.name)).getOrElse(Vector.empty),
            classNoun     = "cell class",
            onCreate      = { (name, cellClass, role) =>
              cellClass match
                case Some(cc) => commit(ProjectService.instantiateCellClass(InstantiateCellClassRequest(cc, name)))
                case None     => commit(ProjectService.addCell(AddCellRequest(name, role)))
              addCellShowVar.set(false)
            },
            onCancel      = () => addCellShowVar.set(false)
          )
        )
      },
      children <-- hierVar.signal.map {
        case None    => List(div(cls := "loading", "Loading…"))
        case Some(h) =>
          h.cells.flatMap { c =>
            val addUnitShowVar = Var(false)
            val cellHeader = div(cls := "tree-cell",
              span(cls := "tree-cell-name", c.name),
              button(cls := "btn-icon", "✎",
                title := s"Rename cell '${c.name}'",
                onClick --> { _ =>
                  Option(dom.window.prompt(s"Rename cell '${c.name}':", c.name))
                    .filter(_.nonEmpty).foreach { n =>
                      if n != c.name then
                        ProjectService.rename(RenameRequest("cell", c.name, newName = n)).foreach {
                          case Right(h2) =>
                            hierVar.set(Some(h2)); errorVar.set(None)
                            selectionVar.update {
                              case Selection.Cell(c0) if c0 == c.name    => Selection.Cell(n)
                              case Selection.Unit(c0, u0) if c0 == c.name => Selection.Unit(n, u0)
                              case other                                  => other
                            }
                          case Left(e) => errorVar.set(Some(e.error))
                        }
                    }
                }
              ),
              button(cls := "btn-icon", "+",
                title := s"Add unit to '${c.name}'",
                onClick --> { _ => addUnitShowVar.update(!_) }
              ),
              button(cls := "btn-icon btn-del", "−",
                title := s"Remove cell '${c.name}'",
                onClick --> { _ =>
                  if dom.window.confirm(s"Remove cell '${c.name}'? All units inside will be lost.") then
                    ProjectService.removeCell(RemoveCellRequest(c.name)).foreach {
                      case Right(h2) =>
                        hierVar.set(Some(h2)); errorVar.set(None)
                        if selectionVar.now().cellName.contains(c.name) then
                          setSelection(Selection.Empty)
                      case Left(e) => errorVar.set(Some(e.error))
                    }
                }
              )
            )
            val unitItems = c.units.map { u =>
              div(
                cls <-- selectionVar.signal.map { sel =>
                  val base = if u.classRef.isDefined then "tree-unit class-bound" else "tree-unit"
                  // Cell included: unit ids are unique within a cell, not across
                  // the project, so matching on the id alone lit up a same-named
                  // unit in every cell at once.
                  if sel.isUnit(c.name, u.id) then s"$base selected" else base
                },
                span(cls := "tree-unit-label",
                  s"${u.id} — ${u.role}",
                  u.classRef.fold("")(cn => s" [$cn]"),
                  onClick --> { _ =>
                    // No `selPhaseVar.set(None)` any more: that was the one-way
                    // door P20 names — it discarded the phase and outer state on
                    // every unit click. `setSelection` restores them (M31.4).
                    setSelection(Selection.Unit(c.name, u.id))
                  }
                ),
                button(cls := "btn-icon btn-del", "−",
                  title := s"Remove unit '${u.id}'",
                  onClick --> { _ =>
                    if dom.window.confirm(s"Remove unit '${u.id}'?") then
                      ProjectService.removeUnit(RemoveUnitRequest(c.name, u.id)).foreach {
                        case Right(h2) =>
                          hierVar.set(Some(h2)); errorVar.set(None)
                          if selectionVar.now().isUnit(c.name, u.id) then setSelection(Selection.Cell(c.name))
                        case Left(e) => errorVar.set(Some(e.error))
                      }
                  }
                ),
                // EM sub-items (4th tree level) + inner EM items (5th level, M26)
                children <-- selectionVar.signal.map { sel =>
                  // Shown while the unit *or one of its EMs* is selected, so
                  // stepping into an EM does not collapse the list you stepped
                  // through.
                  if sel.cellName.contains(c.name) && sel.unitId.contains(u.id) then
                    u.ems.flatMap { em =>
                      // M31.2 — an EM is a selection now, not a scroll target.
                      // It used to expand the EM block and scroll it into view,
                      // which only worked because every EM was rendered on the
                      // unit page; with a workspace per selection there is no
                      // block to scroll to.
                      val emItem = div(
                        cls <-- selectionVar.signal.map(s =>
                          if s.isEm(c.name, u.id, em.id) then "tree-em selected" else "tree-em"),
                        span(cls := "tree-em-label",
                          s"${em.id} — ${em.role}",
                          onClick --> { _ => setSelection(Selection.Em(c.name, u.id, em.id)) }
                        )
                      )
                      // Inner EMs address by slash-path, the same EmRef form the
                      // model uses, so no second field is needed to disambiguate.
                      val innerItems = em.innerEms.map { inner =>
                        val path = s"${em.id}/${inner.id}"
                        div(
                          cls <-- selectionVar.signal.map(s =>
                            if s.isEm(c.name, u.id, path) then "tree-inner-em selected" else "tree-inner-em"),
                          span(cls := "tree-inner-em-label",
                            s"↳ ${inner.id} — ${inner.role}",
                            onClick --> { _ => setSelection(Selection.Em(c.name, u.id, path)) }
                          )
                        )
                      }
                      emItem :: innerItems.toList
                    }.toList
                  else List.empty
                }
              )
            }
            val addUnitForm = div(
              child.maybe <-- addUnitShowVar.signal.map { show =>
                Option.when(show)(
                  createEntityForm(
                    idPlaceholder = "unit id",
                    idDefault     = "U-",
                    classes       = h.classes.unitClasses.map(_.name),
                    classNoun     = "unit class",
                    onCreate      = { (id, unitClass, role) =>
                      unitClass match
                        case Some(uc) =>
                          commit(ProjectService.instantiateUnitClass(InstantiateUnitClassRequest(c.name, id, uc)))
                        case None =>
                          commit(ProjectService.addUnit(AddUnitRequest(c.name, id, role)))
                      addUnitShowVar.set(false)
                    },
                    onCancel      = () => addUnitShowVar.set(false)
                  )
                )
              }
            )
            (cellHeader :: addUnitForm :: unitItems.toList)
          }.toList
      }
      ),
      controllersRegion,
      interfacesRegion,
      devicesRegion,
      acasRegion,
      // No "+" here since M40.7. It minted an EM class with no states, CMs or
      // parameters that nothing could then fill; a class now comes from promoting an
      // equipment module that already works, from the EM workspace.
      Fold.region("nav:classes", "Classes")(
      div(cls := "nav-sub-head", "Unit"),
      children <-- hierVar.signal.map {
        case None    => List.empty
        case Some(h) =>
          val ucItems = h.classes.unitClasses.map { uc =>
            div(
              cls <-- selectionVar.signal.map(s =>
                if s.unitClassName.contains(uc.name) then "tree-unit is-class selected" else "tree-unit is-class"
              ),
              span(cls := "tree-unit-label",
                s"⊞ ${uc.name}",
                onClick --> { _ =>
                  setSelection(Selection.UnitClass(uc.name))
                }
              ),
              button(cls := "btn-icon btn-del", "−",
                title := s"Remove class '${uc.name}'",
                onClick --> { _ =>
                  if dom.window.confirm(s"Remove unit class '${uc.name}'? All bound units must be unbound first.") then
                    ProjectService.removeClass(RemoveClassRequest("unit", uc.name)).foreach {
                      case Right(h2) =>
                        hierVar.set(Some(h2)); errorVar.set(None)
                        if selectionVar.now().unitClassName.contains(uc.name) then setSelection(Selection.Empty)
                      case Left(e) => errorVar.set(Some(e.error))
                    }
                }
              )
            )
          }
          val addUCBtn = div(cls := "tree-unit",
            button(cls := "btn btn-sm", "+ Unit Class",
              onClick --> { _ =>
                Option(dom.window.prompt("New unit class name:", "")).map(_.trim).filter(_.nonEmpty).foreach { name =>
                  commit(ProjectService.addUnitClass(AddUnitClassRequest(name)))
                }
              }
            )
          )
          (ucItems :+ addUCBtn).toList
      },
      // EM classes (M30.2) — the only class kind with no navigator presence until
      // now, reachable only by opening a unit class that happened to reference it.
      div(cls := "nav-sub-head", "EM"),
      children <-- hierVar.signal.map {
        case None    => List.empty
        case Some(h) =>
          if h.classes.emClasses.isEmpty then
            List(div(cls := "tree-unit", span(cls := "empty-msg", "No EM classes.")))
          else h.classes.emClasses.map { ec =>
            div(
              cls <-- selectionVar.signal.map(s =>
                if s.emClassName.contains(ec.name) then "tree-unit is-class selected" else "tree-unit is-class"
              ),
              span(cls := "tree-unit-label",
                s"⊞ ${ec.name}",
                onClick --> { _ => setSelection(Selection.EmClass(ec.name)) }
              )
            )
          }.toList
      },
      // Cell Classes (M27.5) — a sub-head inside CLASSES, not a peer region: it is
      // the same kind of thing as a unit class, which is exactly what four equal
      // top-level labels failed to convey.
      div(cls := "nav-sub-head", "Cell"),
      children <-- hierVar.signal.map {
        case None    => List.empty
        case Some(h) =>
          val ccItems = h.classes.cellClasses.map { cc =>
            div(
              cls <-- selectionVar.signal.map(s =>
                if s.cellClassName.contains(cc.name) then "tree-unit is-class selected" else "tree-unit is-class"
              ),
              span(cls := "tree-unit-label",
                s"⊞ ${cc.name}",
                onClick --> { _ =>
                  setSelection(Selection.CellClass(cc.name))
                }
              ),
              button(cls := "btn-icon btn-del", "−",
                title := s"Remove cell class '${cc.name}'",
                onClick --> { _ =>
                  if dom.window.confirm(s"Remove cell class '${cc.name}'? All cells instantiated from it are unaffected.") then
                    ProjectService.removeClass(RemoveClassRequest("cell", cc.name)).foreach {
                      case Right(h2) =>
                        hierVar.set(Some(h2)); errorVar.set(None)
                        if selectionVar.now().cellClassName.contains(cc.name) then setSelection(Selection.Empty)
                      case Left(e) => errorVar.set(Some(e.error))
                    }
                }
              )
            )
          }
          val addCCBtn = div(cls := "tree-unit",
            button(cls := "btn btn-sm", "+ Cell Class",
              onClick --> { _ =>
                Option(dom.window.prompt("New cell class name:", "")).map(_.trim).filter(_.nonEmpty).foreach { name =>
                  commit(ProjectService.addCellClass(AddCellClassRequest(name)))
                }
              }
            )
          )
          (ccItems :+ addCCBtn).toList
      }
      ),
      Fold.region("nav:library", "Library")(
      children <-- libraryVar.signal.map { entries =>
        if entries.isEmpty then List(div(cls := "tree-unit", span(cls := "empty-msg", "Library is empty.")))
        else
          val grouped = entries.groupBy(_.kind)
          List("cell", "unit", "em", "cm").flatMap { kind =>
            grouped.get(kind).toList.flatMap { kindEntries =>
              val kindLabel = div(cls := "tree-cell", span(cls := "tree-cell-name", kind.capitalize))
              val items = kindEntries.map { e =>
                div(cls := "tree-unit",
                  span(cls := "tree-unit-label",
                    title := s"${e.description} (v${e.version})",
                    e.name
                  ),
                  button(cls := "btn-icon", "▶",
                    title := s"Instantiate '${e.name}' from library",
                    onClick --> { _ =>
                      ProjectService.instantiateFromLibrary(InstantiateFromLibraryRequest(kind, e.name)).foreach {
                        case Right(h) => hierVar.set(Some(h)); errorVar.set(None)
                        case Left(e2) => errorVar.set(Some(e2.error))
                      }
                    }
                  ),
                  button(cls := "btn-icon btn-del", "✕",
                    title := s"Delete '${e.name}' from library",
                    onClick --> { _ =>
                      if dom.window.confirm(s"Delete '${e.name}' from library?") then
                        ProjectService.deleteFromLibrary(kind, e.name).foreach {
                          case Right(_) => refresh()
                          case Left(e2) => errorVar.set(Some(e2.error))
                        }
                    }
                  )
                )
              }
              kindLabel :: items.toList
            }
          }
      }
      )
    )
