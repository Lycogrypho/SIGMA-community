package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmifrontend.{AppState, Inspector, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M29.5 — foldable sections, and the content-dependent default.
  *
  * The default is the part worth testing hardest. "Everything foldable" on its
  * own does not reduce clutter, because nothing is folded until the user folds
  * it; "empty collapses, populated opens" is what makes a freshly-opened
  * workspace quiet without ever hiding real content. And because the default is
  * derived per render rather than stored, a section that later fills up has to
  * open by itself — a stored set of folded keys could not express that, which is
  * why `foldVar` holds overrides instead.
  */
class FoldSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit = TestFixture.resetState()

  /** A fresh element per call: Laminar forbids mounting one instance twice. */
  private def body: HtmlElement = div("body")

  private def clickIn(root: dom.Element, selector: String): Unit =
    Option(root.querySelector(selector)) match
      case Some(el) => el.asInstanceOf[dom.html.Element].click()
      case None     => fail(s"no element matched '$selector'")

  private def folded(root: dom.Element): Boolean =
    Option(root.querySelector(".section-body")).map(_.classList.contains("folded"))
      .getOrElse(fail("no .section-body"))

  describe("the content-dependent default"):

    it("opens a populated section"):
      withMounted(CreateForms.section("k/populated", "Conditions", Inspector.Empty, rows = 3)(body)): root =>
        folded(root) shouldBe false

    it("collapses an empty section"):
      withMounted(CreateForms.section("k/empty", "Conditions", Inspector.Empty, rows = 0)(body)): root =>
        folded(root) shouldBe true

    // The reason `foldVar` stores overrides rather than folded keys: a section
    // that was empty and has since been filled must open on its own.
    it("re-opens a section that has since been populated"):
      withMounted(CreateForms.section("k/grow", "X", Inspector.Empty, rows = 0)(body)): root =>
        folded(root) shouldBe true
      AppState.foldVar.now().get("k/grow") shouldBe None   // nothing was recorded
      withMounted(CreateForms.section("k/grow", "X", Inspector.Empty, rows = 2)(body)): root =>
        folded(root) shouldBe false

    it("keeps an explicit choice against the default"):
      // Collapse a populated section by hand...
      withMounted(CreateForms.section("k/explicit", "X", Inspector.Empty, rows = 2)(body)): root =>
        clickIn(root, ".fold-toggle")
        folded(root) shouldBe true
      AppState.foldVar.now().get("k/explicit") shouldBe Some(true)
      // ...and it stays collapsed on the next render, default notwithstanding.
      withMounted(CreateForms.section("k/explicit", "X", Inspector.Empty, rows = 2)(body)): root =>
        folded(root) shouldBe true

    it("expanding an empty section is remembered too"):
      withMounted(CreateForms.section("k/openEmpty", "X", Inspector.Empty, rows = 0)(body)): root =>
        clickIn(root, ".fold-toggle")
        folded(root) shouldBe false
      AppState.foldVar.now().get("k/openEmpty") shouldBe Some(false)

  describe("the header"):

    // Collapsing empty sections by default only helps if you can still see that
    // they are empty — otherwise a collapsed section looks like a hidden one.
    it("states how much a section holds, collapsed or not"):
      withMounted(CreateForms.section("k/count", "Conditions", Inspector.Empty, rows = 4)(body)): root =>
        root.textOf(".section-count") shouldBe "4"
      withMounted(CreateForms.section("k/count0", "Conditions", Inspector.Empty, rows = 0)(body)): root =>
        root.textOf(".section-count") shouldBe "empty"

    it("keeps a folded body mounted so its state survives"):
      withMounted(CreateForms.section("k/mounted", "X", Inspector.Empty, rows = 1)(div("inner-content"))): root =>
        clickIn(root, ".fold-toggle")
        folded(root) shouldBe true
        root.textContent should include("inner-content")

  describe("sections in a real workspace"):

    it("folds one section of the unit workspace without touching the others"):
      withMounted(UnitDetail.render("cell1", plainUnit, hierarchy)): root =>
        val before = root.findAll(".section-body").map(_.classList.contains("folded"))
        before.size should be >= 2
        clickIn(root, ".section-title .fold-toggle")
        val after = root.findAll(".section-body").map(_.classList.contains("folded"))
        withClue(s"before=$before after=$after: "):
          before.zip(after).count { case (b, a) => b != a } shouldBe 1
