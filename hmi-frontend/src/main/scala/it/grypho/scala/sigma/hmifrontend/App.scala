package it.grypho.scala.sigma.hmifrontend

import com.raquo.laminar.api.L.*
import org.scalajs.dom

/** SIGMA Graphical HMI — Edit Mode (SIGMA §3.10.4).
  *
  * Composition root only. Since SIGMA §2.13 each view lives in its own file under
  * `views/`, and the reactive state they share lives in [[AppState]]; what
  * remains here is the entry point, the page skeleton, and the dispatch that
  * decides which detail view the right-hand panel shows.
  *
  * Every successful mutation refreshes `AppState.hierVar` from the server, so
  * the UI always shows the validated project state.
  *
  * New views get their own file — see SIGMA DesignNotes.md §5.16 for the layout convention
  * and for why views read `AppState` directly instead of taking parameters.
  */
object App:

  // Wildcard-imported rather than qualified at each use site: this keeps every
  // reference identical to what it was before the SIGMA §2.13 split.
  import AppState.*

  // ── entry point ─────────────────────────────────────────────────────────────

  def main(args: Array[String]): Unit =
    Option(dom.document.querySelector("#sigma-app")) match
      case None => ()
      case Some(container) =>
        // index.html seeds #sigma-app with a "Loading SIGMA HMI…" placeholder;
        // renderOnDomContentLoaded *appends*, so without this the placeholder
        // would stay on screen above the toolbar for the whole session (SIGMA §1.13).
        container.innerHTML = ""
        renderOnDomContentLoaded(container, appRoot)
        refresh()
        readLayout()
        syncSimState()

  // ── root ────────────────────────────────────────────────────────────────────

  private def appRoot: HtmlElement =
    div(cls := "sigma-app",
      // Hidden probe: fires onLoad/onError whenever pidCacheBust changes, updating pidAvailableVar.
      img(
        src <-- pidCacheBust.signal.map(t => s"${ProjectService.pidUrl}?t=$t"),
        styleAttr := "display:none;position:absolute",
        onLoad  --> { _ => pidAvailableVar.set(true) },
        onError --> { _ => pidAvailableVar.set(false) }
      ),
      views.Toolbar.render,
      child.maybe <-- errorVar.signal.map(_.map(msg =>
        div(cls := "error-banner",
          span(s"Error: $msg"),
          button(cls := "btn-dismiss", "✕", onClick --> { _ => errorVar.set(None) })
        )
      )),
      // M41.6 — what the last move could not carry. Its own banner, not the error
      // one: the move succeeded, and styling it as a failure would train the
      // operator to dismiss the only message saying what the model just lost.
      child.maybe <-- moveNotesVar.signal.map(notes => Option.when(notes.nonEmpty)(
        div(cls := "move-banner",
          span(cls := "move-banner-head", "The move could not carry everything:"),
          ul(cls := "move-note-list", notes.map(n => li(cls := "move-note", n))),
          button(cls := "btn-dismiss", "✕", onClick --> { _ => moveNotesVar.set(Vector.empty) })
        )
      )),
      // M34.4 — a project that is not yet a folder says so. Not dismissible:
      // it is a fact about the session, not a notification, and the features it
      // disables (P&ID, persisted view state) are otherwise silently missing.
      child.maybe <-- originVar.signal.map(_.filter(_.needsDestination).map(o =>
        div(cls := "origin-banner",
          span(o.describe),
          span(cls := "origin-hint", "Save to create a project folder.")
        )
      )),
      views.ContractBanner.render,
      // Three columns since M30.4: navigator, workspace, inspector. The inspector
      // is always mounted — an inspector that appeared and disappeared would
      // resize the workspace on every selection, which is the reflow the whole
      // milestone is removing.
      div(cls := "main-area",
        views.TreePanel.render,
        // M31.5 — the P&ID is *reference* while structure work happens, so it
        // sits under the workspace rather than replacing it. It was a tab: to
        // look at the drawing you had to leave the tables you were filling in
        // from it, which is the opposite of how the walkthrough describes the
        // job (P3). Full width, because a P&ID is a wide landscape drawing.
        div(cls := "workspace-split",
          // M36b.4 — addressing *replaces* the workspace rather than sharing it
          // like the P&ID does. It is a whole-project job worked through against
          // a wiring schedule, not a reference view consulted while editing one
          // unit, so a selection-driven panel beside it would answer a question
          // nobody is asking at that moment.
          child <-- activeTabVar.signal.map {
            case "addressing" => views.AddressingTab.render
            case _            => detailPanel
          },
          child.maybe <-- activeTabVar.signal.map(t =>
            Option.when(t == "pid")(div(cls := "pid-pane", views.PidTab.render))
          )
        ),
        views.InspectorPanel.render
      ),
      // Mounted once and empty until asked for; a modal that lived inside the
      // toolbar would be clipped by its overflow (M34.6).
      views.ProjectDialogs.render
    )

  // ── right panel ───────────────────────────────────────────────────────────────

  private def detailPanel: HtmlElement =
    div(cls := "detail-panel",
      // One selection, one workspace. This used to be a five-tuple whose *case
      // order* was the exclusivity rule — cell class beat unit class beat unit —
      // because any two of those Vars could be set at once. With `Selection`
      // (M30.4) they cannot, so the match is a plain dispatch and the cases may
      // be read in any order.
      child <-- selectionVar.signal.combineWith(hierVar.signal).map {
        case (_, None) => emptyDetail
        case (sel, Some(h)) => sel match
          case Selection.CellClass(name) =>
            h.classes.cellClasses.find(_.name == name)
              .map(views.CellClassDetail.render(_, h)).getOrElse(emptyDetail)
          case Selection.UnitClass(name) =>
            h.classes.unitClasses.find(_.name == name)
              .map(views.ClassDetail.render(_, h)).getOrElse(emptyDetail)
          case Selection.Unit(cname, uid) =>
            h.cells.find(_.name == cname).flatMap(_.units.find(_.id == uid)) match
              // One unit view since 1.24f2. A bound unit used to get a separate
              // read-only one; its structural edits now route to the class, so the
              // second view was a duplicate that also misdescribed what was possible.
              case Some(u) => views.UnitDetail.render(cname, u, h)
              case None    => emptyDetail
          case Selection.Em(cname, uid, path) =>
            views.EmWorkspace.render(cname, uid, path, h)
          case Selection.Cell(name) =>
            h.cells.find(_.name == name).map(views.CellWorkspace.render).getOrElse(emptyDetail)
          case Selection.EmClass(name) =>
            h.classes.emClasses.find(_.name == name)
              .map(views.EmClassDetail.render(_, h)).getOrElse(emptyDetail)
          case Selection.Empty => emptyDetail
      }
    )

  private def emptyDetail: HtmlElement =
    div(cls := "empty-detail", "← Select a unit from the project tree")

