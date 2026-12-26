package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmifrontend.{AppState, Selection, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M31 exit criterion — one layer of the model per workspace, and no one-way doors.
  *
  * Stated in SIGMA §3.31 as: *selecting a cell, a unit and an EM each yields a workspace
  * containing only that layer's concerns; a round trip unit → EM → unit restores
  * the previously selected phase and phase state.*
  *
  * The second clause is the one with teeth. Before M31.4, clicking a unit ran
  * `selPhaseVar.set(None)`, so stepping into an EM and back meant re-finding the
  * phase and the outer state — the one-way door P20 forbids, in a workflow SIGMA §5.22
  * describes as inherently iterative.
  */
class M31ExitCriterionSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit =
    TestFixture.resetState()
    AppState.unitContextVar.set(Map.empty)

  describe("one layer per workspace"):

    it("a cell workspace shows its units and no device detail"):
      val cell = hierarchy.cells.find(_.name == "cell1").get
      withMounted(CellWorkspace.render(cell)): root =>
        root.textContent should include("U-01")
        // P1: device detail lives two levels down, so it cannot appear here.
        root.has(".cm-table")      shouldBe false
        root.has(".grammar-table") shouldBe false
        root.has(".em-block")      shouldBe false

    it("a unit workspace shows phases and conditions but no EM internals"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        root.has(".phase-sel-row") shouldBe true
        root.has(".cond-table")    shouldBe true
        // The EMs are an index here, not the thing itself.
        root.has(".em-list-table") shouldBe true
        root.has(".em-block")      shouldBe false
        root.has(".grammar-table") shouldBe false

    it("an EM workspace shows that EM's internals and no phase table"):
      withMounted(EmWorkspace.render("cell1", "U-01", "arbiter", hierarchy)): root =>
        root.has(".cm-table")      shouldBe true
        root.has(".grammar-table") shouldBe true
        root.textContent should include("LT-01")
        // Phases belong to the unit, one layer up.
        root.has(".phase-sel-row") shouldBe false
        root.has(".cond-table")    shouldBe false

    it("an EM workspace reaches an inner EM by its slash-path"):
      withMounted(EmWorkspace.render("cell1", "U-01", "arbiter/pump01", hierarchy)): root =>
        root.textContent should include("pump01")
        root.textContent should include("XV-01")   // the inner EM's own CM

    it("says so when the selected EM has been removed"):
      withMounted(EmWorkspace.render("cell1", "U-01", "ghost", hierarchy)): root =>
        root.textContent should include("no longer exists")

  describe("no one-way doors (P20)"):

    it("a unit → EM → unit round trip restores the phase and outer state"):
      AppState.setSelection(Selection.Unit("cell1", "U-01"))
      AppState.selPhaseVar.set(Some("Drain"))
      AppState.selStateVar.set("held")

      AppState.setSelection(Selection.Em("cell1", "U-01", "arbiter"))
      AppState.setSelection(Selection.Unit("cell1", "U-01"))

      AppState.selPhaseVar.now() shouldBe Some("Drain")
      AppState.selStateVar.now() shouldBe "held"

    // The reason context is keyed per unit rather than kept as one global: a
    // single "last phase" is wrong the moment two units have different phases.
    it("remembers each unit's context separately"):
      AppState.setSelection(Selection.Unit("cell1", "U-01"))
      AppState.selPhaseVar.set(Some("Drain"))
      AppState.selStateVar.set("held")

      AppState.setSelection(Selection.Unit("cell1", "U-02"))
      AppState.selPhaseVar.set(Some("Other"))
      AppState.selStateVar.set("aborting")

      AppState.setSelection(Selection.Unit("cell1", "U-01"))
      AppState.selPhaseVar.now() shouldBe Some("Drain")
      AppState.selStateVar.now() shouldBe "held"

    it("falls back to a unit's first phase when it has never been visited"):
      // Step away to something with no unit of its own first, so that arriving at
      // U-01 is genuinely a first visit. Re-selecting the unit you are already on
      // is *not* — that restores where you were, which the round-trip test above
      // covers and which is why this one has to leave first.
      AppState.setSelection(Selection.UnitClass("MixTank"))
      AppState.unitContextVar.set(Map.empty)
      AppState.selPhaseVar.set(Some("stale"))

      AppState.setSelection(Selection.Unit("cell1", "U-01"))
      AppState.selPhaseVar.now() shouldBe Some("Fill")   // plainUnit's first phase
      AppState.selStateVar.now() shouldBe "execute"

    it("stepping into an EM does not disturb its unit's context"):
      AppState.setSelection(Selection.Unit("cell1", "U-01"))
      AppState.selPhaseVar.set(Some("Drain"))
      AppState.setSelection(Selection.Em("cell1", "U-01", "arbiter"))
      // An EM belongs to the unit, so the unit's context still applies.
      AppState.selPhaseVar.now() shouldBe Some("Drain")

  describe("the way back up"):

    // Splitting the page into layers trades a long scroll for being lost unless
    // the route upward is visible.
    it("an EM workspace offers its unit and cell as breadcrumbs"):
      withMounted(EmWorkspace.render("cell1", "U-01", "arbiter", hierarchy)): root =>
        val crumbs = root.findAll(".breadcrumb .link-like").map(_.textContent)
        crumbs should contain("cell1")
        crumbs should contain("U-01")

    it("the unit breadcrumb selects the unit"):
      withMounted(EmWorkspace.render("cell1", "U-01", "arbiter", hierarchy)): root =>
        root.findAll(".breadcrumb .link-like").find(_.textContent == "U-01")
          .getOrElse(fail("no unit crumb"))
          .asInstanceOf[dom.html.Element].click()
        AppState.selectionVar.now() shouldBe Selection.Unit("cell1", "U-01")
