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
/** Cell-class detail (M27.5): the unit slots of a CellClass.
  *
  * Extracted verbatim from `App.cellClassDetailEl` in SIGMA §2.13.5 — body unchanged. */
private[hmifrontend] object CellClassDetail:
  def render(ccNode: CellClassNode, h: HierarchyResponse): HtmlElement =
    div(cls := "unit-detail template",
      div(cls := "unit-header",
        span(cls := "template-chip", "TEMPLATE"),
        span(cls := "section-title", s"Cell Class: ${ccNode.name}"),
        button(cls := "btn btn-sm", "Rename",
          onClick --> { _ =>
            Option(dom.window.prompt(s"Rename cell class '${ccNode.name}' to:", ccNode.name))
              .map(_.trim).filter(n => n.nonEmpty && n != ccNode.name).foreach { newName =>
                ProjectService.renameClass(RenameClassRequest("cell", ccNode.name, newName)).foreach {
                  case Right(h2) => hierVar.set(Some(h2)); errorVar.set(None); setSelection(Selection.CellClass(newName))
                  case Left(e)   => errorVar.set(Some(e.error))
                }
              }
          }
        ),
        button(cls := "btn btn-sm btn-del", "Delete",
          onClick --> { _ =>
            if dom.window.confirm(s"Delete cell class '${ccNode.name}'?") then
              ProjectService.removeClass(RemoveClassRequest("cell", ccNode.name)).foreach {
                case Right(h2) => hierVar.set(Some(h2)); errorVar.set(None); setSelection(Selection.Empty)
                case Left(e)   => errorVar.set(Some(e.error))
              }
          }
        ),
        // SIGMA F_0100: the cell class travels with its unit classes and every EM class they reach.
        SaveToLibrary.controls("cell", ccNode.name)
      ),
      CreateForms.section(s"sec:cellclass/${ccNode.name}/slots", "Unit Slots", Inspector.NewCellClassUnitSlot(ccNode.name), ccNode.unitSlots.size)(
      if ccNode.unitSlots.isEmpty then p(cls := "empty-msg", "No slots defined.")
      else
        table(cls := "slot-table",
          thead(tr(th("Slot name"), th("Unit class"), th(""))),
          tbody(ccNode.unitSlots.map { slot =>
            tr(
              td(slot.slotName),
              td(slot.unitClassName),
              td(button(cls := "btn-icon btn-del", "✕",
                onClick --> { _ =>
                  commit(ProjectService.removeUnitSlot(RemoveUnitSlotRequest(ccNode.name, slot.slotName)))
                }
              ))
            )
          })
        )),
      h3(cls := "section-title", "Instantiate"),
      div(cls := "add-slot-row",
        button(cls := "btn btn-add", "+ Instantiate Cell from this Class",
          onClick --> { _ =>
            Option(dom.window.prompt("New cell name:", "")).map(_.trim).filter(_.nonEmpty).foreach { name =>
              commit(ProjectService.instantiateCellClass(InstantiateCellClassRequest(ccNode.name, name)))
            }
          }
        )
      )
    )