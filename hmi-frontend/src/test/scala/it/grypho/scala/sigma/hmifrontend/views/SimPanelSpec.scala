package it.grypho.scala.sigma.hmifrontend.views

import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.{AppState, FetchStub, MonitoringService, Selection, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** The simulation panel's inputs: the parameter rows of SIGMA F_0004 step 6, and SIGMA F_0052 — what is
  * typed into the panel survives the one-second poll, which used to rebuild every input. */
class SimPanelSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit =
    TestFixture.resetState()
    FetchStub.install()
    MonitoringService.nsIndex.set(None)

  override def afterEach(): Unit =
    SimPanel.show(SimStatusResponse(running = false))
    MonitoringService.nsIndex.set(None)
    FetchStub.uninstall()

  private val rate = SimParamNode("phase", "fill", "rate", "l/s", 0.0, 90.0, 30.0,
    "Plant/U-01/runtime/param/phase/fill/rate")

  private def status(value: Double, tick: Int = 1): SimStatusResponse =
    SimStatusResponse(running = true, tickCount = tick, params = Vector(rate.copy(value = value)),
      mode = Some("Producing"), modes = Vector(SimModeNode("Producing", 1), SimModeNode("Maintenance", 2)),
      // The unit TestFixture selects, in a run of its whole cell (SIGMA F_0047).
      cell = Some("cell1"), units = Vector("U-01", "U-02"), unit = Some("U-01"))

  private def typeInto(el: dom.html.Input, text: String): Unit =
    el.value = text
    el.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))

  private def paramInput(root: dom.Element): dom.html.Input =
    root.querySelector(".sim-param-input").asInstanceOf[dom.html.Input]

  private def clickSet(root: dom.Element): Unit =
    root.findAll(".sim-params button").find(_.textContent == "Set")
      .getOrElse(fail("no Set")).asInstanceOf[dom.html.Element].click()

  // SIGMA F_0121 — a scan that throws used to be swallowed: the clock moved, the state did not.
  describe("a run whose scans fail"):

    it("says so, with the count and the last message"):
      SimPanel.show(status(30.0).copy(scanFailures = 3, scanFailure = Some("IllegalArgumentException: boom")))
      withMounted(SimPanel.render): root =>
        val text = Option(root.querySelector(".sim-scan-failure")).map(_.textContent).getOrElse("")
        text should include("3 scan(s)")
        text should include("boom")

    it("shows nothing while every scan succeeds"):
      SimPanel.show(status(30.0))
      withMounted(SimPanel.render): root =>
        root.querySelector(".sim-scan-failure") shouldBe null

  describe("the parameter rows (SIGMA F_0004 step 6)"):

    it("shows each parameter's value and range"):
      SimPanel.show(status(30.0))
      withMounted(SimPanel.render): root =>
        val text = root.querySelector(".sim-params").textContent
        text should include("rate")
        // Scala.js prints a whole Double without the `.0` the JVM adds.
        text should include("30 l/s")
        text should include("0..90")

    it("refuses a value outside the range before sending anything"):
      MonitoringService.nsIndex.set(Some(2))
      SimPanel.show(status(30.0))
      withMounted(SimPanel.render): root =>
        typeInto(paramInput(root), "150")
        FetchStub.clear()
        clickSet(root)
        AppState.errorVar.now().getOrElse("") should include("within 0..90")
        FetchStub.callsTo("/api/write") shouldBe empty

    it("writes a value in range through the parameter's OPC node"):
      MonitoringService.nsIndex.set(Some(2))
      SimPanel.show(status(30.0))
      withMounted(SimPanel.render): root =>
        typeInto(paramInput(root), "55")
        FetchStub.clear()
        clickSet(root)
        val writes = FetchStub.callsTo("/api/write")
        writes.map(_.method) shouldBe Vector("POST")
        writes.head.body.getOrElse("") should include("fill%2Frate")
        writes.head.body.getOrElse("") should include("value=55")

  describe("a run of the whole cell (SIGMA F_0047)"):

    it("says every unit of the cell runs on one clock"):
      SimPanel.show(status(30.0))
      withMounted(SimPanel.render): root =>
        root.textContent should include("Every unit of cell 'cell1' runs on one clock: U-01, U-02.")

    it("shows no other unit's state on a unit outside the run"):
      AppState.selectionVar.set(Selection.Unit("cell2", "U-07"))
      SimPanel.show(status(30.0))
      withMounted(SimPanel.render): root =>
        root.textContent should include("A simulation of cell 'cell1' is running (U-01, U-02); this unit is not part of it.")
        root.has(".sim-params") shouldBe false
        root.has(".sim-readout") shouldBe false

    it("asks for the viewed unit's status"):
      AppState.selectionVar.set(Selection.Unit("cell1", "U-02"))
      FetchStub.clear()
      SimPanel.refresh()
      FetchStub.callsTo("/api/sim?unit=U-02").map(_.method) shouldBe Vector("GET")

  describe("inputs survive the poll (SIGMA F_0052)"):

    it("keeps the parameter input, and what is typed in it, while the value updates"):
      SimPanel.show(status(30.0, tick = 1))
      withMounted(SimPanel.render): root =>
        val before = paramInput(root)
        typeInto(before, "55")
        SimPanel.show(status(31.0, tick = 2))
        val after = paramInput(root)
        (after eq before) shouldBe true
        after.value shouldBe "55"
        root.querySelector(".sim-params").textContent should include("31 l/s")

    it("keeps the mode selector and the scenario name field across a poll"):
      SimPanel.show(status(30.0, tick = 1))
      withMounted(SimPanel.render): root =>
        val select = root.querySelector(".sim-mode-select select")
        val name   = root.querySelector(".sim-record input")
        SimPanel.show(status(30.0, tick = 2))
        (root.querySelector(".sim-mode-select select") eq select) shouldBe true
        (root.querySelector(".sim-record input") eq name) shouldBe true

  // SIGMA F_0056 — a signal received from a controller in another cell has no producer in the run.
  describe("signals received from other cells"):

    it("lists each, and sets one as an injection on its received name"):
      SimPanel.show(status(30.0).copy(received = Vector("PL1_LS-01")))
      withMounted(SimPanel.render): root =>
        root.querySelector(".sim-received").textContent should include("PL1_LS-01")
        typeInto(root.querySelector(".sim-received-input").asInstanceOf[dom.html.Input], "1")
        FetchStub.clear()
        root.findAll(".sim-received button").find(_.textContent == "Set")
          .getOrElse(fail("no Set")).asInstanceOf[dom.html.Element].click()
        val body = FetchStub.callsTo("/api/sim/inject").head.body.getOrElse("")
        body should (include("\"tag\":\"PL1_LS-01\"") and include("\"value\":1"))

    it("shows nothing when the run receives nothing from elsewhere"):
      SimPanel.show(status(30.0))
      withMounted(SimPanel.render): root =>
        root.has(".sim-received") shouldBe false

  // SIGMA F_0097 — each CM_AC of the viewed unit, every code already a label from the server.
  describe("the advanced controllers' faceplates"):

    val ac = SimAcNode("AC-01", active = true, mode = "control", station = "auto", acaMode = "control",
      acaStation = "auto", phase = "controlling", refusal = "none", ready = true, modelVersion = 4, modelFitness = 0.92,
      bestVersion = 3, bestFitness = 0.95, autotune = SimAcRequest(2, 1, "success"),
      restore = SimAcRequest(0, 0, "none yet"), event = "action from the page", eventCount = 7, pageAction = true,
      faults = Vector("PageAction"))

    it("shows the ACA's status, the versions with their fitness, the requests and their answers"):
      SimPanel.show(status(30.0).copy(controllers = Vector(ac)))
      withMounted(SimPanel.render): root =>
        val face = root.querySelector(".sim-controllers .sim-ac")
        face.classList.contains("sim-ac-active") shouldBe true
        val text = face.textContent
        text should (include("AC-01") and include("control / ACA control") and include("controlling") and include("none"))
        root.querySelector(".sim-ac-models").textContent should (include("4") and include("0.92") and include("0.95"))
        val requests = root.querySelector(".sim-ac-requests").textContent
        requests should include("success (pending)")
        requests should include("none yet")
        requests should not include "none yet (pending)"

    it("calls out an action from the ACA's page, with the last event and the faults"):
      SimPanel.show(status(30.0).copy(controllers = Vector(ac)))
      withMounted(SimPanel.render): root =>
        root.has(".sim-ac-page") shouldBe true
        root.querySelector(".sim-ac-event").textContent shouldBe "Last event: action from the page (7 so far)"
        root.querySelector(".sim-ac-faults").textContent should include("PageAction")
        SimPanel.show(status(30.0).copy(controllers = Vector(ac.copy(pageAction = false, faults = Vector.empty))))
        root.has(".sim-ac-page") shouldBe false
        root.has(".sim-ac-faults") shouldBe false

    it("shows no section for a unit without a controller"):
      SimPanel.show(status(30.0))
      withMounted(SimPanel.render): root =>
        root.has(".sim-controllers") shouldBe false
