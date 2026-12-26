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
/** P&ID canvas tab (M21.3 + M21.4): background image plus draggable EM overlays.
  *
  * Extracted verbatim from `App.pidTabEl` in SIGMA §2.13.5 — body unchanged. */
private[hmifrontend] object PidTab:
  def render: HtmlElement =
    val pidEmVar = Var("")

    div(cls := "pid-tab",
      // Controls toolbar
      div(cls := "pid-controls",
        label(cls := "btn btn-sm",
          "Upload P&ID",
          input(
            cls    := "hidden-file", typ := "file",
            accept := "image/png,image/jpeg,image/svg+xml,image/gif",
            onChange --> { e =>
              val inp  = e.target.asInstanceOf[dom.HTMLInputElement]
              if inp.files.length > 0 then
                val file = inp.files(0)
                val name = file.name.toLowerCase
                val ext  =
                  if      name.endsWith(".png")             then "png"
                  else if name.endsWith(".jpg") || name.endsWith(".jpeg") then "jpg"
                  else if name.endsWith(".svg")             then "svg"
                  else if name.endsWith(".gif")             then "gif"
                  else                                           "png"
                val reader = new dom.FileReader()
                reader.onload = _ =>
                  val ab = reader.result.asInstanceOf[js.typedarray.ArrayBuffer]
                  ProjectService.uploadPid(ab, ext).foreach {
                    case Right(_) =>
                      pidCacheBust.set(System.currentTimeMillis())
                      errorVar.set(None)
                    case Left(e2) => errorVar.set(Some(e2.error))
                  }
                reader.readAsArrayBuffer(file)
            }
          )
        ),
        button(
          cls <-- editModeVar.signal.map(e => if e then "btn btn-sm active" else "btn btn-sm"),
          child.text <-- editModeVar.signal.map(e => if e then "● Edit" else "○ Monitor"),
          onClick --> { _ => editModeVar.update(!_) }
        ),
        button(cls := "btn btn-sm",
          "Save Layout",
          onClick --> { _ =>
            ProjectService.saveLayout(layoutVar.now()).foreach {
              case Right(_) => errorVar.set(None)
              case Left(e)  => errorVar.set(Some(e.error))
            }
          }
        ),
        // M33.3 — which phase state the overlays are showing.
        //
        // Reads and writes the *workspace's* phase and outer state rather than
        // keeping its own. Since M31.5 the drawing sits under the tables, both
        // visible at once, so two independent selections would be two answers to
        // the same question — and M30.4 already settled that there is one
        // selection. The sub-status is the P&ID's own, because only a Machine
        // slot has one and the tables show them all at once.
        child <-- hierVar.signal.combineWith(selectionVar.signal, selPhaseVar.signal, selStateVar.signal)
          .map { (hOpt, sel, phaseOpt, outerState) =>
            val unitOpt = for
              h <- hOpt; c <- sel.cellName; u <- sel.unitId
              un <- h.cells.find(_.name == c).flatMap(_.units.find(_.id == u))
            yield un
            unitOpt match
              case None => span(cls := "pid-hint", "Select a unit to see its commanded states.")
              case Some(u) =>
                val subs = phaseOpt.map(p => DesignTimeState.subStatusesOf(u, p, outerState)).getOrElse(Vector.empty)
                span(cls := "pid-state-sel",
                  span(cls := "label", "Showing:"),
                  select(cls := "pid-em-sel",
                    onChange.mapToValue --> { p => selPhaseVar.set(Some(p)); selSubStatusVar.set(None) },
                    u.phases.map(p => option(value := p.name, selected := phaseOpt.contains(p.name), p.name))
                  ),
                  select(cls := "pid-em-sel",
                    onChange.mapToValue --> { s => selStateVar.set(s); selSubStatusVar.set(None) },
                    PhaseOuterState.allKeys.map(k => option(value := k, selected := (k == outerState), k))
                  ),
                  // Only a Machine slot has sub-statuses, and without one its
                  // device states are undetermined — so the selector appears
                  // exactly when it is needed.
                  if subs.isEmpty then span()
                  else select(cls := "pid-em-sel",
                    onChange.mapToValue --> { s => selSubStatusVar.set(Some(s)) },
                    child <-- selSubStatusVar.signal.map(_ => span()),
                    subs.map(s => option(value := s, s))
                  )
                )
          },
        // Which question the colours are answering. Without this the two modes
        // are indistinguishable, and "grey" means opposite things in each.
        span(cls := "pid-hint",
          child.text <-- MonitoringService.connected.signal.map(c =>
            if c then "live values" else "commanded by the model")
        ),
        // EM selector — visible when a unit is selected in the tree
        child.maybe <-- hierVar.signal.combineWith(selectionVar.signal).map {
          case (Some(h), Selection.Unit(cname, uid)) =>
            h.cells.find(_.name == cname).flatMap(_.units.find(_.id == uid))
              .filter(_.ems.nonEmpty)
              .map { u =>
                span(
                  span(cls := "label", "Place:"),
                  select(cls := "pid-em-sel",
                    onChange.mapToValue --> pidEmVar.writer,
                    u.ems.map(em => option(value := em.id, em.id))
                  )
                )
              }
          case _ => None
        }
      ),
      // Canvas / placeholder
      child <-- pidAvailableVar.signal.map {
        case false =>
          div(cls := "pid-placeholder",
            p("No P&ID image loaded. Upload one using the button above."),
            p(cls := "pid-hint",
              "Select a unit from the tree, toggle Edit, then click on the canvas to place overlays.")
          )
        case true =>
          div(cls := "pid-canvas",
            img(cls := "pid-img",
              src <-- pidCacheBust.signal.map(t => s"${ProjectService.pidUrl}?t=$t")
            ),
            // HTML wrapper handles CSS absolute positioning; SVG inside is layout-neutral
            div(
              styleAttr := "position:absolute;top:0;left:0;width:100%;height:100%;pointer-events:none",
              // SVG overlay layer (M21.3 + M21.4 SSE-driven color)
              svg.svg(
                svg.width  := "100%",
                svg.height := "100%",
                // Click on blank canvas in edit mode → place overlay
                onClick --> { e =>
                  if editModeVar.now() then
                    val el   = e.currentTarget.asInstanceOf[dom.Element]
                    val rect = el.getBoundingClientRect()
                    val x    = (e.clientX - rect.left) / rect.width
                    val y    = (e.clientY - rect.top)  / rect.height
                    val emId =
                      if pidEmVar.now().nonEmpty then pidEmVar.now()
                      else
                        (for
                          h    <- hierVar.now()
                          cell <- selectionVar.now().cellName
                          uid  <- selectionVar.now().unitId
                          c    <- h.cells.find(_.name == cell)
                          u    <- c.units.find(_.id == uid)
                          em   <- u.ems.headOption
                        yield em.id).getOrElse("")
                    for
                      cell <- selectionVar.now().cellName
                      uid  <- selectionVar.now().unitId
                      if emId.nonEmpty
                    do
                      val id  = s"$cell/$uid/$emId/${System.currentTimeMillis()}"
                      layoutVar.update(l => l.copy(overlays = l.overlays :+ OverlayObject(id, cell, uid, emId, x, y)))
                },
                // Overlay glyphs. Live values when a PLC is attached (M21.4);
                // otherwise what the model *commands* in the selected phase state
                // (M33.2) — which is the case the drawing is most useful in, since
                // the whole point is verifying before any PLC exists (P19).
                children <-- layoutVar.signal
                  .combineWith(MonitoringService.connected.signal, MonitoringService.values.signal,
                               editModeVar.signal, hierVar.signal,
                               selPhaseVar.signal, selStateVar.signal, selSubStatusVar.signal)
                  .map { (layout, connected, liveValues, editMode, hOpt, phaseOpt, outerState, subStatus) =>
                    layout.overlays.flatMap { o =>
                      // Design-time answer for this overlay's own unit: overlays
                      // can belong to different units, so the query is per-overlay
                      // rather than once for the selection.
                      val designed: Option[String] =
                        for
                          h     <- hOpt
                          phase <- phaseOpt
                          u     <- h.cells.find(_.name == o.cellName).flatMap(_.units.find(_.id == o.unitName))
                          em    <- DesignTimeState.resolve(u, phase, outerState, subStatus)
                                     .find(_.emPath == o.emId)
                          st    <- em.state
                        yield st

                      val liveOpt = MonitoringService.valueFor(liveValues, s"${o.cellName}/${o.unitName}/${o.emId}/State")
                      val color =
                        if connected then
                          liveOpt match
                            case None | Some(0.0) => "#888"
                            case _                => "#2a2"
                        // Grey is "this phase state says nothing about this device",
                        // which is a real answer and not a missing reading.
                        else if designed.isDefined then "#2a2" else "#888"

                      // Discrete state only, per P18: there is no design-time value
                      // for a parameter, so the label is a state name, never a number.
                      val caption = if connected then "" else designed.getOrElse("")

                      val xPct = s"${o.x * 100}%"
                      val yPct = s"${o.y * 100}%"
                      List(
                        svg.circle(
                          svg.cx := xPct, svg.cy := yPct, svg.r := "16",
                          svg.fill   := color,
                          svg.stroke := "white",
                          svg.strokeWidth := "2",
                          svg.pointerEvents := (if editMode then "auto" else "none"),
                          onClick --> { e =>
                            if editMode then
                              e.stopPropagation()
                              layoutVar.update(l => l.copy(overlays = l.overlays.filterNot(_.id == o.id)))
                          }
                        ),
                        svg.text(
                          svg.x    := xPct,
                          svg.y    := yPct,
                          svg.textAnchor      := "middle",
                          svg.dominantBaseline := "central",
                          svg.fontSize        := "8px",
                          svg.fill            := "white",
                          svg.fontWeight      := "bold",
                          svg.pointerEvents   := "none",
                          o.emId
                        ),
                        // `dy` rather than arithmetic on `y`: the anchor is a
                        // percentage of the canvas and the offset is in pixels, so
                        // they cannot be added in one attribute.
                        svg.text(
                          svg.x    := xPct,
                          svg.y    := yPct,
                          svg.dy   := "26",
                          svg.textAnchor      := "middle",
                          svg.fontSize        := "9px",
                          svg.fill            := "#4ec9b0",
                          svg.pointerEvents   := "none",
                          caption
                        )
                      )
                    }
                  }
              )
            )
          )
      }
    )
