package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.{AppState, EventSourceStub, FetchStub, MonitoringService, ProjectService, TestFixture}
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AsyncFunSpec
import org.scalatest.matchers.should.Matchers
import upickle.default.write

import scala.concurrent.{ExecutionContext, Future, Promise}

/** F_0035 — what the page shows belongs to the run and to the project it has now, not to the ones
  * before. */
class StaleStateSpec extends AsyncFunSpec with Matchers with BeforeAndAfterEach:

  override implicit def executionContext: ExecutionContext = ExecutionContext.Implicits.global

  override def beforeEach(): Unit =
    TestFixture.resetState()
    EventSourceStub.install()
    FetchStub.install()

  override def afterEach(): Unit =
    MonitoringService.disconnect()
    SimPanel.polled(Right(SimStatusResponse(running = false)))
    TestFixture.resetState()
    FetchStub.uninstall()
    EventSourceStub.uninstall()

  private def settled(): Future[Unit] =
    val p = Promise[Unit]()
    val _ = dom.window.setTimeout(() => p.success(()), 0)
    p.future

  private val running = SimStatusResponse(running = true, cell = Some("cell1"), units = Vector("U-01"), unit = Some("U-01"))

  describe("the marks of forced values"):

    it("go with the run when it is stopped"):
      SimPanel.polled(Right(running))
      AppState.forcedVar.set(Map("LT-01" -> 42.0))
      FetchStub.answer("/api/sim/stop", write(SimStatusResponse(running = false)))
      val container = dom.document.createElement("div")
      dom.document.body.appendChild(container)
      val root    = render(container, Toolbar.render)
      val buttons = container.querySelectorAll("button")
      (0 until buttons.length).map(buttons(_)).find(_.textContent.contains("Stop Sim"))
        .getOrElse(fail("no Stop Sim button")).asInstanceOf[dom.html.Element].click()
      for _ <- settled(); _ <- settled() yield
        root.unmount()
        dom.document.body.removeChild(container)
        AppState.simRunningVar.now() shouldBe false
        AppState.forcedVar.now() shouldBe empty

    it("go when the status says that the run ended, and stay while it runs"):
      SimPanel.polled(Right(running))
      AppState.forcedVar.set(Map("LT-01" -> 42.0))
      SimPanel.polled(Right(running.copy(tickCount = 1)))
      AppState.forcedVar.now() should have size 1
      SimPanel.polled(Right(SimStatusResponse(running = false)))
      Future.successful(AppState.forcedVar.now() shouldBe empty)

  describe("the project's tree"):

    it("keeps the newest answer when an older one arrives after it"):
      val older = TestFixture.hierarchy
      val newer = older.copy(cells = older.cells.map(c => c.copy(name = c.name + "-renamed")))
      FetchStub.answer("/api/project/hierarchy", write(older))
      val release = FetchStub.holdNext("/api/project/hierarchy")
      val first   = ProjectService.getHierarchy()
      FetchStub.answer("/api/project/hierarchy", write(newer))
      for
        second <- ProjectService.getHierarchy()
        _       = release()
        late   <- first
      yield
        second shouldBe Right(newer)
        late shouldBe Right(newer)
