package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.{OpcClient, OpcSecurity}

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.opc.{OpcServer, SigmaNamespace}
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.runtime.PhaseState
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0046 and SIGMA F_0047 — a multi-unit cell through the real [[SimController]] and its OPC
  * server. SIGMA F_0046 scoped every runtime name to its unit: before, every unit's nodes were
  * bound to the one simulated unit through unscoped names, and any unit's command node
  * commanded it. SIGMA F_0047 runs every unit of the cell, each commanded through its own nodes
  * only. */
class SimMultiUnitSpec extends AnyFunSpec with Matchers:

  private def phased(id: String, phase: String) =
    ProcessUnit(id, id, ConditionCatalog(Map.empty), Vector(EquipmentModule(s"EM-$id", id)),
      Phases(PhaseModelKind.StateMachine, Vector(
        Phase(phase, PhaseSlot.Flat(), PhaseSlot.Flat()))))

  // U-01 is simulated and is *not* the last unit: the case the old binding lost.
  private val project = SigmaProject(cells = Vector(ProcessCell("Plant", "Plant",
    Vector(phased("U-01", "fill"), phased("U-02", "drain")))))

  /** A free port for the simulation's server, which must be known before it binds. */
  private def freePort(): Int = OpcServer.freePort()

  private def withSimulation[A](f: (OpcClient, Int) => A): A = withRun((_, c, ns) => f(c, ns))

  private def withRun[A](f: (SimController, OpcClient, Int) => A): A =
    val url = s"opc.tcp://127.0.0.1:${freePort()}/sigma"
    val sim = new SimController(OpcTestClient(url), () => project)
    sim.start("Plant", "U-01", "fill") shouldBe Right(())
    val reader = OpcTestClient(url)
    reader.connect()
    try f(sim, reader, reader.namespaceIndex(SigmaNamespace.NAMESPACE_URI))
    finally
      try reader.disconnect() catch case _: Exception => ()
      sim.stop()

  private def value(c: OpcClient, ns: Int, path: String): AnyRef =
    c.readValue(new NodeId(ns, s"Plant/Plant/$path")).getValue.getValue

  private def eventually(p: => Boolean): Boolean =
    val deadline = System.currentTimeMillis() + 30000   // SIGMA F_0199: generous, returns once p holds
    while !p && System.currentTimeMillis() < deadline do Thread.sleep(20)
    p

  private val idle = java.lang.Float.valueOf(PhaseState.Idle.ordinal.toFloat)

  describe("simulating a cell of two units"):

    it("reports on both units' own PackTags"):
      withSimulation { (c, ns) =>
        value(c, ns, "U-01/packml/Status/UnitModeCurrent") shouldBe java.lang.Integer.valueOf(1)
        value(c, ns, "U-02/packml/Status/UnitModeCurrent") shouldBe java.lang.Integer.valueOf(1)
      }

    it("commands each unit through its own node, and only that unit"):
      withSimulation { (c, ns) =>
        c.writeValue(new NodeId(ns, "Plant/Plant/U-02/runtime/phase_cmd/Reset"), java.lang.Boolean.TRUE)
        eventually(value(c, ns, "U-02/runtime/phase_state") == idle) shouldBe true
        value(c, ns, "U-01/runtime/phase_state") shouldBe java.lang.Float.valueOf(0.0f)   // untouched
        c.writeValue(new NodeId(ns, "Plant/Plant/U-01/runtime/phase_cmd/Reset"), java.lang.Boolean.TRUE)
        eventually(value(c, ns, "U-01/runtime/phase_state") == idle) shouldBe true
      }

    it("takes a command through each unit's PackTags"):
      withSimulation { (c, ns) =>
        def cmd(u: String, m: String) = new NodeId(ns, s"Plant/Plant/$u/packml/Command/$m")
        c.writeValue(cmd("U-02", "CntrlCmd"), java.lang.Integer.valueOf(CommandRegistry.cntrlCmd("Reset")))
        c.writeValue(cmd("U-02", "CmdChangeRequest"), java.lang.Boolean.TRUE)
        eventually(value(c, ns, "U-02/runtime/phase_state") == idle) shouldBe true
        value(c, ns, "U-01/runtime/phase_state") shouldBe java.lang.Float.valueOf(0.0f)
      }

    it("reports the status of the unit asked for, and the run's units"):
      withRun { (sim, _, _) =>
        val st = sim.status(Some("U-02"))
        (st.cell, st.units, st.unit, st.phase) shouldBe
          (Some("Plant"), Vector("U-01", "U-02"), Some("U-02"), Some("drain"))
        sim.status(None).unit shouldBe Some("U-01")
      }

    it("records every started unit, each with its own expectation"):
      withRun { (sim, c, ns) =>
        c.writeValue(new NodeId(ns, "Plant/Plant/U-02/runtime/phase_cmd/Reset"), java.lang.Boolean.TRUE)
        eventually(value(c, ns, "U-02/runtime/phase_state") == idle) shouldBe true
        val sc = sim.record("after reset").toOption.get
        sc.starts shouldBe Vector(ScenarioStart("U-02", "drain"))
        sc.expectations.map(e => (e.unit, e.outerState)) shouldBe Vector((Some("U-02"), "Idle"))
      }

    // F_0017 — recorded at the tick before, it replayed one tick early, or never when made before
    // the first tick.
    it("records an injection at the tick that first reads it, and runs long enough to apply it"):
      withRun { (sim, c, ns) =>
        c.writeValue(new NodeId(ns, "Plant/Plant/U-02/runtime/phase_cmd/Reset"), java.lang.Boolean.TRUE)
        eventually(value(c, ns, "U-02/runtime/phase_state") == idle) shouldBe true
        sim.pause() shouldBe Right(())
        val at = sim.status(None).tickCount
        sim.inject("LT-01", 5.0) shouldBe Right(())
        val expected = Vector(ScenarioInjection(at + 1, Tag("LT-01"), 5.0))
        def recorded() = sim.record("r").fold(fail(_), sc => (sc.injections, sc.ticks, sc.tickProblems))
        recorded() shouldBe (expected, at + 1, Vector.empty)   // paused: the tick that reads it is still to come
        sim.step() shouldBe Right(())
        recorded() shouldBe (expected, at + 1, Vector.empty)
      }

    // Without its first injections a scenario would not replay the run.
    it("refuses to record a run with more injections than it keeps, and still takes them (F_0033)"):
      withRun { (sim, c, ns) =>
        c.writeValue(new NodeId(ns, "Plant/Plant/U-02/runtime/phase_cmd/Reset"), java.lang.Boolean.TRUE)
        eventually(value(c, ns, "U-02/runtime/phase_state") == idle) shouldBe true
        sim.pause() shouldBe Right(())
        (1 to 10000).foreach(i => sim.inject("LT-01", i))
        sim.record("r").map(_.injections.size) shouldBe Right(10000)
        (1 to 5).foreach(_ => sim.inject("LT-01", 7.0) shouldBe Right(()))
        sim.record("r").left.getOrElse("recorded") should include("10000")
      }

    // A reload carries the states over and starts the ticks again; a replay starts every unit from Stopped.
    it("refuses to record a run that was reloaded, until it is started again (F_0051)"):
      withRun { (sim, c, ns) =>
        def reset() =
          c.writeValue(new NodeId(ns, "Plant/Plant/U-02/runtime/phase_cmd/Reset"), java.lang.Boolean.TRUE)
          eventually(sim.status(Some("U-02")).outerState.contains("Idle")) shouldBe true
        reset()
        sim.inject("LT-01", 5.0) shouldBe Right(())
        sim.reload() shouldBe Right(())
        sim.status(Some("U-02")).outerState shouldBe Some("Idle")
        sim.record("r").left.getOrElse("recorded") should include("reloaded")
        sim.stop() shouldBe Right(())
        sim.start("Plant", "U-01", "fill") shouldBe Right(())
        c.disconnect()
        c.connect()
        reset()
        sim.record("r").map(_.injections) shouldBe Right(Vector.empty)
      }
