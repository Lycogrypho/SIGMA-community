package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmifrontend.{AppState, Selection, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** One render test per view (SIGMA §2.13b.4).
  *
  * These finally make "the view still renders" a machine-checked claim. Until
  * now the only evidence was `checkUiLiterals`, which proves a literal exists
  * *somewhere in the bundle* — not that the view containing it can be built at
  * all against a real project.
  *
  * Each test asserts markers the view alone produces, so a view that silently
  * rendered nothing, or threw while building, fails here.
  */
class ViewSmokeSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit = TestFixture.resetState()

  describe("view smoke renders"):

    it("Toolbar renders the app title and the action buttons"):
      withMounted(Toolbar.render): root =>
        root.has(".toolbar")   shouldBe true
        root.textOf(".app-title") should include("SIGMA")
        root.findAll(".btn").size should be > 3

    // SIGMA F_0125 — the selector offers what the server's registry lists, `scala` included; its
    // own list lacked it.
    it("Toolbar's platform selector offers the server's platforms, in its order"):
      withMounted(Toolbar.render): root =>
        val options = root.findAll(".platform-sel option")
        options.map(_.getAttribute("value")) shouldBe TestFixture.platforms.map(_.name)
        options.map(_.textContent) shouldBe TestFixture.platforms.map(_.label)

    it("Toolbar's selector follows the list when it changes"):
      withMounted(Toolbar.render): root =>
        AppState.platformsVar.set(TestFixture.platforms.filterNot(_.name == "tia"))
        root.findAll(".platform-sel option").map(_.getAttribute("value")) should not contain "tia"

    it("TreePanel renders both cells and the units of the first"):
      withMounted(TreePanel.render): root =>
        root.has(".tree-panel") shouldBe true
        val cells = root.findAll(".tree-cell-name").map(_.textContent)
        cells should contain allOf ("cell1", "cell2")
        root.findAll(".tree-unit").map(_.textContent).mkString should include("U-01")

    it("UnitDetail renders the unit header and its phase selector"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        root.has(".unit-detail")   shouldBe true
        root.has(".phase-sel-row") shouldBe true
        root.has(".state-sel-row") shouldBe true

    it("UnitDetail renders the class-bound implementation view"):
      withMounted(UnitDetail.render("cell1", boundUnit, hierarchy)): root =>
        root.textContent should include("MixTank")

    it("ClassDetail renders the unit class and its EM slots"):
      withMounted(ClassDetail.render(mixTankClass, hierarchy)): root =>
        root.textContent should include("MixTank")
        root.textContent should include("feeder")

    it("CellClassDetail renders the cell class and its unit slots"):
      withMounted(CellClassDetail.render(lineClass, hierarchy)): root =>
        root.textContent should include("Line")
        root.textContent should include("mixer")

    it("EmDetail renders the EM, its control modules and its inner EM"):
      withMounted(EmDetail.render("cell1", "U-01", arbiter, hierarchy)): root =>
        root.has(".em-block") shouldBe true
        val text = root.textContent
        text should include("arbiter")
        text should include("LT-01")
        text should include("pump01")   // inner EM (M26)

    it("PidTab renders the canvas tab"):
      withMounted(PidTab.render): root =>
        root.textContent.trim should not be empty

    it("PhaseMatrix.slotSection renders the Machine slot's sub-statuses"):
      withMounted(PhaseMatrix.slotSection("cell1", plainUnit, Some("Fill"), "execute")): root =>
        val text = root.textContent
        text should include("Priming")
        text should include("Filling")

    it("PhaseMatrix.timerPanel renders the phase's timers"):
      withMounted(PhaseMatrix.timerPanel("cell1", plainUnit, Some("Fill"))): root =>
        root.textContent should include("dwell")

  // M30.3. Before this, all four workspaces were `div(cls := "unit-detail")` with
  // `div(cls := "unit-header")` inside, differing only in the first word of the
  // title. The exit criterion is stated as "distinguishable by something other
  // than its title text", so these assert structure and never text.
  describe("template vs instance marking (M30.3)"):

    it("marks a unit class workspace as a template"):
      withMounted(ClassDetail.render(mixTankClass, hierarchy)): root =>
        root.has(".unit-detail.template") shouldBe true
        root.textOf(".template-chip") shouldBe "TEMPLATE"

    it("marks a cell class workspace as a template"):
      withMounted(CellClassDetail.render(lineClass, hierarchy)): root =>
        root.has(".unit-detail.template") shouldBe true
        root.has(".template-chip") shouldBe true

    it("does not mark a plain instance workspace"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        root.has(".unit-detail.template") shouldBe false
        root.has(".template-chip")        shouldBe false

    // The reciprocal half: a bound unit's structure lives in its class, so the
    // route to it is offered rather than left for the user to infer. Since 1.24f2 this
    // is the *same* view as an unbound unit's — the structural controls route to the
    // class — so what marks it is the class badge and the bindings section, not a
    // separate read-only view.
    it("a class-bound unit shows its class and offers a way into it"):
      withMounted(UnitDetail.render("cell1", boundUnit, hierarchy)): root =>
        root.has(".class-badge")          shouldBe true
        root.has(".bindings")             shouldBe true
        root.has(".unit-detail.template") shouldBe false
        root.findAll(".btn").map(_.textContent).mkString should include("Edit class")

    it("an unbound unit has no class badge and no bindings section"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        root.has(".class-badge") shouldBe false
        root.has(".bindings")    shouldBe false

    it("the edit-class button selects the class and clears the unit selection"):
      withMounted(UnitDetail.render("cell1", boundUnit, hierarchy)): root =>
        root.findAll(".btn").find(_.textContent.contains("Edit class"))
          .getOrElse(fail("no edit-class button"))
          .asInstanceOf[org.scalajs.dom.html.Element].click()
        AppState.selectionVar.now() shouldBe Selection.UnitClass("MixTank")

  describe("view smoke renders — empty and edge inputs"):

    // A view is at least as likely to break on an empty project as a full one,
    // and the smoke fixture above would never catch it.
    it("TreePanel renders with no cells at all"):
      AppState.hierVar.set(Some(hierarchy.copy(cells = Vector.empty)))
      withMounted(TreePanel.render): root =>
        root.has(".tree-panel") shouldBe true

    it("UnitDetail renders a unit with no EMs, phases or conditions"):
      val bare = plainUnit.copy(ems = Vector.empty, phases = Vector.empty, conditions = Vector.empty)
      withMounted(UnitDetail.render("cell1", bare, hierarchy)): root =>
        root.has(".unit-detail") shouldBe true

    it("PhaseMatrix.slotSection renders an unknown phase as empty, not a crash"):
      withMounted(PhaseMatrix.slotSection("cell1", plainUnit, Some("NoSuchPhase"), "execute")): root =>
        root.textContent.trim shouldBe ""
