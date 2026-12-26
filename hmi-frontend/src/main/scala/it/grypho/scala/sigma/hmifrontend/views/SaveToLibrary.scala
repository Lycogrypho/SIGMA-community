package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.*
import it.grypho.scala.sigma.hmifrontend.AppState.*

import scala.concurrent.ExecutionContext.Implicits.global

/** The *Save to Library* button of a class header and the form it opens (M19).
  *
  * One definition for the unit class and the cell class (SIGMA F_0100): the second copy was about to
  * be the first one with `"unit"` changed to `"cell"`. A view file rather than `Shared`,
  * because it reads `AppState`. */
private[hmifrontend] object SaveToLibrary:

  /** The button and the form, for class `className` of library kind `kind` (`unit`, `cell`). */
  def controls(kind: String, className: String): Seq[Modifier[HtmlElement]] =
    val showVar = Var(false)
    val descVar = Var("")
    val verVar  = Var("1.0")
    Seq(
      button(cls := "btn btn-sm", "Save to Library",
        onClick --> { _ => showVar.update(!_) }
      ),
      child.maybe <-- showVar.signal.map { show =>
        Option.when(show)(
          div(cls := "save-lib-form",
            input(cls := "desc-input", typ := "text", placeholder := "description (optional)",
              onInput.mapToValue --> descVar.writer),
            input(cls := "desc-input", typ := "text", placeholder := "version",
              defaultValue := "1.0",
              onInput.mapToValue --> verVar.writer),
            button(cls := "btn btn-add", "Save",
              onClick --> { _ =>
                ProjectService.saveToLibrary(
                  SaveToLibraryRequest(kind, className, descVar.now(), verVar.now())
                ).foreach {
                  case Right(_) => showVar.set(false); refresh()
                  case Left(e)  => errorVar.set(Some(e.error))
                }
              }
            )
          )
        )
      }
    )
