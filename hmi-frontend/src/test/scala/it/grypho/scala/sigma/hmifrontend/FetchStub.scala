package it.grypho.scala.sigma.hmifrontend

import it.grypho.scala.sigma.hmicore.*
import org.scalajs.dom
import upickle.default.*

import scala.scalajs.js

/** Records the HTTP requests a view issues, without a server (SIGMA §2.13b.6).
  *
  * `ProjectService` builds its calls on `dom.fetch`, so that global *is* the
  * boundary: replacing it lets a test assert the request a click produced —
  * method, path and JSON body — which is the part that actually encodes intent.
  * Asserting against a live server would test the backend a second time and make
  * these tests slow and order-dependent for no extra coverage.
  *
  * Every stubbed response is a success carrying the fixture hierarchy, because
  * `ProjectService.mutate` re-fetches the hierarchy after a successful mutation;
  * returning something unparseable would make each mutation surface as a parse
  * error instead of the request under test.
  */
object FetchStub:

  final case class Call(method: String, url: String, body: Option[String])

  private val recorded = scala.collection.mutable.ArrayBuffer.empty[Call]
  private var original: js.Any = js.undefined
  private var installed = false

  def calls: Vector[Call] = recorded.toVector

  /** Calls whose URL contains `fragment` — the usual way to assert one mutation
    * without depending on the hierarchy re-fetch that follows it. */
  def callsTo(fragment: String): Vector[Call] = calls.filter(_.url.contains(fragment))

  def clear(): Unit = recorded.clear()

  /** Requests whose URL or body contains a key are answered with its status and body, not ok
    * (SIGMA F_0153): what the server sends for a write it refuses. Cleared by [[install]]. */
  private val refusals = scala.collection.mutable.LinkedHashMap.empty[String, (Int, String)]

  def refuse(fragment: String, status: Int, body: String): Unit = refusals(fragment) = (status, body)

  /** Requests whose URL contains a key are answered ok with its body rather than the hierarchy
    * (SIGMA F_0143): what a read of another payload, the I/O map's, gets. Cleared by [[install]]. */
  private val answers = scala.collection.mutable.LinkedHashMap.empty[String, String]

  def answer(fragment: String, body: String): Unit = answers(fragment) = body

  /** Requests whose URL contains a key are rejected, as `fetch` rejects when nothing came back
    * (SIGMA F_0155): a server stopped or out of reach. Cleared by [[install]]. */
  private val unreachables = scala.collection.mutable.Set.empty[String]

  def unreachable(fragment: String): Unit = unreachables += fragment

  /** The next request whose URL contains the fragment is answered, with what it would have got when
    * it was made, only once the function returned here is called (F_0035): a slow answer. */
  private var held = Option.empty[(String, js.Promise[Unit])]

  def holdNext(fragment: String): () => Unit =
    var release: () => Unit = () => ()
    held = Some(fragment -> new js.Promise[Unit]((resolve, _) => release = () => { val _ = resolve(()) }))
    () => release()

  /** The global object, as a value. `fetch` is read and written as its property, as
    * `ConfirmStub` and `EventSourceStub` do (SIGMA F_0089): `js.Dynamic.global.fetch = f`
    * compiles to a bare `fetch = f`, an assignment to an undeclared global that strict
    * mode refuses — and jsdom ships no `fetch`, so the global is genuinely undeclared.
    * A property read yields `undefined` where a bare read would throw `ReferenceError`. */
  private def globalObject: js.Dynamic = js.Dynamic.global.globalThis

  private def globalFetch: js.Any = globalObject.fetch

  def install(): Unit =
    if !installed then
      original  = globalFetch
      installed = true
    recorded.clear()
    refusals.clear()
    answers.clear()
    unreachables.clear()
    held = None
    val json = write(TestFixture.hierarchy)
    val fn: js.Function2[js.Any, js.Any, js.Promise[js.Any]] = (url, init) =>
      val d      = init.asInstanceOf[js.Dynamic]
      val method =
        if js.isUndefined(init) || js.isUndefined(d.method) then "GET"
        else d.method.asInstanceOf[String]
      val body =
        if js.isUndefined(init) || js.isUndefined(d.body) then None
        else Some(d.body.asInstanceOf[String])
      recorded += Call(method, url.toString, body)
      val refused = refusals.collectFirst {
        case (f, answer) if url.toString.contains(f) || body.exists(_.contains(f)) => answer
      }
      val answered = answers.collectFirst { case (f, b) if url.toString.contains(f) => b }
      val (ok, status, text) = refused.fold((true, 200, answered.getOrElse(json)))((s, b) => (false, s, b))
      // A TypeError, as a browser's fetch rejects with when no answer came back.
      if unreachables.exists(url.toString.contains) then
        js.Promise.reject(js.Dynamic.newInstance(js.Dynamic.global.TypeError)("Failed to fetch"))
          .asInstanceOf[js.Promise[js.Any]]
      else
        val answer: js.Any = js.Dynamic.literal(
          ok     = ok,
          status = status,
          text   = js.Any.fromFunction0(() => js.Promise.resolve[String](text))
        )
        held.filter((f, _) => url.toString.contains(f)).fold(js.Promise.resolve[js.Any](answer)) { (_, released) =>
          held = None
          released.`then`[js.Any](_ => answer)
        }
    globalObject.updateDynamic("fetch")(fn)

  def uninstall(): Unit =
    if installed then
      globalObject.updateDynamic("fetch")(original)
      installed = false
    recorded.clear()
