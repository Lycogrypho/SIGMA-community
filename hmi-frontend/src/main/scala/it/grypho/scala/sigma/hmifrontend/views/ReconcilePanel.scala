package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.*
import it.grypho.scala.sigma.hmifrontend.AppState.*
import org.scalajs.dom

import scala.concurrent.ExecutionContext.Implicits.global

/** Reconciling a hand-edited generated file back into the model (M39.6).
  *
  * During commissioning the plant, not the model, is the final authority
  * (SIGMA §5.5, §5.10) — so re-importing an edited `phase_*.st` is a routine step, not
  * a recovery route. The panel shows what the import *would* change before it
  * changes anything, reusing M36b's preview shape: the two problems are the same
  * — an external artefact proposing to overwrite model state — and a reader who
  * has seen the address-list preview can read this one.
  *
  * It also shows what the import **cannot** carry (`unreadable`), which is the
  * half that used to be silent.
  */
private[hmifrontend] object ReconcilePanel:

  private val previewVar = Var[Option[ReversePreviewDto]](None)
  private val pendingVar = Var("")
  /** The chosen file's name, which is what selects the parser (M39.5). */
  private val fileNameVar = Var("")

  def render(cellName: String): HtmlElement =
    div(cls := "reconcile-panel",
      h4(cls := "section-sub", "Reverse import"),
      p(cls := "form-hint",
        "Load an edited generated phase file (.st, .scl or .l5x) to see what it would change before applying it."),

      label(cls := "btn btn-sm", "Choose phase file",
        input(cls := "hidden-file", typ := "file", accept := ".st,.scl,.l5x,text/plain",
          onChange --> { e => readFile(e.target.asInstanceOf[dom.HTMLInputElement], cellName) })
      ),

      child.maybe <-- previewVar.signal.map(_.map(previewView(cellName, _)))
    )

  private def readFile(input: dom.HTMLInputElement, cellName: String): Unit =
    if input.files.length > 0 then
      val reader = new dom.FileReader()
      reader.onload = _ =>
        val text = reader.result.asInstanceOf[String]
        pendingVar.set(text)
        ProjectService.previewReverse(cellName, text, fileNameVar.now()).foreach {
          case Right(pv) => previewVar.set(Some(pv)); errorVar.set(None)
          case Left(e)   => previewVar.set(None); errorVar.set(Some(e.error))
        }
      fileNameVar.set(input.files(0).name)
      reader.readAsText(input.files(0))
      // Clear it, or choosing the same file twice fires no change event.
      input.value = ""

  private def previewView(cellName: String, pv: ReversePreviewDto): HtmlElement =
    val counts = pv.changes.groupBy(_.verdict).view.mapValues(_.size).toMap
    div(cls := "reconcile-preview",
      div(cls := "reconcile-head", s"${pv.phaseName} — ${pv.cellName}"),

      div(cls := "import-counts",
        Seq(
          "set"        -> "new",
          "overwrite"  -> "overwritten",
          "remove"     -> "removed",
          "unchanged"  -> "unchanged",
          "unresolved" -> "unresolved (skipped)",
          "unreadable" -> "not readable (keep by hand)"
        ).collect { case (k, label) if counts.getOrElse(k, 0) > 0 =>
          span(cls := s"import-count ${verdictClass(k)}", s"${counts(k)} $label")
        }
      ),

      // Unchanged rows are omitted: this list exists to be checked, and a row
      // that changes nothing is noise in it. The rows that cannot be applied
      // stay, because those are the ones needing a decision.
      table(cls := "import-table",
        tbody(
          pv.changes.filterNot(_.verdict == "unchanged").map { c =>
            tr(cls := s"import-row ${verdictClass(c.verdict)}",
              // SIGMA F_0130 — an L5X holds every unit's phases, so its rows name theirs.
              td(if c.phase.nonEmpty then s"${c.phase} · ${c.outerState}" else c.outerState),
              td(if c.emId.nonEmpty then c.emId else "—"),
              td(if c.current.isEmpty || c.proposed.isEmpty then c.current + c.proposed else s"${c.current} → ${c.proposed}"),
              td(if c.detail.nonEmpty then c.detail else c.verdict)
            )
          }
        )
      ),

      div(cls := "form-actions",
        button(cls := "btn btn-sm", disabled := pv.applicable == 0,
          s"Apply ${pv.applicable} change(s)",
          onClick --> { _ =>
            ProjectService.applyReverse(cellName, pendingVar.now(), fileNameVar.now()).foreach {
              case Right(h) => hierVar.set(Some(h)); errorVar.set(None); previewVar.set(None)
              case Left(e)  => errorVar.set(Some(e.error))
            }
          }),
        button(cls := "btn btn-sm", "Cancel", onClick --> { _ => previewVar.set(None) })
      )
    )

  /** Literal class per verdict, for the same reason as M36b's import preview:
    * `CssCoverageSpec` reads the view's string literals, so a computed class
    * name is invisible to it and would ship unstyled. */
  private def verdictClass(verdict: String): String = verdict match
    case "set"        => "import-set"
    case "overwrite"  => "import-overwrite"
    case "remove"     => "import-overwrite"
    case "unchanged"  => "import-unchanged"
    case "unresolved" => "import-unknownTag"
    case "unreadable" => "import-malformed"
    case _            => "import-row"
