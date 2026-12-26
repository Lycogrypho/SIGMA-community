package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.*
import it.grypho.scala.sigma.hmifrontend.AppState.*

/** The EM workspace (M31.2) — one equipment module, on its own page.
  *
  * Thin on purpose. [[EmDetail]] already rendered exactly this EM's concerns —
  * parameters, inner EMs, control modules, the CM × state grammar — because it
  * was written as a self-contained block to be stacked on the unit page. What was
  * missing was not content but a *place*: the block only existed inside a list of
  * every other EM, which is the stacking P15 objects to. So this adds the frame,
  * not the body.
  *
  * The breadcrumb is the load-bearing part. Once a workspace shows one layer, the
  * way back up has to be visible, or splitting the page trades a long scroll for
  * being lost — and P20 is explicit that no step may be a one-way door.
  */
private[hmifrontend] object EmWorkspace:

  def render(cellName: String, unitId: String, emPath: String, h: HierarchyResponse): HtmlElement =
    resolve(cellName, unitId, emPath, h) match
      case None =>
        // The EM can vanish under its own workspace — deleted from the tree, or
        // its unit renamed. Land somewhere real rather than showing a blank page.
        div(cls := "unit-detail",
          div(cls := "unit-header", span(cls := "section-title", emPath)),
          p(cls := "empty-msg", "This equipment module no longer exists."),
          button(cls := "btn btn-sm", "Back to the unit",
            onClick --> { _ => setSelection(Selection.Unit(cellName, unitId)) })
        )
      case Some(em) =>
        div(cls := "unit-detail",
          breadcrumb(cellName, unitId, emPath),
          EmDetail.render(cellName, unitId, em, h, Some(emPath))
        )

  /** `arbiter/pump01` resolves through the EM tree, the same slash-path form the
    * model's `EmRef` uses. */
  private def resolve(cellName: String, unitId: String, emPath: String,
                      h: HierarchyResponse): Option[EmNode] =
    h.cells.find(_.name == cellName)
      .flatMap(_.units.find(_.id == unitId))
      .flatMap(u => Shared.allEmPairs(u.ems).find(_._1 == emPath).map(_._2))

  private def breadcrumb(cellName: String, unitId: String, emPath: String): HtmlElement =
    div(cls := "breadcrumb",
      span(cls := "link-like", cellName,
        onClick --> { _ => setSelection(Selection.Cell(cellName)) }),
      span(cls := "crumb-sep", "›"),
      span(cls := "link-like", unitId,
        onClick --> { _ => setSelection(Selection.Unit(cellName, unitId)) }),
      span(cls := "crumb-sep", "›"),
      span(cls := "crumb-current", emPath)
    )
