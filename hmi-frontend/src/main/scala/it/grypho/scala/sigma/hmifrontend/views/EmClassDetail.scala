package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.*
import it.grypho.scala.sigma.hmifrontend.AppState.*
import org.scalajs.dom

import scala.concurrent.ExecutionContext.Implicits.global

/** The EM class workspace (M30.2) — **read-only over the class's contents**.
  *
  * Until now an EM class had no view at all: it appeared as a bare name in a list
  * inside the *unit* class workspace, so seeing one meant first selecting a
  * different class it had nothing to do with.
  *
  * Read-only is a decision, not an omission. There is no mutation anywhere in
  * SIGMA for an EM class's states, CM shapes, parameters or inner slots —
  * `addEmClass` creates one with all four empty and nothing can fill them. The
  * paths that produce a *populated* EM class are `promoteToClass`, which mints
  * one per EM when a unit is promoted, and library import. Making that visible is
  * the whole value here; inventing an editor is **M39**, which has a product
  * question to settle first (whether from-scratch authoring should exist at all,
  * or whether the gesture should be "promote this EM").
  *
  * Rename and delete *are* offered, because those mutations exist and are what
  * the old list in `ClassDetail` provided — this view replaces it rather than
  * losing capability.
  */
private[hmifrontend] object EmClassDetail:

  def render(ec: EmClassNode, h: HierarchyResponse): HtmlElement =
    // Instances that resolve to this class, so "what would I break?" is answerable
    // before deleting it. Reads unit classes' slots, which is where the reference
    // actually lives — an EM instance never names its class directly.
    val usedBy: Vector[String] =
      h.classes.unitClasses.flatMap(uc =>
        uc.emSlots.filter(_.emClassName == ec.name).map(s => s"${uc.name}/${s.slotName}")
      )

    div(cls := "unit-detail template",
      div(cls := "unit-header",
        span(cls := "template-chip", "TEMPLATE"),
        span(cls := "section-title", s"EM Class: ${ec.name}"),
        // 1.24f2b — the default role is the one EM-class field no instance edit can
        // reach: an instance's own role is its own. It is therefore edited here.
        input(cls := "desc-input", typ := "text", defaultValue := ec.defaultRole,
          placeholder := "Default role",
          title := "The role a freshly stamped instance of this class starts with",
          onBlur.mapToValue --> { r =>
            if r != ec.defaultRole then
              commit(ProjectService.setEmClassRole(SetEmClassRoleRequest(ec.name, r)))
          }
        ),
        button(cls := "btn btn-sm", "Rename",
          onClick --> { _ =>
            Option(dom.window.prompt(s"Rename EM class '${ec.name}' to:", ec.name))
              .map(_.trim).filter(n => n.nonEmpty && n != ec.name).foreach { newName =>
                ProjectService.renameClass(RenameClassRequest("em", ec.name, newName)).foreach {
                  case Right(h2) =>
                    hierVar.set(Some(h2)); errorVar.set(None)
                    setSelection(Selection.EmClass(newName))
                  case Left(e) => errorVar.set(Some(e.error))
                }
              }
          }
        ),
        button(cls := "btn btn-sm btn-del", "Delete",
          onClick --> { _ =>
            val warn =
              if usedBy.isEmpty then s"Delete EM class '${ec.name}'?"
              else s"Delete EM class '${ec.name}'? It is used by ${usedBy.size} slot(s): ${usedBy.mkString(", ")}."
            if dom.window.confirm(warn) then
              ProjectService.removeClass(RemoveClassRequest("em", ec.name)).foreach {
                case Right(h2) =>
                  hierVar.set(Some(h2)); errorVar.set(None)
                  setSelection(Selection.Empty)
                case Left(e) => errorVar.set(Some(e.error))
              }
          }
        )
      ),

      // States the class defines aside, this is the answer to "why is this class
      // empty?" for anything created with the navigator's "+".
      // 1.24f2b — this said structure "cannot be authored here yet (M39)". Half of that
      // is still true and half is not: it cannot be authored *here*, but it is no longer
      // frozen — SIGMA §1.24 made every field editable through any instance of the class, and
      // that is deliberate rather than pending. A class-side twin of each instance
      // mutation was considered and rejected as a second copy of one table.
      p(cls := "class-info",
        if ec.parameters.isEmpty && ec.controlModules.isEmpty && ec.states.isEmpty then
          "This EM class is empty. A populated class comes from promoting an equipment " +
          "module to a class, or from importing one from the library."
        else if ec.instanceCount > 0 then
          s"States, control modules and parameters are edited through any of the " +
          s"${ec.instanceCount} module(s) bound to this class — the edit lands here and " +
          "reaches all of them. This view shows what the class currently defines."
        else
          "States, control modules and parameters are edited through a module bound to " +
          "this class; nothing is bound to it yet, so there is no instance to edit through."
      ),

      h3(cls := "section-title", "Control Module Shapes"),
      if ec.controlModules.isEmpty then p(cls := "empty-msg", "No control module shapes.")
      else table(cls := "cm-table",
        thead(tr(th("Kind"), th("Slot tag"), th("Description"))),
        tbody(
          ec.controlModules.map { cm =>
            tr(td(cm.kind), td(cls := "slot-tag", cm.slotTag), td(cm.description))
          }
        )
      ),
      p(cls := "create-note",
        "Slot tags are placeholders — each instance binds them to physical tags."
      ),

      h3(cls := "section-title", "States"),
      if ec.states.isEmpty then p(cls := "empty-msg", "No states defined.")
      else table(cls := "status-table",
        thead(tr(th("State"), th("Commands"))),
        tbody(
          ec.states.map { st =>
            tr(
              td(cls := "matrix-em-cell", st.name),
              td(
                if st.commands.isEmpty then span(cls := "empty-msg", "—")
                else span(st.commands.map(c => s"${c.cmTag} ${Shared.grammarCellText(c)}").mkString("; "))
              )
            )
          }
        )
      ),

      h3(cls := "section-title", "Parameters"),
      if ec.parameters.isEmpty then p(cls := "empty-msg", "No parameters defined.")
      else table(cls := "param-table",
        thead(tr(th("Name"), th("Unit"), th("Min"), th("Max"))),
        tbody(
          ec.parameters.map(pm =>
            tr(td(pm.name), td(pm.unit), td(Doubles.render(pm.min)), td(Doubles.render(pm.max)))
          )
        )
      ),

      h3(cls := "section-title", "Inner EM Slots"),
      if ec.innerEmSlots.isEmpty then p(cls := "empty-msg", "No inner EM slots.")
      else table(cls := "param-table",
        thead(tr(th("Slot"), th("EM class"), th(""))),
        tbody(
          ec.innerEmSlots.map { s =>
            tr(
              td(s.slotName),
              td(span(cls := "link-like", s.emClassName,
                onClick --> { _ => setSelection(Selection.EmClass(s.emClassName)) }
              )),
              td(button(cls := "btn-icon btn-del", "✕",
                title := s"Remove inner slot '${s.slotName}'",
                onClick --> { _ =>
                  if dom.window.confirm(s"Remove inner slot '${s.slotName}' from '${ec.name}'?") then
                    commit(ProjectService.removeInnerEmSlot(InnerEmSlotRequest(ec.name, s.slotName)))
                }
              ))
            )
          }
        )
      ),
      // An inner slot is the class's own structure and has a class-addressed mutation
      // (1.24b5), unlike states and CMs — so it is edited here rather than through an
      // instance.
      button(cls := "btn btn-sm", "+ Inner slot",
        title := "Add a nested EM slot to this class",
        onClick --> { _ =>
          Option(dom.window.prompt("Slot name:", "")).map(_.trim).filter(_.nonEmpty).foreach { slot =>
            Option(dom.window.prompt(s"Which EM class fills '$slot'?", ""))
              .map(_.trim).filter(_.nonEmpty).foreach { inner =>
                commit(ProjectService.addInnerEmSlot(InnerEmSlotRequest(ec.name, slot, inner)))
              }
          }
        }
      ),

      h3(cls := "section-title", "Used By"),
      if usedBy.isEmpty then p(cls := "empty-msg", "No unit class slot uses this EM class.")
      else table(cls := "param-table",
        thead(tr(th("Unit class"), th("Slot"))),
        tbody(
          h.classes.unitClasses.flatMap(uc =>
            uc.emSlots.filter(_.emClassName == ec.name).map(s =>
              tr(
                td(span(cls := "link-like", uc.name,
                  onClick --> { _ => setSelection(Selection.UnitClass(uc.name)) }
                )),
                td(s.slotName)
              )
            )
          )
        )
      )
    )
