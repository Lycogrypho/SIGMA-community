package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.{OpcClient, OpcSecurity}

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.SimParamNode
import it.grypho.scala.sigma.opc.SigmaNamespace
import it.grypho.scala.sigma.persistence.SigmaProject
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0004 step 6 — a running simulation's parameters, end to end through the real
  * [[SimController]] and its OPC server: the status lists each value with the node it is
  * written through, a write to that node changes it, and a value outside the range is
  * refused and read back as the old one. */
class SimParamSpec extends AnyFunSpec with Matchers:

  private val project = SigmaProject(cells = Vector(ProcessCell("Plant", "Plant", Vector(
    ProcessUnit("U-01", "Mixer", ConditionCatalog(Map.empty),
      Vector(EquipmentModule("EM-01", "Agitator", parameters = Vector(Parameter("speed", "%", 0, 100, Some(40.0))))),
      Phases(PhaseModelKind.StateMachine, Vector(
        Phase("fill", PhaseSlot.Flat(), PhaseSlot.Flat(),
          parameters = Vector(Parameter("rate", "l/s", 0, 90, Some(30.0)))))))))))

  private def freePort(): Int =
    val s = new java.net.ServerSocket(0)
    try s.getLocalPort finally s.close()

  private def withSimulation[A](f: (SimController, OpcClient, Int) => A): A =
    val url = s"opc.tcp://127.0.0.1:${freePort()}/sigma"
    val sim = new SimController(OpcTestClient(url), () => project)
    sim.start("Plant", "U-01", "fill") shouldBe Right(())
    val writer = OpcTestClient(url)
    writer.connect()
    try f(sim, writer, writer.namespaceIndex(SigmaNamespace.NAMESPACE_URI))
    finally
      try writer.disconnect() catch case _: Exception => ()
      sim.stop()

  // SIGMA F_0048 — under the cell's implicit controller, named after it.
  private val root     = NodePaths.unit("Plant", "Plant", "U-01")
  private val rateNode = NodePaths.phaseParam(root, "fill", "rate")

  private def rate(sim: SimController): Double = sim.status.params.find(_.name == "rate").get.value

  it("lists every parameter with its value, range and node"):
    withSimulation { (sim, _, _) =>
      sim.status.params shouldBe Vector(
        SimParamNode("phase", "fill", "rate", "l/s", 0, 90, 30.0, rateNode),
        SimParamNode("em", "EM-01", "speed", "%", 0, 100, 40.0,
          NodePaths.emParam(root, "EM-01", "speed")))
    }

  it("takes a value written to the parameter's node"):
    withSimulation { (sim, writer, ns) =>
      writer.writeValue(new NodeId(ns, rateNode), java.lang.Float.valueOf(55.0f))
      rate(sim) shouldBe 55.0
    }

  // The chain SIGMA F_0004 promised, read where an MES reads it: set through the parameter's
  // node, reported by the PackTags descriptor of that (phase, parameter) slot.
  it("reports a written value on Status.Parameter, the slot an MES reads"):
    withSimulation { (_, client, ns) =>
      val statusValue = new NodeId(ns, s"$root/packml/Status/Parameter/1/Value")
      client.readValue(statusValue).getValue.getValue shouldBe java.lang.Float.valueOf(30.0f)
      client.writeValue(new NodeId(ns, rateNode), java.lang.Float.valueOf(55.0f))
      client.readValue(statusValue).getValue.getValue shouldBe java.lang.Float.valueOf(55.0f)
    }

  // SIGMA F_0045 — a line controller's value through PackML: written to Command.Parameter,
  // taken at the next command.
  it("takes a value written to Command.Parameter when the next command is taken"):
    withSimulation { (sim, client, ns) =>
      def at(member: String) = new NodeId(ns, s"$root/packml/Command/$member")
      client.writeValue(at("Parameter/1/Value"), java.lang.Float.valueOf(55.0f))
      rate(sim) shouldBe 30.0
      client.writeValue(at("CntrlCmd"), java.lang.Integer.valueOf(CommandRegistry.cntrlCmd("Reset")))
      client.writeValue(at("CmdChangeRequest"), java.lang.Boolean.TRUE)
      rate(sim) shouldBe 55.0
    }

  // SIGMA F_0120 — the panel addresses the nodes the run's server built, from the project the run
  // started from, not from the project being edited meanwhile: a controller reassigned during
  // the run moves no node until a reload.
  it("keeps addressing the run's nodes after the project is edited during the run"):
    val url = s"opc.tcp://127.0.0.1:${freePort()}/sigma"
    @volatile var current = project
    val sim = new SimController(OpcTestClient(url), () => current)
    sim.start("Plant", "U-01", "fill") shouldBe Right(())
    val writer = OpcTestClient(url)
    writer.connect()
    try
      current = project.copy(cells = project.cells.map(_.copy(controller = Some("PLC-9"))))
      val node = sim.status.params.find(_.name == "rate").map(_.node)
      node shouldBe Some(rateNode)
      writer.writeValue(new NodeId(writer.namespaceIndex(SigmaNamespace.NAMESPACE_URI), rateNode),
        java.lang.Float.valueOf(55.0f))
      rate(sim) shouldBe 55.0
      sim.status.modelChanged shouldBe true
    finally
      try writer.disconnect() catch case _: Exception => ()
      sim.stop()

  it("refuses a value outside the range, and the node reads back the one it kept"):
    withSimulation { (sim, writer, ns) =>
      writer.writeValue(new NodeId(ns, rateNode), java.lang.Float.valueOf(150.0f))
      rate(sim) shouldBe 30.0
      writer.readValue(new NodeId(ns, rateNode)).getValue.getValue shouldBe java.lang.Float.valueOf(30.0f)
    }
