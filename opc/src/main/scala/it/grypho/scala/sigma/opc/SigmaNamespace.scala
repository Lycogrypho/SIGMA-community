package it.grypho.scala.sigma.opc

import org.eclipse.milo.opcua.sdk.core.{AccessLevel, Reference}
import org.eclipse.milo.opcua.sdk.server.{AddressSpace, ManagedNamespaceWithLifecycle, OpcUaServer}
import org.eclipse.milo.opcua.sdk.server.nodes.{UaFolderNode, UaVariableNode}
import org.eclipse.milo.opcua.stack.core.types.builtin.{DataValue, LocalizedText, NodeId, StatusCode, Variant}
import org.eclipse.milo.opcua.stack.core.types.structured.WriteValue
import it.grypho.scala.sigma.core.behavior.{
  BoolSignal, CmFaults, CmType, CommandRegistry, CompositeCm, ControlModule, ControllerLayout, Devices, EquipmentModule,
  Interfaces,
  NodePaths, PackTag, PackTagExtent, PackTagGroup, PackTagLayout, PackTagRegistry, PackTagShape, PackTagSource,
  PackTagType, Parameter, ParameterKind, PrimitiveCM, ProcessCell, ProcessUnit, RealSignal, RuntimeTags, SignalValue,
  Subscription, Tag, ValueSource}
import it.grypho.scala.sigma.persistence.SigmaProject

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

object SigmaNamespace:
  val NAMESPACE_URI: String = "urn:sigma:address-space"

  /** PackML phase command names exposed as write-only OPC UA nodes under `runtime/phase_cmd/`.
    *
    * From [[it.grypho.scala.sigma.core.behavior.CommandRegistry CommandRegistry]] since M42.12. Written out by hand this list had gone
    * stale without anyone noticing: it still offered `Restart`, which M42 removed,
    * and offered no `Unhold`, `Suspend` or `Unsuspend`, which M42 added — so the
    * server published one command the runtime would ignore and withheld three it
    * would have accepted. */
  val PhaseCommandNames: Seq[String] = CommandRegistry.commands

  // `phaseParamNode` and `emParamNode` lived here (SIGMA F_0004 step 6); every node path is
  // `core.behavior.NodePaths` since SIGMA F_0048, so the exports and the HMI read the same one.

/** Standard OPC UA namespace-0 node identifiers used to build the address space.
  *
  * Milo 1.0 moved these well-known constants into the package-private `NodeIds0`
  * superclass of `NodeIds`; Scala cannot reach Java static fields inherited
  * through a subclass, so they are reconstructed here from their fixed OPC UA
  * numeric identifiers (Part 6 / the standard NodeId set — these never change). */
private object StdNodeIds:
  val Boolean:              NodeId = new NodeId(0, 1)
  val Int32:                NodeId = new NodeId(0, 6)
  val Float:                NodeId = new NodeId(0, 10)
  val String:               NodeId = new NodeId(0, 12)
  val Organizes:            NodeId = new NodeId(0, 35)
  val HasComponent:         NodeId = new NodeId(0, 47)
  val BaseDataVariableType: NodeId = new NodeId(0, 63)
  val ObjectsFolder:        NodeId = new NodeId(0, 85)

