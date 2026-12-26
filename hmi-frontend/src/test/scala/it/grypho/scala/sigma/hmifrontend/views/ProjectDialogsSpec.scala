package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.{AppState, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M34.6 — the two dialogs, and the toolbar's dependence on project origin.
  *
  * What is worth pinning here is not that the markup renders but that the
  * *wording is derived*, not fixed. Both dialogs make a claim about what is
  * about to be written to disk — "creates `X/X.json`", "copies `a.json` as
  * `Y.json`", "converts `a.xml` to `Y.json`" — and a wrong claim in the one
  * dialog that can lose data is worse than no claim at all.
  */
class ProjectDialogsSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit = TestFixture.resetState()

  private def typeInto(root: dom.Element, selector: String, index: Int, text: String): Unit =
    val inputs = root.findAll(selector)
    inputs.length should be > index
    val el = inputs(index).asInstanceOf[dom.html.Input]
    el.value = text
    el.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))

  describe("the New Project dialog"):

    it("is absent until asked for"):
      withMounted(ProjectDialogs.render): root =>
        root.has(".modal-backdrop") shouldBe false

    it("says exactly what it will create, from the two fields"):
      ProjectDialogs.openNewProject()
      withMounted(ProjectDialogs.render): root =>
        root.has(".modal-backdrop") shouldBe true
        typeInto(root, ".dialog-input", 0, "ColdStore")
        typeInto(root, ".dialog-input", 1, "C:/projects")
        root.textOf(".dialog-preview") shouldBe "Creates C:/projects/ColdStore/ColdStore.json"

    it("refuses to create until both fields are filled"):
      ProjectDialogs.openNewProject()
      withMounted(ProjectDialogs.render): root =>
        def createBtn = root.findAll(".dialog-actions .btn-add").head.asInstanceOf[dom.html.Button]
        createBtn.disabled shouldBe true
        typeInto(root, ".dialog-input", 0, "ColdStore")
        createBtn.disabled shouldBe true          // still no destination
        typeInto(root, ".dialog-input", 1, "C:/projects")
        createBtn.disabled shouldBe false

    it("closes on Cancel without touching the project"):
      ProjectDialogs.openNewProject()
      withMounted(ProjectDialogs.render): root =>
        root.findAll(".dialog-actions .btn").head.asInstanceOf[dom.html.Element].click()
        root.has(".modal-backdrop") shouldBe false
      AppState.hierVar.now() shouldBe Some(TestFixture.hierarchy)

  /** A folder holding two adoptable files, one of each kind. */
  private val node = MissingModelNode(
    dir        = "C:/plants/ColdStore",
    expected   = "ColdStore.json",
    candidates = Vector("C:/plants/ColdStore/other.json", "C:/plants/ColdStore/legacy.xml")
  )

  describe("the missing-model dialog"):

    it("offers every candidate the folder holds, by file name"):
      ProjectDialogs.showMissingModel(node)
      withMounted(ProjectDialogs.render): root =>
        val opts = root.findAll("option").map(_.textContent)
        opts shouldBe Seq("other.json", "legacy.xml")

    // "Copy" is right for a .json and wrong for an .xml, which is decoded and
    // re-written. Saying the wrong one would misdescribe a write to disk.
    it("says 'copies' for a .json and 'converts' for an .xml"):
      ProjectDialogs.showMissingModel(node)
      withMounted(ProjectDialogs.render): root =>
        root.textOf(".dialog-preview") shouldBe "Copies other.json as ColdStore.json"
        val sel = root.querySelector("select").asInstanceOf[dom.html.Select]
        sel.value = "C:/plants/ColdStore/legacy.xml"
        sel.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
        root.textOf(".dialog-preview") shouldBe "Converts legacy.xml to ColdStore.json"

    it("names the file it would create, and still offers all three choices"):
      ProjectDialogs.showMissingModel(node)
      withMounted(ProjectDialogs.render): root =>
        root.textOf(".modal-title") shouldBe "No ColdStore.json in this folder"
        val labels = root.findAll(".dialog-actions button").map(_.textContent)
        labels shouldBe Seq("Cancel", "Create empty ColdStore.json", "Use selected file")

    // A folder with nothing to adopt still gets the other two answers, and must
    // not offer a "use selected file" over an empty list.
    it("drops the picker when there is nothing to adopt"):
      ProjectDialogs.showMissingModel(node.copy(candidates = Vector.empty))
      withMounted(ProjectDialogs.render): root =>
        root.has("select") shouldBe false
        root.findAll(".dialog-note").map(_.textContent) should contain(
          "The folder holds no .json or .xml project file.")

  describe("the origin banner"):

    it("is absent for a folder project"):
      AppState.originVar.set(Some(ProjectOriginNode("folder", "C:/plants/ColdStore", Some("C:/plants/ColdStore"))))
      withMounted(originBanner): root =>
        root.has(".origin-banner") shouldBe false

    it("shows for a new or imported project, with what to do about it"):
      AppState.originVar.set(Some(ProjectOriginNode("imported", "imported from legacy.json", None)))
      withMounted(originBanner): root =>
        root.textOf(".origin-banner") should include("legacy.json")
        root.textOf(".origin-hint") shouldBe "Save to create a project folder."

  /** The banner as `App` mounts it. Duplicated rather than exported from `App`,
    * which is the composition root and takes no arguments — one small copy is
    * cheaper than opening it up for a test. */
  private def originBanner: HtmlElement =
    div(
      child.maybe <-- AppState.originVar.signal.map(_.filter(_.needsDestination).map(o =>
        div(cls := "origin-banner",
          span(o.describe),
          span(cls := "origin-hint", "Save to create a project folder.")
        )
      ))
    )
