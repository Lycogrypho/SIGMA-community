package it.grypho.scala.sigma.hmifrontend

import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Covers the browser half of the SSE live-value path.
  *
  * `MonitoringService` is the frontend's only transport seam for live values, and
  * until now nothing exercised it: the SIGMA §2.13b render tests set its Vars directly
  * rather than driving frames through it. These tests close that gap by pushing
  * exact `HmiApi.toSseEvent` payloads through a stubbed `EventSource`.
  *
  * The complementary server-side half — that `GET /api/events` really emits those
  * frames — is `hmi/…/SseStreamSpec`. Together they cover the path end to end
  * without a browser; what remains browser-only is whether a real `EventSource`
  * reconnects as expected, which is noted as a residual gap in SIGMA §5.18.
  */
class MonitoringServiceSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit =
    EventSourceStub.install()
    FetchStub.install()
    MonitoringService.disconnect()   // clears values / connected / source
    MonitoringService.nsIndex.set(None)

  override def afterEach(): Unit =
    MonitoringService.disconnect()
    MonitoringService.nsIndex.set(None)
    FetchStub.uninstall()
    EventSourceStub.uninstall()

  val node = "ns=2;s=cell1/U-01/EM-01/LT_01"

  describe("MonitoringService.connect"):

    it("opens a stream to /api/events and reports connected once it is open (SIGMA F_0155)"):
      MonitoringService.connect()
      EventSourceStub.lastUrl shouldBe Some("/api/events")
      MonitoringService.connected.now() shouldBe false
      EventSourceStub.open()
      MonitoringService.connected.now() shouldBe true

    // SIGMA F_0155 — a 401 on a guarded HMI: the browser closes the stream for good.
    it("drops a stream the browser has closed, says so, and opens a new one on the next connect"):
      AppState.errorVar.set(None)
      MonitoringService.connect()
      EventSourceStub.error(readyState = 2)
      MonitoringService.connected.now() shouldBe false
      AppState.errorVar.now() shouldBe Some(MonitoringService.StreamLost)
      MonitoringService.connect()
      EventSourceStub.instanceCount shouldBe 2

    it("keeps a stream the browser is retrying, shown as not connected until it reopens"):
      AppState.errorVar.set(None)
      MonitoringService.connect()
      EventSourceStub.open()
      EventSourceStub.error(readyState = 0)
      MonitoringService.connected.now() shouldBe false
      AppState.errorVar.now() shouldBe None
      MonitoringService.connect()
      EventSourceStub.instanceCount shouldBe 1
      EventSourceStub.open()
      MonitoringService.connected.now() shouldBe true

    // Reconnecting on every render would silently multiply subscriptions on the
    // server, which the operator would see as duplicated live updates.
    it("is idempotent — a second call opens no second stream"):
      MonitoringService.connect()
      MonitoringService.connect()
      EventSourceStub.instanceCount shouldBe 1

  describe("MonitoringService frame handling"):

    it("stores a numeric value under its full node id"):
      MonitoringService.connect()
      EventSourceStub.emit(EventSourceStub.frame(node, "42.5"))
      MonitoringService.values.now() should contain(node -> 42.5)

    it("surfaces booleans as 1.0 and 0.0"):
      MonitoringService.connect()
      EventSourceStub.emit(EventSourceStub.frame(node, "true"))
      MonitoringService.values.now()(node) shouldBe 1.0
      EventSourceStub.emit(EventSourceStub.frame(node, "false"))
      MonitoringService.values.now()(node) shouldBe 0.0

    it("ignores string and null values rather than coercing them"):
      MonitoringService.connect()
      EventSourceStub.emit(EventSourceStub.frame(node, "\"Running\""))
      EventSourceStub.emit(EventSourceStub.frame(node, "null"))
      MonitoringService.values.now() shouldBe empty

    // A malformed frame must not take the stream down: the operator would lose
    // every subsequent live value, which is worse than losing one.
    it("skips a malformed frame without throwing or losing earlier values"):
      MonitoringService.connect()
      EventSourceStub.emit(EventSourceStub.frame(node, "1.0"))
      noException should be thrownBy EventSourceStub.emit("{ not json !!!")
      noException should be thrownBy EventSourceStub.emit("""{"noNodeId":true}""")
      MonitoringService.values.now() should contain(node -> 1.0)

    it("keeps the latest value for a node"):
      MonitoringService.connect()
      EventSourceStub.emit(EventSourceStub.frame(node, "1.0"))
      EventSourceStub.emit(EventSourceStub.frame(node, "7.0"))
      MonitoringService.values.now()(node) shouldBe 7.0

  describe("MonitoringService namespace discovery"):

    // WRITE_ONLY command nodes never appear in the stream, so the namespace
    // index can only be learned from a frame — this is what makes commands
    // addressable at all.
    it("learns the namespace index from the first frame"):
      MonitoringService.connect()
      MonitoringService.nsIndex.now() shouldBe None
      EventSourceStub.emit(EventSourceStub.frame(node, "1.0"))
      MonitoringService.nsIndex.now() shouldBe Some(2)

    it("does not let a later frame change it"):
      MonitoringService.connect()
      EventSourceStub.emit(EventSourceStub.frame(node, "1.0"))
      EventSourceStub.emit(EventSourceStub.frame("ns=9;s=other/tag", "1.0"))
      MonitoringService.nsIndex.now() shouldBe Some(2)

    // F_0027 — learnt once for the page's life, it sent every write to the first server's index.
    it("learns it again from a new stream, and keeps the old one until then"):
      MonitoringService.connect()
      EventSourceStub.emit(EventSourceStub.frame(node, "1.0"))
      MonitoringService.disconnect()
      MonitoringService.nsIndex.now() shouldBe Some(2)
      MonitoringService.connect()
      EventSourceStub.emit(EventSourceStub.frame("ns=3;s=cell1/U-01/EM-01/LT_01", "1.0"))
      MonitoringService.nsIndex.now() shouldBe Some(3)

    it("learns it again when the browser reopens the stream itself"):
      MonitoringService.connect()
      EventSourceStub.open()
      EventSourceStub.emit(EventSourceStub.frame(node, "1.0"))
      EventSourceStub.error(readyState = 0)
      EventSourceStub.open()
      EventSourceStub.emit(EventSourceStub.frame("ns=3;s=cell1/U-01/EM-01/LT_01", "1.0"))
      MonitoringService.nsIndex.now() shouldBe Some(3)

  describe("MonitoringService.valueFor"):

    it("matches on the s= identifier, ignoring the namespace index"):
      val live = Map("ns=2;s=cell1/U-01/EM-01/LT_01" -> 3.5)
      MonitoringService.valueFor(live, "cell1/U-01/EM-01/LT_01") shouldBe Some(3.5)

    it("returns None for a path that is not live"):
      MonitoringService.valueFor(Map(node -> 1.0), "cell1/U-01/EM-01/NOPE") shouldBe None

    it("does not match on a partial path suffix"):
      MonitoringService.valueFor(Map(node -> 1.0), "LT_01") shouldBe None

  describe("MonitoringService.writeValue"):

    // The request itself is issued synchronously; only its answer is asynchronous.
    given scala.concurrent.ExecutionContext = scala.concurrent.ExecutionContext.Implicits.global

    it("does nothing until a namespace index is known"):
      MonitoringService.connect()
      FetchStub.clear()
      MonitoringService.writeValue("cell1/U-01/runtime/phase_cmd/Start", 1.0).value shouldBe Some(scala.util.Success(false))
      FetchStub.callsTo("/api/write") shouldBe empty

    it("posts the node id and value once the namespace is known"):
      MonitoringService.connect()
      EventSourceStub.emit(EventSourceStub.frame(node, "1.0"))
      FetchStub.clear()
      val _ = MonitoringService.writeValue("cell1/U-01/runtime/phase_cmd/Start", 1.0)

      val calls = FetchStub.callsTo("/api/write")
      calls should have size 1
      calls.head.method shouldBe "POST"
      val body = calls.head.body.getOrElse("")
      body should include("nodeId=")
      // form-encoded, so the ';' and '/' of the node id are percent-escaped
      body should include("ns%3D2")
      body should include("value=1")

  describe("MonitoringService.disconnect"):

    it("closes the stream, clears live values and reports disconnected"):
      MonitoringService.connect()
      EventSourceStub.emit(EventSourceStub.frame(node, "1.0"))
      MonitoringService.values.now() should not be empty

      MonitoringService.disconnect()
      EventSourceStub.lastClosed shouldBe true
      MonitoringService.connected.now() shouldBe false
      MonitoringService.values.now() shouldBe empty

    it("can reconnect after disconnecting"):
      MonitoringService.connect()
      MonitoringService.disconnect()
      MonitoringService.connect()
      EventSourceStub.instanceCount shouldBe 2
      EventSourceStub.open()
      MonitoringService.connected.now() shouldBe true
