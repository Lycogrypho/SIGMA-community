package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.{DeviceStatusNode, ParameterNode, StateNode}
import it.grypho.scala.sigma.hmifrontend.{AppState, ConfirmStub, FetchStub, MonitoringService, TestFixture, Inspector}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Interaction tests for the EM detail (SIGMA §2.13b.6). */
class EmDetailSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit =
    TestFixture.resetState()
    MonitoringService.connected.set(false)
    MonitoringService.values.set(Map.empty)
    FetchStub.install()

  override def afterEach(): Unit =
    MonitoringService.connected.set(false)
    FetchStub.uninstall()
    ConfirmStub.uninstall()

  def render(): HtmlElement = EmDetail.render("cell1", "U-01", arbiter, hierarchy)

  def clickIn(root: dom.Element, selector: String): Unit =
    Option(root.querySelector(selector)) match
      case Some(el) => el.asInstanceOf[dom.html.Element].click()
      case None     => fail(s"no element matched '$selector'")

  describe("EmDetail structure"):

    it("renders a row per control module tag"):
      withMounted(render()): root =>
        val text = root.findAll(".cm-row").map(_.textContent).mkString(" ")
        text should include("LT-01")
        text should include("XV-01")

    // Inner EMs (M26) are listed as rows in an "Inner EMs" section, not as
    // nested `.em-block`s — the EM block is the outer EM's own frame.
    it("lists the inner EM in the Inner EMs section (M26)"):
      withMounted(render()): root =>
        root.findAll(".em-block").map(_.getAttribute("id")) shouldBe Vector("em-block-arbiter")
        root.textContent should include("Inner EMs")
        root.textContent should include("pump01")

    it("says so plainly when an EM has no inner EMs"):
      withMounted(EmDetail.render("cell1", "U-01", innerPump, hierarchy)): root =>
        root.textOf(".empty-msg") should not be empty
        root.textContent should include("No inner EMs.")

  // SIGMA F_0074 — the only place an inner module's state is set: its parent's states.
  describe("the child states table"):

    it("offers each child's states under each of this module's states"):
      withMounted(render()): root =>
        root.textContent should include("Child states (inner EM × State)")
        root.findAll(".child-state-sel").size shouldBe 2   // pump01 × Idle, Feeding
        root.findAll(".child-state-sel option").map(_.textContent).take(3) shouldBe Seq("—", "Off", "Running")

    it("posts the chosen state, and the wiring once assigned"):
      val wired = arbiter.copy(states = Vector(StateNode("Idle"),
        StateNode("Feeding", children = Vector(DeviceStatusNode("pump01", "Running")))))
      withMounted(EmDetail.render("cell1", "U-01", wired, hierarchy)): root =>
        val sel = root.findAll(".child-state-sel").head.asInstanceOf[dom.html.Select]
        sel.value = "Off"
        sel.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
        FetchStub.callsTo("/api/project/child-state").head.body.getOrElse("") should include("\"childState\":\"Off\"")
        // Feeding assigns the pump: its row shows the wiring of setpoint into the pump's speed.
        root.findAll(".child-state-cell .wiring-from").map(_.textContent) shouldBe Seq("setpoint")

  describe("EmDetail folding"):

    // The fold key is "cell/unit/em", so a wrong key would fold the wrong EM —
    // invisible to any markup-level check.
    // Since M29.5 `foldVar` records explicit choices as key → folded, rather than
    // a set of folded keys, because the default is content-dependent.
    it("clicking the fold caret records this EM's key and hides the body"):
      withMounted(render()): root =>
        AppState.foldVar.now().get("em:cell1/U-01/arbiter") shouldBe None
        root.textContent should include("LT-01")

        clickIn(root, ".fold-toggle")
        AppState.foldVar.now().get("em:cell1/U-01/arbiter") shouldBe Some(true)
        root.textContent should not include "LT-01"

        clickIn(root, ".fold-toggle")
        AppState.foldVar.now().get("em:cell1/U-01/arbiter") shouldBe Some(false)
        root.textContent should include("LT-01")

  describe("EmDetail CM configuration (M25.6)"):

    // M30.5 moved the panel itself into the inspector column, so EmDetail's job
    // here is narrower: name the CM the inspector should show, and mark its row.
    // The panel's own behaviour is covered by InspectorPanelSpec.
    it("the config button names the CM for the inspector"):
      withMounted(render()): root =>
        AppState.inspectorVar.now() shouldBe Inspector.Empty
        clickIn(root, ".btn-config")
        AppState.inspectorVar.now() shouldBe Inspector.Cm("cell1", "U-01", "arbiter", "LT-01")

    it("pressing it again on the same CM closes the inspector"):
      withMounted(render()): root =>
        clickIn(root, ".btn-config")
        clickIn(root, ".btn-config")
        AppState.inspectorVar.now() shouldBe Inspector.Empty

    // The panel no longer renders between the table and what follows it, which
    // was the defect: opening one pushed the rest of the workspace down.
    it("renders no config panel inside the workspace"):
      withMounted(render()): root =>
        clickIn(root, ".btn-config")
        root.has(".cm-config-panel") shouldBe false

    it("the selected CM's row is marked"):
      withMounted(render()): root =>
        clickIn(root, ".btn-config")
        root.findAll(".cm-row-selected").map(_.textContent).mkString should include("LT-01")

  // SIGMA F_0050 — an edit on a class-bound module lands on its class; with two modules
  // sharing it, the parameter Save asks first, as ✕ always did.
  describe("edits on a class-bound module ask first (SIGMA F_0050)"):

    def renderBound(): HtmlElement = EmDetail.render("cell1", "U-01", boundArbiter, boundEmHierarchy)
    def saveFirstParam(root: dom.Element): Unit =
      root.findAll(".param-table button").find(_.textContent == "Save")
        .getOrElse(fail("no parameter Save")).asInstanceOf[dom.html.Element].click()

    it("asks before saving a parameter, and sends nothing when declined"):
      ConfirmStub.install(answer = false)
      withMounted(renderBound()): root =>
        FetchStub.clear()
        saveFirstParam(root)
        ConfirmStub.asked.mkString should include("The parameter 'setpoint'")
        FetchStub.callsTo("/api/project/parameter") shouldBe empty

    it("saves the parameter when confirmed"):
      ConfirmStub.install(answer = true)
      withMounted(renderBound()): root =>
        FetchStub.clear()
        saveFirstParam(root)
        FetchStub.callsTo("/api/project/parameter").map(_.method) shouldBe Vector("PUT")

    it("asks nothing for an inline module"):
      ConfirmStub.install(answer = false)
      withMounted(render()): root =>
        FetchStub.clear()
        saveFirstParam(root)
        ConfirmStub.asked shouldBe empty
        FetchStub.callsTo("/api/project/parameter").map(_.method) shouldBe Vector("PUT")

    // SIGMA F_0051 — grammar commands now reach the class, so they ask like any class edit.
    it("asks before changing a grammar cell, and restores it when declined"):
      ConfirmStub.install(answer = false)
      withMounted(renderBound()): root =>
        val cell = root.querySelector(".grammar-cell").asInstanceOf[dom.html.Input]
        val before = cell.value
        cell.value = "open"
        FetchStub.clear()
        cell.dispatchEvent(new dom.Event("blur", new dom.EventInit { bubbles = true }))
        ConfirmStub.asked.mkString should include("The command of ")
        FetchStub.callsTo("/api/project/command") shouldBe empty
        cell.value shouldBe before

    it("posts nothing for a grammar cell left as it was"):
      ConfirmStub.install(answer = true)
      withMounted(renderBound()): root =>
        val cell = root.querySelector(".grammar-cell").asInstanceOf[dom.html.Input]
        FetchStub.clear()
        cell.dispatchEvent(new dom.Event("blur", new dom.EventInit { bubbles = true }))
        ConfirmStub.asked shouldBe empty
        FetchStub.callsTo("/api/project/command") shouldBe empty

    it("asks about the class too before removing an inner module"):
      ConfirmStub.install(answer = true)
      withMounted(renderBound()): root =>
        clickIn(root, "[title=\"Remove inner EM 'pump01'\"]")
        ConfirmStub.asked.mkString should include("The inner equipment module 'pump01'")

  // SIGMA F_0004 step 6 — the starting value, in its own column.
  describe("a parameter's starting value"):

    def startInput(root: dom.Element): dom.html.Input =
      root.querySelector(".param-table tbody tr").querySelectorAll("input").item(3).asInstanceOf[dom.html.Input]

    it("sets it on blur, through the start route"):
      withMounted(render()): root =>
        val in = startInput(root)
        in.value = "80"
        FetchStub.clear()
        in.dispatchEvent(new dom.Event("blur", new dom.EventInit { bubbles = true }))
        val puts = FetchStub.callsTo("/api/project/parameter/start")
        puts.map(_.method) shouldBe Vector("PUT")
        puts.head.body.getOrElse("") should include("80")

    it("on a bound module, shows the class default beside an empty instance value"):
      val inst = arbiter.copy(parameters = Vector(ParameterNode("setpoint", "degC", 0.0, 120.0,
        initial = Some(50.0), instance = true, classInitial = Some(50.0), overridden = false)))
      withMounted(EmDetail.render("cell1", "U-01", inst, hierarchy)): root =>
        val in = startInput(root)
        in.value shouldBe ""
        in.getAttribute("placeholder") shouldBe "class: 50"   // Scala.js: no `.0`

    it("sends nothing when the value did not change"):
      withMounted(render()): root =>
        FetchStub.clear()
        startInput(root).dispatchEvent(new dom.Event("blur", new dom.EventInit { bubbles = true }))
        FetchStub.callsTo("/api/project/parameter/start") shouldBe empty
  // SIGMA F_0014 — a Bool starts off or on, a Str from a text; neither shows a range.
  describe("a Bool and a Str parameter's row"):

    def withKinds = arbiter.copy(parameters = Vector(
      ParameterNode("flush", "", 0.0, 1.0, initial = Some(1.0), paramKind = "Bool"),
      ParameterNode("recipe", "", 0.0, 0.0, paramKind = "Str", initialText = Some("Lager"))))
    def rows(root: dom.Element) = root.querySelectorAll(".param-table tbody tr")

    it("shows no range, and names the kind"):
      withMounted(EmDetail.render("cell1", "U-01", withKinds, hierarchy)): root =>
        root.findAll(".param-none").size shouldBe 4
        root.findAll(".param-kind").map(_.textContent.trim) shouldBe Vector("Bool", "Str")

    it("sets a Bool's start from off/on, as 0 or 1"):
      withMounted(EmDetail.render("cell1", "U-01", withKinds, hierarchy)): root =>
        val sel = rows(root).item(0).querySelector("select.param-bool").asInstanceOf[dom.html.Select]
        sel.value shouldBe "on"
        sel.value = "off"
        FetchStub.clear()
        sel.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
        FetchStub.callsTo("/api/project/parameter/start").head.body.getOrElse("") should include("\"value\":0")

    it("sets a Str's start from its text"):
      withMounted(EmDetail.render("cell1", "U-01", withKinds, hierarchy)): root =>
        val in = rows(root).item(1).querySelector("input.param-text").asInstanceOf[dom.html.Input]
        in.value shouldBe "Lager"
        in.value = "Stout"
        FetchStub.clear()
        in.dispatchEvent(new dom.Event("blur", new dom.EventInit { bubbles = true }))
        FetchStub.callsTo("/api/project/parameter/start").head.body.getOrElse("") should include("\"text\":\"Stout\"")

  // SIGMA F_0055 — an inner module's workspace sent its bare id, which the server looked for
  // among the top-level modules and refused every time.
  describe("an inner module's own workspace"):

    // Through the workspace, which is what knows the path.
    def renderInner(): HtmlElement = EmWorkspace.render("cell1", "U-01", "arbiter/pump01", hierarchy)

    it("addresses its edits by the module's path"):
      withMounted(renderInner()): root =>
        FetchStub.clear()
        root.findAll(".param-table button").find(_.textContent == "Save")
          .getOrElse(fail("no parameter Save")).asInstanceOf[dom.html.Element].click()
        val puts = FetchStub.callsTo("/api/project/parameter")
        puts.map(_.method) shouldBe Vector("PUT")
        puts.head.body.getOrElse("") should include("\"em\":\"arbiter/pump01\"")

    it("shows its own id, and offers no rename"):
      withMounted(renderInner()): root =>
        root.textOf(".em-id") shouldBe "pump01"
        root.findAll("button").map(_.textContent) should not contain "Rename EM"

  describe("phase parameter rows (SIGMA F_0004 step 6)"):

    it("are editable, and Save sends unit, range and starting value"):
      val withRate = plainUnit.copy(phases = plainUnit.phases.map(ph =>
        if ph.name == "Fill" then ph.copy(parameters = Vector(ParameterNode("rate", "%", 0.0, 100.0, Some(30.0)))) else ph))
      withMounted(PhaseMatrix.paramPanel("cell1", withRate, Some("Fill"))): root =>
        val inputs = root.querySelector(".param-table tbody tr").querySelectorAll("input")
        val max = inputs.item(2).asInstanceOf[dom.html.Input]
        max.value = "50"
        max.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))
        FetchStub.clear()
        root.findAll(".param-table button").find(_.textContent == "Save")
          .getOrElse(fail("no Save")).asInstanceOf[dom.html.Element].click()
        val puts = FetchStub.callsTo("/api/project/phase/param")
        puts.map(_.method) shouldBe Vector("PUT")
        val body = puts.head.body.getOrElse("")
        body should include("\"max\":50")
        body should include("\"initial\":30")

  describe("EmDetail forced values"):

    // A forced tag is a latched override the operator must be able to see and
    // clear; the row styling is the only indication it is not a live reading.
    it("a forced tag marks its row and can be cleared"):
      withMounted(render()): root =>
        AppState.forcedVar.set(Map("LT-01" -> 42.0))
        root.findAll(".cm-row.forced").map(_.textContent).mkString should include("LT-01")

        AppState.forcedVar.set(Map.empty)
        root.findAll(".cm-row.forced") shouldBe empty
