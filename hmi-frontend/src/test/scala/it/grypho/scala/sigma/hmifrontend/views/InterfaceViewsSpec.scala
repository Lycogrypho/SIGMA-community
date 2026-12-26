package it.grypho.scala.sigma.hmifrontend.views

import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.{AppState, FetchStub, Inspector, Selection, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalajs.dom
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0056 — the Interfaces region, the controller inspector, and the interface inspector
  * with its member tree; SIGMA F_0062 — a unit class's interfaces and an instance's wiring. */
class InterfaceViewsSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit =
    TestFixture.resetState()
    FetchStub.install()

  override def afterEach(): Unit = FetchStub.uninstall()

  private val signals = Vector(
    SignalNode("cell1", "U-01", "EM-01", "LS-01", "DI"),
    SignalNode("cell1", "U-01", "EM-01", "LT-01", "AI"),
    SignalNode("cell1", "U-01", "EM-01/EM-IN", "LS-03", "DI"))
  private val tank = InterfaceNode("Tank", "PLC-1", Vector("PLC-2"), "PutGet", 1000, 1,
    Vector(SelectionNode("signal", tag = "LS-01")), Vector("LS-01"))
  private val linked = hierarchy.copy(
    controllers = Vector(ControllerNode("PLC-1", Some("Siemens"), Some("10.0.0.1"), Some("PL1"), signals = signals),
      ControllerNode("PLC-2", id = Some("PL2"))),
    interfaces = Vector(tank),
    protocols = Vector(ProtocolNode("PutGet", "PUT/GET"), ProtocolNode("ModbusTcp", "Modbus TCP", "SIGMA F_0061")))

  private def click(e: dom.Element): Unit = e.asInstanceOf[dom.html.Element].click()
  private def boxes(root: dom.Element): Seq[dom.html.Input] =
    root.findAll(".member-row input").map(_.asInstanceOf[dom.html.Input])

  describe("the navigator's interfaces section"):

    it("says nothing crosses when no interface is declared"):
      withMounted(TreePanel.render): root =>
        root.textContent should include("None: no signal crosses controllers.")

    it("lists each interface with its ends, and opens one in the inspector"):
      AppState.hierVar.set(Some(linked))
      withMounted(TreePanel.render): root =>
        val label = root.findAll(".tree-unit-label").find(_.textContent.contains("Tank · PLC-1 → PLC-2"))
        label shouldBe defined
        label.foreach(click)
        AppState.inspectorVar.now() shouldBe Inspector.Interface("Tank")

    it("opens a controller, shown with its ID, in the inspector"):
      AppState.hierVar.set(Some(linked))
      withMounted(TreePanel.render): root =>
        root.findAll(".tree-unit-label").find(_.textContent.contains("PLC-1 [PL1] · Siemens")).foreach(click)
        AppState.inspectorVar.now() shouldBe Inspector.Controller("PLC-1")

  describe("the controller inspector"):

    it("saves a changed ID when the field is left"):
      withMounted(InterfaceViews.controller(linked.controllers(1), linked)): root =>
        val id = root.querySelector(".controller-id").asInstanceOf[dom.html.Input]
        id.value = "TNK"
        id.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))
        FetchStub.clear()
        id.dispatchEvent(new dom.FocusEvent("blur"))
        FetchStub.callsTo("/api/project/controller/id").head.body.getOrElse("") should include("\"TNK\"")

    it("offers a connection id for every other controller"):
      withMounted(InterfaceViews.controller(linked.controllers.head, linked)): root =>
        root.textContent should include("Connection id to PLC-2")
        root.textContent should not include "Connection id to PLC-1"

    // SIGMA F_0066 — derived by the server, shown read-only.
    it("lists its SCADA blocks with each member's node id, and nothing to edit"):
      val scada = linked.controllers.head.copy(scadaNamespace = Some("urn:plc1"), scada = Vector(
        ScadaBlockNode("PL1_SCADA_U_01", written = false, Vector(ScadaMemberNode("CM_LT_01", "Real", "\"PL1_SCADA_U_01\".\"CM_LT_01\""))),
        ScadaBlockNode("SCADA_PL1_U_01", written = true, Vector(ScadaMemberNode("UnitMode", "Int", "\"SCADA_PL1_U_01\".\"UnitMode\"")))))
      withMounted(InterfaceViews.controller(scada, linked)): root =>
        root.findAll(".scada-block-name").map(_.textContent) shouldBe
          Seq("PL1_SCADA_U_01 — read by the SCADA", "SCADA_PL1_U_01 — written by the SCADA")
        root.querySelector(".scada-ns").textContent shouldBe "Namespace: urn:plc1"
        root.findAll(".scada-members code").map(_.textContent) shouldBe
          Seq("\"PL1_SCADA_U_01\".\"CM_LT_01\"", "\"SCADA_PL1_U_01\".\"UnitMode\"")
        root.findAll(".scada-block input") shouldBe empty

    // SIGMA F_0109 - the security choices are the server's, each with a default entry for unset.
    it("offers the OPC UA security the hierarchy lists, and saves what is chosen"):
      val h = linked.copy(opcUaSecurity = OpcUaSecurityNode(Vector("None", "Basic256Sha256"), Vector("None", "Sign"),
        Vector("anonymous", "user"), "Basic256Sha256, Sign, user"))
      withMounted(InterfaceViews.controller(h.controllers.head, h)): root =>
        root.querySelector(".opcua-security-defaults").textContent should include("Basic256Sha256, Sign, user")
        val policy = root.querySelector(".opcua-policy").asInstanceOf[dom.html.Select]
        policy.options.map(_.value).toSeq shouldBe Seq("", "None", "Basic256Sha256")
        policy.value = "None"
        policy.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
        val identity = root.querySelector(".opcua-identity").asInstanceOf[dom.html.Select]
        identity.value = "anonymous"
        identity.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
        FetchStub.clear()
        root.findAll("button").find(_.textContent == "Save connection").foreach(_.asInstanceOf[dom.html.Button].click())
        val body = FetchStub.callsTo("/api/project/controller/connection").head.body.getOrElse("")
        body should include("\"opcUaSecurityPolicy\":\"None\"")
        body should include("\"opcUaIdentity\":\"anonymous\"")
        body should not include "opcUaSecurityMode\":\""

    it("shows no SCADA section for a controller with no unit"):
      withMounted(InterfaceViews.controller(linked.controllers(1), linked)): root =>
        root.textContent should not include "SCADA blocks"

  describe("the interface inspector"):

    it("shows the producer's signals as a tree, unit, modules by path, then signals"):
      withMounted(InterfaceViews.interface(Some(tank), linked)): root =>
        root.findAll(".member-row").map(_.textContent) shouldBe
          Seq("cell1 / U-01", "EM-01", "LS-01 (DI)", "LT-01 (AI)", "EM-IN", "LS-03 (DI)")
        boxes(root).map(_.checked) shouldBe Seq(false, false, true, false, false, false)

    it("selects a module as a group, carrying what is beneath it and dropping what it covers"):
      withMounted(InterfaceViews.interface(Some(tank), linked)): root =>
        click(boxes(root)(1))
        val after = boxes(root)
        after.map(_.checked) shouldBe Seq(false, true, true, true, true, true)
        after.drop(2).map(_.disabled) shouldBe Seq(true, true, true, true)
        FetchStub.clear()
        root.findAll(".iface-actions button").find(_.textContent == "Save").foreach(click)
        val body = FetchStub.callsTo("/api/project/interface").head.body.getOrElse("")
        body should include("\"emPath\":\"EM-01\"")
        body should not include "\"tag\":\"LS-01\""
        body should include("\"previous\":\"Tank\"")

    it("names the entry that will generate a protocol not generated yet"):
      withMounted(InterfaceViews.interface(None, linked)): root =>
        root.textContent should include("Modbus TCP (not generated yet, SIGMA F_0061)")

    it("offers every controller but the producer as a consumer"):
      withMounted(InterfaceViews.interface(None, linked)): root =>
        root.findAll(".iface-consumer").map(_.textContent) shouldBe Seq("PLC-2")

  // SIGMA F_0061 — the mechanism by brand pair until chosen, who initiates, Modbus's word order.
  describe("choosing the mechanism"):
    def withFamilies(p: String, c: String) = linked.copy(controllers = Vector(
      linked.controllers(0).copy(family = Some(p)), linked.controllers(1).copy(family = Some(c))))
    def protocol(root: dom.Element) = root.querySelector(".iface-protocol").asInstanceOf[dom.html.Select].value
    def tick(root: dom.Element): Unit =
      val box = root.querySelector(".iface-consumer input").asInstanceOf[dom.html.Input]
      box.checked = true
      box.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
    val both = Vector(ProtocolNode("PutGet", "PUT/GET"), ProtocolNode("ModbusTcp", "Modbus TCP"),
      ProtocolNode("OpcUa", "OPC UA"))

    it("defaults to PUT/GET between Siemens controllers and to Modbus TCP across brands"):
      val siemens = withFamilies("Siemens", "Siemens").copy(protocols = both)
      withMounted(InterfaceViews.interface(None, siemens)): root =>
        tick(root)
        protocol(root) shouldBe "PutGet"
      val mixed = withFamilies("Siemens", "Rockwell").copy(protocols = both)
      withMounted(InterfaceViews.interface(None, mixed)): root =>
        tick(root)
        protocol(root) shouldBe "ModbusTcp"

    it("offers the word order for Modbus only, and sends the initiator and word order"):
      val existing = tank.copy(protocol = "ModbusTcp", initiator = "Producer", wordOrder = "LowFirst")
      withMounted(InterfaceViews.interface(Some(existing), linked.copy(protocols = both))): root =>
        root.has(".iface-word-order") shouldBe true
        FetchStub.clear()
        root.findAll(".iface-actions button").find(_.textContent == "Save").foreach(click)
        val body = FetchStub.callsTo("/api/project/interface").head.body.getOrElse("")
        body should (include("\"initiator\":\"Producer\"") and include("\"wordOrder\":\"LowFirst\""))
      withMounted(InterfaceViews.interface(Some(tank), linked.copy(protocols = both))): root =>
        root.has(".iface-word-order") shouldBe false

  // SIGMA F_0063 — interfaces to devices outside the project.
  describe("interfaces to devices"):
    val drive = DeviceInterfaceNode("Drive", "PLC-1", DeviceEndNode("DRV", "10.0.0.9"),
      points = Vector(DevicePointNode("Ready", at = "4.2", resolved = "register 4.2")))
    val withDevice = linked.copy(deviceInterfaces = Vector(drive), protocols = Vector(
      ProtocolNode("PutGet", "PUT/GET"), ProtocolNode("ModbusTcp", "Modbus TCP"), ProtocolNode("Msg", "MSG", "SIGMA F_0064")))
    def save(root: dom.Element): String =
      FetchStub.clear()
      root.findAll(".iface-actions button").find(_.textContent == "Save").foreach(click)
      FetchStub.callsTo("/api/project/device-interface").head.body.getOrElse("")

    it("lists each in the navigator with its controller and device, opening it in the inspector"):
      AppState.hierVar.set(Some(withDevice))
      withMounted(TreePanel.render): root =>
        val label = root.findAll(".tree-unit-label").find(_.textContent.contains("Drive · PLC-1 ← DRV"))
        label shouldBe defined
        label.foreach(click)
        AppState.inspectorVar.now() shouldBe Inspector.DeviceInterface("Drive")

    it("shows where each point lies, and offers only the mechanisms generated"):
      withMounted(InterfaceViews.device(Some(drive), withDevice)): root =>
        root.textContent should include("register 4.2")
        root.textContent should not include "MSG"

    it("adds a point, keeps every row's text while another is edited, and saves them in order"):
      withMounted(InterfaceViews.device(Some(drive), withDevice)): root =>
        root.findAll("button").find(_.textContent == "+ Point").foreach(click)
        val names = root.findAll(".binding-table input.binding-input[placeholder='name']").map(_.asInstanceOf[dom.html.Input])
        names.size shouldBe 2
        names(1).value = "Speed"
        names(1).dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))
        root.findAll(".binding-table input.binding-input[placeholder='name']").map(_.asInstanceOf[dom.html.Input].value) shouldBe
          Seq("Ready", "Speed")
        val body = save(root)
        body should include("\"previous\":\"Drive\"")
        body should include("{\"name\":\"Ready\",\"at\":\"4.2\",\"resolved\":\"register 4.2\"},{\"name\":\"Speed\"}")

    it("clears the points when the direction changes, sent ones chosen among the controller's signals"):
      withMounted(InterfaceViews.device(Some(drive), withDevice)): root =>
        val dir = root.findAll("select").map(_.asInstanceOf[dom.html.Select]).find(_.innerHTML.contains("ToDevice"))
        dir.foreach { s => s.value = "ToDevice"; s.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true })) }
        root.findAll(".binding-table tbody tr") shouldBe empty
        root.findAll("button").find(_.textContent == "+ Point").foreach(click)
        root.findAll(".binding-table tbody select option").map(_.textContent) shouldBe Seq("", "LS-01", "LT-01", "LS-03")

  // SIGMA F_0062 — an interface declared on a unit class, and an instance's wiring of it.
  describe("interfaces declared on unit classes"):
    val tankEm = EmClassNode("TankEm", "tank", controlModules = Vector(CmShapeNode("DI", "$high"), CmShapeNode("AI", "$level")),
      innerEmSlots = Vector(EmSlotNode("valve", "ValveEm")))
    val valveEm = EmClassNode("ValveEm", "valve", controlModules = Vector(CmShapeNode("DO", "$open")))
    val tankClass = UnitClassNode("Tank", Vector(EmSlotNode("tank", "TankEm")), Vector.empty, Vector.empty,
      interfaces = Vector(ClassInterfaceNode("Level", Vector(ClassMemberNode("slotTag", "tank", "$high")))))
    val instance = UnitNode("U-01", "tank", Vector.empty, Vector.empty, Vector.empty, classRef = Some("Tank"), runsOn = "PLC-1")
    val withClass = linked.copy(classes = ClassCatalogNode(Vector(tankClass), Vector(tankEm, valveEm)),
      cells = Vector(CellNode("cell1", "c", Vector(instance))),
      interfaces = Vector(InterfaceNode("Level_U_01", "PLC-1", Vector("PLC-2"), "PutGet", 1000, 1, Vector.empty, Vector("LS-01"),
        origin = Some(ClassOriginNode("Tank", "Level", "cell1", "U-01")))))

    it("shows the class's slots as a tree, slots by path, then their control modules"):
      withMounted(InterfaceViews.classInterface(tankClass, tankClass.interfaces.headOption, withClass)): root =>
        root.findAll(".member-row").map(_.textContent) shouldBe
          Seq("Whole unit", "tank (TankEm)", "$high (DI)", "$level (AI)", "valve (ValveEm)", "$open (DO)")
        boxes(root).map(_.checked) shouldBe Seq(false, false, true, false, false, false)

    it("selects a slot as a group, dropping what it covers, and saves it on the class"):
      withMounted(InterfaceViews.classInterface(tankClass, tankClass.interfaces.headOption, withClass)): root =>
        click(boxes(root)(1))
        boxes(root).drop(2).map(_.disabled) shouldBe Seq(true, true, true, true)
        FetchStub.clear()
        root.findAll(".iface-actions button").find(_.textContent == "Save").foreach(click)
        val body = FetchStub.callsTo("/api/project/class/interface").head.body.getOrElse("")
        body should include("\"members\":[{\"kind\":\"slot\",\"path\":\"tank\"}]")
        body should include("\"previous\":\"Level\"")

    it("wires an instance's interface: its consumers and transport, never its members"):
      withMounted(InterfaceViews.wiring("cell1", instance, "Level", withClass)): root =>
        root.has(".member-tree") shouldBe false
        root.textContent should include("Generated as Level_U_01.")
        val box = root.querySelector(".iface-consumer input").asInstanceOf[dom.html.Input]
        box.checked = true
        box.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
        FetchStub.clear()
        root.findAll(".iface-actions button").find(_.textContent == "Save").foreach(click)
        val body = FetchStub.callsTo("/api/project/unit/interface").head.body.getOrElse("")
        body should (include("\"unit\":\"U-01\"") and include("\"name\":\"Level\"") and include("\"consumers\":[\"PLC-2\"]"))

    it("lists an instance's interface in the navigator read-only, opening its unit"):
      AppState.hierVar.set(Some(withClass))
      withMounted(TreePanel.render): root =>
        val row = root.findAll(".tree-unit").find(_.textContent.contains("Level_U_01 · PLC-1 → PLC-2 (class Tank)"))
        row shouldBe defined
        row.exists(_.has(".btn-del")) shouldBe false
        row.flatMap(_.findAll(".tree-unit-label").headOption).foreach(click)
        AppState.selectionVar.now() shouldBe Selection.Unit("cell1", "U-01")
        AppState.inspectorVar.now() shouldBe Inspector.InterfaceWiring("cell1", "U-01", "Level")