/** Populates the Milo address space from a [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]].
  *
  * Hierarchy: Objects → {cell} → {unit} → {em} → {tag variable}
  * Node IDs are path strings: `"cellName/unitId/emId/tagName"`.
  *
  * Each runtime node is bound under its unit's scoped name, `<cell>/<unit>/<local>`
  * ([[it.grypho.scala.sigma.core.behavior.RuntimeTags RuntimeTags]], SIGMA F_0046), and only
  * for the units `boundUnits` names; another unit's nodes exist but stay unbound.
  *
  * When `valueSource` is supplied, each unit also gets a `runtime/` subtree:
  *   - `runtime/phase_state`         — Float, READ_ONLY  (ISA-88 outer-state ordinal)
  *   - `runtime/phase_mode`          — Float, READ_WRITE (PackML unit-mode number, M42.12)
  *   - `runtime/phase_cmd/{Name}`    — Boolean, WRITE_ONLY (triggers PhaseCommand)
  *   - `runtime/em/{emId}/state`     — Float, READ_ONLY  (1.0 active / 0.0 idle)
  *   - `runtime/param/phase/{phase}/{name}`, `runtime/param/em/{emPath}/{name}` —
  *                                     Float, READ_WRITE (a parameter's value, SIGMA F_0004)
  *
  * and, when the unit has phases, its PackTags (M42.17) under `packml/`:
  *   - `packml/Command/{Member}`     — READ_WRITE; `CntrlCmd` + `CmdChangeRequest` and
  *                                     `UnitMode` + `UnitModeChangeRequest` drive the unit
  *   - `packml/Status/{Member}`, `packml/Admin/{Member}` — READ_ONLY
  *   - an array member is a folder of elements `{Member}/{i}` or `{Member}/{i}/{j}`;
  *     a descriptor array holds `{i}/ID`, `Name`, `Unit`, `Value`
  *   Types follow `PackTagRegistry` (Int32 / Boolean / Float / String); a stub is
  *   present, zero and read-only, with its reason in the node's Description.
  *
  * OPC UA writes to command nodes are routed to `valueSource.write()`; listener
  * callbacks from `valueSource` update the corresponding READ_ONLY node values.
  */
