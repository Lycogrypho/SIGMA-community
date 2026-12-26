package it.grypho.scala.sigma.opc

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import org.eclipse.milo.opcua.sdk.client.OpcUaClient
import org.eclipse.milo.opcua.stack.core.AttributeId
import org.eclipse.milo.opcua.stack.core.types.builtin.{DataValue, LocalizedText, NodeId, QualifiedName}
import org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.{UByte, Unsigned}
import org.eclipse.milo.opcua.stack.core.types.enumerated.{BrowseDirection, TimestampsToReturn}
import org.eclipse.milo.opcua.stack.core.types.structured.{BrowseDescription, BrowseResult, ReadValueId, ReferenceDescription}
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.{Controller, SigmaProject}

/** Well-known OPC UA namespace-0 ids, rebuilt from their fixed spec identifiers:
  * Milo 1.0 hides them behind the package-private `NodeIds0`, unreachable from
  * Scala via static inheritance (see `SigmaNamespace.StdNodeIds`). */
private object StdIds:
  val ObjectsFolder:          NodeId = new NodeId(0, 85)
  val HierarchicalReferences: NodeId = new NodeId(0, 33)
  val Server_NamespaceArray:  NodeId = new NodeId(0, 2255)
  val Boolean:                NodeId = new NodeId(0, 1)
  val Int32:                  NodeId = new NodeId(0, 6)
  val Float:                  NodeId = new NodeId(0, 10)
  val String:                 NodeId = new NodeId(0, 12)

/** Minimal [[ValueSource]] — enough to switch the runtime subtree on, which is
  * what decides whether the `runtime/em/…` nodes are built at all. */
private class StubValueSource extends ValueSource:
  def read(tag: Tag): Option[SignalValue] = None
  def write(tag: Tag, value: SignalValue): Unit = ()
  def subscribe(tag: Tag, listener: SignalValue => Unit): Subscription =
    new Subscription { def cancel(): Unit = () }

