package it.grypho.scala.sigma.opc

import it.grypho.scala.sigma.comm.{OpcClient, OpcSecurity}
import it.grypho.scala.sigma.core.behavior.BoolSignal
import org.eclipse.milo.opcua.sdk.core.{AccessLevel, Reference}
import org.eclipse.milo.opcua.sdk.server.{ManagedNamespaceWithLifecycle, OpcUaServer, OpcUaServerConfig, OpcUaServerConfigLimits}
import org.eclipse.milo.opcua.sdk.server.nodes.{UaFolderNode, UaVariableNode}
import org.eclipse.milo.opcua.stack.core.types.builtin.LocalizedText
import org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.{UInteger, Unsigned}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.util.concurrent.{CyclicBarrier, Executors, TimeUnit}

/** Folder `a` under Objects holds folder `b` and the variables `v1` to `v7`; `b` holds `a` and `v1`
  * again. OPC UA allows both: an address space is a graph, not a tree. */
private class LoopNamespace(server: OpcUaServer) extends ManagedNamespaceWithLifecycle(server, "urn:test:loop"):

  private def folder(name: String): UaFolderNode =
    val node = new UaFolderNode(getNodeContext(), newNodeId(name), newQualifiedName(name), LocalizedText.english(name))
    getNodeManager().addNode(node)
    node

  private def variable(name: String): UaVariableNode =
    val node = new UaVariableNode.UaVariableNodeBuilder(getNodeContext())
      .setNodeId(newNodeId(name))
      .setAccessLevel(AccessLevel.READ_ONLY)
      .setUserAccessLevel(AccessLevel.READ_ONLY)
      .setBrowseName(newQualifiedName(name))
      .setDisplayName(LocalizedText.english(name))
      .setDataType(StdNodeIds.Boolean)
      .setTypeDefinition(StdNodeIds.BaseDataVariableType)
      .build()
    node.setValue(OpcValues.toDataValue(BoolSignal(true), StdNodeIds.Boolean))
    getNodeManager().addNode(node)
    node

  getLifecycleManager.addStartupTask { () =>
    val (a, b) = (folder("a"), folder("b"))
    val vs     = (1 to 7).map(i => variable(s"v$i"))
    a.addReference(new Reference(a.getNodeId, StdNodeIds.Organizes, StdNodeIds.ObjectsFolder.expanded(), false))
    a.addOrganizes(b)
    vs.foreach(a.addOrganizes(_))
    b.addOrganizes(a)
    b.addOrganizes(vs.head)
  }

/** F_0034 — what the client does with a server that is not as tidy as SIGMA's own, and with two threads
  * that connect it at once. */
class OpcClientServerSpec extends AnyFunSpec with Matchers:

  /** A server of a [[LoopNamespace]] that returns at most `perNode` references at a time (0: all), the
    * Milo server behind it, and a client, not yet connected. */
  private def withServer[A](perNode: Int)(f: (OpcUaServer, OpcClient) => A): A =
    val limits = new OpcUaServerConfigLimits:
      override def getMaxReferencesPerNode(): UInteger = Unsigned.uint(perNode)
    var milo   = Option.empty[OpcUaServer]
    val server = new OpcServer(OpcServerConfig(port = 0, serverName = "sigma-untidy"), (c, t) =>
      val s = new OpcUaServer(OpcUaServerConfig.copy(c).setLimits(limits).build(), t)
      milo = Some(s)
      s)
    server.start()
    val client = new OpcClient(server.endpointUrl, OpcSecurity.anonymous, 60L)
    try
      val s = milo.getOrElse(fail("no server was built"))
      server.publish(Vector(new LoopNamespace(s)))
      f(s, client)
    finally
      client.disconnect()
      server.stop()

  private val names = (1 to 7).map(i => s"v$i").toVector

  /** The names of the variables found in the loop's namespace. */
  private def found(client: OpcClient): Vector[String] =
    val ns = client.namespaceIndex("urn:test:loop")
    client.browseVariables().filter(_.nodeId.getNamespaceIndex.intValue == ns).map(_.browseName)

  describe("OpcClient, browsing"):

    it("finds each variable once in folders that hold each other"):
      withServer(perNode = 0) { (_, client) =>
        client.connect()
        found(client).sorted shouldBe names
      }

    it("reads every page of a server that returns a node's children a few at a time"):
      withServer(perNode = 3) { (_, client) =>
        client.connect()
        val ns = client.namespaceIndex("urn:test:loop")
        val a  = client.browse().find(_.nodeId.getNamespaceIndex.intValue == ns).getOrElse(fail("folder a not found"))
        client.browse(a.nodeId).map(_.browseName).sorted shouldBe "b" +: names
      }

  describe("OpcClient, connected by several threads at once"):

    it("leaves no session open once it is disconnected"):
      withServer(perNode = 0) { (milo, client) =>
        val threads = 4
        val pool    = Executors.newFixedThreadPool(threads)
        val start   = new CyclicBarrier(threads)
        try
          val runs = Vector.fill(threads)(pool.submit[Unit] { () => start.await(); client.connect() })
          runs.foreach(_.get(120, TimeUnit.SECONDS))
          client.isConnected shouldBe true
          milo.getSessionManager.getAllSessions.size shouldBe 1
          client.disconnect()
          milo.getSessionManager.getAllSessions.size shouldBe 0
        finally pool.shutdownNow()
      }
