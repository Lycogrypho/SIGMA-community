package it.grypho.scala.sigma.hmifrontend.views

import it.grypho.scala.sigma.hmifrontend.{AppState, Selection, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M30.2 — the EM class workspace, and its route in the navigator.
  *
  * The milestone's exit criterion is "an EM class is reachable without touching a
  * unit class", so the reachability half is tested through [[TreePanel]] rather
  * than by calling the view directly.
  */
class EmClassDetailSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit = TestFixture.resetState()

  describe("reaching an EM class (M30.2)"):

    it("lists EM classes in the navigator under their own sub-head"):
      withMounted(TreePanel.render): root =>
        val classes = root.querySelector(".nav-classes")
        classes.findAll(".nav-sub-head").map(_.textContent) shouldBe Seq("Unit", "EM", "Cell")
        classes.textContent should include("Feeder")
        classes.textContent should include("Agitator")

    // The exit criterion, stated directly: no unit class is involved.
    it("selects an EM class straight from the tree"):
      withMounted(TreePanel.render): root =>
        root.findAll(".tree-unit-label").find(_.textContent.trim == "⊞ Feeder")
          .getOrElse(fail("no Feeder row in the navigator"))
          .asInstanceOf[org.scalajs.dom.html.Element].click()
        AppState.selectionVar.now() shouldBe Selection.EmClass("Feeder")

  describe("the EM class workspace"):

    it("is marked as a template, like the other two class views"):
      withMounted(EmClassDetail.render(feederClass, hierarchy)): root =>
        root.has(".unit-detail.template") shouldBe true
        root.has(".template-chip")        shouldBe true

    it("shows the CM shapes with their slot tags"):
      withMounted(EmClassDetail.render(feederClass, hierarchy)): root =>
        val tags = root.findAll(".slot-tag").map(_.textContent)
        tags should contain allOf ("$level", "$inlet")

    it("shows states with their commands"):
      withMounted(EmClassDetail.render(feederClass, hierarchy)): root =>
        val text = root.textContent
        text should include("Idle")
        text should include("Feeding")
        text should include("$inlet Open")

    it("shows parameters"):
      withMounted(EmClassDetail.render(feederClass, hierarchy)): root =>
        root.textContent should include("setpoint")

    // The whole reason this view exists read-only: an EM class made with the
    // navigator's "+" is empty and cannot be filled in, and saying nothing about
    // that leaves the user hunting for an editor that does not exist.
    it("explains why an empty EM class is empty"):
      withMounted(EmClassDetail.render(agitatorClass, hierarchy)): root =>
        val note = root.textOf(".class-info")
        note.toLowerCase should include("promoting an equipment module")

    // 1.24f2b — this used to assert the *absence* of the note for a populated class,
    // because the note only ever said "you cannot author this". It now says where the
    // structure is edited instead, which a populated class needs more than an empty one.
    it("says where a populated class's structure is edited"):
      withMounted(EmClassDetail.render(feederClass, hierarchy)): root =>
        root.textOf(".class-info").toLowerCase should include("edited through")

    it("offers the class-addressed edits: default role and inner slots"):
      withMounted(EmClassDetail.render(feederClass, hierarchy)): root =>
        root.has(".desc-input") shouldBe true
        root.findAll(".btn").map(_.textContent).mkString should include("Inner slot")

    // "What would I break?" has to be answerable before Delete is pressed, and an
    // EM instance never names its class — the reference lives in a unit class slot.
    it("lists the unit-class slots that use this class"):
      withMounted(EmClassDetail.render(feederClass, hierarchy)): root =>
        root.textContent should include("MixTank")
        root.textContent should include("feeder")

    it("reports no users for a class nothing references"):
      withMounted(EmClassDetail.render(agitatorClass, hierarchy)): root =>
        root.textContent should include("No unit class slot uses this EM class.")

    it("navigates to a using unit class"):
      withMounted(EmClassDetail.render(feederClass, hierarchy)): root =>
        root.findAll(".link-like").find(_.textContent == "MixTank")
          .getOrElse(fail("no link to the using unit class"))
          .asInstanceOf[org.scalajs.dom.html.Element].click()
        AppState.selectionVar.now() shouldBe Selection.UnitClass("MixTank")
