package it.grypho.scala.sigma.hmifrontend

import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AsyncFunSpec
import org.scalatest.matchers.should.Matchers

/** M42.18 — the live command panel drives a unit through its PackTags.
  *
  * Asynchronous, unlike [[MonitoringServiceSpec]]: the second write is issued
  * only after the first has been answered, so it lands on a later microtask and
  * a synchronous assertion would see one request where two were meant. The
  * ordering is the property under test — a `CmdChangeRequest` that overtakes its
  * `CntrlCmd` is a command of 0.
  */
class PackMlCommandSpec extends AsyncFunSpec with Matchers with BeforeAndAfterEach:

  // ScalaTest's default serial context drains only its own queue, and a
  // `js.Promise.toFuture` completes on the JS microtask queue instead — the
  // first run died with "Queue is empty while future is not completed". The
  // views run on the global context, so the test does too.
  override implicit def executionContext: scala.concurrent.ExecutionContext =
    scala.concurrent.ExecutionContext.Implicits.global

  override def beforeEach(): Unit =
    EventSourceStub.install()
    FetchStub.install()
    MonitoringService.disconnect()
    MonitoringService.nsIndex.set(None)

  override def afterEach(): Unit =
    MonitoringService.disconnect()
    MonitoringService.nsIndex.set(None)
    FetchStub.uninstall()
    EventSourceStub.uninstall()

  private val node = "ns=2;s=cell1/U-01/EM-01/LT_01"

  private def learnNamespace(): Unit =
    MonitoringService.connect()
    EventSourceStub.emit(EventSourceStub.frame(node, "1.0"))
    FetchStub.clear()

  describe("MonitoringService.sendPackMlCommand"):

    it("writes the command's number to CntrlCmd, then raises CmdChangeRequest"):
      learnNamespace()
      MonitoringService.sendPackMlCommand("cell1/U-01", "Start").map { _ =>
        val calls = FetchStub.callsTo("/api/write")
        calls should have size 2
        calls.map(_.method).distinct shouldBe Vector("POST")
        val first  = calls(0).body.getOrElse("")
        val second = calls(1).body.getOrElse("")
        first  should include("packml%2FCommand%2FCntrlCmd")
        first  should include("value=2")            // Start is 2, as CommandRegistry numbers it
        second should include("packml%2FCommand%2FCmdChangeRequest")
        second should include("value=1")
      }

    it("sends nothing for a command the vocabulary does not have"):
      learnNamespace()
      MonitoringService.sendPackMlCommand("cell1/U-01", "Restart").map { _ =>
        FetchStub.callsTo("/api/write") shouldBe empty
      }

    it("sends nothing until the namespace index is known"):
      MonitoringService.connect()
      FetchStub.clear()
      MonitoringService.sendPackMlCommand("cell1/U-01", "Start").map { _ =>
        FetchStub.callsTo("/api/write") shouldBe empty
      }

  describe("MonitoringService.sendPackMlMode"):

    it("writes the mode number to UnitMode, then raises UnitModeChangeRequest"):
      learnNamespace()
      MonitoringService.sendPackMlMode("cell1/U-01", 2).map { _ =>
        val calls = FetchStub.callsTo("/api/write")
        calls should have size 2
        calls(0).body.getOrElse("") should (include("packml%2FCommand%2FUnitMode") and include("value=2"))
        calls(1).body.getOrElse("") should (include("UnitModeChangeRequest") and include("value=1"))
      }
