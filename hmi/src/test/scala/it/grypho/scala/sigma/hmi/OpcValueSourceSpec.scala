package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.{OpcClient, OpcValueSource, OpcSecurity}

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.opc.{OpcServer, OpcServerConfig, SigmaNamespace}
import it.grypho.scala.sigma.persistence.SigmaProject
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.util.concurrent.{CountDownLatch, TimeUnit}

class OpcValueSourceSpec extends AnyFunSpec with Matchers:

  // ── Fixture: same CM topology as OpcClientSpec, treated as the "soft PLC" ──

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

  private val serverPort = 0  // OS-assigned per server instance (SIGMA §1.11)
  private val config     = OpcServerConfig(port = serverPort, serverName = "sigma-plc-test")

  private def withSource[A](f: OpcValueSource => A): A =
    val server = new OpcServer(config)
    server.start()
    server.loadProject(project)
    val client = OpcTestClient(server.endpointUrl)
    client.connect()
    val ns = client.namespaceIndex(SigmaNamespace.NAMESPACE_URI)
    val mapping: Map[Tag, NodeId] = Map(
      Tag("HT-01-01-01") -> new NodeId(ns, "TestCell/TestCell/U-01/EM-01/HT_01_01_01"),
      Tag("TT-01-01-01") -> new NodeId(ns, "TestCell/TestCell/U-01/EM-01/TT_01_01_01"),
      Tag("M.01.01.01")  -> new NodeId(ns, "TestCell/TestCell/U-01/EM-01/M_01_01_01")
    )
    val vs = OpcValueSource(client, mapping)
    try f(vs)
    finally
      client.disconnect()
      server.stop()

  // ── Tests ──────────────────────────────────────────────────────────────────

  describe("OpcValueSource.read"):

    it("returns BoolSignal(false) for a DO node at initial value"):
      withSource { vs =>
        vs.read(Tag("HT-01-01-01")) shouldBe Some(BoolSignal(false))
      }

    it("returns RealSignal(0.0f) for an AI node at initial value"):
      withSource { vs =>
        vs.read(Tag("TT-01-01-01")) shouldBe Some(RealSignal(0.0f))
      }

    it("returns None for a tag not present in the mapping"):
      withSource { vs =>
        vs.read(Tag("UNKNOWN")) shouldBe None
      }

  describe("OpcValueSource.write"):

    it("writes BoolSignal(true) to a DO node and reads it back"):
      withSource { vs =>
        vs.write(Tag("HT-01-01-01"), BoolSignal(true))
        vs.read(Tag("HT-01-01-01")) shouldBe Some(BoolSignal(true))
      }

    it("writes RealSignal(42.5f) to an AO node and reads it back"):
      withSource { vs =>
        vs.write(Tag("M.01.01.01"), RealSignal(42.5f))
        vs.read(Tag("M.01.01.01")) shouldBe Some(RealSignal(42.5f))
      }

    it("silently ignores writes to tags absent from the mapping"):
      withSource { vs =>
        noException should be thrownBy vs.write(Tag("UNKNOWN"), BoolSignal(true))
      }

  describe("OpcValueSource group operations (SIGMA F_0093)"):

    it("writes a set in one request and reads it back as one, every tag Good"):
      withSource { vs =>
        val set = Vector(Tag("HT-01-01-01") -> BoolSignal(true), Tag("M.01.01.01") -> RealSignal(12.5f))
        vs.writeAll(set) shouldBe Map(Tag("HT-01-01-01") -> WriteResult.Good, Tag("M.01.01.01") -> WriteResult.Good)
        vs.readAll(set.map(_._1) :+ Tag("TT-01-01-01")) shouldBe
          (set.toMap + (Tag("TT-01-01-01") -> RealSignal(0.0f)))
      }

    it("answers Bad for an unmapped tag and for a value of the wrong type, and writes the rest"):
      withSource { vs =>
        val results = vs.writeAll(Vector(
          Tag("UNKNOWN")     -> BoolSignal(true),
          Tag("HT-01-01-01") -> RealSignal(1.0f),   // a Float on a Boolean node: the server refuses it
          Tag("M.01.01.01")  -> RealSignal(3.0f)))
        results(Tag("M.01.01.01")) shouldBe WriteResult.Good
        results(Tag("UNKNOWN")) shouldBe a[WriteResult.Bad]
        results(Tag("HT-01-01-01")) shouldBe a[WriteResult.Bad]
        vs.read(Tag("M.01.01.01")) shouldBe Some(RealSignal(3.0f))
      }

    it("leaves an unmapped tag out of a group read"):
      withSource { vs =>
        vs.readAll(Vector(Tag("UNKNOWN"), Tag("HT-01-01-01"))) shouldBe Map(Tag("HT-01-01-01") -> BoolSignal(false))
      }

  describe("OpcValueSource.subscribe"):

    it("delivers the current value on the first publish cycle (write before subscribe)"):
      withSource { vs =>
        vs.write(Tag("HT-01-01-01"), BoolSignal(true))
        val latch = new CountDownLatch(1)
        var received: Option[SignalValue] = None
        val sub = vs.subscribe(Tag("HT-01-01-01"), v => {
          if v == BoolSignal(true) then
            received = Some(v)
            latch.countDown()
        })
        try
          latch.await(30, TimeUnit.SECONDS) shouldBe true
          received shouldBe Some(BoolSignal(true))
        finally
          sub.cancel()
      }

    it("cancel on a no-mapping subscription does not throw"):
      withSource { vs =>
        val sub = vs.subscribe(Tag("UNKNOWN"), _ => ())
        noException should be thrownBy sub.cancel()
      }
