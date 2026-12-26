package it.grypho.scala.sigma.opc

import org.eclipse.milo.opcua.sdk.core.{AccessLevel, Reference}
import org.eclipse.milo.opcua.sdk.server.{AddressSpace, ManagedNamespaceWithLifecycle, OpcUaServer}
import org.eclipse.milo.opcua.sdk.server.nodes.{UaFolderNode, UaVariableNode}
import org.eclipse.milo.opcua.stack.core.types.builtin.{LocalizedText, NodeId, StatusCode}
import org.eclipse.milo.opcua.stack.core.types.structured.WriteValue
import it.grypho.scala.sigma.core.behavior.{
  BoolSignal, CmFaults, IntSignal, PackTagGroup, PackTagRegistry, RealSignal, RuntimeTags, ScadaDirection, ScadaSource, ScadaType,
  SignalValue, Subscription, Tag, ValueSource}
import it.grypho.scala.sigma.core.behavior.ScadaAddresses

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** The SCADA blocks as the controllers' own OPC UA servers publish them (SIGMA F_0066; SIGMA DesignNotes
  * §5.59): one namespace per URI the project's controllers publish in, each block member under
  * the node id its controller's brand spells
  * ([[it.grypho.scala.sigma.core.behavior.ScadaAddresses ScadaAddresses]]) — so one SCADA configuration
  * reads and writes the simulation and the plant alike. The per-module address space
  * ([[SigmaNamespace]], SIGMA F_0058) stays beside it.
  *
  * A member reads the runtime name of what it mirrors, for the units `boundUnits` names. What
  * the simulation does not compute is served as the plant's would read in it: a module
  * enabled (the simulation runs its modules enabled, SIGMA DesignNotes §5.59), no link lost. A
  * module's fault reads the run, which raises it from its cause or a forcing (SIGMA F_0101). A member the SCADA writes goes where the generated input copy puts it: a parameter,
  * a PackTags `Command` member, a module's auto/manual switch and manual value; a module's
  * enable, disable, acknowledge and clear are accepted and change nothing.
  *
  * A `CM_AC`'s members (SIGMA F_0097) read and write its record as the run serves it,
  * `RuntimeTags.acMember` in the unit's scope: what the SCADA reads, what the ACA writes, the
  * staged edit, its apply and the acknowledge, which the run's scan takes as the PLC's would.
  *
  * @param uri    the namespace these points are published in
  * @param points every SCADA block member published in `uri`
  * @param acTags each configured `CM_AC` by (cell name, tag) ([[it.grypho.scala.sigma.core.behavior.ScadaBlocks.acTags ScadaBlocks.acTags]])
  */