class SigmaNamespace(
  server:      OpcUaServer,
  project:     SigmaProject,
  valueSource: Option[ValueSource] = None,
  /** The (cell, unit) pairs `valueSource` serves; `None` for every unit (SIGMA F_0046). A
    * simulation serves one unit, and binding the others to it is what made their nodes
    * show and command the simulated unit. */
  boundUnits:  Option[Set[(String, String)]] = None
) extends ManagedNamespaceWithLifecycle(server, SigmaNamespace.NAMESPACE_URI):

  // Milo 1.2 (SIGMA F_0190): the address space samples its monitored items itself, as
  // `SubscriptionModel`, now deprecated, did for it.

  // runtime node maps — only populated when valueSource is defined. Keyed by the
  // *scoped* tag (SIGMA F_0046), so two units never share an entry.
  private val nodeByTag   = mutable.HashMap.empty[Tag, UaVariableNode]
  private val tagByNodeId = mutable.HashMap.empty[NodeId, Tag]
  /** Bound tags whose value is read once at build, so a node shows the truth from the
    * first browse: the PackTags and the parameter values (SIGMA F_0004). */
  private val readAtBuild = mutable.Set.empty[Tag]
  private var runtimeSubs = List.empty[Subscription]

  /** One unit's bindings: each runtime node under the unit's scoped name
    * ([[it.grypho.scala.sigma.core.behavior.RuntimeTags RuntimeTags]]), and nothing at
    * all when no source serves the unit — its nodes then neither update nor route a
    * write anywhere, rather than reaching another unit's state. */
  private final class UnitBinding(val scope: String, val bound: Boolean):
    def reads(local: String, node: UaVariableNode): Unit =
      if bound then
        val t = Tag(scope + local)
        nodeByTag(t) = node
        if local.startsWith(PackTagRegistry.runtimeTagPrefix) || local.startsWith(RuntimeTags.paramPrefix) then
          readAtBuild += t
    def writes(local: String, nodeId: NodeId): Unit =
      if bound then tagByNodeId(nodeId) = Tag(scope + local)
    /** Marks a subtree an unbound unit still shows, so a client can tell why it is zero. */
    def describe(folder: UaFolderNode): Unit =
      if !bound then folder.setDescription(LocalizedText.english(
        "not bound: no value source serves this unit (SIGMA F_0046)"))

  getLifecycleManager().addStartupTask(() => buildAddressSpace())
  getLifecycleManager().addShutdownTask(() => runtimeSubs.foreach(_.cancel()))

  private def buildAddressSpace(): Unit =
    // SIGMA F_0048 — a root folder per controller, each holding the cells of the units it runs;
    // a cell split across two controllers appears under both, with its own units in each.
    // The cell each controller's generated code is laid out for, whose PackTags extents the
    // nodes must match.
    val laidOut = ControllerLayout.controllerCells(project.cells).map(c => c.name -> c).toMap
    val controllerFolders = mutable.HashMap.empty[String, UaFolderNode]
    for (controller, hosted) <- ControllerLayout.assignment(project.cells) do
      val controllerFolder = makeFolder(controller, controller, StdNodeIds.ObjectsFolder)
      controllerFolders(controller) = controllerFolder
      val cellFolders      = mutable.HashMap.empty[String, UaFolderNode]
      for (cell, unit) <- hosted do
        val cellFolder = cellFolders.getOrElseUpdate(cell.name,
          makeFolder(cell.name, s"$controller/${cell.name}", controllerFolder.getNodeId))
        val unitPath   = NodePaths.unit(controller, cell.name, unit.id)
        val unitFolder = makeFolder(unit.id, unitPath, cellFolder.getNodeId)
        // SIGMA F_0066 — a bound unit's module nodes read the run, which now computes them.
        val bound = valueSource.isDefined && boundUnits.forall(_.contains(cell.name -> unit.id))
        for em <- unit.equipmentModules do
          buildEmFolder(em, unitPath, unitFolder.getNodeId, bound)
        if valueSource.isDefined then
          val binding = UnitBinding(RuntimeTags.unitScope(cell.name, unit.id),
            boundUnits.forall(_.contains(cell.name -> unit.id)))
          val runtime = buildRuntimeNodes(unitPath, unitFolder.getNodeId, unit.equipmentModules, binding)
          buildParamNodes(unitPath, unit, runtime, binding)
          // M42.17 — PackTags for the units that have them in generated code too.
          if PackTagLayout.phasedUnits(cell).exists(_.id == unit.id) then
            buildPackMlNodes(laidOut.getOrElse(controller, cell), unit, unitPath, unitFolder.getNodeId, binding)

    // SIGMA F_0056 — each consumer's interface statuses, where the SCADA exports address them
    // (`NodePaths.interfaceStatus`), so one SCADA configuration works against the simulation
    // and the plant. Always FALSE: a simulated link is never lost and both ends share one
    // layout. (A `commLost(name)` condition reads the run's `iface/<name>/CommLost` signal,
    // which an injection writes (SIGMA F_0101); these nodes do not mirror it yet.)
    val ifaceFolders = mutable.HashMap.empty[String, UaFolderNode]
    for
      // SIGMA F_0063 — and each device interface's, on its controller.
      (ctrl, block, status) <- Interfaces.statusPoints(project.interfaces, project.wiring.ids) ++
                                 Devices.statusPoints(project.deviceInterfaces, project.wiring.ids)
      parent                <- controllerFolders.get(ctrl)
    do
      val root  = ifaceFolders.getOrElseUpdate(ctrl, makeFolder("interfaces", s"$ctrl/interfaces", parent.getNodeId))
      val blockFolder = ifaceFolders.getOrElseUpdate(s"$ctrl/$block",
        makeFolder(block, s"$ctrl/interfaces/$block", root.getNodeId))
      val _ = makeVariable(CmType.DI, status, NodePaths.interfaceStatus(ctrl, block, status), blockFolder, writable = false)

    for vs <- valueSource do
      runtimeSubs = nodeByTag.map { case (tag, node) =>
        vs.subscribe(tag, sv => node.setValue(toDataValue(sv, node.getDataType)))
      }.toList
      // A PackTag reads right from the first browse — UnitModeCurrent is 1, not
      // the node's zero — rather than after the first change pushes it.
      for (tag, node) <- nodeByTag if readAtBuild(tag)
          sv <- vs.read(tag) do
        node.setValue(toDataValue(sv, node.getDataType))

  /** One folder per equipment module, its control-module nodes inside it, and the
    * same again for each inner EM (SIGMA §1.16).
    *
    * **Nested, not flattened into one folder with path-derived names.** An
    * `EmRef` addresses an inner EM by slash path (`arbiter/pump01`) and
    * `StGenerator` names its files from the same path, so nesting is what makes
    * the OPC browse path agree with both. Nothing already published moves: a
    * top-level EM keeps its exact node id and only inner EMs — which had no node
    * at all — are added.
    *
    * In a `bound` unit every node reads the run, and an output is read-only (SIGMA F_0141): the run
    * computes it, so a write would be stored on the node and never reach the run. Manual and
    * auto go through the module's SCADA block commands, in `ScadaNamespace` (SIGMA F_0066). Elsewhere
    * an output stays writable.
    */
  private def buildEmFolder(em: EquipmentModule, parentPath: String, parentId: NodeId, bound: Boolean): Unit =
    def bind(t: Tag, node: UaVariableNode): Unit = if bound then nodeByTag(t) = node
    val emPath   = s"$parentPath/${em.id}"
    val emFolder = makeFolder(em.id, emPath, parentId)
    // SIGMA §1.15 — a composite's channels are addressable I/O like any other, so they
    // get nodes too. Listing only primitives made a composite unmonitorable:
    // written by the PLC, computed by the runtime, absent from the address space.
    for (cmTag, cmType) <- em.controlModules.flatMap(cmPoints) do
      val tag = NodePaths.tagSegment(cmTag.value)
      bind(cmTag, makeVariable(cmType, tag, s"$emPath/$tag", emFolder, writable = cmType.isOutput && !bound))
    // SIGMA F_0068 — each fault a module can raise, a component of its node, where the SCADA
    // exports address it. SIGMA F_0101 — in a bound unit it reads the run, which raises it from its
    // cause or a forcing; FALSE otherwise.
    for
      cm    <- em.controlModules.collect { case p: PrimitiveCM => p }
      fault <- CmFaults.of(cm)
    do
      val cmPath = s"$emPath/${NodePaths.tagSegment(cm.tag.value)}"
      bind(Tag(RuntimeTags.cmFault(cm.tag.value, fault.member)),
        makeFault(fault.member, NodePaths.cmFault(cmPath, fault.member), newNodeId(cmPath)))
    for inner <- em.equipmentModules do
      buildEmFolder(inner, emPath, emFolder.getNodeId, bound)

  private def buildRuntimeNodes(
    unitPath:     String,
    unitParentId: NodeId,
    ems:          Vector[EquipmentModule],
    binding:      UnitBinding
  ): UaFolderNode =
    val runtimePath   = s"$unitPath/runtime"
    val runtimeFolder = makeFolder("runtime", runtimePath, unitParentId)
    binding.describe(runtimeFolder)

    // phase_state — READ_ONLY Float
    val phaseStateNode = makeRuntimeVar(
      "phase_state", s"$runtimePath/phase_state",
      StdNodeIds.Float, AccessLevel.READ_ONLY,
      new DataValue(new Variant(java.lang.Float.valueOf(0.0f))),
      runtimeFolder
    )
    binding.reads(RuntimeTags.phaseState, phaseStateNode)

    // phase_mode - READ_WRITE Float (M42.12). Writable because selecting a mode is
    // what an operator station does; a refused write leaves the value where it was.
    val phaseModeNode = makeRuntimeVar(
      "phase_mode", s"$runtimePath/phase_mode",
      StdNodeIds.Float, AccessLevel.READ_WRITE,
      new DataValue(new Variant(java.lang.Float.valueOf(1.0f))),
      runtimeFolder
    )
    binding.reads(RuntimeTags.phaseMode, phaseModeNode)
    binding.writes(RuntimeTags.phaseMode, phaseModeNode.getNodeId)

    // phase_cmd/ — WRITE_ONLY Boolean per ISA-88 command
    val cmdFolderPath = s"$runtimePath/phase_cmd"
    val cmdFolder     = makeFolder("phase_cmd", cmdFolderPath, runtimeFolder.getNodeId)
    for name <- SigmaNamespace.PhaseCommandNames do
      val nodeId = newNodeId(s"$cmdFolderPath/$name")
      makeRuntimeVar(
        name, s"$cmdFolderPath/$name",
        StdNodeIds.Boolean, AccessLevel.WRITE_ONLY,
        new DataValue(new Variant(java.lang.Boolean.FALSE)),
        cmdFolder
      )
      binding.writes(RuntimeTags.cmd(name), nodeId)

    // em/{path}/state — READ_ONLY Float per Equipment Module, inner EMs included.
    //
    // SIGMA §1.16 — this covered only top-level EMs, while `RuntimeValueSource`
    // publishes `em/{emId}/state` for every activation and an inner EM's
    // activation carries its **slash path** (`arbiter/pump01`, from `EmRef.id`).
    // So an inner EM's state was computed, published, and had nowhere to land.
    val emFolderPath = s"$runtimePath/em"
    val emRootFolder = makeFolder("em", emFolderPath, runtimeFolder.getNodeId)

    def buildEmState(
      ems:        Vector[EquipmentModule],
      parentPath: String,
      parentId:   NodeId,
      tagPrefix:  String
    ): Unit =
      for em <- ems do
        val emSubPath   = s"$parentPath/${em.id}"
        val emSubFolder = makeFolder(em.id, emSubPath, parentId)
        val stateNode   = makeRuntimeVar(
          "state", s"$emSubPath/state",
          StdNodeIds.Float, AccessLevel.READ_ONLY,
          new DataValue(new Variant(java.lang.Float.valueOf(0.0f))),
          emSubFolder
        )
        // The *tag* keeps the flat slash-path form the value source publishes,
        // while the *folders* nest — the browse tree mirrors the model, and the
        // subscription key stays exactly what `RuntimeValueSource` emits.
        val tagPath = if tagPrefix.isEmpty then em.id else s"$tagPrefix/${em.id}"
        binding.reads(RuntimeTags.emState(tagPath), stateNode)
        buildEmState(em.equipmentModules, emSubPath, emSubFolder.getNodeId, tagPath)

    buildEmState(ems, emFolderPath, emRootFolder.getNodeId, "")
    runtimeFolder

  /** `runtime/param/phase/<phase>/<name>` and `runtime/param/em/<emPath>/<name>`, one node
    * per parameter of the unit (SIGMA F_0004 step 6), readable and writable — what an HMI, a SCADA
    * or any OPC client reads and sets a value through. Typed by kind (SIGMA F_0014): Float, Boolean,
    * or String for a `Str` — which, alone, has no PackTags slot, so the set is PackTags' plus
    * the texts, in the slots' order. */
  private def buildParamNodes(unitPath: String, unit: ProcessUnit, runtime: UaFolderNode, binding: UnitBinding): Unit =
    val phaseParams = unit.phases.phases.flatMap(ph => ph.parameters.map(ph.name -> _))
    val emParams    = EquipmentModule.tree(unit.equipmentModules).flatMap((path, em) => em.parameters.map(path -> _))
    if phaseParams.nonEmpty || emParams.nonEmpty then
      val runtimePath = s"$unitPath/runtime"
      val folders     = mutable.HashMap(runtimePath -> runtime)
      /** The folder at `path` under the runtime folder, made with its parents as needed. */
      def folder(path: String): UaFolderNode =
        folders.get(path) match
          case Some(f) => f
          case None =>
            val i = path.lastIndexOf('/')
            val f = makeFolder(path.drop(i + 1), path, folder(path.take(i)).getNodeId)
            folders(path) = f
            f
      def node(pathId: String, local: String, p: Parameter): Unit =
        val i = pathId.lastIndexOf('/')
        val (dataType, zero) = p.kind match
          case ParameterKind.Real => (StdNodeIds.Float, java.lang.Float.valueOf(0.0f))
          case ParameterKind.Bool => (StdNodeIds.Boolean, java.lang.Boolean.FALSE)
          case ParameterKind.Str  => (StdNodeIds.String, "")
        val v = makeRuntimeVar(pathId.drop(i + 1), pathId, dataType, AccessLevel.READ_WRITE,
          new DataValue(new Variant(zero)), folder(pathId.take(i)))
        binding.reads(local, v)
        binding.writes(local, v.getNodeId)
      phaseParams.foreach { (ph, p) =>
        node(NodePaths.phaseParam(unitPath, ph, p.name), RuntimeTags.paramPhase(ph, p.name), p)
      }
      emParams.foreach { (path, p) =>
        node(NodePaths.emParam(unitPath, path, p.name), RuntimeTags.paramEm(path, p.name), p)
      }

  // ── PackTags (M42.17) ───────────────────────────────────────────────────────

  /** One node per `PackTagRegistry` member, under `packml/{Group}/`, in the shape
    * the generated code declares (M42.16a) and sized by the same `PackTagLayout`.
    * Derived members are bound to the value source's `packml/…` tags; a stub is a
    * plain zero node whose Description carries the registry's reason, so an OPC
    * client sees exactly what an integrator reading the generated UDT sees. */
  private def buildPackMlNodes(
      cell: ProcessCell, unit: ProcessUnit, unitPath: String, unitParentId: NodeId, binding: UnitBinding
  ): Unit =
    val counts = PackTagLayout.counts(cell, project.modes)
    val root   = makeFolder("packml", s"$unitPath/packml", unitParentId)
    binding.describe(root)
    // SIGMA F_0004 step 5 — the slots every backend and the simulation number the same way
    // (PackTagLayout): (name, parameter) per phase parameter and per EM parameter.
    val phaseParams = PackTagLayout.phaseSlots(unit).map(s => s.name -> s.param)
    val emParams    = PackTagLayout.emSlots(unit).map(s => s.name -> s.param)

    for group <- PackTagGroup.values do
      val groupPath   = s"$unitPath/packml/$group"
      val groupFolder = makeFolder(group.toString, groupPath, root.getNodeId)
      val writable    = group == PackTagGroup.Command
      val access      = if writable then AccessLevel.READ_WRITE else AccessLevel.READ_ONLY

      for tag <- PackTagRegistry.of(group) do
        val memberPath = s"$groupPath/${tag.name}"
        def element(name: String, pathId: String, parent: UaFolderNode, index: Int*): Unit =
          val node = makePackMlVar(name, pathId, tag.plcType, access, tag, parent)
          // Bound when the simulation can answer it: a derived member, or a Command
          // latch the runtime reads back. A stub stays a zero the client may write.
          if tag.isDerived || writable then
            val local = PackTagRegistry.runtimeTag(group, tag.name, index*)
            binding.reads(local, node)
            if writable then binding.writes(local, node.getNodeId)

        tag.shape match
          case PackTagShape.Scalar =>
            element(tag.name, memberPath, groupFolder)
          case PackTagShape.Values(dims) =>
            val folder = makeFolder(tag.name, memberPath, groupFolder.getNodeId)
            dims.map(counts.of) match
              case Vector(n) =>
                for i <- 1 to n do element(i.toString, s"$memberPath/$i", folder, i)
              case Vector(n, m) =>
                for i <- 1 to n do
                  val row = makeFolder(i.toString, s"$memberPath/$i", folder.getNodeId)
                  for j <- 1 to m do element(j.toString, s"$memberPath/$i/$j", row, i, j)
              case _ => ()
          case PackTagShape.Descriptors(extent) =>
            val folder = makeFolder(tag.name, memberPath, groupFolder.getNodeId)
            val params: Vector[(String, Parameter)] = extent match
              case PackTagExtent.PhaseParameters => phaseParams
              case PackTagExtent.EmParameters    => emParams
              case _                             => Vector.empty
            for i <- 1 to counts.of(extent) do
              val entry = makeFolder(i.toString, s"$memberPath/$i", folder.getNodeId)
              val p     = params.lift(i - 1)
              // ID, Name and Unit are the model's and do not change at run time.
              makeStaticVar("ID",    s"$memberPath/$i/ID",    StdNodeIds.Int32,  java.lang.Integer.valueOf(if p.isDefined then i else 0), entry)
              makeStaticVar("Name",  s"$memberPath/$i/Name",  StdNodeIds.String, p.fold("")(_._1), entry)
              makeStaticVar("Unit",  s"$memberPath/$i/Unit",  StdNodeIds.String, p.fold("")(_._2.unit), entry)
              val value = makePackMlVar("Value", s"$memberPath/$i/Value", PackTagType.Real, access, tag, entry)
              // SIGMA F_0004 step 5 — a reported Value is the parameter's retained value, bound
              // like any derived member. SIGMA F_0045 — Command's is the line's: written here and
              // read back, and taken into the parameter at the next command.
              if p.isDefined then
                val local = s"${PackTagRegistry.runtimeTag(group, tag.name, i)}/Value"
                binding.reads(local, value)
                if writable then binding.writes(local, value.getNodeId)

  private def packMlDataType(t: PackTagType): NodeId = t match
    case PackTagType.Bool => StdNodeIds.Boolean
    case PackTagType.Int  => StdNodeIds.Int32
    case PackTagType.Real => StdNodeIds.Float
    case PackTagType.Text => StdNodeIds.String

  private def zeroOf(t: PackTagType): AnyRef = t match
    case PackTagType.Bool => java.lang.Boolean.FALSE
    case PackTagType.Int  => java.lang.Integer.valueOf(0)
    case PackTagType.Real => java.lang.Float.valueOf(0.0f)
    case PackTagType.Text => ""

  /** The registry's reason beside a stub, its source beside a derived member —
    * the same text the generated code carries as a comment. */
  private def packMlDescription(tag: PackTag): String = tag.source match
    case PackTagSource.Stub(reason)  => s"SIGMA:TODO $reason"
    case PackTagSource.Derived(from) => s"from $from"

  private def makePackMlVar(
    name:   String,
    pathId: String,
    t:      PackTagType,
    access: java.util.Set[AccessLevel],
    tag:    PackTag,
    parent: UaFolderNode
  ): UaVariableNode =
    val node = makeRuntimeVar(name, pathId, packMlDataType(t), access,
      new DataValue(new Variant(zeroOf(t))), parent)
    node.setDescription(LocalizedText.english(packMlDescription(tag)))
    node

  private def makeStaticVar(name: String, pathId: String, dataType: NodeId, value: AnyRef, parent: UaFolderNode): Unit =
    makeRuntimeVar(name, pathId, dataType, AccessLevel.READ_ONLY, new DataValue(new Variant(value)), parent)

  private def makeRuntimeVar(
    name:     String,
    pathId:   String,
    dataType: NodeId,
    access:   java.util.Set[AccessLevel],
    initial:  DataValue,
    parent:   UaFolderNode
  ): UaVariableNode =
    val varNode = new UaVariableNode.UaVariableNodeBuilder(getNodeContext())
      .setNodeId(newNodeId(pathId))
      .setAccessLevel(access)
      .setUserAccessLevel(access)
      .setBrowseName(newQualifiedName(name))
      .setDisplayName(LocalizedText.english(name))
      .setDataType(dataType)
      .setTypeDefinition(StdNodeIds.BaseDataVariableType)
      .build()
    varNode.setValue(initial)
    getNodeManager().addNode(varNode)
    varNode.addReference(new Reference(
      varNode.getNodeId, StdNodeIds.Organizes, parent.getNodeId.expanded(), false
    ))
    varNode

  /** A read-only BOOL component of node `parentId`, FALSE until a run moves it (SIGMA F_0068). */
  private def makeFault(name: String, pathId: String, parentId: NodeId): UaVariableNode =
    val node = new UaVariableNode.UaVariableNodeBuilder(getNodeContext())
      .setNodeId(newNodeId(pathId))
      .setAccessLevel(AccessLevel.READ_ONLY)
      .setUserAccessLevel(AccessLevel.READ_ONLY)
      .setBrowseName(newQualifiedName(name))
      .setDisplayName(LocalizedText.english(name))
      .setDataType(StdNodeIds.Boolean)
      .setTypeDefinition(StdNodeIds.BaseDataVariableType)
      .build()
    node.setValue(new DataValue(new Variant(java.lang.Boolean.FALSE)))
    getNodeManager().addNode(node)
    node.addReference(new Reference(node.getNodeId, StdNodeIds.HasComponent, parentId.expanded(), false))
    node

  private def makeFolder(name: String, pathId: String, parentId: NodeId): UaFolderNode =
    val folder = new UaFolderNode(
      getNodeContext(),
      newNodeId(pathId),
      newQualifiedName(name),
      LocalizedText.english(name)
    )
    getNodeManager().addNode(folder)
    folder.addReference(new Reference(
      folder.getNodeId, StdNodeIds.Organizes, parentId.expanded(), false
    ))
    folder

  /** Every addressable point of a control module: a primitive is one, a
    * composite is its command and feedback channels. */
  private def cmPoints(cm: ControlModule): Vector[(Tag, CmType)] = cm match
    case p: PrimitiveCM => Vector(p.tag -> p.cmType)
    case composite      => CompositeCm.channels(composite).map(ch => ch.tag -> ch.cmType)

  // Takes a `CmType` rather than a `PrimitiveCM` since SIGMA §1.15: the node shape
  // depends only on the type, and a composite channel has no PrimitiveCM to pass.
  private def makeVariable(
      cmType: CmType, tag: String, pathId: String, parent: UaFolderNode, writable: Boolean
  ): UaVariableNode =
    // SIGMA F_0010 — typed by the module's value; SIGMA F_0141 — writable only for an output no run computes.
    val dataType = if cmType.analog then StdNodeIds.Float else StdNodeIds.Boolean
    val access   = if writable then AccessLevel.READ_WRITE else AccessLevel.READ_ONLY

    val varNode = new UaVariableNode.UaVariableNodeBuilder(getNodeContext())
      .setNodeId(newNodeId(pathId))
      .setAccessLevel(access)
      .setUserAccessLevel(access)
      .setBrowseName(newQualifiedName(tag))
      .setDisplayName(LocalizedText.english(tag))
      .setDataType(dataType)
      .setTypeDefinition(StdNodeIds.BaseDataVariableType)
      .build()

    val initial: DataValue =
      if cmType.analog then new DataValue(new Variant(java.lang.Float.valueOf(0.0f)))
      else new DataValue(new Variant(java.lang.Boolean.FALSE))
    varNode.setValue(initial)

    getNodeManager().addNode(varNode)
    varNode.addReference(new Reference(
      varNode.getNodeId, StdNodeIds.Organizes, parent.getNodeId.expanded(), false
    ))
    varNode

  // ── ValueSource bridge: OPC UA writes → valueSource.write() ───────────────

  override def write(
    ctx:         AddressSpace.WriteContext,
    writeValues: java.util.List[WriteValue]
  ): java.util.List[StatusCode] =
    val statuses = super.write(ctx, writeValues)
    for vs <- valueSource do
      for wv <- OpcValues.accepted(writeValues, statuses) do
        for tag <- tagByNodeId.get(wv.getNodeId) do
          fromDataValue(wv.getValue).foreach(sv => vs.write(tag, sv))
          // SIGMA F_0004 step 6 — the attribute write above stored what the client sent; the
          // source may have refused it (a value outside a parameter's range, an undeclared
          // mode). Show what the source holds now, so a refused write reads back the old
          // value rather than the rejected one.
          for node <- nodeByTag.get(tag); now <- vs.read(tag) do
            node.setValue(toDataValue(now, node.getDataType))
    statuses

  // ── Data value conversions: one definition for every namespace (SIGMA F_0066) ──────────────

  private def toDataValue(sv: SignalValue, dataType: NodeId): DataValue = OpcValues.toDataValue(sv, dataType)
  private def fromDataValue(dv: DataValue): Option[SignalValue]         = OpcValues.fromDataValue(dv)
