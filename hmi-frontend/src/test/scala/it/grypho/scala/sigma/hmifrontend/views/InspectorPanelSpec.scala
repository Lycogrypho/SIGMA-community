package it.grypho.scala.sigma.hmifrontend.views

import it.grypho.scala.sigma.hmicore.{CmNode, CmTextFieldNode, CmTypeFieldNode, CmTypeNode, Sentinels}
import it.grypho.scala.sigma.hmifrontend.{AppState, ConfirmStub, FetchStub, Inspector, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M30.4 / M30.5 — the inspector column.
  *
  * The behaviour worth pinning is positional. The CM config panel used to render
  * inside the CM table, so opening it displaced everything below; the column is
  * always mounted so that opening and closing an inspector changes nothing about
  * the workspace's geometry. That last property is asserted in the browser suite
  * (`LayoutE2ESpec`) where there is a layout engine — jsdom has none.
  */
class InspectorPanelSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit =
    TestFixture.resetState()
    FetchStub.install()

  override def afterEach(): Unit =
    FetchStub.uninstall()
    ConfirmStub.uninstall()

  private def clickIn(root: dom.Element, selector: String): Unit =
    Option(root.querySelector(selector)) match
      case Some(el) => el.asInstanceOf[dom.html.Element].click()
      case None     => fail(s"no element matched '$selector'")

  describe("the inspector column"):

    it("shows a hint rather than collapsing when nothing is selected"):
      AppState.inspectorVar.set(Inspector.Empty)
      withMounted(InspectorPanel.render): root =>
        root.has(".inspector")       shouldBe true
        root.has(".inspector-empty") shouldBe true

    it("shows the CM's config fields when a CM is inspected"):
      AppState.inspectorVar.set(Inspector.Cm("cell1", "U-01", "arbiter", "LT-01"))
      withMounted(InspectorPanel.render): root =>
        root.textOf(".inspector-title") shouldBe "LT-01"
        val text = root.textContent
        text should include("Config_H")
        text should include("Config_L")

    it("closes on the header's ✕"):
      AppState.inspectorVar.set(Inspector.Cm("cell1", "U-01", "arbiter", "LT-01"))
      withMounted(InspectorPanel.render): root =>
        clickIn(root, ".inspector-head .btn-icon")
        AppState.inspectorVar.now() shouldBe Inspector.Empty
        root.has(".inspector-empty") shouldBe true

    // A CM can disappear under an open inspector — deleted, or its EM renamed.
    // Editing fields for a tag that no longer exists would post mutations that
    // fail, so the panel has to notice rather than render a stale form.
    it("reports a CM that no longer exists instead of showing a stale form"):
      AppState.inspectorVar.set(Inspector.Cm("cell1", "U-01", "arbiter", "NO-SUCH-TAG"))
      withMounted(InspectorPanel.render): root =>
        root.textContent should include("no longer available")
        root.has(".config-table") shouldBe false

    it("reports a CM whose EM is gone"):
      AppState.inspectorVar.set(Inspector.Cm("cell1", "U-01", "ghost-em", "LT-01"))
      withMounted(InspectorPanel.render): root =>
        root.textContent should include("no longer available")

    // XV-01 is a DO with no config schema, so it must not be inspectable —
    // matching EmDetail, which only renders ⚙ when configSchema is non-empty.
    it("treats a CM without a config schema as unavailable"):
      AppState.inspectorVar.set(Inspector.Cm("cell1", "U-01", "arbiter", "XV-01"))
      withMounted(InspectorPanel.render): root =>
        root.has(".config-table") shouldBe false

  // SIGMA F_0010 — a text field is a choice among what it may name, so no free text reaches validation.
  describe("text configuration (SIGMA F_0010)"):

    val counter = CmNode("DO", Vector("CT-01"), "counter", configText = Vector(
      CmTextFieldNode("Config_SourceTag", Vector("LT-01", "FT-02"), required = false, current = Some("GONE-01")),
      CmTextFieldNode("Config_TriggerState", Vector("Idle", "Feeding"), required = true)))
    def withCounter(): Unit =
      AppState.hierVar.set(Some(hierarchy.copy(cells = hierarchy.cells.map(c => c.copy(units = c.units.map(u =>
        if u.id == "U-01" then u.copy(ems = Vector(arbiter.copy(cms = arbiter.cms :+ counter))) else u))))))
      AppState.inspectorVar.set(Inspector.Cm("cell1", "U-01", "arbiter", "CT-01"))

    def selects(root: dom.Element) = root.findAll(".config-text-input").map(_.asInstanceOf[dom.html.Select])
    def choose(s: dom.html.Select, v: String): Unit =
      s.value = v
      s.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))

    it("inspects a module with only text fields, offering its options and keeping a dangling name visible"):
      withCounter()
      withMounted(InspectorPanel.render): root =>
        root.has(".config-text-table") shouldBe true
        val Seq(source, trigger) = selects(root): @unchecked
        source.value shouldBe "GONE-01"
        source.options.toSeq.map(_.value) shouldBe Seq("", "GONE-01", "LT-01", "FT-02")
        trigger.options.toSeq.map(_.value) shouldBe Seq("", "Idle", "Feeding")
        root.textContent should include("required")

    it("sets a field on a choice and clears an optional one on the blank"):
      withCounter()
      withMounted(InspectorPanel.render): root =>
        val Seq(source, trigger) = selects(root): @unchecked
        FetchStub.clear()
        choose(trigger, "Feeding")
        choose(source, "")
        val calls = FetchStub.calls.filterNot(_.method == "GET")
        calls.map(c => c.method -> c.url.endsWith("/api/project/cm/config/text")) shouldBe Seq("PUT" -> true, "DELETE" -> true)
        calls.head.body.getOrElse("") should include("Feeding")
        calls(1).body.getOrElse("") should include("Config_SourceTag")

  // SIGMA F_0010 — an accumulator is refused without its trigger or source, so the add form asks for it.
  describe("adding an accumulator (SIGMA F_0010)"):

    it("offers the type's reference as a choice of what it may name, and posts it"):
      AppState.hierVar.set(Some(hierarchy.copy(cmTypes = Vector(CmTypeNode("DO"),
        CmTypeNode("RunHour", Vector(CmTypeFieldNode("Config_TriggerState", "state"))),
        CmTypeNode("Totalizer", Vector(CmTypeFieldNode("Config_SourceTag", "module", Vector("AI"))))))))
      AppState.inspectorVar.set(Inspector.NewCm("cell1", "U-01", "arbiter"))
      withMounted(InspectorPanel.render): root =>
        def choose(s: dom.html.Select, v: String): Unit =
          s.value = v
          s.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
        root.has(".cm-text-choice") shouldBe false
        val kind = root.findAll("select.form-input").head.asInstanceOf[dom.html.Select]
        choose(kind, "Totalizer")
        root.findAll(".cm-text-choice option").map(_.textContent) shouldBe Seq("—", "LT-01")
        choose(kind, "RunHour")
        val trigger = root.findAll(".cm-text-choice").head.asInstanceOf[dom.html.Select]
        trigger.options.toSeq.map(_.value) shouldBe Seq("", "Idle", "Feeding")
        choose(trigger, "Feeding")
        val tag = root.findAll(".form-input").collectFirst {
          case e if e.getAttribute("type") == "text" => e.asInstanceOf[dom.html.Input]
        }.getOrElse(fail("no text input"))
        tag.value = "RH-01"
        tag.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))
        FetchStub.clear()
        root.findAll(".form-actions .btn").find(_.textContent == "Add CM")
          .getOrElse(fail("no submit")).asInstanceOf[dom.html.Element].click()
        val body = FetchStub.calls.filterNot(_.method == "GET").headOption.flatMap(_.body).getOrElse("")
        body should include("RunHour")
        body should include("\"Config_TriggerState\":\"Feeding\"")

  // M30.6. The complaint was that a unit page showing three EMs rendered thirteen
  // create-forms at once, and empty bordered inputs draw the eye harder than
  // filled data. The forms now live here, opened by a section's (+).
  describe("create-forms in the inspector (M30.6)"):

    it("renders each form kind with a labelled field per input"):
      val cases = Seq(
        Inspector.NewCm("cell1", "U-01", "arbiter")           -> "Tag",
        Inspector.NewParam("cell1", "U-01", "arbiter")        -> "Min",
        Inspector.NewInnerEm("cell1", "U-01", "arbiter")      -> "Role",
        Inspector.NewEm("cell1", "U-01")                      -> "From class",
        Inspector.NewCondition("cell1", "U-01")               -> "Kind",
        Inspector.NewTimer("cell1", "U-01", "Fill")           -> "Kind",
        Inspector.NewTransition("cell1", "U-01", "Fill", "execute") -> "When",
        Inspector.NewClassCondition("MixTank")                -> "Kind",
        Inspector.NewClassEmSlot("MixTank")                   -> "EM class",
        Inspector.NewCellClassUnitSlot("Line")                -> "Unit class"
      )
      for (insp, expectedLabel) <- cases do
        AppState.inspectorVar.set(insp)
        withClue(s"$insp: "):
          withMounted(InspectorPanel.render): root =>
            root.has(".create-panel") shouldBe true
            root.findAll(".form-label").map(_.textContent) should contain(expectedLabel)

    it("closes on Cancel without posting anything"):
      AppState.inspectorVar.set(Inspector.NewCm("cell1", "U-01", "arbiter"))
      withMounted(InspectorPanel.render): root =>
        FetchStub.clear()
        root.findAll(".form-actions .btn").find(_.textContent == "Cancel")
          .getOrElse(fail("no Cancel")).asInstanceOf[dom.html.Element].click()
        AppState.inspectorVar.now() shouldBe Inspector.Empty
        FetchStub.calls.filterNot(_.method == "GET") shouldBe empty

    it("posts the typed values when submitted"):
      AppState.inspectorVar.set(Inspector.NewCm("cell1", "U-01", "arbiter"))
      withMounted(InspectorPanel.render): root =>
        val tag = root.findAll(".form-input").collectFirst {
          case e if e.getAttribute("type") == "text" => e.asInstanceOf[dom.html.Input]
        }.getOrElse(fail("no text input"))
        tag.value = "XV-99"
        tag.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))
        FetchStub.clear()
        root.findAll(".form-actions .btn").find(_.textContent == "Add CM")
          .getOrElse(fail("no submit")).asInstanceOf[dom.html.Element].click()

        val posts = FetchStub.calls.filterNot(_.method == "GET")
        posts should not be empty
        posts.head.body.getOrElse("") should include("XV-99")

    // A blank required field must not post — the inline forms enforced this and
    // the behaviour has to survive the move.
    it("posts nothing when the required field is blank"):
      AppState.inspectorVar.set(Inspector.NewCm("cell1", "U-01", "arbiter"))
      withMounted(InspectorPanel.render): root =>
        FetchStub.clear()
        root.findAll(".form-actions .btn").find(_.textContent == "Add CM")
          .getOrElse(fail("no submit")).asInstanceOf[dom.html.Element].click()
        FetchStub.calls.filterNot(_.method == "GET") shouldBe empty

    // The condition form is the one that branches eleven ways, and it used to be
    // duplicated between UnitDetail and ClassDetail. One body now serves both.
    it("varies the condition form's payload fields by kind"):
      AppState.inspectorVar.set(Inspector.NewCondition("cell1", "U-01"))
      withMounted(InspectorPanel.render): root =>
        def labels = root.findAll(".form-label").map(_.textContent)
        labels should contain("Period (ms)")            // Clock, the default
        val kind = root.findAll(".form-input").collectFirst {
          case e if e.tagName.toLowerCase == "select" => e.asInstanceOf[dom.html.Select]
        }.getOrElse(fail("no kind select"))
        kind.value = "Status"
        kind.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
        labels should contain("Tag")
        labels should not contain "Period (ms)"

  // M32.3. `AlwaysTrue` has been honoured by the runtime and all three generators
  // since SIGMA §1.9, and until now the HMI could not author it: an unconditional arc
  // was expressible in the DSL and not in the editor.
  describe("condition sentinels in the transition form (M32.3)"):

    it("offers 'always' and 'never' alongside the catalog"):
      AppState.inspectorVar.set(Inspector.NewTransition("cell1", "U-01", "Fill", "execute"))
      withMounted(InspectorPanel.render): root =>
        val whenSelect = root.querySelector(".create-panel select").asInstanceOf[dom.html.Select]
        val labels = root.findAll(".create-panel select option").map(_.textContent)
        labels should contain("always")
        labels should contain("never")
        labels should contain("levelHigh")   // a real catalog entry, still there

    it("authors the sentinel's wire name, not its label"):
      AppState.inspectorVar.set(Inspector.NewTransition("cell1", "U-01", "Fill", "execute"))
      withMounted(InspectorPanel.render): root =>
        val opts = root.findAll(".create-panel select option")
        opts.find(_.textContent == "always").map(_.getAttribute("value")) shouldBe
          Some(Sentinels.AlwaysTrue)
        opts.find(_.textContent == "never").map(_.getAttribute("value")) shouldBe
          Some(Sentinels.AlwaysFalse)

    // Before this, the form refused to render at all without a catalog entry —
    // so the first transition of a new unit could not be authored.
    it("renders for a unit with no conditions at all"):
      val bare = plainUnit.copy(conditions = Vector.empty)
      AppState.hierVar.set(Some(hierarchy.copy(cells = Vector(
        hierarchy.cells.head.copy(units = Vector(bare))
      ))))
      AppState.inspectorVar.set(Inspector.NewTransition("cell1", "U-01", "Fill", "execute"))
      withMounted(InspectorPanel.render): root =>
        root.has(".create-panel") shouldBe true
        root.findAll(".create-panel select option").map(_.textContent) should contain("always")

  describe("editing from the inspector"):

    it("posts a config change on blur"):
      AppState.inspectorVar.set(Inspector.Cm("cell1", "U-01", "arbiter", "LT-01"))
      withMounted(InspectorPanel.render): root =>
        val input = root.querySelector(".config-num-input").asInstanceOf[dom.html.Input]
        input.value = "91"
        input.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))
        FetchStub.clear()
        input.dispatchEvent(new dom.Event("blur", new dom.EventInit { bubbles = true }))

        val posts = FetchStub.calls.filterNot(_.method == "GET")
        posts should not be empty
        posts.head.url should include("/api/project/cm/config")
        posts.head.body.getOrElse("") should include("91")

  // SIGMA F_0014 — a parameter's kind decides the fields the form shows and what it sends.
  describe("adding a parameter of each kind (SIGMA F_0014)"):

    def addWith(kind: String, start: dom.Element => Unit): String =
      AppState.inspectorVar.set(Inspector.NewParam("cell1", "U-01", "arbiter"))
      withMounted(InspectorPanel.render): root =>
        val kindSel = root.findAll("select.form-input").head.asInstanceOf[dom.html.Select]
        kindSel.value = kind
        kindSel.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
        val name = root.findAll(".form-input").collectFirst {
          case e if e.getAttribute("type") == "text" => e.asInstanceOf[dom.html.Input]
        }.getOrElse(fail("no text input"))
        name.value = "p"
        name.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))
        start(root)
        FetchStub.clear()
        root.findAll(".form-actions .btn").find(_.textContent == "Add parameter")
          .getOrElse(fail("no submit")).asInstanceOf[dom.html.Element].click()
        FetchStub.callsTo("/api/project/parameter").head.body.getOrElse("")

    it("shows a Bool an off/on start and no range, and sends its kind and start"):
      val body = addWith("Bool", root =>
        root.findAll(".form-label").map(_.textContent) should not contain "Min"
        val on = root.findAll("select.form-input").last.asInstanceOf[dom.html.Select]
        on.value = "on"
        on.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true })))
      body should (include("\"paramKind\":\"Bool\"") and include("\"initial\":1"))

    it("shows a Str a text start, and sends it as text"):
      val body = addWith("Str", root =>
        val start = root.findAll("input.form-input").filter(_.getAttribute("placeholder") == "optional text")
          .head.asInstanceOf[dom.html.Input]
        start.value = "Lager"
        start.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true })))
      body should (include("\"paramKind\":\"Str\"") and include("\"initialText\":\"Lager\""))

  // SIGMA F_0050 — the add forms and the CM configuration reach a bound module's class too, and
  // used to do so without the question EmDetail asks.
  describe("edits from the inspector on a class-bound module (SIGMA F_0050)"):

    it("asks before adding a parameter, and posts nothing when declined"):
      AppState.hierVar.set(Some(boundEmHierarchy))
      ConfirmStub.install(answer = false)
      AppState.inspectorVar.set(Inspector.NewParam("cell1", "U-01", "arbiter"))
      withMounted(InspectorPanel.render): root =>
        val name = root.findAll(".form-input").collectFirst {
          case e if e.getAttribute("type") == "text" => e.asInstanceOf[dom.html.Input]
        }.getOrElse(fail("no text input"))
        name.value = "Dwell"
        name.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))
        FetchStub.clear()
        root.findAll(".form-actions .btn").find(_.textContent == "Add parameter")
          .getOrElse(fail("no submit")).asInstanceOf[dom.html.Element].click()
        ConfirmStub.asked.mkString should include("The parameter 'Dwell'")
        FetchStub.calls.filterNot(_.method == "GET") shouldBe empty

    it("asks before a configuration change, and restores the field when declined"):
      AppState.hierVar.set(Some(boundEmHierarchy))
      ConfirmStub.install(answer = false)
      AppState.inspectorVar.set(Inspector.Cm("cell1", "U-01", "arbiter", "LT-01"))
      withMounted(InspectorPanel.render): root =>
        val input  = root.querySelector(".config-num-input").asInstanceOf[dom.html.Input]
        val before = input.value
        input.value = "91"
        input.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))
        FetchStub.clear()
        input.dispatchEvent(new dom.Event("blur", new dom.EventInit { bubbles = true }))
        ConfirmStub.asked.mkString should include("The configuration of 'LT-01'")
        FetchStub.calls.filterNot(_.method == "GET") shouldBe empty
        input.value shouldBe before

  // SIGMA F_0026 — editing a condition opens the form that creates one, seeded. The seeding is
  // where this can go wrong quietly: a field left at its create-time default would silently
  // overwrite the stored value on save, which is worse than not offering the edit at all.
  describe("editing a condition (SIGMA F_0026)"):

    it("opens the form seeded with the entry's name, kind and values"):
      // `levelHigh` is an OverThreshold on LT-01 at 90.0 in the fixture.
      AppState.inspectorVar.set(Inspector.EditCondition("cell1", "U-01", "levelHigh"))
      withMounted(InspectorPanel.render): root =>
        val inputs = root.querySelectorAll("input").toVector.map(_.asInstanceOf[dom.html.Input])
        inputs.map(_.value) should contain("levelHigh")
        inputs.map(_.value) should contain("LT-01")
        inputs.map(_.value) should contain("90")
        root.querySelector("select").asInstanceOf[dom.html.Select].value shouldBe "OverThreshold"

    it("shows the name read-only, because it is the key the update looks up"):
      AppState.inspectorVar.set(Inspector.EditCondition("cell1", "U-01", "levelHigh"))
      withMounted(InspectorPanel.render): root =>
        val name = root.querySelectorAll("input").toVector
          .map(_.asInstanceOf[dom.html.Input]).find(_.value == "levelHigh")
          .getOrElse(fail("no name input"))
        name.disabled shouldBe true

    it("submits a PUT to the update route, carrying the unchanged name"):
      AppState.inspectorVar.set(Inspector.EditCondition("cell1", "U-01", "levelHigh"))
      withMounted(InspectorPanel.render): root =>
        FetchStub.clear()
        clickIn(root, ".btn-add")
        val puts = FetchStub.calls.filter(_.method == "PUT")
        puts should not be empty
        puts.head.url should include("/api/project/condition")
        puts.head.body.getOrElse("") should include("levelHigh")

    it("labels the action Save rather than Add"):
      AppState.inspectorVar.set(Inspector.EditCondition("cell1", "U-01", "levelHigh"))
      withMounted(InspectorPanel.render): root =>
        root.querySelector(".btn-add").textContent should include("Save")

    it("reports a condition that no longer exists instead of opening an empty form"):
      AppState.inspectorVar.set(Inspector.EditCondition("cell1", "U-01", "gone"))
      withMounted(InspectorPanel.render): root =>
        root.textContent should include("gone")
        root.querySelector(".btn-add") shouldBe null

    it("edits a unit class's condition through the class route"):
      AppState.inspectorVar.set(Inspector.EditClassCondition("MixTank", "levelHigh"))
      withMounted(InspectorPanel.render): root =>
        FetchStub.clear()
        clickIn(root, ".btn-add")
        val puts = FetchStub.calls.filter(_.method == "PUT")
        puts should not be empty
        puts.head.url should include("/api/project/class/condition")
