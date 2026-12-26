package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.{AppState, FetchStub, ProjectService, SimulationService, TestFixture}
import org.scalajs.dom
import org.scalatest.{Assertion, BeforeAndAfterEach}
import org.scalatest.funspec.AsyncFunSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.{ExecutionContext, Future, Promise}

/** SIGMA F_0155: a server that cannot be reached is reported, not dropped.
  *
  * A rejected `fetch` was a failed Future that every `Right` / `Left` handler ignored: an edit
  * applied nothing without a word, the simulation panel froze on its last status, and Save
  * ignored whether the layout was written. Asynchronous, as `WriteRefusalSpec` is.
  */
class UnreachableServerSpec extends AsyncFunSpec with Matchers with BeforeAndAfterEach:

  override implicit def executionContext: ExecutionContext = ExecutionContext.Implicits.global

  override def beforeEach(): Unit =
    TestFixture.resetState()
    FetchStub.install()

  override def afterEach(): Unit =
    SimPanel.polled(Right(SimStatusResponse(running = false)))
    AppState.originVar.set(None)
    FetchStub.uninstall()

  /** Resolves after every task queued so far, the stubbed answers' included. */
  private def settled(): Future[Unit] =
    val p = Promise[Unit]()
    val _ = dom.window.setTimeout(() => p.success(()), 0)
    p.future

  private def mounted(el: HtmlElement)(body: dom.Element => Future[Assertion]): Future[Assertion] =
    val container = dom.document.createElement("div")
    dom.document.body.appendChild(container)
    val root = render(container, el)
    body(container).andThen { _ =>
      root.unmount()
      dom.document.body.removeChild(container)
    }

  describe("a request that never reaches the server"):

    it("is a Left saying the server is unreachable, from the project service"):
      FetchStub.unreachable("/api/project/hierarchy")
      ProjectService.getHierarchy().map { r =>
        r.left.toOption.map(_.error).getOrElse("") should startWith("Server unreachable: ")
      }

    it("is a Left saying the server is unreachable, from the simulation service"):
      FetchStub.unreachable("/api/sim")
      SimulationService.status().map { r =>
        r.left.toOption.map(_.error).getOrElse("") should startWith("Server unreachable: ")
      }

    it("reaches the error banner through an edit"):
      FetchStub.unreachable("/api/project")
      AppState.errorVar.set(None)
      AppState.commit(ProjectService.getHierarchy())
      settled().map(_ => AppState.errorVar.now().getOrElse("") should startWith("Server unreachable: "))

  describe("the simulation panel's poll"):

    it("marks the status stale when a poll is not answered, and clears it when one is"):
      val running = SimStatusResponse(running = true, tickCount = 7,
        cell = Some("cell1"), units = Vector("U-01"), unit = Some("U-01"))
      SimPanel.polled(Right(running))
      mounted(SimPanel.render) { root =>
        def stale = Option(root.querySelector(".sim-stale")).map(_.textContent)
        stale shouldBe None
        SimPanel.polled(Left(MutationError("Server unreachable: TypeError: Failed to fetch")))
        stale shouldBe Some(SimPanel.StaleStatus + "Server unreachable: TypeError: Failed to fetch")
        SimPanel.polled(Right(running.copy(tickCount = 8)))
        Future.successful(stale shouldBe None)
      }

  describe("Save"):

    it("reports a layout that was not written, after the refresh that follows"):
      AppState.originVar.set(Some(ProjectOriginNode("folder", "Plant", folder = Some("/projects/Plant"))))
      FetchStub.refuse("/api/layout", 409, """{"error":"the project has no folder"}""")
      mounted(Toolbar.render) { root =>
        val buttons = root.querySelectorAll("button")
        (0 until buttons.length).map(buttons(_)).find(_.textContent == "Save")
          .getOrElse(fail("no Save button")).asInstanceOf[dom.html.Element].click()
        for _ <- settled(); _ <- settled(); _ <- settled() yield
          AppState.errorVar.now() shouldBe Some(Toolbar.LayoutNotSaved + "the project has no folder")
      }

    it("sends a folder path with any character as JSON that reads back the same"):
      val path = "C:\\Plants\\\"Cold\" Store\n\ttab\u0001"
      ProjectService.saveAs(path).map { _ =>
        val sent = FetchStub.callsTo("/api/project/save").lastOption.flatMap(_.body).getOrElse("")
        ujson.read(sent)("path").str shouldBe path
      }
