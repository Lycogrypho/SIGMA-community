package it.grypho.scala.sigma.hmifrontend

import org.scalajs.dom

import scala.scalajs.js

/** Answers `window.confirm` without a dialog, and records what was asked (SIGMA F_0050).
  *
  * jsdom implements `confirm` as "not implemented" and returns false, so a view that
  * asks before an edit could not be tested either way. Install with the answer the
  * test needs; `asked` is every question in order. */
object ConfirmStub:

  private val questions = scala.collection.mutable.ArrayBuffer.empty[String]
  private var original: js.Any = js.undefined
  private var installed = false

  def asked: Vector[String] = questions.toVector

  def install(answer: Boolean): Unit =
    val window = dom.window.asInstanceOf[js.Dynamic]
    if !installed then
      original  = window.confirm
      installed = true
    questions.clear()
    val fn: js.Function1[String, Boolean] = msg => { questions += msg; answer }
    window.updateDynamic("confirm")(fn)

  def uninstall(): Unit =
    if installed then
      dom.window.asInstanceOf[js.Dynamic].updateDynamic("confirm")(original)
      installed = false
    questions.clear()
