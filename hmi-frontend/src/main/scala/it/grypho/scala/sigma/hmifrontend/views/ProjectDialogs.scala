package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.*
import it.grypho.scala.sigma.hmifrontend.AppState.*
import org.scalajs.dom

import scala.concurrent.ExecutionContext.Implicits.global

/** The two modal dialogs M34 needs: *New Project* and *missing model*.
  *
  * Both replace a `window.prompt` chain. A prompt can ask one question and offer
  * two answers — but New Project asks two questions, and the missing-model case
  * has three outcomes and a list of files to pick from, which a prompt cannot
  * express without asking the user to retype a path they can see.
  *
  * The dialog state lives here rather than in [[AppState]]: it is chrome, not
  * project state, and nothing outside this file needs to read it. [[Toolbar]]
  * opens them through [[openNewProject]] / [[showMissingModel]].
  */
private[hmifrontend] object ProjectDialogs:

  // ── state ───────────────────────────────────────────────────────────────────

  private val newOpenVar = Var(false)
  private val nameVar    = Var("")
  private val whereVar   = Var("")

  private val missingVar = Var[Option[MissingModelNode]](None)
  /** Which candidate the missing-model dialog has selected, "" for none. */
  private val chosenVar  = Var("")

  def openNewProject(): Unit =
    nameVar.set("")
    // Seed the destination from the open project's folder's *parent* is
    // tempting, but the browser has no path arithmetic and guessing wrong is
    // worse than an empty field the user pastes into.
    whereVar.set(originVar.now().flatMap(_.folder).getOrElse(""))
    newOpenVar.set(true)

  def showMissingModel(m: MissingModelNode): Unit =
    chosenVar.set(m.candidates.headOption.getOrElse(""))
    missingVar.set(Some(m))

  // ── rendering ───────────────────────────────────────────────────────────────

  /** Mounted once, at the app root; renders nothing until a dialog is open. */
  def render: HtmlElement =
    div(
      child.maybe <-- newOpenVar.signal.map(Option.when(_)(newProjectDialog)),
      child.maybe <-- missingVar.signal.map(_.map(missingModelDialog))
    )

  private def newProjectDialog: HtmlElement =
    modal("New Project", () => newOpenVar.set(false))(
      p(cls := "dialog-note",
        "SIGMA creates a folder named after the project and stores the model, " +
        "the P&ID and generated code inside it."),
      div(cls := "dialog-field",
        label(cls := "form-label", "Project name"),
        input(
          cls := "dialog-input", typ := "text", placeholder := "ColdStore",
          value <-- nameVar, onInput.mapToValue --> nameVar.writer
        )
      ),
      div(cls := "dialog-field",
        label(cls := "form-label", "Destination folder"),
        input(
          cls := "dialog-input", typ := "text", placeholder := "C:\\projects",
          value <-- whereVar, onInput.mapToValue --> whereVar.writer
        )
      ),
      // Says exactly what will appear on disk, because the user names a project
      // but gets a folder — and only one of those two is what they typed.
      p(cls := "dialog-preview",
        child.text <-- nameVar.signal.combineWith(whereVar.signal).map { (n, w) =>
          if n.trim.isEmpty || w.trim.isEmpty then " "
          else s"Creates ${w.trim}/${n.trim}/${n.trim}.json"
        }
      ),
      div(cls := "dialog-actions",
        button(cls := "btn btn-sm", "Cancel", onClick --> { _ => newOpenVar.set(false) }),
        button(cls := "btn btn-add", "Create",
          disabled <-- nameVar.signal.combineWith(whereVar.signal).map((n, w) => n.trim.isEmpty || w.trim.isEmpty),
          onClick --> { _ =>
            ProjectService.newProjectIn(nameVar.now().trim, whereVar.now().trim).foreach {
              case Right(h) =>
                newOpenVar.set(false)
                hierVar.set(Some(h)); errorVar.set(None)
                setSelection(Selection.Empty)
                forcedVar.set(Map.empty)
                refresh()
              case Left(e) => errorVar.set(Some(e.error))
            }
          }
        )
      )
    )

  /** The three-choice dialog for a folder with no `<folderName>.json` (M34.1b).
    *
    * Cancel is a real answer, not an escape hatch: the folder may simply be the
    * wrong one, and creating a project in it would be the destructive guess. */
  private def missingModelDialog(m: MissingModelNode): HtmlElement =
    modal(s"No ${m.expected} in this folder", () => missingVar.set(None))(
      p(cls := "dialog-note", m.dir),
      if m.candidates.isEmpty then
        p(cls := "dialog-note", "The folder holds no .json or .xml project file.")
      else
        div(cls := "dialog-field",
          label(cls := "form-label", "Use one of these instead"),
          select(cls := "dialog-input",
            onChange.mapToValue --> chosenVar.writer,
            m.candidates.map(c => option(value := c, fileNameOf(c)))
          ),
          // Names both the copy and its new name: adopting a file writes a
          // *second* file, and an `.xml` is converted rather than copied.
          p(cls := "dialog-preview",
            child.text <-- chosenVar.signal.map { c =>
              if c.isEmpty then " "
              else if c.toLowerCase.endsWith(".xml") then s"Converts ${fileNameOf(c)} to ${m.expected}"
              else s"Copies ${fileNameOf(c)} as ${m.expected}"
            }
          )
        ),
      div(cls := "dialog-actions",
        button(cls := "btn btn-sm", "Cancel", onClick --> { _ => missingVar.set(None) }),
        button(cls := "btn btn-sm", s"Create empty ${m.expected}",
          onClick --> { _ =>
            ProjectService.createEmptyIn(m.dir).foreach(handleOpen)
          }
        ),
        button(cls := "btn btn-add", "Use selected file",
          disabled <-- chosenVar.signal.map(_.isEmpty),
          onClick --> { _ =>
            ProjectService.adoptModel(m.dir, chosenVar.now()).foreach(handleOpen)
          }
        )
      )
    )

  private def handleOpen(r: Either[MutationError, OpenFolderResponse]): Unit = r match
    case Right(resp) if resp.ok =>
      missingVar.set(None); errorVar.set(None)
      setSelection(Selection.Empty)
      forcedVar.set(Map.empty)
      refresh()
    // A second "still missing" can only mean the folder changed underneath us.
    case Right(resp) => resp.missing.foreach(showMissingModel)
    case Left(e)     => errorVar.set(Some(e.error))

  private def fileNameOf(p: String): String =
    p.split("[\\\\/]").lastOption.filter(_.nonEmpty).getOrElse(p)

  /** Shared chrome: a dim backdrop that closes on click, and a titled card that
    * does not — so a stray click outside cancels but one inside never does. */
  private def modal(heading: String, close: () => Unit)(body: Modifier[HtmlElement]*): HtmlElement =
    div(cls := "modal-backdrop",
      onClick --> { _ => close() },
      div(cls := "modal-card",
        onClick.stopPropagation --> { _ => () },
        div(cls := "modal-title", heading),
        body
      )
    )
