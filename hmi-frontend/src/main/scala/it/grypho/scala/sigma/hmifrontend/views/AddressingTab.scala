package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.*
import it.grypho.scala.sigma.hmifrontend.AppState.*
import org.scalajs.dom

import scala.concurrent.ExecutionContext.Implicits.global
import scala.scalajs.js

/** The I/O addressing screen (M36b.4).
  *
  * A flat table of every addressable signal in the project, which is how the job
  * is actually done: an address list is worked through tag by tag against a
  * wiring schedule, not device by device through the plant tree.
  *
  * **Grading happens here, in the browser.** `core` is JVM-only, so the server
  * sends the grammar's regex and this applies it with `js.RegExp` — one
  * definition, no round trip per keystroke (SIGMA DesignNotes.md §5.26). The verdict
  * shown while typing is *advice*: the server re-grades on save and is the
  * authority, so a stale or absent pattern can never let a bad address through.
  */
private[hmifrontend] object AddressingTab:

  /** Rows and grammar, refetched after every committed change. */
  private val ioVar     = Var[Option[IoMapResponse]](None)
  private val filterVar = Var("")
  /** A parsed import awaiting confirmation — the second half of M36b.6. */
  private val previewVar = Var[Option[IoImportPreview]](None)
  private val pendingCsv = Var("")
  /** Where the last export landed, so the file can actually be found. */
  private val exportedVar = Var[Option[String]](None)

  def refresh(): Unit =
    ProjectService.getIoMap().foreach {
      case Right(r) => ioVar.set(Some(r)); errorVar.set(None)
      case Left(e)  => errorVar.set(Some(e.error))
    }

  private def commit(f: => scala.concurrent.Future[Either[MutationError, IoMapResponse]]): Unit =
    f.foreach {
      case Right(r) => ioVar.set(Some(r)); errorVar.set(None)
      case Left(e)  => errorVar.set(Some(e.error)); refresh()
    }

  /** True when `address` satisfies the project's grammar, or when there is
    * nothing to satisfy — an unrecognised brand means "no opinion" (SIGMA §5.25), and
    * an exempt row is checked for completeness only (M36.4). */
  private def graded(io: Option[IoMapResponse], row: IoRowNode, address: String): Boolean =
    if address.isEmpty || row.unchecked then true
    else io.flatMap(grammarOf(_, row.controller)).flatMap(_.pattern) match
      case None    => true
      case Some(p) => new js.RegExp(s"^(?:$p)$$").test(address)

  /** SIGMA F_0143 — the grammar of `controller`'s PLC; the project's when it is not listed. */
  private def grammarOf(io: IoMapResponse, controller: String): Option[IoControllerNode] =
    io.controllers.find(_.name == controller)
      .orElse(Some(IoControllerNode(controller, io.brand, io.describe, io.pattern)))

  def render: HtmlElement =
    div(cls := "addressing-tab",
      onMountCallback(_ => refresh()),

      div(cls := "addressing-head",
        h3(cls := "section-title", "I/O addressing"),
        child.text <-- ioVar.signal.map {
          case Some(r) => s"${r.rows.count(_.address.nonEmpty)} of ${r.rows.size} bound"
          case None    => "loading…"
        },
        input(
          cls := "form-input addressing-filter", placeholder := "filter by tag or location",
          onInput.mapToValue --> filterVar
        ),
        // Writes into the project's exports/, so the answer worth showing is
        // *where it went* — a silent success would leave the user hunting for a
        // file SIGMA chose the name of.
        button(cls := "btn btn-sm", "Export CSV",
          onClick --> { _ =>
            ProjectService.exportIoCsv().foreach {
              case Right(path) => exportedVar.set(Some(path)); errorVar.set(None)
              case Left(e)     => exportedVar.set(None); errorVar.set(Some(e.error))
            }
          }),
        label(cls := "btn btn-sm", "Import CSV",
          input(cls := "hidden-file", typ := "file", accept := ".csv,text/csv",
            onChange --> { e => readCsv(e.target.asInstanceOf[dom.HTMLInputElement]) })
        )
      ),

      // The grammar in words, so a rejected address says what was wanted. Absent
      // when the brand is unrecognised, and that absence is stated rather than
      // left to look like "nothing is being checked by accident".
      // SIGMA F_0143 — one line per controller when the project has several, each in its own notation.
      child <-- ioVar.signal.map {
        case Some(r) if r.controllers.size > 1 =>
          div(cls := "form-hint", r.controllers.map(c => div(c.describe match
            case Some(d) => s"${c.name}: expected shape $d"
            case None    => s"${c.name}: no PLC brand, so addresses are not shape-checked")).toSeq)
        case Some(r) => r.describe match
          case Some(d) => div(cls := "form-hint", s"Expected shape: $d")
          case None    => div(cls := "form-hint",
            "No PLC brand is set for this project, so addresses are not shape-checked.")
        case None => emptyNode
      },

      child.maybe <-- exportedVar.signal.map(_.map(p =>
        div(cls := "export-note", s"Written to $p")
      )),

      child.maybe <-- previewVar.signal.map(_.map(importPreview)),

      table(cls := "iomap-table",
        thead(tr(th("Controller"), th("Tag"), th("Kind"), th("Location"), th("Address"), th("Unchecked"), th(""))),
        tbody(
          children <-- ioVar.signal.combineWith(filterVar.signal).map { (io, f) =>
            io.map(_.rows).getOrElse(Vector.empty)
              .filter(r => matches(r, f))
              .map(row(io, _))
              .toSeq
          }
        )
      )
    )

  private def matches(r: IoRowNode, filter: String): Boolean =
    val f = filter.trim.toLowerCase
    f.isEmpty || r.tag.toLowerCase.contains(f) || r.path.toLowerCase.contains(f) ||
      r.controller.toLowerCase.contains(f)

  private def row(io: Option[IoMapResponse], r: IoRowNode): HtmlElement =
    // Local, so typing is not a round trip and the row does not flicker back to
    // the server's value between keystrokes.
    val draft = Var(r.address)
    tr(
      cls := "iomap-row",
      cls("unbound") <-- draft.signal.map(_.trim.isEmpty),
      td(cls := "iomap-controller", r.controller),
      td(cls := "iomap-tag", r.tag),
      td(cls := "iomap-kind", r.kind, span(cls := "iomap-origin", s" ${r.origin}")),
      td(cls := "iomap-path", r.path),
      td(
        input(
          cls := "binding-input",
          cls("invalid") <-- draft.signal.map(d => !graded(io, r, d.trim)),
          value := r.address,
          onInput.mapToValue --> draft,
          // Commit on blur and on Enter rather than per keystroke: every commit
          // is a validated mutation, and half-typed addresses are not addresses.
          onBlur --> { _ => save(r, draft.now()) },
          onKeyDown --> { e => if e.key == "Enter" then save(r, draft.now()) }
        )
      ),
      td(
        input(typ := "checkbox", checked := r.unchecked,
          onChange --> { e =>
            commit(ProjectService.setIoUnchecked(r.tag, e.target.asInstanceOf[dom.HTMLInputElement].checked, r.controller))
          })
      ),
      td(
        button(cls := "btn-del", "✕", disabled := r.address.isEmpty,
          onClick --> { _ => commit(ProjectService.clearIoAddress(r.tag, r.controller)) })
      )
    )

  private def save(r: IoRowNode, draft: String): Unit =
    val next = draft.trim
    if next == r.address then ()                                     // nothing to do
    else if next.isEmpty then commit(ProjectService.clearIoAddress(r.tag, r.controller))
    else commit(ProjectService.setIoAddress(r.tag, next, r.controller))

  // ── import (M36b.6) ────────────────────────────────────────────────────────

  private def readCsv(input: dom.HTMLInputElement): Unit =
    if input.files.length > 0 then
      val reader = new dom.FileReader()
      reader.onload = _ =>
        val text = reader.result.asInstanceOf[String]
        pendingCsv.set(text)
        ProjectService.previewIoImport(text).foreach {
          case Right(p) => previewVar.set(Some(p)); errorVar.set(None)
          case Left(e)  => errorVar.set(Some(e.error))
        }
      reader.readAsText(input.files(0))
      // Clear it, or choosing the same file twice fires no change event.
      input.value = ""

  /** The CSS class for a verdict, spelled out rather than interpolated.
    *
    * `CssCoverageSpec` reads the *literals* a view uses, so a computed class
    * name is invisible to it — it would ship unstyled and the guard would say
    * nothing. Naming them here keeps the check honest in both directions. */
  private def verdictClass(verdict: String): String = verdict match
    case IoImportVerdict.Set        => "import-set"
    case IoImportVerdict.Overwrite  => "import-overwrite"
    case IoImportVerdict.Unchanged  => "import-unchanged"
    case IoImportVerdict.UnknownTag => "import-unknownTag"
    case IoImportVerdict.Malformed  => "import-malformed"
    case _                          => "import-row"

  /** What the import would do, before it does any of it. */
  private def importPreview(p: IoImportPreview): HtmlElement =
    val counts = p.rows.groupBy(_.verdict).view.mapValues(_.size).toMap
    div(cls := "import-preview",
      h4(cls := "section-sub", "Import preview"),
      if p.errors.nonEmpty then
        div(cls := "import-errors", p.errors.map(e => div(cls := "import-error", e)).toSeq)
      else emptyNode,
      div(cls := "import-counts",
        Seq(
          IoImportVerdict.Set        -> "new",
          IoImportVerdict.Overwrite  -> "overwritten",
          IoImportVerdict.Unchanged  -> "unchanged",
          IoImportVerdict.UnknownTag -> "unknown tag (skipped)",
          IoImportVerdict.Malformed  -> "malformed (skipped)"
        ).collect { case (k, label) if counts.getOrElse(k, 0) > 0 =>
          span(cls := s"import-count ${verdictClass(k)}", s"${counts(k)} $label")
        }
      ),
      // Only the rows that would change, and the rejected ones with their
      // reason. An unchanged row is noise in a list meant to be checked.
      table(cls := "import-table",
        tbody(
          p.rows.filterNot(_.verdict == IoImportVerdict.Unchanged).map { r =>
            tr(cls := s"import-row ${verdictClass(r.verdict)}",
              td(r.controller),
              td(r.tag),
              td(if r.current.nonEmpty then s"${r.current} → ${r.address}" else r.address),
              td(if r.detail.nonEmpty then r.detail else r.verdict)
            )
          }.toSeq
        )
      ),
      div(cls := "form-actions",
        button(cls := "btn btn-sm", disabled := p.applicable == 0,
          s"Apply ${p.applicable} change(s)",
          onClick --> { _ =>
            commit(ProjectService.applyIoImport(pendingCsv.now()))
            previewVar.set(None)
          }),
        button(cls := "btn btn-sm", "Cancel", onClick --> { _ => previewVar.set(None) })
      )
    )
