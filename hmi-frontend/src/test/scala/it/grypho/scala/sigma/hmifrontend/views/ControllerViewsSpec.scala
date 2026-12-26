package it.grypho.scala.sigma.hmifrontend.views

import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.{AppState, FetchStub, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0048 — the controllers section, and choosing what a cell or unit runs on. */
class ControllerViewsSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit =
    TestFixture.resetState()
    FetchStub.install()

  override def afterEach(): Unit = FetchStub.uninstall()

  private val withControllers = hierarchy.copy(controllers = Vector(
    ControllerNode("PLC-1", Some("Siemens"), Some("10.0.0.1")), ControllerNode("PLC-2")))

  private def change(sel: dom.html.Select, to: String): Unit =
    sel.value = to
    sel.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))

  describe("the navigator's controllers section"):

    it("says every cell runs on its own when none is declared"):
      withMounted(TreePanel.render): root =>
        root.textContent should include("None: every cell runs on its own.")

    it("lists each controller with its PLC's brand"):
      AppState.hierVar.set(Some(withControllers))
      withMounted(TreePanel.render): root =>
        root.textContent should include("PLC-1 · Siemens")
        root.textContent should include("PLC-2")

  describe("choosing a controller"):

    it("is not offered while the project declares none"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        root.has(".controller-picker") shouldBe false

    it("assigns a unit, naming what it runs on otherwise"):
      withMounted(UnitDetail.render("cell1", plainUnit, withControllers)): root =>
        val sel = root.querySelector(".controller-picker select").asInstanceOf[dom.html.Select]
        sel.options.item(0).textContent shouldBe "its cell's (cell1)"
        FetchStub.clear()
        change(sel, "PLC-2")
        val puts = FetchStub.callsTo("/api/project/controller/assign")
        puts.map(_.method) shouldBe Vector("PUT")
        puts.head.body.getOrElse("") should (include("\"unit\":\"U-01\"") and include("\"controller\":\"PLC-2\""))

    it("clears a cell's, back to its own"):
      AppState.hierVar.set(Some(withControllers))
      val cell = withControllers.cells.head.copy(controller = Some("PLC-1"))
      withMounted(CellWorkspace.render(cell)): root =>
        val sel = root.querySelector(".controller-picker select").asInstanceOf[dom.html.Select]
        sel.value shouldBe "PLC-1"
        FetchStub.clear()
        change(sel, "")
        FetchStub.callsTo("/api/project/controller/assign").head.body.getOrElse("") should not include "PLC-1"
