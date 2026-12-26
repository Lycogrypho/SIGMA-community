package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.{AppState, EventSourceStub, FetchStub, MonitoringService, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.{Assertion, BeforeAndAfterEach}
import org.scalatest.funspec.AsyncFunSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.scalajs.js

/** SIGMA F_0153 — a write the server refuses is a refusal, not a success.
  *
  * `fetch` fails only on a network error, so a 400 or a 500 from `POST /api/write` resolved as
  * success: a PackML command's second write went out after the first was refused, a refused
  * parameter cleared what the operator typed, and a force sent nowhere still marked its row.
  * Asynchronous, as [[it.grypho.scala.sigma.hmifrontend.PackMlCommandSpec]] is: each answer
  * lands on a later microtask, so every assertion waits for [[settled]].
  */
class WriteRefusalSpec extends AsyncFunSpec with Matchers with BeforeAndAfterEach:

  override implicit def executionContext: ExecutionContext = ExecutionContext.Implicits.global

  override def beforeEach(): Unit =
    TestFixture.resetState()
    EventSourceStub.install()
    FetchStub.install()
    MonitoringService.disconnect()
    MonitoringService.nsIndex.set(None)

  override def afterEach(): Unit =
    SimPanel.show(SimStatusResponse(running = false))
    MonitoringService.disconnect()
    MonitoringService.nsIndex.set(None)
    FetchStub.uninstall()
    EventSourceStub.uninstall()

  /** Resolves after every microtask queued so far, the stubbed answers' included. */
  private def settled(): Future[Unit] =
    val p = Promise[Unit]()
    val _ = dom.window.setTimeout(() => p.success(()), 0)
    p.future

  /** Mounts `el` for as long as `body`'s future runs, then unmounts it. */
  private def mounted(el: HtmlElement)(body: dom.Element => Future[Assertion]): Future[Assertion] =
    val container = dom.document.createElement("div")
    dom.document.body.appendChild(container)
    val root = render(container, el)
    body(container).andThen { _ =>
      root.unmount()
      dom.document.body.removeChild(container)
    }

  private def learnNamespace(): Unit =
    MonitoringService.connect()
    EventSourceStub.open()   // SIGMA F_0155: connected once the stream opens, as a browser reports it
    EventSourceStub.emit(EventSourceStub.frame("ns=2;s=cell1/U-01/EM-01/LT_01", "1.0"))
    FetchStub.clear()

  private def typeInto(el: dom.html.Input, text: String): Unit =
    el.value = text
    el.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))

  private val refusal = """{"error":"node refused the value"}"""

  describe("MonitoringService"):

    it("sends no CmdChangeRequest when CntrlCmd is refused, and fails with the server's reason"):
      learnNamespace()
      FetchStub.refuse("CntrlCmd", 500, refusal)
      MonitoringService.sendPackMlCommand("cell1/U-01", "Abort").failed.map { e =>
        FetchStub.callsTo("/api/write") should have size 1
        e.getMessage should include("node refused the value")
      }

    it("fails a refused write, naming the status when the body says nothing"):
      learnNamespace()
      FetchStub.refuse("fill%2Frate", 401, "")
      MonitoringService.writeValue("Plant/U-01/runtime/param/phase/fill/rate", 5.0).failed.map { e =>
        e.getMessage should include("401")
      }

  describe("a refused parameter write (SimPanel)"):

    val rate = SimParamNode("phase", "fill", "rate", "l/s", 0.0, 90.0, 30.0, "Plant/U-01/runtime/param/phase/fill/rate")

    it("keeps what the operator typed and shows the reason"):
      MonitoringService.nsIndex.set(Some(2))
      FetchStub.refuse("fill%2Frate", 400, refusal)
      SimPanel.show(SimStatusResponse(running = true, tickCount = 1, params = Vector(rate),
        cell = Some("cell1"), units = Vector("U-01"), unit = Some("U-01")))
      mounted(SimPanel.render) { root =>
        val input = root.querySelector(".sim-param-input").asInstanceOf[dom.html.Input]
        typeInto(input, "55")
        root.findAll(".sim-params button").find(_.textContent == "Set")
          .getOrElse(fail("no Set")).asInstanceOf[dom.html.Element].click()
        settled().map { _ =>
          root.querySelector(".sim-param-input").asInstanceOf[dom.html.Input].value shouldBe "55"
          AppState.errorVar.now().getOrElse("") should include("node refused the value")
        }
      }

  describe("a force over the live connection (EmDetail)"):

    def force(root: dom.Element, value: String): Unit =
      val input = root.querySelector(".force-input").asInstanceOf[dom.html.Input]
      typeInto(input, value)
      input.dispatchEvent(new dom.KeyboardEvent("keydown", new dom.KeyboardEventInit { key = "Enter"; bubbles = true }))

    it("is not marked forced when nothing could be sent yet, and says so"):
      MonitoringService.connected.set(true)
      mounted(EmDetail.render("cell1", "U-01", arbiter, hierarchy)) { root =>
        force(root, "42")
        settled().map { _ =>
          FetchStub.callsTo("/api/write") shouldBe empty
          AppState.forcedVar.now() shouldBe empty
          AppState.errorVar.now() should not be empty
        }
      }

    it("is not marked forced when the server refuses it"):
      learnNamespace()
      FetchStub.refuse("/api/write", 500, refusal)
      mounted(EmDetail.render("cell1", "U-01", arbiter, hierarchy)) { root =>
        force(root, "42")
        settled().map { _ =>
          FetchStub.callsTo("/api/write") should have size 1
          AppState.forcedVar.now() shouldBe empty
          AppState.errorVar.now().getOrElse("") should include("node refused the value")
        }
      }

    it("is marked forced once the server has taken it"):
      learnNamespace()
      mounted(EmDetail.render("cell1", "U-01", arbiter, hierarchy)) { root =>
        force(root, "42")
        settled().map { _ =>
          AppState.forcedVar.now().values.toVector shouldBe Vector(42.0)
        }
      }
