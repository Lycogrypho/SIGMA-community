package it.grypho.scala.sigma.hmifrontend.views

import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.{AppState, ConfirmStub, FetchStub, Inspector, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import upickle.default.read

/** SIGMA F_0095 — a `CM_AC` in the HMI: its configuration in the inspector, the form that adds one,
  * and the ACAs in the navigator. */
class AcEditorSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  import AcEditorSpec.*

  override def beforeEach(): Unit =
    TestFixture.resetState()
    AppState.hierVar.set(Some(withAc))
    FetchStub.install()

  override def afterEach(): Unit =
    FetchStub.uninstall()
    ConfirmStub.uninstall()

  private def inspectAc(): Unit = AppState.inspectorVar.set(Inspector.Cm("cell1", "U-01", "arbiter", "AC-01"))

  /** The control after the label `caption` in `card`. */
  private def fieldOf(card: dom.Element, caption: String): dom.html.Element =
    val labels = card.findAll(".form-label")
    labels.find(_.textContent == caption).map(_.nextElementSibling.asInstanceOf[dom.html.Element])
      .getOrElse(fail(s"no field '$caption' among ${labels.map(_.textContent).mkString(", ")}"))

  private def typeInto(el: dom.html.Element, v: String): Unit =
    el.asInstanceOf[dom.html.Input].value = v
    el.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))

  private def choose(el: dom.html.Element, v: String): Unit =
    el.asInstanceOf[dom.html.Select].value = v
    el.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))

  private def optionsOf(el: dom.html.Element): Seq[String] = el.asInstanceOf[dom.html.Select].options.toSeq.map(_.value)

  private def click(root: dom.Element, text: String): Unit =
    root.findAll("button").find(_.textContent == text).getOrElse(fail(s"no button '$text'"))
      .asInstanceOf[dom.html.Element].click()

  private def mutations = FetchStub.calls.filterNot(_.method == "GET")

  describe("the inspector"):

    it("shows the identity and each member, offering only the unit's AIs and AOs and the contract's roles"):
      inspectAc()
      withMounted(InspectorPanel.render): root =>
        root.textOf(".ac-identity") shouldBe s"Identity ${config.identity}"
        root.findAll(".ac-section").map(_.firstElementChild.textContent) shouldBe
          Seq("Inputs (1/5)", "Controlled variables (1/5)", "Outputs (1/5)", "Parameters (1)")
        val Seq(head, input, cv, output, param) = root.findAll(".ac-member"): @unchecked
        fieldOf(head, "ACA").asInstanceOf[dom.html.Select].value shouldBe "edge-1"
        fieldOf(input, "Reads").asInstanceOf[dom.html.Select].options.toSeq.map(_.value) shouldBe Seq("LT-01")
        fieldOf(input, "Role").asInstanceOf[dom.html.Select].options.toSeq.map(_.value) shouldBe Seq("measured", "disturbance")
        fieldOf(cv, "Combines").asInstanceOf[dom.html.Input].value shouldBe "L=1"
        fieldOf(cv, "Role").asInstanceOf[dom.html.Select].value shouldBe "upper"
        // SIGMA F_0104 — a learning limit per side; an upper CV's on its upper side.
        fieldOf(cv, "Learning limit, lower").asInstanceOf[dom.html.Input].value shouldBe ""
        fieldOf(cv, "Learning limit, upper").asInstanceOf[dom.html.Input].value shouldBe "0.5"
        fieldOf(output, "Drives").asInstanceOf[dom.html.Select].options.toSeq.map(_.value) shouldBe Seq("SC-01")
        fieldOf(param, "Value").asInstanceOf[dom.html.Input].value shouldBe "20"

    it("picks the kind among AIACE's and the parameters among its engineered and tuned ones (step 1)"):
      inspectAc()
      withMounted(InspectorPanel.render): root =>
        val Seq(head, _, _, _, param) = root.findAll(".ac-member"): @unchecked
        optionsOf(fieldOf(head, "Kind")) shouldBe Seq("mpc", "pid")
        fieldOf(head, "Kind").asInstanceOf[dom.html.Select].value shouldBe "mpc"
        // `bias` is learnt, so never offered; `w_<cv>` named for the CV.
        optionsOf(fieldOf(param, "Name")) shouldBe Seq("design", "np", "w_Lv")
        root.findAll(".ac-section button").last.asInstanceOf[dom.html.Element].click()
        val added = root.findAll(".ac-member").last
        fieldOf(added, "Name").asInstanceOf[dom.html.Select].value shouldBe "design"
        fieldOf(added, "Value").getAttribute("placeholder") shouldBe "a | b | c (default a)"
        fieldOf(added, "Value").getAttribute("title") shouldBe "the design"

    it("saves the whole draft at once, with the identity it was given"):
      inspectAc()
      withMounted(InspectorPanel.render): root =>
        choose(fieldOf(root.findAll(".ac-member").head, "Kind"), "pid")
        val Seq(head, _, cv, _, param) = root.findAll(".ac-member"): @unchecked
        fieldOf(head, "Kind version").asInstanceOf[dom.html.Input].value shouldBe "2"
        typeInto(fieldOf(cv, "Combines"), "L=2, L2=-1")
        typeInto(fieldOf(param, "Value"), "fast")
        FetchStub.clear()
        click(root, "Save")
        val Seq(put) = mutations: @unchecked
        (put.method, put.url.endsWith("/api/project/cm/ac")) shouldBe ("PUT", true)
        read[SetAdvancedControllerRequest](put.body.getOrElse("")) shouldBe SetAdvancedControllerRequest(
          "cell1", "U-01", "arbiter", "AC-01", config.copy(kind = "pid", kindVersion = 2,
            cvs = Vector(config.cvs.head.copy(terms = Map("L" -> 2.0, "L2" -> -1.0))),
            parameters = Vector(AcParamNode("np", text = Some("fast")))))

    // SIGMA F_0158 - the kind's `hypothesis` key says whether the field is offered, and how.
    it("offers a hypothesis where the kind takes one, and saves it"):
      val optional = "Hypothesis (optional): a file beside the ACA's configuration"
      AppState.hierVar.set(Some(withAc.copy(acContract = contract.copy(kinds = kinds.map(k =>
        if k.id == "mpc" then k.copy(hypothesis = "optional") else k)))))
      inspectAc()
      withMounted(InspectorPanel.render): root =>
        val head = root.findAll(".ac-member").head
        typeInto(fieldOf(head, optional), " plant.json ")
        FetchStub.clear()
        click(root, "Save")
        read[SetAdvancedControllerRequest](mutations.head.body.getOrElse("")).config.hypothesis shouldBe Some("plant.json")
      AppState.hierVar.set(Some(withAc))
      inspectAc()
      withMounted(InspectorPanel.render): root =>
        root.findAll(".ac-member").head.findAll(".form-label").map(_.textContent).filter(_.startsWith("Hypothesis")) shouldBe empty

    it("refuses to save a number that does not read, and says which"):
      inspectAc()
      withMounted(InspectorPanel.render): root =>
        val Seq(head, _, cv, _, _) = root.findAll(".ac-member"): @unchecked
        typeInto(fieldOf(head, "Sample time (s)"), "fast")
        FetchStub.clear()
        click(root, "Save")
        mutations shouldBe empty
        AppState.errorVar.now() shouldBe Some("ts: 'fast' does not read")
        typeInto(fieldOf(head, "Sample time (s)"), "0.5")
        typeInto(fieldOf(cv, "Combines"), "L")
        click(root, "Save")
        mutations shouldBe empty
        AppState.errorVar.now() shouldBe Some("CV 0 terms: 'L' does not read")

    it("adds and removes a member, and offers no more than the contract's capacity"):
      AppState.hierVar.set(Some(withAc.copy(acContract = contract.copy(capacity = 2))))
      inspectAc()
      withMounted(InspectorPanel.render): root =>
        root.findAll(".ac-section button").map(_.getAttribute("title")) shouldBe
          Seq("Add input", "Add CV", "Add output", "Add parameter")
        root.findAll(".ac-section button").head.asInstanceOf[dom.html.Element].click()
        root.findAll(".ac-section").head.firstElementChild.textContent shouldBe "Inputs (2/2)"
        root.findAll(".ac-section button").map(_.getAttribute("title")) should not contain "Add input"
        root.findAll(".ac-remove").find(_.getAttribute("title") == "Remove CV 0")
          .getOrElse(fail("no remove")).asInstanceOf[dom.html.Element].click()
        FetchStub.clear()
        click(root, "Save")
        val body = read[SetAdvancedControllerRequest](mutations.head.body.getOrElse(""))
        body.config.inputs.map(_.source) shouldBe Vector("LT-01", "LT-01")
        body.config.cvs shouldBe empty

    it("asks before editing a class-bound module's configuration, which is its class's"):
      AppState.hierVar.set(Some(withAc.copy(
        cells = withAc.cells.map(c => c.copy(units = c.units.map(u =>
          if u.id == "U-01" then u.copy(ems = u.ems.map(_.copy(classRef = Some("Feeder")))) else u))),
        classes = catalog.copy(emClasses = catalog.emClasses.map(ec =>
          if ec.name == "Feeder" then ec.copy(instanceCount = 2) else ec)))))
      ConfirmStub.install(false)
      inspectAc()
      withMounted(InspectorPanel.render): root =>
        FetchStub.clear()
        click(root, "Save")
        ConfirmStub.asked should have size 1
        mutations shouldBe empty

  describe("adding a CM_AC"):

    it("asks for its kind, ACA and the output it drives, and posts them to its own route"):
      AppState.inspectorVar.set(Inspector.NewCm("cell1", "U-01", "arbiter"))
      withMounted(InspectorPanel.render): root =>
        val kind = root.findAll("select.form-input").head.asInstanceOf[dom.html.Select]
        kind.value = "AC"
        kind.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
        val form = root.querySelector(".create-panel")
        optionsOf(fieldOf(form, "Controller kind")) shouldBe Seq("mpc", "pid")
        fieldOf(form, "Controller kind").asInstanceOf[dom.html.Select].value shouldBe "mpc"
        typeInto(fieldOf(form, "Output alias"), "S")
        typeInto(fieldOf(form, "Tag"), "AC-02")
        fieldOf(form, "Output drives").asInstanceOf[dom.html.Select].value shouldBe "SC-01"
        FetchStub.clear()
        click(root, "Add CM")
        val Seq(post) = mutations: @unchecked
        (post.method, post.url.endsWith("/api/project/cm/ac")) shouldBe ("POST", true)
        read[AddAdvancedControllerRequest](post.body.getOrElse("")) shouldBe AddAdvancedControllerRequest(
          "cell1", "U-01", "arbiter", "AC-02", "", AcConfigNode(kind = "mpc", aca = "edge-1",
            outputs = Vector(AcOutputNode("S", "SC-01"))))

    it("says when there is no ACA to run it"):
      AppState.hierVar.set(Some(withAc.copy(acas = Vector.empty)))
      AppState.inspectorVar.set(Inspector.NewCm("cell1", "U-01", "arbiter"))
      withMounted(InspectorPanel.render): root =>
        val kind = root.findAll("select.form-input").head.asInstanceOf[dom.html.Select]
        kind.value = "AC"
        kind.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
        root.textContent should include("Declare an ACA first")

  describe("the ACAs in the navigator"):

    it("lists each with its description and how many controllers it runs, and removes one"):
      AppState.hierVar.set(Some(withAc.copy(acas = Vector(
        AcaNode("edge-1", "skid PC", Vector("cell1/U-01/arbiter/AC-01")), AcaNode("edge-2")))))
      ConfirmStub.install(true)
      withMounted(TreePanel.render): root =>
        val rows = root.findAll(".aca-row .tree-unit-label").map(_.textContent)
        rows shouldBe Seq("edge-1 · skid PC (1)", "edge-2 (0)")
        FetchStub.clear()
        root.findAll(".aca-row .btn-del").last.asInstanceOf[dom.html.Element].click()
        val Seq(del) = mutations: @unchecked
        (del.method, del.url.endsWith("/api/project/aca"), del.body.getOrElse("")) shouldBe
          ("DELETE", true, """{"name":"edge-2"}""")

    it("says when there is none"):
      AppState.hierVar.set(Some(withAc.copy(acas = Vector.empty)))
      withMounted(TreePanel.render): root =>
        root.textContent should include("None: no advanced controller runs.")

