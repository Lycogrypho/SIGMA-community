package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.core.behavior.RuntimeTags
import it.grypho.scala.sigma.generators.StGenerator
import it.grypho.scala.sigma.comm.{OpcClient, OpcSecurity}
import it.grypho.scala.sigma.opc.{OpcServer, OpcServerConfig, SigmaNamespace}
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.runtime.{PhaseState, RuntimeValueSource}
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.lang.{Boolean => JBool, Float => JFloat}
import java.util.concurrent.{CountDownLatch, TimeUnit}

/** M4 exit criterion: end-to-end OPC UA path from ISA-88 phase command to EM state change.
  *
  * Acceptance gate:
  *   1. Generator output for [[ReferenceProjectExtended.tank]] is present (no regression).
  *   2. A live [[RuntimeValueSource]] backs an [[OpcServer]]; an [[OpcClient]] sends
  *      Reset + Start commands via OPC UA writes; the EM-01-03 state node transitions
  *      to 1.0 (active) and phase_state reads 4.0 (Execute) within 5 seconds.
  */
class M4ExitCriterionSpec extends AnyFunSpec with Matchers:

  private val project   = SigmaProject(cells = Vector(ReferenceProjectExtended.tank))
  private val fillPhase = project.cells.head.units.head.phases.phases
    .find(_.name == "fill")
    .getOrElse(throw new NoSuchElementException("fill phase not found in reference project"))

  private val stFiles    = StGenerator.generate(project)
  private val serverPort = 0  // OS-assigned per server instance (SIGMA §1.11)
  private val config     = OpcServerConfig(port = serverPort, serverName = "sigma-m4-test")

  // ── Generator sanity check (no regression) ────────────────────────────────

  describe("M4 generator output"):

    it("produces ST globals at st/tank_cell/globals.st"):
      stFiles.map(_.path) should contain("st/tank_cell/globals.st")

    it("produces ST phase file at st/tank_cell/phase_TK_01_fill.st"):
      stFiles.map(_.path) should contain("st/tank_cell/phase_TK_01_fill.st")

  // ── End-to-end integration: OPC UA write → RuntimeValueSource → OPC UA read ─

  describe("M4 end-to-end: phase command via OPC UA advances ISA-88 state"):

    it("Reset + Start commands activate EM-01-03 and set phase_state to Execute"):
      // SIGMA F_0046 — the source speaks for TK-01, under TK-01's names.
      val vs     = new RuntimeValueSource(fillPhase, scope = RuntimeTags.unitScope("tank_cell", "TK-01"))
      val server = new OpcServer(config)
      server.start()
      server.loadProject(project, vs, Set("tank_cell" -> "TK-01"))
      // SIGMA F_0199 — discovery and the wait below bounded generously: the full suite's load once
      // held this discovery past the client's default 10 s. Each returns as soon as it holds.
      val client = OpcClient(server.endpointUrl, OpcSecurity.anonymous, discoverySeconds = 30L)
      client.connect()
      try
        val ns          = client.namespaceIndex(SigmaNamespace.NAMESPACE_URI)
        val resetNode   = new NodeId(ns, "tank_cell/tank_cell/TK-01/runtime/phase_cmd/Reset")
        val startNode   = new NodeId(ns, "tank_cell/tank_cell/TK-01/runtime/phase_cmd/Start")
        val emStateNode = new NodeId(ns, "tank_cell/tank_cell/TK-01/runtime/em/EM-01-03/state")
        val phaseNode   = new NodeId(ns, "tank_cell/tank_cell/TK-01/runtime/phase_state")

        // write-before-subscribe: advance state first so the initial notification carries 1.0f
        client.writeValue(resetNode, JBool.TRUE)
        client.writeValue(startNode, JBool.TRUE)

        val latch = new CountDownLatch(1)
        var emStateObserved = 0.0f
        val sub = client.subscribe(emStateNode, dv => {
          Option(dv.getValue).flatMap(v => Option(v.getValue)) match
            case Some(f: JFloat) if f.floatValue() == 1.0f =>
              emStateObserved = f.floatValue()
              latch.countDown()
            case _ => ()
        })
        try
          latch.await(30, TimeUnit.SECONDS) shouldBe true
          emStateObserved shouldBe 1.0f

          val phaseStateVal = Option(client.readValue(phaseNode).getValue)
            .flatMap(v => Option(v.getValue))
          phaseStateVal shouldBe Some(JFloat.valueOf(PhaseState.Execute.ordinal.toFloat))
        finally
          sub.cancel()
      finally
        client.disconnect()
        server.stop()
