package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.*
import it.grypho.scala.sigma.hmifrontend.AppState.*
import org.scalajs.dom

import scala.concurrent.ExecutionContext.Implicits.global

/** The cell workspace (M31.3) — a process cell's identity and its units.
  *
  * Selecting a cell used to render the empty-detail placeholder: the navigator
  * could reach the state, and nothing answered it. A cell with no units — which
  * `refresh` selects on load when a project starts that way — therefore opened on
  * "← Select a unit from the project tree", pointing at a tree that had nothing
  * to select.
  *
  * P1 falls out of the layering: this shows units and their shape, never device
  * detail, because device detail lives two levels down.
  */
private[hmifrontend] object CellWorkspace:

  def render(cell: CellNode): HtmlElement =
    div(cls := "unit-detail",
      div(cls := "unit-header",
        span(cls := "section-title", s"Cell: ${cell.name}"),
        input(cls := "desc-input", typ := "text", defaultValue := cell.role,
          placeholder := "Role / description",
          onBlur.mapToValue --> { desc =>
            if desc != cell.role then
              commit(ProjectService.setDescription(
                DescriptionRequest("cell", cell.name, text = desc)))
          }
        ),
        // SIGMA F_0048 — the controller this cell's units run on, unless one names its own.
        child.maybe <-- hierVar.signal.map(_.flatMap(h =>
          Shared.controllerPicker(h, cell.name, None, cell.controller, s"its own (${cell.name})"))),
        button(cls := "btn btn-sm", "Rename",
          onClick --> { _ =>
            Option(dom.window.prompt(s"Rename cell '${cell.name}':", cell.name))
              .map(_.trim).filter(n => n.nonEmpty && n != cell.name).foreach { n =>
                ProjectService.rename(RenameRequest("cell", cell.name, newName = n)).foreach {
                  case Right(h2) =>
                    hierVar.set(Some(h2)); errorVar.set(None)
                    setSelection(Selection.Cell(n))
                  case Left(e) => errorVar.set(Some(e.error))
                }
              }
          }
        )
      ),
      CreateForms.section(s"sec:cell/${cell.name}/units", "Process Units",
        Inspector.Empty, cell.units.size)(
        if cell.units.isEmpty then
          p(cls := "empty-msg", "No units in this cell. Add one with the ＋ on the cell row in the navigator.")
        else table(cls := "em-list-table",
          thead(tr(th("Id"), th("Role"), th("EMs"), th("Phases"), th(""))),
          tbody(
            cell.units.map { u =>
              tr(
                td(cls := "matrix-em-cell",
                  span(cls := "link-like", u.id,
                    onClick --> { _ => setSelection(Selection.Unit(cell.name, u.id)) })
                ),
                td(u.role),
                td(u.ems.size.toString),
                td(u.phases.map(_.name).mkString(", ")),
                td(
                  // A class-bound unit says so here as well as in the tree: this
                  // is where someone deciding what to open is looking.
                  u.classRef.map(cn => span(cls := "class-badge", cn)).getOrElse(span()),
                  button(cls := "btn btn-sm", "Open",
                    onClick --> { _ => setSelection(Selection.Unit(cell.name, u.id)) })
                )
              )
            }
          )
        )
      ),
      // M39.6 — a reverse import is cell-scoped (the ST file names its cell), so
      // the cell workspace is where it belongs.
      ReconcilePanel.render(cell.name)
    )
