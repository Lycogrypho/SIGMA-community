package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmifrontend.{AppState, FetchStub, Selection, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Interaction tests for the hierarchy tree (SIGMA §2.13b.5).
  *
  * This is the first spec that tests *wiring* rather than markup, which is
  * precisely the gap the SIGMA §2.13.1 literal diff cannot see: a tree that renders
  * every label correctly but writes the wrong `Var` on click passes the literal
  * check and fails here.
  */
class TreePanelSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit =
    TestFixture.resetState()
    FetchStub.install()

  override def afterEach(): Unit = FetchStub.uninstall()

  /** Clicks the first element matching `selector`, failing loudly if absent —
    * a silent no-op here would make the assertion that follows meaningless. */
  def click(root: dom.Element, selector: String): Unit =
    Option(root.querySelector(selector)) match
      case Some(el) => el.asInstanceOf[dom.html.Element].click()
      case None     => fail(s"no element matched '$selector'")

  def clickWithText(root: dom.Element, selector: String, text: String): Unit =
    root.findAll(selector).find(_.textContent.contains(text)) match
      case Some(el) => el.asInstanceOf[dom.html.Element].click()
      case None     => fail(s"no '$selector' containing '$text'")

  /** Exact-text click.
    *
    * Needed because unit rows and class rows share `.tree-unit-label`, and a
    * class-bound unit renders its class name in its own label
    * ("U-02 — Mix tank (from class) [MixTank]"). A `contains` match for
    * "MixTank" therefore hits the *unit* row, which is earlier in document
    * order — the class rows are distinguished only by their "⊞ " prefix. */
  def clickExact(root: dom.Element, selector: String, text: String): Unit =
    root.findAll(selector).find(_.textContent.trim == text) match
      case Some(el) => el.asInstanceOf[dom.html.Element].click()
      case None     =>
        val seen = root.findAll(selector).map(e => s"'${e.textContent.trim}'").mkString(", ")
        fail(s"no '$selector' with exact text '$text'; saw: $seen")

  def setInput(root: dom.Element, selector: String, value: String): Unit =
    val el = root.querySelector(selector).asInstanceOf[dom.html.Input]
    el.value = value
    el.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))

  describe("TreePanel selection"):

    it("clicking a unit selects it and clears any class selection"):
      AppState.selectionVar.set(Selection.UnitClass("MixTank"))
      withMounted(TreePanel.render): root =>
        clickWithText(root, ".tree-unit-label", "U-01")
        // One value replaces four assertions: the other three states are not
        // merely absent, they are unrepresentable alongside this one (M30.4).
        AppState.selectionVar.now() shouldBe Selection.Unit("cell1", "U-01")

    it("clicking a unit class selects it and clears the unit selection"):
      withMounted(TreePanel.render): root =>
        clickExact(root, ".tree-unit-label", "⊞ MixTank")
        AppState.selectionVar.now() shouldBe Selection.UnitClass("MixTank")

    it("clicking a cell class selects it and clears everything else"):
      withMounted(TreePanel.render): root =>
        clickExact(root, ".tree-unit-label", "⊞ Line")
        AppState.selectionVar.now() shouldBe Selection.CellClass("Line")

    // A class-bound unit is visually distinct from a plain one, and the tree is
    // the only place that distinction is shown.
    it("marks a class-bound unit and names its class in the row"):
      withMounted(TreePanel.render): root =>
        root.findAll(".tree-unit.class-bound") should not be empty
        root.findAll(".tree-unit-label").map(_.textContent).mkString should include("[MixTank]")

    // The EM rows only exist for the selected unit, so this also pins that the
    // children <-- selectionVar wiring actually populates them.
    it("shows the selected unit's EMs, including nested inner EMs"):
      withMounted(TreePanel.render): root =>
        root.findAll(".tree-em-label").map(_.textContent).mkString should include("arbiter")
        root.findAll(".tree-inner-em-label").map(_.textContent).mkString should include("pump01")

  describe("TreePanel navigator regions (M30.1)"):

    // SIGMA F_0048 added Controllers, between the plant and the catalog: the PLCs are part of the
    // plant's implementation, not a class. SIGMA F_0056 added Interfaces beside them, SIGMA F_0063 Devices,
    // SIGMA F_0095 the ACAs that run the advanced controllers.
    it("renders exactly the seven regions, each with its own header"):
      withMounted(TreePanel.render): root =>
        root.findAll(".nav-region").size shouldBe 7
        root.findAll(".nav-region-title").map(_.textContent) shouldBe
          Seq("Plant", "Controllers", "Interfaces", "Devices", "ACAs", "Classes", "Library")

    // P7: the complaint was that implementation and classes were four
    // identically-styled labels in one scroll. All three class kinds are now
    // sub-heads *inside* CLASSES, not peers of PLANT.
    it("puts all three class kinds inside the Classes region, not beside it"):
      withMounted(TreePanel.render): root =>
        val classes = root.querySelector(".nav-classes")
        classes should not be null
        classes.findAll(".nav-sub-head").map(_.textContent) shouldBe Seq("Unit", "EM", "Cell")
        classes.textContent should include("MixTank")   // unit class
        classes.textContent should include("Feeder")    // EM class (M30.2)
        classes.textContent should include("Line")      // cell class

    it("folds and unfolds each region independently"):
      withMounted(TreePanel.render): root =>
        // Collapse CLASSES only.
        click(root, ".nav-classes .nav-region-title")
        root.querySelector(".nav-classes .nav-region-body").classList.contains("folded") shouldBe true
        root.querySelector(".nav-plant .nav-region-body").classList.contains("folded")   shouldBe false
        root.querySelector(".nav-library .nav-region-body").classList.contains("folded") shouldBe false
        // ...and restore it.
        click(root, ".nav-classes .nav-region-title")
        root.querySelector(".nav-classes .nav-region-body").classList.contains("folded") shouldBe false

    // Folding hides the body with a class rather than unmounting it, so that a
    // section keeps its state across a fold. Assert the content is still there.
    it("keeps a folded region's content mounted"):
      withMounted(TreePanel.render): root =>
        click(root, ".nav-plant .nav-region-title")
        root.querySelector(".nav-plant .nav-region-body").classList.contains("folded") shouldBe true
        root.findAll(".tree-cell-name").map(_.textContent) should contain("cell1")

  describe("TreePanel create forms"):

    it("the cell '+' reveals the create form and Cancel hides it again"):
      withMounted(TreePanel.render): root =>
        root.has(".create-form") shouldBe false
        click(root, ".nav-plant .btn-icon")
        root.has(".create-form") shouldBe true
        clickWithText(root, ".create-form .btn", "Cancel")
        root.has(".create-form") shouldBe false

    // SIGMA §2.10's rule: a class-bound element takes its role from the class, so the
    // role input must disappear once a class is chosen.
    it("choosing a class replaces the role input with the explanatory note"):
      withMounted(TreePanel.render): root =>
        click(root, ".nav-plant .btn-icon")
        root.has(".create-role") shouldBe true
        root.has(".create-note") shouldBe false

        val sel = root.querySelector(".create-class").asInstanceOf[dom.html.Select]
        sel.value = "Line"
        sel.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))

        root.has(".create-role") shouldBe false
        root.has(".create-note") shouldBe true
        root.textOf(".create-note") should include("Line")

    it("creating a cell posts the id that was typed"):
      withMounted(TreePanel.render): root =>
        click(root, ".nav-plant .btn-icon")
        setInput(root, ".create-id", "cell42")
        FetchStub.clear()
        clickWithText(root, ".create-form .btn", "Create")

        val mutations = FetchStub.calls.filterNot(_.method == "GET")
        mutations should not be empty
        mutations.head.method shouldBe "POST"
        mutations.head.url    should include("/api/project/cell")
        mutations.head.body.getOrElse("") should include("cell42")

    // The form pre-fills "cell_new", so this must clear the field first —
    // clicking Create untouched submits the default, which is correct behaviour
    // and not what this test is about.
    it("an emptied id creates nothing"):
      withMounted(TreePanel.render): root =>
        click(root, ".nav-plant .btn-icon")
        setInput(root, ".create-id", "   ")
        FetchStub.clear()
        clickWithText(root, ".create-form .btn", "Create")
        FetchStub.calls.filterNot(_.method == "GET") shouldBe empty

    it("instantiating from a class posts the chosen class name"):
      withMounted(TreePanel.render): root =>
        click(root, ".nav-plant .btn-icon")
        setInput(root, ".create-id", "line01")
        val sel = root.querySelector(".create-class").asInstanceOf[dom.html.Select]
        sel.value = "Line"
        sel.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
        FetchStub.clear()
        clickWithText(root, ".create-form .btn", "Create")

        val mutations = FetchStub.calls.filterNot(_.method == "GET")
        mutations should not be empty
        val body = mutations.head.body.getOrElse("")
        body should include("line01")
        body should include("Line")