final class ScadaNamespace(
    server:      OpcUaServer,
    uri:         String,
    points:      Vector[ScadaAddresses.Point],
    valueSource: Option[ValueSource] = None,
    boundUnits:  Option[Set[(String, String)]] = None,
    acTags:      Set[(String, String)] = Set.empty
) extends ManagedNamespaceWithLifecycle(server, uri):

  // Milo 1.2 (SIGMA F_0190): the address space samples its monitored items itself, as
  // `SubscriptionModel`, now deprecated, did for it.
  private val readers = mutable.LinkedHashMap.empty[Tag, Vector[UaVariableNode]]
  private val writers = mutable.HashMap.empty[NodeId, (SignalValue => Unit, Option[Tag])]
  private var subs    = List.empty[Subscription]
  /** Every member that is a module's fault, as `CmFaults` lists them. */
  private val faultMembers: Set[String] = CmFaults.byType.values.flatten.map(_.member).toSet

  getLifecycleManager().addStartupTask(() => build())
  getLifecycleManager().addShutdownTask(() => subs.foreach(_.cancel()))

  private def build(): Unit =
    val folders = mutable.HashMap.empty[String, UaFolderNode]
    def folder(id: String, name: String, parent: NodeId): UaFolderNode =
      folders.getOrElseUpdate(id, makeFolder(id, name, parent))
    for p <- points do
      val ctrl  = folder(s"sigma:${p.server.ident}", p.server.ident, StdNodeIds.ObjectsFolder)
      val block = folder(s"sigma:${p.server.ident}/${p.block.name}", p.block.name, ctrl.getNodeId)
      bind(p, variable(p, block))
    for vs <- valueSource do
      subs = readers.toList.map { (t, nodes) =>
        vs.subscribe(t, sv => nodes.foreach(n => n.setValue(OpcValues.toDataValue(sv, n.getDataType))))
      }
      for (t, nodes) <- readers; sv <- vs.read(t); n <- nodes do n.setValue(OpcValues.toDataValue(sv, n.getDataType))

  /** Binds `node` to what `p` mirrors, when a value source serves its unit. */
  private def bind(p: ScadaAddresses.Point, node: UaVariableNode): Unit =
    val bound = p.block.unit.forall(u => boundUnits.forall(_.contains(p.block.cell -> u)))
    for vs <- valueSource if bound do
      val scope = p.block.unit.fold("")(RuntimeTags.unitScope(p.block.cell, _))
      def scoped(local: String) = Tag(scope + local)
      def ac(t: String) = acTags(p.block.cell -> t)
      val read: Option[Tag] = p.member.source match
        case ScadaSource.ModuleValue(t)                     => Some(Tag(t))
        case ScadaSource.ModuleMember(t, "Status_Auto")     => Some(scoped(RuntimeTags.cmAuto(t)))
        // SIGMA F_0101 — a fault, as the run raises it from its cause or a forcing.
        case ScadaSource.ModuleMember(t, m) if faultMembers(m) => Some(Tag(RuntimeTags.cmFault(t, m)))
        // SIGMA F_0097 — a controller's record member, read and written as the run holds it.
        case ScadaSource.ModuleMember(t, m) if ac(t)        => Some(scoped(RuntimeTags.acMember(t, m)))
        case ScadaSource.ModuleCommand(t, m) if ac(t)       => Some(scoped(RuntimeTags.acMember(t, m)))
        case ScadaSource.ModuleMember(_, _)                 => None
        case ScadaSource.EmState(path)                      => Some(scoped(RuntimeTags.emIndex(path)))
        case ScadaSource.UnitState                          => Some(scoped(RuntimeTags.unitState))
        case ScadaSource.UnitMode                           =>
          Some(scoped(PackTagRegistry.runtimeTag(PackTagGroup.Status, "UnitModeCurrent")))
        case ScadaSource.PhaseParam(ph, x)                  => Some(scoped(RuntimeTags.paramPhase(ph, x)))
        case ScadaSource.EmParam(path, x)                   => Some(scoped(RuntimeTags.paramEm(path, x)))
        case ScadaSource.PackCommand(m)                     => Some(scoped(PackTagRegistry.runtimeTag(PackTagGroup.Command, m)))
        case ScadaSource.ModuleCommand(t, "Commands_ManIn" | "Val_ManIn") => Some(scoped(RuntimeTags.cmManIn(t)))
        case ScadaSource.ModuleCommand(_, _)                => None
        case ScadaSource.InterfaceStatus(_, _)              => None
      read.foreach(t => readers(t) = readers.getOrElse(t, Vector.empty) :+ node)
      if p.writable then
        // A text commands nothing (SIGMA F_0014): `asBool` takes it as false.
        val write: Option[SignalValue => Unit] = p.member.source match
          case ScadaSource.ModuleCommand(t, "Commands_EnableAutoCmd") =>
            Some(sv => if sv.asBool then vs.write(scoped(RuntimeTags.cmAuto(t)), BoolSignal(true)))
          case ScadaSource.ModuleCommand(t, "Commands_EnableManCmd") =>
            Some(sv => if sv.asBool then vs.write(scoped(RuntimeTags.cmAuto(t)), BoolSignal(false)))
          // SIGMA F_0010 — an internal module's reset, which the run applies at once.
          case ScadaSource.ModuleCommand(t, "Commands_Reset") =>
            Some(sv => if sv.asBool then vs.write(scoped(RuntimeTags.cmReset(t)), BoolSignal(true)))
          case ScadaSource.ModuleCommand(_, _) if read.isEmpty => None
          case _ => read.map(t => (sv: SignalValue) => vs.write(t, sv))
        write.foreach(w => writers(node.getNodeId) = (w, read))

  private def variable(p: ScadaAddresses.Point, parent: UaFolderNode): UaVariableNode =
    val dataType = p.member.dataType match
      case ScadaType.Bool => StdNodeIds.Boolean
      case ScadaType.Int  => StdNodeIds.Int32
      case ScadaType.Real => StdNodeIds.Float
      case ScadaType.Text => StdNodeIds.String
    val access = if p.block.direction == ScadaDirection.FromScada then AccessLevel.READ_WRITE else AccessLevel.READ_ONLY
    val node = new UaVariableNode.UaVariableNodeBuilder(getNodeContext())
      .setNodeId(newNodeId(p.nodeId))
      .setAccessLevel(access)
      .setUserAccessLevel(access)
      .setBrowseName(newQualifiedName(p.member.name))
      .setDisplayName(LocalizedText.english(p.member.name))
      .setDataType(dataType)
      .setTypeDefinition(StdNodeIds.BaseDataVariableType)
      .build()
    // A module reads enabled in the simulation, which runs its modules so; all else from zero.
    val enabled = p.member.source match
      case ScadaSource.ModuleMember(_, "Status_Enabled") => true
      case _                                             => false
    node.setValue(OpcValues.toDataValue(BoolSignal(enabled), dataType))
    getNodeManager().addNode(node)
    node.addReference(new Reference(node.getNodeId, StdNodeIds.Organizes, parent.getNodeId.expanded(), false))
    node

  private def makeFolder(id: String, name: String, parentId: NodeId): UaFolderNode =
    val folder = new UaFolderNode(getNodeContext(), newNodeId(id), newQualifiedName(name), LocalizedText.english(name))
    getNodeManager().addNode(folder)
    folder.addReference(new Reference(folder.getNodeId, StdNodeIds.Organizes, parentId.expanded(), false))
    folder

  /** A write the server accepted lands as the generated input copy would apply it (SIGMA F_0112:
    * only those); the node then shows what the source holds, so a write the source refused
    * reads back the old value. */
  override def write(ctx: AddressSpace.WriteContext, writeValues: java.util.List[WriteValue]): java.util.List[StatusCode] =
    val statuses = super.write(ctx, writeValues)
    for
      vs <- valueSource.toList
      wv <- OpcValues.accepted(writeValues, statuses)
      (w, read) <- writers.get(wv.getNodeId)
    do
      OpcValues.fromDataValue(wv.getValue).foreach(w)
      for t <- read; now <- vs.read(t); n <- readers.getOrElse(t, Vector.empty) do
        n.setValue(OpcValues.toDataValue(now, n.getDataType))
    statuses

object ScadaNamespace:
  /** One namespace per URI the project's controllers publish their SCADA blocks in. */
  def all(
      server: OpcUaServer, points: Vector[ScadaAddresses.Point], valueSource: Option[ValueSource],
      boundUnits: Option[Set[(String, String)]], acTags: Set[(String, String)] = Set.empty
  ): Vector[ScadaNamespace] =
    points.map(_.server.namespaceUri).distinct.map(uri =>
      ScadaNamespace(server, uri, points.filter(_.server.namespaceUri == uri), valueSource, boundUnits, acTags))
