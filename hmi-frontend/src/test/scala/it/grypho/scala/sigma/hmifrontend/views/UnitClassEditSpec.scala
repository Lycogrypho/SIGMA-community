package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmifrontend.{AppState, ConfirmStub, FetchStub, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0054 — a structural edit through a class-bound unit lands on the unit's class and
  * reaches every unit bound to it, so every view that makes one asks first. Only the
  * phase tabs did; the phase panels, the condition table and the add forms did not. */
class UnitClassEditSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit =
    TestFixture.resetState()
    AppState.hierVar.set(Some(boundUnitHierarchy))
    FetchStub.install()

  override def afterEach(): Unit =
    FetchStub.uninstall()
    ConfirmStub.uninstall()

  private def flatSelect(root: dom.Element): dom.html.Select =
    root.querySelector(".status-table .matrix-state-cell select").asInstanceOf[dom.html.Select]

  private def change(sel: dom.html.Select, to: String): Unit =
    sel.value = to
    sel.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))

  private def clickTitled(root: dom.Element, text: String): Unit =
    root.findAll("button").find(_.textContent == text)
      .getOrElse(fail(s"no button '$text'")).asInstanceOf[dom.html.Element].click()

  describe("the phase panels of a class-bound unit"):

    it("ask before assigning a state, send nothing and put the select back when declined"):
      ConfirmStub.install(answer = false)
      withMounted(PhaseMatrix.slotSection("cell1", boundPlainUnit, Some("Fill"), "held")): root =>
        val sel = flatSelect(root)
        sel.value shouldBe "Idle"
        FetchStub.clear()
        change(sel, "Feeding")
        ConfirmStub.asked.mkString should include("The phase 'Fill'")
        ConfirmStub.asked.mkString should include("all 2 units")
        FetchStub.callsTo("/api/project/status") shouldBe empty
        sel.value shouldBe "Idle"

    it("send the assignment when confirmed"):
      ConfirmStub.install(answer = true)
      withMounted(PhaseMatrix.slotSection("cell1", boundPlainUnit, Some("Fill"), "held")): root =>
        FetchStub.clear()
        change(flatSelect(root), "Feeding")
        FetchStub.callsTo("/api/project/status").map(_.method) shouldBe Vector("PUT")

    it("ask before removing a timer"):
      ConfirmStub.install(answer = false)
      withMounted(PhaseMatrix.timerPanel("cell1", boundPlainUnit, Some("Fill"))): root =>
        FetchStub.clear()
        root.querySelector(".timer-table .btn-del").asInstanceOf[dom.html.Element].click()
        ConfirmStub.asked.mkString should include("The timer 'dwell'")
        FetchStub.callsTo("/api/project/timer") shouldBe empty

    it("ask nothing for a standalone unit"):
      AppState.hierVar.set(Some(hierarchy))
      ConfirmStub.install(answer = false)
      withMounted(PhaseMatrix.slotSection("cell1", plainUnit, Some("Fill"), "held")): root =>
        FetchStub.clear()
        change(flatSelect(root), "Feeding")
        ConfirmStub.asked shouldBe empty
        FetchStub.callsTo("/api/project/status").map(_.method) shouldBe Vector("PUT")

  describe("the condition table of a class-bound unit"):

    it("asks before removing a condition"):
      ConfirmStub.install(answer = false)
      withMounted(UnitDetail.render("cell1", boundPlainUnit, boundUnitHierarchy)): root =>
        FetchStub.clear()
        root.querySelector(".cond-table .btn-del").asInstanceOf[dom.html.Element].click()
        ConfirmStub.asked.mkString should include("The condition 'levelHigh'")
        FetchStub.callsTo("/api/project/condition") shouldBe empty

  describe("the unit-level add forms of a class-bound unit"):

    it("ask before adding a timer"):
      ConfirmStub.install(answer = false)
      withMounted(CreateForms.newTimer("cell1", "U-01", "Fill")): root =>
        val name = root.querySelector("input").asInstanceOf[dom.html.Input]
        name.value = "soak"
        name.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))
        FetchStub.clear()
        clickTitled(root, "Add timer")
        ConfirmStub.asked.mkString should include("The timer 'soak'")
        FetchStub.callsTo("/api/project/timer") shouldBe empty