class AddressSpaceSpec extends AnyFunSpec with Matchers:

  // ── Shared fixture ────────────────────────────────────────────────────────

  private val tempSensor = ControlModule(CmType.AI, Tag("TT-01-01-01"), "Temp Sensor")
  private val heater     = ControlModule(CmType.DO, Tag("HT-01-01-01"), "Heater")
  private val motor      = ControlModule(CmType.AO, Tag("M.01.01.01"),  "Motor speed")

  private val em = EquipmentModule("EM-01", "Test EM",
    controlModules = Vector(tempSensor, heater, motor))

  private val unit = ProcessUnit(
    "U-01", "Test Unit",
    ConditionCatalog(Map.empty),
    Vector(em),
    Phases(PhaseModelKind.StateMachine, Vector.empty)
  )

  private val cell    = ProcessCell("TestCell", "Test", Vector(unit))
  private val project = SigmaProject(cells = Vector(cell))

  // port = 0: every `new OpcServer(config)` below gets its own OS-assigned port.
  // `withServerAndClient` runs once per test, so a fixed port meant ~10 rapid
  // rebinds of the same socket and an intermittent "No endpoints bound" (SIGMA §1.11).
  private val config = OpcServerConfig(port = 0, serverName = "sigma-as-test")

  // ── Test helpers ──────────────────────────────────────────────────────────

  // SIGMA §1.15 — a composite's channels are addressable I/O, so the address space has
  // to expose them. One discrete and one analog composite, so both the
  // Boolean/Float and the read-write/read-only halves are exercised.
  private val feedValve = CM_V2S(Tag("XV-01-cmd"), Tag("XV-01-fb"), "Feed valve")
  private val flowValve = CM_CV(Tag("FCV-01-sp"), Tag("FCV-01-pv"), "Flow valve")

  private val compositeProject = SigmaProject(cells = Vector(
    ProcessCell("TestCell", "Test", Vector(
      ProcessUnit("U-01", "Test Unit", ConditionCatalog(Map.empty),
        Vector(EquipmentModule("EM-01", "Composite EM",
          controlModules = Vector(feedValve, flowValve))),
        Phases(PhaseModelKind.StateMachine, Vector.empty))))))

  // SIGMA §1.16 — a nested EM tree. `arbiter` carries a CM and an inner `pump01`,
  // which carries its own; the address space must reach both levels.
  private val nestedProject = SigmaProject(cells = Vector(
    ProcessCell("TestCell", "Test", Vector(
      ProcessUnit("U-01", "Test Unit", ConditionCatalog(Map.empty),
        Vector(EquipmentModule("arbiter", "Feed arbiter",
          controlModules   = Vector(ControlModule(CmType.DO, Tag("HT-01"), "Heater")),
          equipmentModules = Vector(EquipmentModule("pump01", "Transfer pump",
            controlModules = Vector(ControlModule(CmType.AI, Tag("PT-02"), "Pressure")))))),
        Phases(PhaseModelKind.StateMachine, Vector.empty))))))

  private def withServerAndClient[A](f: OpcUaClient => A): A =
    withProject(project)(f)

  // M42.17 — a unit with a phase gets its PackTags; the stub answers one of them,
  // which is enough to prove a node is read from the source, typed, at build time.
  private val phasedProject = SigmaProject(cells = Vector(
    ProcessCell("TestCell", "Test", Vector(
      ProcessUnit("U-01", "Test Unit", ConditionCatalog(Map.empty),
        Vector(EquipmentModule("EM-01", "Test EM", controlModules = Vector(heater))),
        Phases(PhaseModelKind.StateMachine, Vector(
          Phase("fill", Map.empty, Vector.empty, Vector(Parameter("Target", "l", 0, 100))))))))))

  private class PackMlStub extends StubValueSource:
    /** Every write received, by tag (SIGMA F_0004 step 6). The parameter keeps answering 33 —
      * as a source does that refused the write — so a node can be seen to read back the
      * source's value rather than what the client sent. */
    val writes = java.util.concurrent.ConcurrentLinkedQueue[String]()
    // Scoped to the unit (SIGMA F_0046), as every runtime name is.
    override def read(tag: Tag): Option[SignalValue] = tag.value match
      case "TestCell/U-01/packml/Status/UnitModeCurrent"   => Some(RealSignal(2.0f))
      case "TestCell/U-01/packml/Status/Parameter/1/Value" => Some(RealSignal(42.0f))   // SIGMA F_0004 step 5
      case "TestCell/U-01/param/phase/fill/Target"         => Some(RealSignal(33.0f))   // SIGMA F_0004 step 6
      case _                                               => None
    override def write(tag: Tag, value: SignalValue): Unit = writes.add(tag.value)

  private def withPackMl[A](f: OpcUaClient => A): A = withPackMlStub((c, _) => f(c))

  private def withPackMlStub[A](f: (OpcUaClient, PackMlStub) => A): A =
    val stub   = new PackMlStub
    val server = new OpcServer(config)
    server.start()
    server.loadProject(phasedProject, stub)
    val client = OpcUaClient.create(server.endpointUrl)
    client.connect()
    try f(client, stub)
    finally
      try client.disconnect() catch case _: Exception => ()
      server.stop()

  /** As [[withProject]], but with a value source attached — which is what decides
    * whether the `runtime/` subtree is built at all. */
  private def withRuntime[A](f: OpcUaClient => A): A =
    val server = new OpcServer(config)
    server.start()
    server.loadProject(nestedProject, new StubValueSource)
    val client = OpcUaClient.create(server.endpointUrl)
    client.connect()
    try f(client)
    finally
      try client.disconnect() catch case _: Exception => ()
      server.stop()

  private def withProject[A](p: SigmaProject)(f: OpcUaClient => A): A =
    val server = new OpcServer(config)
    server.start()
    server.loadProject(p)
    // Milo 1.0 client: create + connect/disconnect are synchronous and throw on failure.
    val client = OpcUaClient.create(server.endpointUrl)
    client.connect()
    try f(client)
    finally
      try client.disconnect() catch case _: Exception => ()
      server.stop()

  private def browse(client: OpcUaClient, nodeId: NodeId): Seq[ReferenceDescription] =
    val desc = new BrowseDescription(
      nodeId,
      BrowseDirection.Forward,
      StdIds.HierarchicalReferences,
      true,
      Unsigned.uint(3),   // NodeClass: Object | Variable
      Unsigned.uint(63)   // BrowseResultMask: All
    )
    val result: BrowseResult = client.browse(desc)
    Option(result.getReferences).map(_.toSeq).getOrElse(Seq.empty)

  private def nsIdx(client: OpcUaClient): Int =
    val readId = new ReadValueId(
      StdIds.Server_NamespaceArray,
      AttributeId.Value.uid(), null, QualifiedName.NULL_VALUE
    )
    val resp     = client.read(0.0, TimestampsToReturn.Neither, java.util.List.of(readId))
    val nsArray  = resp.getResults()(0).getValue.getValue.asInstanceOf[Array[String]]
    nsArray.indexOf(SigmaNamespace.NAMESPACE_URI)

  private def readAttr(client: OpcUaClient, nodeId: NodeId, attr: AttributeId): DataValue =
    val readId = new ReadValueId(nodeId, attr.uid(), null, QualifiedName.NULL_VALUE)
    client.read(0.0, TimestampsToReturn.Neither, java.util.List.of(readId))
      .getResults()(0)

  // ── Tests ─────────────────────────────────────────────────────────────────

  describe("OpcServer.loadProject — address-space structure"):

    // SIGMA F_0048 — a root folder per controller; a cell without one is its own, named after it.
    it("exposes a folder for each controller under the Objects folder, holding its cells"):
      withServerAndClient { client =>
        val names = browse(client, StdIds.ObjectsFolder).map(_.getBrowseName.getName)
        names should contain("TestCell")
        browse(client, new NodeId(nsIdx(client), "TestCell")).map(_.getBrowseName.getName) shouldBe Seq("TestCell")
      }

    it("exposes a folder for each unit under the cell folder"):
      withServerAndClient { client =>
        val ns    = nsIdx(client)
        val names = browse(client, new NodeId(ns, "TestCell/TestCell")).map(_.getBrowseName.getName)
        names should contain("U-01")
      }

    it("exposes a folder for each EM under the unit folder"):
      withServerAndClient { client =>
        val ns    = nsIdx(client)
        val names = browse(client, new NodeId(ns, "TestCell/TestCell/U-01")).map(_.getBrowseName.getName)
        names should contain("EM-01")
      }

    it("exposes one variable node per control module under the EM folder"):
      withServerAndClient { client =>
        val ns    = nsIdx(client)
        val names = browse(client, new NodeId(ns, "TestCell/TestCell/U-01/EM-01")).map(_.getBrowseName.getName)
        names should contain allOf ("TT_01_01_01", "HT_01_01_01", "M_01_01_01")
      }

  describe("OpcServer.loadProject — variable node data types"):

    it("DO control module has Boolean data type"):
      withServerAndClient { client =>
        val ns   = nsIdx(client)
        val dv   = readAttr(client, new NodeId(ns, "TestCell/TestCell/U-01/EM-01/HT_01_01_01"), AttributeId.DataType)
        dv.getValue.getValue shouldBe StdIds.Boolean
      }

    it("AI control module has Float data type"):
      withServerAndClient { client =>
        val ns   = nsIdx(client)
        val dv   = readAttr(client, new NodeId(ns, "TestCell/TestCell/U-01/EM-01/TT_01_01_01"), AttributeId.DataType)
        dv.getValue.getValue shouldBe StdIds.Float
      }

    it("AO control module has Float data type"):
      withServerAndClient { client =>
        val ns   = nsIdx(client)
        val dv   = readAttr(client, new NodeId(ns, "TestCell/TestCell/U-01/EM-01/M_01_01_01"), AttributeId.DataType)
        dv.getValue.getValue shouldBe StdIds.Float
      }

  describe("OpcServer.loadProject — access levels"):

    it("AI variable node is read-only (CurrentRead set, CurrentWrite not set)"):
      withServerAndClient { client =>
        val ns    = nsIdx(client)
        val dv    = readAttr(client, new NodeId(ns, "TestCell/TestCell/U-01/EM-01/TT_01_01_01"), AttributeId.AccessLevel)
        val level = dv.getValue.getValue.asInstanceOf[UByte].intValue
        (level & 0x01) shouldBe 1 // CurrentRead
        (level & 0x02) shouldBe 0 // CurrentWrite absent
      }

    it("DO variable node is read-write (CurrentRead and CurrentWrite both set)"):
      withServerAndClient { client =>
        val ns    = nsIdx(client)
        val dv    = readAttr(client, new NodeId(ns, "TestCell/TestCell/U-01/EM-01/HT_01_01_01"), AttributeId.AccessLevel)
        val level = dv.getValue.getValue.asInstanceOf[UByte].intValue
        (level & 0x03) shouldBe 3 // CurrentRead + CurrentWrite
      }

    it("AO variable node is read-write (CurrentRead and CurrentWrite both set)"):
      withServerAndClient { client =>
        val ns    = nsIdx(client)
        val dv    = readAttr(client, new NodeId(ns, "TestCell/TestCell/U-01/EM-01/M_01_01_01"), AttributeId.AccessLevel)
        val level = dv.getValue.getValue.asInstanceOf[UByte].intValue
        (level & 0x03) shouldBe 3 // CurrentRead + CurrentWrite
      }

    // SIGMA F_0141 — a bound unit's module nodes read the run (SIGMA F_0066), which computes them; a write
    // there was stored on the node, answered Good and never reached the run. Manual and auto
    // go through the module's SCADA block commands (`ScadaNamespace`).
    it("makes a bound unit's output nodes read-only, and refuses a write to one"):
      withPackMlStub { (client, stub) =>
        val ns    = nsIdx(client)
        val node  = new NodeId(ns, "TestCell/TestCell/U-01/EM-01/HT_01_01_01")
        val level = readAttr(client, node, AttributeId.AccessLevel).getValue.getValue.asInstanceOf[UByte].intValue
        (level & 0x03) shouldBe 1 // CurrentRead only
        val wv = new org.eclipse.milo.opcua.stack.core.types.structured.WriteValue(
          node, AttributeId.Value.uid(), null, // null-ok: Milo indexRange
          new DataValue(new org.eclipse.milo.opcua.stack.core.types.builtin.Variant(java.lang.Boolean.TRUE)))
        val status = client.write(java.util.List.of(wv)).getResults()(0)
        status.isGood shouldBe false
        stub.writes.isEmpty shouldBe true
        readAttr(client, node, AttributeId.Value).getValue.getValue shouldBe java.lang.Boolean.FALSE
      }

    it("leaves an unbound unit's output nodes writable beside a bound one"):
      val two = SigmaProject(cells = Vector(ProcessCell("TestCell", "Test", Vector(
        unit, unit.copy(id = "U-02")))))
      val server = new OpcServer(config)
      server.start()
      server.loadProject(two, new StubValueSource, Set("TestCell" -> "U-01"))
      val client = OpcUaClient.create(server.endpointUrl)
      client.connect()
      try
        def level(u: String) = readAttr(client, new NodeId(nsIdx(client), s"TestCell/TestCell/$u/EM-01/HT_01_01_01"),
          AttributeId.AccessLevel).getValue.getValue.asInstanceOf[UByte].intValue & 0x03
        level("U-01") shouldBe 1
        level("U-02") shouldBe 3
      finally
        try client.disconnect() catch case _: Exception => ()
        server.stop()

  // ── composite CM channels (SIGMA §1.15) ──────────────────────────────────────────
  //
  // `SigmaNamespace` narrowed to `PrimitiveCM`, exactly as the command lookups
  // did (SIGMA §1.14), so a composite had no node at all: written by the PLC, computed
  // by the runtime, and invisible to any OPC client.

  describe("OpcServer.loadProject — composite control modules"):

    it("exposes a variable node for both channels of every composite"):
      withProject(compositeProject) { client =>
        val ns    = client.getNamespaceTable.getIndex(SigmaNamespace.NAMESPACE_URI)
        val names = browse(client, new NodeId(ns, "TestCell/TestCell/U-01/EM-01")).map(_.getBrowseName.getName)
        names should contain allOf ("XV_01_cmd", "XV_01_fb", "FCV_01_sp", "FCV_01_pv")
      }

    // Each channel takes the node shape of the primitive it stands for — that is
    // what decides whether a client may write it.
    it("types each channel by the primitive it stands for"):
      withProject(compositeProject) { client =>
        val ns = client.getNamespaceTable.getIndex(SigmaNamespace.NAMESPACE_URI)
        def dataType(tag: String): NodeId =
          readAttr(client, new NodeId(ns, s"TestCell/TestCell/U-01/EM-01/$tag"), AttributeId.DataType)
            .getValue.getValue.asInstanceOf[NodeId]
        dataType("XV_01_cmd") shouldBe StdIds.Boolean
        dataType("XV_01_fb")  shouldBe StdIds.Boolean
        dataType("FCV_01_sp") shouldBe StdIds.Float
        dataType("FCV_01_pv") shouldBe StdIds.Float
      }

    it("makes a command channel writable and a feedback channel read-only"):
      withProject(compositeProject) { client =>
        val ns = nsIdx(client)
        // `UByte`, as the read-only / read-write tests above already establish.
        def canWrite(tag: String): Boolean =
          val level = readAttr(client, new NodeId(ns, s"TestCell/TestCell/U-01/EM-01/$tag"), AttributeId.AccessLevel)
            .getValue.getValue.asInstanceOf[UByte].intValue
          (level & 0x02) != 0
        canWrite("XV_01_cmd") shouldBe true
        canWrite("FCV_01_sp") shouldBe true
        canWrite("XV_01_fb")  shouldBe false
        canWrite("FCV_01_pv") shouldBe false
      }

  // ── inner equipment modules (SIGMA §1.16) ────────────────────────────────────────
  //
  // Both `buildAddressSpace` and `buildRuntimeNodes` iterated `unit.equipmentModules`
  // directly, so a nested EM had neither a CM node nor a runtime state node —
  // while `RuntimeValueSource` publishes `em/{slash/path}/state` for it.

  describe("OpcServer.loadProject — inner equipment modules"):

    it("nests an inner EM's folder inside its parent"):
      withProject(nestedProject) { client =>
        val names = browse(client, new NodeId(nsIdx(client), "TestCell/TestCell/U-01/arbiter"))
          .map(_.getBrowseName.getName)
        names should contain("pump01")   // the inner EM folder
        names should contain("HT_01")    // the parent's own CM, still there
      }

    it("exposes an inner EM's control modules under that folder"):
      withProject(nestedProject) { client =>
        val names = browse(client, new NodeId(nsIdx(client), "TestCell/TestCell/U-01/arbiter/pump01"))
          .map(_.getBrowseName.getName)
        names should contain("PT_02")
      }

    // The node id follows the EmRef slash path, so the OPC browse path, the
    // generated ST identifier and the model all agree on how an inner EM is named.
    it("addresses an inner EM's node by its slash path"):
      withProject(nestedProject) { client =>
        val dv = readAttr(client,
          new NodeId(nsIdx(client), "TestCell/TestCell/U-01/arbiter/pump01/PT_02"), AttributeId.DataType)
        dv.getValue.getValue.asInstanceOf[NodeId] shouldBe StdIds.Float
      }

    // A top-level EM's node id is unchanged by the nesting — nothing already
    // published moves, only inner EMs are added.
    it("leaves a top-level EM's node id exactly where it was"):
      withProject(nestedProject) { client =>
        val dv = readAttr(client,
          new NodeId(nsIdx(client), "TestCell/TestCell/U-01/arbiter/HT_01"), AttributeId.DataType)
        dv.getValue.getValue.asInstanceOf[NodeId] shouldBe StdIds.Boolean
      }

  // The runtime subtree had the same top-level-only walk, and it is the half that
  // actually loses data: `RuntimeValueSource` publishes `em/{slash/path}/state`
  // for an inner EM's activation, so the value was computed, published, and had
  // no node to land on.

  // M42.17 — the PackTags, as an external client sees them: the same members,
  // shapes and sizes the generated UDTs declare, under packml/.

  describe("OpcServer.loadProject — PackTags"):

    def node(client: OpcUaClient, path: String) = new NodeId(nsIdx(client), s"TestCell/TestCell/U-01/packml/$path")
    def dataType(client: OpcUaClient, path: String): NodeId =
      readAttr(client, node(client, path), AttributeId.DataType).getValue.getValue.asInstanceOf[NodeId]
    def accessLevel(client: OpcUaClient, path: String): Int =
      readAttr(client, node(client, path), AttributeId.AccessLevel).getValue.getValue.asInstanceOf[UByte].intValue()

    it("builds Command, Status and Admin for a phased unit, and nothing for one without phases"):
      withPackMl { client =>
        browse(client, new NodeId(nsIdx(client), "TestCell/TestCell/U-01/packml")).map(_.getBrowseName.getName).toSet shouldBe
          Set("Command", "Status", "Admin")
      }
      withRuntime { client =>
        browse(client, new NodeId(nsIdx(client), "TestCell/TestCell/U-01")).map(_.getBrowseName.getName) should not contain "packml"
      }

    it("declares every registry member, typed as the registry says"):
      withPackMl { client =>
        dataType(client, "Command/CntrlCmd")              shouldBe StdIds.Int32
        dataType(client, "Command/UnitModeChangeRequest") shouldBe StdIds.Boolean
        dataType(client, "Status/MachSpeed")              shouldBe StdIds.Float
        PackTagRegistry.of(PackTagGroup.Status).filter(_.shape == PackTagShape.Scalar).foreach { t =>
          withClue(t.name)(browse(client, node(client, "Status")).map(_.getBrowseName.getName) should contain(t.name))
        }
      }

    it("makes Command writable and the rest read-only"):
      withPackMl { client =>
        accessLevel(client, "Command/CntrlCmd") & 3        shouldBe 3   // CurrentRead | CurrentWrite
        accessLevel(client, "Status/UnitModeCurrent") & 3  shouldBe 1
        accessLevel(client, "Admin/AccTimeSinceReset") & 3 shouldBe 1
      }

    it("carries a stub's reason in the node's Description, as the generated code does in a comment"):
      withPackMl { client =>
        val d = readAttr(client, node(client, "Status/MachSpeed"), AttributeId.Description)
          .getValue.getValue.asInstanceOf[LocalizedText].getText
        d should startWith("SIGMA:TODO")
        d should include("machine-speed")
      }

    it("lays out the arrays by position and the descriptors with the model's names"):
      withPackMl { client =>
        val states = OuterStateRegistry.all.size
        dataType(client, s"Admin/StateCurrentTime/3/$states") shouldBe StdIds.Int32   // 3 standard modes × 17 states
        dataType(client, "Admin/ModeCurrentTime/1")            shouldBe StdIds.Int32
        // SIGMA F_0004 step 5 — one slot per (phase, parameter), named `phase.x`.
        readAttr(client, node(client, "Status/Parameter/1/Name"), AttributeId.Value).getValue.getValue shouldBe "fill.Target"
        readAttr(client, node(client, "Status/Parameter/1/Unit"), AttributeId.Value).getValue.getValue shouldBe "l"
        readAttr(client, node(client, "Status/Parameter/1/ID"),   AttributeId.Value).getValue.getValue shouldBe java.lang.Integer.valueOf(1)
        dataType(client, "Status/Parameter/1/Value") shouldBe StdIds.Float
      }

    it("reads a bound member from the value source, as the node's type, before anything moves"):
      withPackMl { client =>
        readAttr(client, node(client, "Status/UnitModeCurrent"), AttributeId.Value).getValue.getValue shouldBe
          java.lang.Integer.valueOf(2)
      }

    // SIGMA F_0004 step 5 — a parameter descriptor's Value is bound like any derived member;
    // it was a static zero.
    it("reads a parameter's Value from the value source"):
      withPackMl { client =>
        readAttr(client, node(client, "Status/Parameter/1/Value"), AttributeId.Value).getValue.getValue shouldBe
          java.lang.Float.valueOf(42.0f)
      }

  // SIGMA F_0004 step 6 — a parameter's value, readable and writable by any OPC client.
  describe("OpcServer.loadProject — parameter value nodes"):

    // SIGMA F_0048 — under the cell's implicit controller, named after it.
    val path = "TestCell/TestCell/U-01/runtime/param/phase/fill/Target"

    it("publishes each parameter as a writable Float node, reading the source from the start"):
      withPackMl { client =>
        val n = new NodeId(nsIdx(client), path)
        readAttr(client, n, AttributeId.DataType).getValue.getValue shouldBe StdIds.Float
        (readAttr(client, n, AttributeId.AccessLevel).getValue.getValue.asInstanceOf[UByte].intValue() & 3) shouldBe 3
        readAttr(client, n, AttributeId.Value).getValue.getValue shouldBe java.lang.Float.valueOf(33.0f)
        path shouldBe NodePaths.phaseParam(NodePaths.unit("TestCell", "TestCell", "U-01"), "fill", "Target")
      }

    it("routes a write under the unit's scoped name, and reads back what the source holds"):
      withPackMlStub { (client, stub) =>
        val wv = new org.eclipse.milo.opcua.stack.core.types.structured.WriteValue(
          new NodeId(nsIdx(client), path), AttributeId.Value.uid(), null, // null-ok: Milo indexRange
          new DataValue(new org.eclipse.milo.opcua.stack.core.types.builtin.Variant(java.lang.Float.valueOf(150.0f))))
        client.write(java.util.List.of(wv))
        stub.writes.toArray.toSeq shouldBe Seq("TestCell/U-01/param/phase/fill/Target")
        // The source still holds 33 — it refused 150 — so the node must not show 150.
        readAttr(client, new NodeId(nsIdx(client), path), AttributeId.Value).getValue.getValue shouldBe
          java.lang.Float.valueOf(33.0f)
      }

  // SIGMA F_0114 — a reload loads the project again on the same server. The first load's namespaces
  // stayed registered under the same URI, bound to the stopped run.
  describe("OpcServer.loadProject — a second load"):

    val path = "TestCell/TestCell/U-01/runtime/param/phase/fill/Target"

    /** As the first stub, answering another mode, so a read says which source served it. */
    class SecondStub extends PackMlStub:
      override def read(tag: Tag): Option[SignalValue] = tag.value match
        case "TestCell/U-01/packml/Status/UnitModeCurrent" => Some(RealSignal(3.0f))
        case _                                             => super.read(tag)

    it("replaces the first: reads come from the second source and writes reach only it"):
      val (first, second) = (new PackMlStub, new SecondStub)
      val server = new OpcServer(config)
      server.start()
      server.loadProject(phasedProject, first)
      server.loadProject(phasedProject, second)
      val client = OpcUaClient.create(server.endpointUrl)
      client.connect()
      try
        val mode = new NodeId(nsIdx(client), "TestCell/TestCell/U-01/packml/Status/UnitModeCurrent")
        readAttr(client, mode, AttributeId.Value).getValue.getValue shouldBe java.lang.Integer.valueOf(3)
        val wv = new org.eclipse.milo.opcua.stack.core.types.structured.WriteValue(
          new NodeId(nsIdx(client), path), AttributeId.Value.uid(), null, // null-ok: Milo indexRange
          new DataValue(new org.eclipse.milo.opcua.stack.core.types.builtin.Variant(java.lang.Float.valueOf(50.0f))))
        client.write(java.util.List.of(wv))
        second.writes.toArray.toSeq shouldBe Seq("TestCell/U-01/param/phase/fill/Target")
        first.writes.isEmpty shouldBe true
      finally
        try client.disconnect() catch case _: Exception => ()
        server.stop()

  // SIGMA F_0014 — a Bool parameter's node is a Boolean, a Str's a String, read from the source.
  describe("OpcServer.loadProject — parameter nodes typed by kind"):

    val kinds = SigmaProject(cells = Vector(ProcessCell("TestCell", "Test", Vector(
      ProcessUnit("U-01", "Test Unit", ConditionCatalog(Map.empty),
        Vector(EquipmentModule("EM-01", "Test EM",
          parameters = Vector(dsl.boolParameter("flush"), dsl.textParameter("recipe")))),
        Phases(PhaseModelKind.StateMachine, Vector.empty))))))

    class KindStub extends StubValueSource:
      override def read(tag: Tag): Option[SignalValue] = tag.value match
        case "TestCell/U-01/param/em/EM-01.flush"  => Some(BoolSignal(true))
        case "TestCell/U-01/param/em/EM-01.recipe" => Some(TextSignal("Lager"))
        case _                                    => None

    it("publishes a Bool as a Boolean node and a Str as a String node, each with the source's value"):
      val server = new OpcServer(config)
      server.start()
      server.loadProject(kinds, new KindStub)
      val client = OpcUaClient.create(server.endpointUrl)
      client.connect()
      try
        val root = NodePaths.unit("TestCell", "TestCell", "U-01")
        val flush  = new NodeId(nsIdx(client), NodePaths.emParam(root, "EM-01", "flush"))
        val recipe = new NodeId(nsIdx(client), NodePaths.emParam(root, "EM-01", "recipe"))
        readAttr(client, flush,  AttributeId.DataType).getValue.getValue shouldBe StdIds.Boolean
        readAttr(client, recipe, AttributeId.DataType).getValue.getValue shouldBe StdIds.String
        readAttr(client, flush,  AttributeId.Value).getValue.getValue shouldBe java.lang.Boolean.TRUE
        readAttr(client, recipe, AttributeId.Value).getValue.getValue shouldBe "Lager"
      finally
        try client.disconnect() catch case _: Exception => ()
        server.stop()

  describe("OpcServer.loadProject — inner EM runtime state nodes"):

    it("nests a state node for an inner EM under its parent"):
      withRuntime { client =>
        val names = browse(client, new NodeId(nsIdx(client), "TestCell/TestCell/U-01/runtime/em/arbiter"))
          .map(_.getBrowseName.getName)
        names should contain("pump01")   // the inner EM's folder
        names should contain("state")    // the parent's own state node, still there
      }

    it("exposes the inner EM's state node itself"):
      withRuntime { client =>
        val dv = readAttr(client,
          new NodeId(nsIdx(client), "TestCell/TestCell/U-01/runtime/em/arbiter/pump01/state"),
          AttributeId.DataType)
        dv.getValue.getValue.asInstanceOf[NodeId] shouldBe StdIds.Float
      }

    it("leaves a top-level EM's runtime node id where it was"):
      withRuntime { client =>
        val dv = readAttr(client,
          new NodeId(nsIdx(client), "TestCell/TestCell/U-01/runtime/em/arbiter/state"), AttributeId.DataType)
        dv.getValue.getValue.asInstanceOf[NodeId] shouldBe StdIds.Float
      }

  // ── SIGMA F_0046 — a multi-unit cell: each unit's nodes are its own ─────────────────────────────────

  describe("OpcServer.loadProject — several units in one cell (SIGMA F_0046)"):

    // Both units phased, so both get runtime/ and packml/ nodes; the source serves U-01.
    def phased(id: String, em: String, phase: String) =
      ProcessUnit(id, id, ConditionCatalog(Map.empty), Vector(EquipmentModule(em, em)),
        Phases(PhaseModelKind.StateMachine, Vector(Phase(phase, Map.empty, Vector.empty, Vector.empty))))
    val twoUnits = SigmaProject(cells = Vector(ProcessCell("TestCell", "Test",
      Vector(phased("U-01", "EM-01", "fill"), phased("U-02", "EM-02", "drain")))))

    /** Answers U-01's mode under its scoped tag, and records every write it receives. */
    class ScopedStub extends StubValueSource:
      val writes = java.util.concurrent.ConcurrentLinkedQueue[String]()
      override def read(tag: Tag): Option[SignalValue] =
        Option.when(tag.value == s"${RuntimeTags.unitScope("TestCell", "U-01")}packml/Status/UnitModeCurrent")(RealSignal(2.0f))
      override def write(tag: Tag, value: SignalValue): Unit = writes.add(tag.value)

    def withTwoUnits[A](f: (OpcUaClient, ScopedStub) => A): A =
      val stub   = new ScopedStub
      val server = new OpcServer(config)
      server.start()
      server.loadProject(twoUnits, stub, Set("TestCell" -> "U-01"))
      val client = OpcUaClient.create(server.endpointUrl)
      client.connect()
      try f(client, stub)
      finally
        try client.disconnect() catch case _: Exception => ()
        server.stop()

    def nodeOf(client: OpcUaClient, path: String) = new NodeId(nsIdx(client), s"TestCell/TestCell/$path")
    def write(client: OpcUaClient, path: String, v: AnyRef): Unit =
      val wv = new org.eclipse.milo.opcua.stack.core.types.structured.WriteValue(
        nodeOf(client, path), AttributeId.Value.uid(), null, new DataValue(new org.eclipse.milo.opcua.stack.core.types.builtin.Variant(v))) // null-ok: Milo indexRange
      client.write(java.util.List.of(wv))

    it("shows the served unit's value on its own node, not on the last unit's"):
      withTwoUnits { (client, _) =>
        readAttr(client, nodeOf(client, "U-01/packml/Status/UnitModeCurrent"), AttributeId.Value).getValue.getValue shouldBe
          java.lang.Integer.valueOf(2)
        readAttr(client, nodeOf(client, "U-02/packml/Status/UnitModeCurrent"), AttributeId.Value).getValue.getValue shouldBe
          java.lang.Integer.valueOf(0)
      }

    it("routes a write on the served unit's node under that unit's scope"):
      withTwoUnits { (client, stub) =>
        write(client, "U-01/packml/Command/CntrlCmd", java.lang.Integer.valueOf(2))
        stub.writes.toArray.toSeq shouldBe Seq("TestCell/U-01/packml/Command/CntrlCmd")
      }

    it("never routes a write on another unit's node to the source"):
      withTwoUnits { (client, stub) =>
        write(client, "U-02/packml/Command/CntrlCmd", java.lang.Integer.valueOf(2))
        write(client, "U-02/runtime/phase_cmd/Start", java.lang.Boolean.TRUE)
        stub.writes.isEmpty shouldBe true
      }

    // SIGMA F_0112 — the server answers a mistyped write Bad; the run must not apply it either.
    it("never routes a write the server refused"):
      withTwoUnits { (client, stub) =>
        val wv = new org.eclipse.milo.opcua.stack.core.types.structured.WriteValue(
          nodeOf(client, "U-01/packml/Command/CntrlCmd"), AttributeId.Value.uid(), null, // null-ok: Milo indexRange
          new DataValue(new org.eclipse.milo.opcua.stack.core.types.builtin.Variant("two")))
        client.write(java.util.List.of(wv)).getResults()(0).isGood shouldBe false
        stub.writes.isEmpty shouldBe true
      }

    it("says on an unbound unit's folders that no source serves it"):
      withTwoUnits { (client, _) =>
        val d = readAttr(client, nodeOf(client, "U-02/packml"), AttributeId.Description)
          .getValue.getValue.asInstanceOf[LocalizedText].getText
        d should include("not bound")
      }

  // SIGMA F_0056 — each consumer's interface statuses, where the SCADA exports address them.
  describe("OpcServer.loadProject — interface status nodes"):

    val iface = SigmaProject(
      cells = Vector(ProcessCell("TestCell", "Test", Vector(
        unit.copy(id = "U-01", controller = Some("PLC-1")),
        unit.copy(id = "U-02", equipmentModules = Vector.empty, controller = Some("PLC-2"))))),
      controllers = Vector(
        Controller("PLC-1", id = Some("PL1")), Controller("PLC-2", id = Some("PL2"))),
      interfaces = Vector(Interface("Tank", "PLC-1", Vector("PLC-2"),
        selections = Vector(MemberSelection.OfSignal(Tag("TT-01-01-01"))))))

    it("serves CommLost and VersionMismatch under the consumer, FALSE, at NodePaths' address"):
      withProject(iface) { client =>
        Interfaces.Statuses.foreach { s =>
          val n = new NodeId(nsIdx(client), NodePaths.interfaceStatus("PLC-2", "PL1_PL2_Tank", s))
          readAttr(client, n, AttributeId.DataType).getValue.getValue shouldBe StdIds.Boolean
          readAttr(client, n, AttributeId.Value).getValue.getValue shouldBe java.lang.Boolean.FALSE
        }
        browse(client, new NodeId(nsIdx(client), "PLC-1")).map(_.getBrowseName.getName) should not contain "interfaces"
      }
