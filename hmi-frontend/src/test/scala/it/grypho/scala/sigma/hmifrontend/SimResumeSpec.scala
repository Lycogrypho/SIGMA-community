package it.grypho.scala.sigma.hmifrontend

import it.grypho.scala.sigma.hmicore.SimStatusResponse
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AsyncFunSpec
import org.scalatest.matchers.should.Matchers
import upickle.default.write

import scala.concurrent.{ExecutionContext, Future, Promise}

/** F_0027 - a page opened, or reloaded, while a simulation runs shows its live values: it knew of the
  * run and never opened the stream. */
class SimResumeSpec extends AsyncFunSpec with Matchers with BeforeAndAfterEach:

  override implicit def executionContext: ExecutionContext = ExecutionContext.Implicits.global

  override def beforeEach(): Unit =
    TestFixture.resetState()
    EventSourceStub.install()
    FetchStub.install()
    MonitoringService.disconnect()

  override def afterEach(): Unit =
    MonitoringService.disconnect()
    AppState.simRunningVar.set(false)
    FetchStub.uninstall()
    EventSourceStub.uninstall()

  private def settled(): Future[Unit] =
    val p = Promise[Unit]()
    val _ = dom.window.setTimeout(() => p.success(()), 0)
    p.future

  private def synced(running: Boolean): Future[Unit] =
    FetchStub.answer("/api/sim", write(SimStatusResponse(running = running)))
    AppState.syncSimState()
    for _ <- settled(); _ <- settled() yield ()

  it("opens the stream when the server says a simulation is running"):
    synced(running = true).map { _ =>
      AppState.simRunningVar.now() shouldBe true
      EventSourceStub.lastUrl shouldBe Some("/api/events")
    }

  it("opens none when nothing is running"):
    synced(running = false).map(_ => EventSourceStub.instanceCount shouldBe 0)
