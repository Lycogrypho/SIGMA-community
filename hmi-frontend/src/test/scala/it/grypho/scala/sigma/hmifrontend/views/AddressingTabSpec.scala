package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.{FetchStub, TestFixture}
import org.scalajs.dom
import org.scalatest.{Assertion, BeforeAndAfterEach}
import org.scalatest.funspec.AsyncFunSpec
import org.scalatest.matchers.should.Matchers
import upickle.default.write

import scala.concurrent.{ExecutionContext, Future, Promise}

/** SIGMA F_0143 — the addressing screen has a row per controller and tag, each graded in its own
  * controller's notation and saved to its own controller's map. Asynchronous: the I/O map is
  * fetched on mount, so every assertion waits for [[settled]]. */
class AddressingTabSpec extends AsyncFunSpec with Matchers with BeforeAndAfterEach:

  override implicit def executionContext: ExecutionContext = ExecutionContext.Implicits.global

  // `LT-01` on two controllers: an IEC one and one in Rockwell's notation.
  private val twoControllers = IoMapResponse(
    rows = Vector(
      IoRowNode("LT-01", "A / U-1 / EM", "AI", "AI", controller = "PLC1"),
      IoRowNode("LT-01", "B / U-2 / EM", "AI", "AI", controller = "PLC2")),
    controllers = Vector(
      IoControllerNode("PLC1", Some("CODESYS"), Some("IEC shape"), Some("%IW[0-9]+")),
      IoControllerNode("PLC2", Some("Rockwell"), Some("Rockwell shape"), Some("Local:[0-9]+:I\\.Data\\[[0-9]+\\]"))))

  override def beforeEach(): Unit =
    TestFixture.resetState()
    FetchStub.install()
    FetchStub.answer("/api/project/iomap", write(twoControllers))

  override def afterEach(): Unit = FetchStub.uninstall()

  private def settled(): Future[Unit] =
    val p = Promise[Unit]()
    val _ = dom.window.setTimeout(() => p.success(()), 0)
    p.future

  private def mounted(body: dom.Element => Future[Assertion]): Future[Assertion] =
    val container = dom.document.createElement("div")
    dom.document.body.appendChild(container)
    val root = render(container, AddressingTab.render)
    settled().flatMap(_ => body(container)).andThen { _ =>
      root.unmount()
      dom.document.body.removeChild(container)
    }

  private def inputs(root: dom.Element): Vector[dom.html.Input] =
    val all = root.querySelectorAll(".iomap-row .binding-input")
    (0 until all.length).map(i => all(i).asInstanceOf[dom.html.Input]).toVector

  private def typeInto(el: dom.html.Input, text: String): Unit =
    el.value = text
    el.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))

  it("lists a row per controller, and says each controller's shape"):
    mounted: root =>
      val ctrls = root.querySelectorAll(".iomap-controller")
      (0 until ctrls.length).map(ctrls(_).textContent) shouldBe Seq("PLC1", "PLC2")
      root.textContent should include("PLC1: expected shape IEC shape")
      root.textContent should include("PLC2: expected shape Rockwell shape")

  it("grades each row in its own controller's notation"):
    mounted: root =>
      val plc1 = inputs(root)(0)
      val plc2 = inputs(root)(1)
      typeInto(plc1, "%IW100")
      typeInto(plc2, "%IW100")
      plc1.classList.contains("invalid") shouldBe false
      plc2.classList.contains("invalid") shouldBe true

  it("saves an address to its row's controller"):
    mounted: root =>
      val plc2 = inputs(root)(1)
      FetchStub.clear()
      typeInto(plc2, "Local:1:I.Data[0]")
      plc2.dispatchEvent(new dom.Event("blur"))
      val puts = FetchStub.callsTo("/api/project/iomap").filter(_.method == "PUT")
      puts should have size 1
      puts.head.body.getOrElse("") should (include("\"controller\":\"PLC2\"") and include("Local:1:I.Data[0]"))
