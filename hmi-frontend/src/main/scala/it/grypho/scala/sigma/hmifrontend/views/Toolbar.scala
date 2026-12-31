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
/** Top toolbar: project new/open/save, generate, monitor, simulate, tab switch.
  *
  * Extracted verbatim from `App.toolbarEl` in SIGMA §2.13.4 — body unchanged. */
private[hmifrontend] object Toolbar:

  /** Whether the `Export ▾` menu is showing. Local to the toolbar — no other
    * view has any reason to know, so it stays out of `AppState`. */
  private val exportOpenVar = Var(false)

  /** The label of platform `p` among `platforms`, or its name. The list is the server's
    * (`AppState.platformsVar`, SIGMA F_0125); the toolbar kept its own until then, one short of the
    * CLI's. */
  private def platformLabel(platforms: Vector[PlatformNode], p: String): String =
    platforms.find(_.name == p).fold(p)(_.label)

  /** Ask for a destination folder and save into it (M34.5).
    *
    * Shared by Save and Save As because on a new or imported project they are
    * the same action. The prompt asks for a *folder*: the model inside is named
    * after it, so the user no longer picks a filename — one less way for the
    * folder name and the file name to disagree.
    */
  /** What a generate run wrote, and its notes, which the CLI prints too (F_0091). */
  private[hmifrontend] def generatedMessage(r: GenerateResponse): String =
    (s"Generated ${r.files.length} artifact(s) in ${r.outDir}:" +: (r.files.take(10) ++ r.notes.map(n => s"\nNote: $n")))
      .mkString("\n")

  private def saveAsFlow(): Unit =
    val suggestion = originVar.now().flatMap(_.folder).getOrElse("")
    Option(dom.window.prompt(
      "Save project into folder (it will be created; the project takes its name):",
      suggestion
    )).map(_.trim).filter(_.nonEmpty).foreach { dir =>
      ProjectService.saveAs(dir).foreach {
        case Right(_) =>
          errorVar.set(None)
          // Re-read the origin once the layout is written: the project has just stopped
          // being new/imported, and the banner and Save behaviour both key off that.
          saveLayoutThenRefresh()
        case Left(e) => errorVar.set(Some(e.error))
      }
    }

  /** What the operator is told when the project was saved and its layout was not. */
  val LayoutNotSaved: String = "The project was saved, but its layout was not: "

  /** Write the layout beside a saved project, then refresh; a layout that was not written is
    * reported after the refresh, which would otherwise clear it (SIGMA F_0155). It was ignored. */
  private def saveLayoutThenRefresh(): Unit =
    ProjectService.saveLayout(currentLayout).foreach { r =>
      refreshThen(() => r match
        case Left(e) => errorVar.set(Some(LayoutNotSaved + e.error))
        case _       => ())
    }

  def render: HtmlElement =
    div(cls := "toolbar",
      // Decorative: `alt` is empty on purpose, since the adjacent title already
      // names the application and a screen reader should not say it twice.
      img(cls := "app-logo", src := "/logo.svg", alt := ""),
      span(cls := "app-title", "SIGMA HMI"),
      // M34.6 — New asks for a name and a destination, because a project is a
      // folder and a folder needs both. The confirm stays: it is still the one
      // button that discards unsaved work.
      button(cls := "btn btn-new", "New",
        onClick --> { _ =>
          if dom.window.confirm("Create a new project? Unsaved changes will be lost.") then
            ProjectDialogs.openNewProject()
        }
      ),
      // Opening a *folder* cannot go through a file input: the browser gives no
      // path for a directory, and the server is the one that must read it.
      button(cls := "btn btn-open", "Open",
        onClick --> { _ =>
          Option(dom.window.prompt("Open project folder:", originVar.now().flatMap(_.folder).getOrElse("")))
            .map(_.trim).filter(_.nonEmpty).foreach { dir =>
              ProjectService.openFolder(dir).foreach {
                case Right(r) if r.ok =>
                  errorVar.set(None)
                  projectReplaced()
                // Not an error: the folder is fine, the model is missing, and
                // that is a question with three answers (M34.1b).
                case Right(r) => r.missing.foreach(ProjectDialogs.showMissingModel)
                case Left(e)  => errorVar.set(Some(e.error))
              }
            }
        }
      ),
      // "Import", not "Load": a file picked here has no path to write back to,
      // so the project becomes imported and the first Save asks for a folder.
      label(cls := "btn",
        "Import",
        input(
          cls := "hidden-file", typ := "file", accept := ".json,.xml",
          onChange --> { e =>
            val inp   = e.target.asInstanceOf[dom.HTMLInputElement]
            val files = inp.files
            if files.length > 0 then
              val reader = new dom.FileReader()
              val fileName = files(0).name
              reader.onload = _ =>
                val text = reader.result.asInstanceOf[String]
                ProjectService.load(text, fileName).foreach {
                  case Right(h) =>
                    hierVar.set(Some(h)); errorVar.set(None)
                    // Pick up the new imported origin, so the banner appears and
                    // Save starts asking for a folder.
                    projectReplaced()
                  case Left(e2) => errorVar.set(Some(e2.error))
                }
              reader.readAsText(files(0))
          }
        )
      ),
      // M34.5 — Save writes into the project folder. A new or imported project
      // has none, so Save *becomes* Save As rather than failing: the user asked
      // to save, and being told "you cannot" when the answer is "where?" is a
      // worse answer than asking.
      button(cls := "btn btn-save", "Save",
        onClick --> { _ =>
          if originVar.now().forall(_.needsDestination) then saveAsFlow()
          else
            ProjectService.save().foreach {
              case Right(_) =>
                errorVar.set(None)
                // View state rides along with the project (SIGMA §5.24): fold changes
                // made and not saved are lost, which is the agreed trade.
                saveLayoutThenRefresh()
              case Left(e) => errorVar.set(Some(e.error))
            }
        }
      ),
      button(cls := "btn btn-saveas", "Save As", onClick --> { _ => saveAsFlow() }),
      select(cls := "platform-sel",
        onChange.mapToValue --> genPlatVar.writer,
        children <-- platformsVar.signal.map(_.map(p =>
          option(value := p.name, selected := (p.name == genPlatVar.now()), p.label)))
      ),
      // M34.7 — Generate and Export XML are the same kind of act: both write a
      // derived artifact into `exports/`, neither is a save. Grouping them under
      // one control says so, and keeps XML from reading as a second save format.
      div(cls := "menu-wrap",
        button(cls := "btn btn-gen", "Export ▾", onClick --> { _ => exportOpenVar.update(!_) }),
        child.maybe <-- exportOpenVar.signal.map(Option.when(_)(
          div(cls := "menu-pop",
            button(cls := "menu-item",
              child.text <-- genPlatVar.signal.combineWith(platformsVar.signal)
                .map((p, ps) => s"Generate code — ${platformLabel(ps, p)}"),
              onClick --> { _ =>
                exportOpenVar.set(false)
                ProjectService.generate(genPlatVar.now()).foreach {
                  case Right(r) =>
                    errorVar.set(None)
                    dom.window.alert(generatedMessage(r))
                  case Left(e) => errorVar.set(Some(e.error))
                }
              }
            ),
            button(cls := "menu-item", "Export XML",
              onClick --> { _ =>
                exportOpenVar.set(false)
                ProjectService.exportXml().foreach {
                  case Right(body) => errorVar.set(None); dom.window.alert(s"Exported $body")
                  case Left(e)     => errorVar.set(Some(e.error))
                }
              }
            )
          )
        ))
      ),
      button(
        cls <-- activeTabVar.signal.map(t => if t == "pid" then "btn btn-pid active" else "btn btn-pid"),
        // Pins the drawing under the workspace rather than replacing it (M31.5).
        child.text <-- pidAvailableVar.signal.combineWith(activeTabVar.signal).map { (avail, tab) =>
          val label = if avail then "▦ P&ID" else "▦ P&ID*"
          if tab == "pid" then s"$label ▾" else label
        },
        onClick --> { _ => activeTabVar.update(t => if t == "pid" then "project" else "pid") }
      ),
      // M36b.4. Toggles back to the workspace, so the button is the way out as
      // well as the way in — addressing replaces the workspace, and a screen you
      // can only leave through the navigator is a trap.
      button(
        cls <-- activeTabVar.signal.map(t =>
          if t == "addressing" then "btn btn-addr active" else "btn btn-addr"),
        child.text <-- activeTabVar.signal.map(t =>
          if t == "addressing" then "⌗ Addressing ▾" else "⌗ Addressing"),
        onClick --> { _ =>
          activeTabVar.update(t => if t == "addressing" then "project" else "addressing")
        }
      ),
      button(
        cls <-- MonitoringService.connected.signal.map(c => if c then "btn btn-monitor active" else "btn btn-monitor"),
        child.text <-- MonitoringService.connected.signal.map(c => if c then "◉ Monitoring" else "○ Monitor"),
        onClick --> { _ =>
          if MonitoringService.connected.now() then MonitoringService.disconnect()
          else MonitoringService.connect()
        }
      ),
      child.maybe <-- simRunningVar.signal.map { running =>
        if !running then None
        else Some(
          button(cls := "btn btn-sim-stop", "■ Stop Sim",
            onClick --> { _ =>
              SimulationService.stop().foreach {
                case Right(_) =>
                  errorVar.set(None); simRunningVar.set(false); MonitoringService.disconnect()
                case Left(e) => errorVar.set(Some(e.error))
              }
            }
          )
        )
      }
    )
