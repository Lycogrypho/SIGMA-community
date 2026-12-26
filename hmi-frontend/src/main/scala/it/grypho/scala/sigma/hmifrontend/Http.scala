package it.grypho.scala.sigma.hmifrontend

import it.grypho.scala.sigma.hmicore.MutationError
import org.scalajs.dom
import upickle.default.write

import scala.concurrent.{ExecutionContext, Future}
import scala.scalajs.js
import scala.scalajs.js.Thenable.Implicits.*
import scala.util.control.NonFatal

/** The one `fetch` of the services (SIGMA F_0155).
  *
  * A request that never reached the server (stopped, unreachable, the connection reset) is a
  * rejected promise, which every `.foreach { case Right / Left }` handler dropped: an edit applied
  * nothing without a word. Here it becomes an answer like any refusal, not ok, its body a
  * [[it.grypho.scala.sigma.hmicore.MutationError MutationError]] saying the server is unreachable,
  * so each caller's existing `Left` branch reports it.
  */
private[hmifrontend] object Http:

  /** How a refusal that never reached the server begins. */
  val Unreachable: String = "Server unreachable"

  /** `fetch(path, init)`, a rejection answered as a not-ok response. */
  def fetch(path: String, init: dom.RequestInit)(using ExecutionContext): Future[dom.Response] =
    dom.fetch(path, init).toFuture.recover { case NonFatal(e) => unreachable(e) }

  /** The answer for a request that failed with `e`: status 0, as a browser reports it. */
  private[hmifrontend] def unreachable(e: Throwable): dom.Response =
    val why  = Option(e.getMessage).filter(_.nonEmpty).getOrElse(e.toString)
    val body = write(MutationError(s"$Unreachable: $why"))
    js.Dynamic.literal(
      ok     = false,
      status = 0,
      text   = js.Any.fromFunction0(() => js.Promise.resolve[String](body))
    ).asInstanceOf[dom.Response]