object AcEditorSpec:

  /** Two kinds shaped as the server sends AIACE's; `pid` at version 2 to show the version follows
    * the kind, a learnt `bias` (none in kinds.json 1.0) to show it is never offered. */
  val kinds: Vector[AcKindNode] = Vector(
    AcKindNode("mpc", "Model predictive control", 1, Some(1.0), Vector("measured"), Vector("setpoint", "upper", "lower", "within"),
      Vector(
        AcParamSpecNode("design", "kind", "engineered", "choice", options = Vector("a", "b", "c"), default = "a", description = "the design"),
        AcParamSpecNode("np", "kind", "tuned", "integer", min = Some(1), max = Some(200), default = "20"),
        AcParamSpecNode("w_<cv>", "cv", "tuned", "real", min = Some(0), max = Some(1000), default = "1"),
        AcParamSpecNode("bias", "kind", "learnt", "real"))),
    AcKindNode("pid", "PID", 2, Some(0.1), Vector("measured"), Vector("setpoint")))

  val contract: AcContractNode = AcContractNode(5, "^[A-Za-z][A-Za-z0-9_]*$", Vector("measured", "disturbance"),
    Vector("setpoint", "upper", "lower", "within"), kinds)

  val config: AcConfigNode = AcConfigNode(
    identity = "7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57", kind = "mpc", aca = "edge-1",
    inputs   = Vector(AcInputNode("L", "LT-01", "%")),
    cvs      = Vector(AcCvNode("Lv", "%", Map("L" -> 1.0), "upper", learnUpper = Some(0.5))),
    outputs  = Vector(AcOutputNode("S", "SC-01", "%")),
    parameters = Vector(AcParamNode("np", number = Some(20))))

  val speed: CmNode = CmNode("AO", Vector("SC-01"), "Speed")
  val ac: CmNode    = CmNode("AC", Vector("AC-01"), "Level control", ac = Some(config))

  /** The fixture's `U-01` with an AO and a CM_AC beside its AI, one ACA, the AC type. */
  val withAc: HierarchyResponse = hierarchy.copy(
    cells = hierarchy.cells.map(c => c.copy(units = c.units.map(u =>
      if u.id == "U-01" then u.copy(ems = u.ems.map(e => e.copy(cms = e.cms ++ Vector(speed, ac)))) else u))),
    cmTypes = Vector(CmTypeNode("DO"), CmTypeNode("AC", advanced = true)),
    acas = Vector(AcaNode("edge-1")),
    acContract = contract)
