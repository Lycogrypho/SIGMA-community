package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmifrontend.{AppState, FetchStub, MonitoringService, Selection, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Interaction tests for the unit detail (SIGMA §2.13b.6). */
class UnitDetailSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit =
    TestFixture.resetState()
    MonitoringService.connected.set(false)
    MonitoringService.values.set(Map.empty)
    FetchStub.install()

  override def afterEach(): Unit =
    MonitoringService.connected.set(false)
    FetchStub.uninstall()

  def clickTab(root: dom.Element, text: String): Unit =
    root.findAll(".tab").find(_.textContent.trim == text) match
      case Some(el) => el.asInstanceOf[dom.html.Element].click()
      case None     =>
        fail(s"no .tab '$text'; saw: ${root.findAll(".tab").map(_.textContent.trim).mkString(", ")}")

  describe("UnitDetail phase and state selection"):

    it("clicking a phase tab selects that phase"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        clickTab(root, "Drain")
        AppState.selPhaseVar.now() shouldBe Some("Drain")
        clickTab(root, "Fill")
        AppState.selPhaseVar.now() shouldBe Some("Fill")

    it("the selected phase tab is the active one"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        clickTab(root, "Drain")
        val active = root.findAll(".tab.active").map(_.textContent.trim)
        active should contain("Drain")
        active should not contain "Fill"

    it("clicking an outer-state tab selects that state"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        clickTab(root, "held")
        AppState.selStateVar.now() shouldBe "held"

    // The payoff of the two selections above: the slot section must actually
    // swap between the Machine and Flat renderings. This is the wiring that a
    // literal diff cannot see, since both renderings ship in the bundle either
    // way.
    it("switching outer state swaps the Machine slot for the Flat one"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        clickTab(root, "execute")
        root.textContent should include("Priming")     // Machine sub-statuses
        clickTab(root, "held")
        root.textContent should not include "Priming"  // Flat slot has none

    it("switching phase redraws the slot section for the new phase"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        clickTab(root, "execute")
        root.textContent should include("Priming")
        clickTab(root, "Drain")                        // Drain/execute is Flat
        root.textContent should not include "Priming"

  describe("UnitDetail simulation panel"):

    it("offers Start while the simulation is stopped"):
      AppState.simRunningVar.set(false)
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        root.has(".sim-panel") shouldBe true
        root.findAll(".btn-sim").map(_.textContent).mkString should include("Start")

    it("offers Stop once the simulation is running"):
      AppState.simRunningVar.set(true)
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        root.findAll(".btn-sim-stop").map(_.textContent).mkString should include("Stop")

  describe("UnitDetail live command panel"):

    // Gated on the monitoring connection, so its absence is as much a feature
    // as its presence — an operator must not be able to issue a phase command
    // to a machine the HMI is not actually connected to.
    it("is hidden while monitoring is disconnected"):
      MonitoringService.connected.set(false)
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        root.has(".cmd-panel") shouldBe false

    it("appears once monitoring connects, offering every ISA-88 command"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        MonitoringService.connected.set(true)
        root.has(".cmd-panel") shouldBe true
        val opts = root.findAll(".cmd-sel option").map(_.textContent)
        opts should contain allOf ("Reset", "Start", "Hold", "Stop", "Abort")

  describe("UnitDetail equipment modules"):

    // M31.1 inverted this: the unit workspace lists its EMs, it does not render
    // them. Rendering every EM here is what stacked conditions, every EM, every
    // EM's CMs, parameters, inner EMs and grammar matrices into one scroll (P15).
    it("lists the unit's equipment modules rather than rendering them"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        root.findAll(".em-block") shouldBe empty
        val rows = root.findAll(".em-list-table tbody .matrix-em-cell").map(_.textContent.trim)
        rows should contain("arbiter")
        rows.map(_.replace("↳", "").trim) should contain("pump01")   // inner EM too

    it("opens an EM's own workspace from the list"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        root.findAll(".em-list-table .link-like").find(_.textContent.trim == "arbiter")
          .getOrElse(fail("no arbiter row"))
          .asInstanceOf[org.scalajs.dom.html.Element].click()
        AppState.selectionVar.now() shouldBe Selection.Em("cell1", "U-01", "arbiter")

  // 1.24f2c — `reorderCondition` had a service wrapper and no caller, on this side or
  // the class side, so the catalog's order could not be changed from the UI at all.
  // The order is semantic: a condition may reference an earlier one by name.
  describe("reordering the conditions catalog (1.24f2c)"):

    it("offers an up and a down button on every condition row"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        val rows = root.findAll(".cond-table tbody tr")
        rows.size shouldBe 3
        rows.foreach { r =>
          val labels = r.querySelectorAll("button").toVector.map(_.textContent)
          labels should contain("▲")
          labels should contain("▼")
        }

    it("disables up on the first row and down on the last, so the column keeps its width"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        def btn(row: Int, label: String) =
          root.findAll(".cond-table tbody tr")(row)
            .querySelectorAll("button").toVector
            .find(_.textContent == label).getOrElse(fail(s"no '$label' on row $row"))
            .asInstanceOf[org.scalajs.dom.html.Button]
        btn(0, "▲").disabled shouldBe true
        btn(0, "▼").disabled shouldBe false
        btn(2, "▲").disabled shouldBe false
        btn(2, "▼").disabled shouldBe true
