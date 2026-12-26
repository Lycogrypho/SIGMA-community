package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmifrontend.AppState.*

/** SIGMA F_0202 — with no AIACE contract installed and a `CM_AC` in the project, the server's line
  * saying so (`acContract.notice`), which every generate run repeats in its notes. Not
  * dismissible, as the origin banner is not: a fact about the installation, gone once a contract
  * is installed or the last `CM_AC` removed. */
object ContractBanner:

  def render: HtmlElement =
    div(child.maybe <-- hierVar.signal.map(_.flatMap(_.acContract.notice).map(n => div(cls := "contract-banner", n))))
