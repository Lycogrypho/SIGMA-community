package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.{OpcClient, OpcSecurity}
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.SimAcRequest
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.runtime.AcRecordState
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.util.UUID

/** SIGMA F_0097 step 5 - a `CM_AC`'s faceplate as the simulation's status carries it: the requests with
  * their answers, the page action called out, the faults by name; and the real [[SimController]]
  * reporting the run's controllers. `hmi`'s tests run with no contract (SIGMA F_0164), so every code is
  * its number here; the contract's labels are tested where it is installed. */
class AcFaceplateSpec extends AnyFunSpec with Matchers:

  import AcFaceplateSpec.*

  describe("a record as its faceplate"):

    val n = AcFaceplate.node("AC-01", record)

    it("labels every code as its number when no contract is installed"):
      (n.mode, n.acaMode, n.station, n.phase, n.refusal, n.event) shouldBe
        ("code 2", "code 2", "code 0", "code 6", "code 0", "code 18")
      n.autotune shouldBe SimAcRequest(2, 1, "code 1")
      n.restore shouldBe SimAcRequest(0, 0, "code 0")

    it("carries the versions, the fitness, the readiness and whether the ACA drives the outputs"):
      (n.active, n.ready, n.modelVersion, n.bestVersion) shouldBe (true, true, 4, 3)
      n.modelFitness shouldBe 0.92
      n.eventCount shouldBe 7

    it("calls out an action from the ACA's page, and names the faults raised now"):
      n.pageAction shouldBe true
      n.faults shouldBe Vector("PageAction")

    it("says when a code is not one the contract lists"):
      AcFaceplate.node("AC-01", AcRecordState(Map("Status_Phase" -> 99.0))).phase shouldBe "code 99"

  describe("in the simulation's status"):

    it("lists the viewed unit's controllers, as the run's scan leaves them"):
      val cs = scanned()
      cs.map(_.tag) shouldBe Vector("AC-01")
      cs.head.active shouldBe false
      (cs.head.mode, cs.head.refusal) shouldBe ("code 0", "code 0")

object AcFaceplateSpec:

  /** A record as an ACA leaves it, its codes from every list the faceplate labels. */
  val record: AcRecordState = AcRecordState(Map("Status_Active" -> 1.0, "Mode" -> 2.0, "Status_Mode" -> 2.0,
    "Status_Phase" -> 6.0, "Status_Refusal" -> 0.0, "Status_Ready" -> 1.0, "Model_Version" -> 4.0,
    "Model_Fitness" -> 0.92, "Best_Version" -> 3.0, "Best_Fitness" -> 0.95, "Autotune_Request" -> 2.0,
    "Autotune_Answered" -> 1.0, "Autotune_Result" -> 1.0, "Event_Code" -> 18.0, "Event_Count" -> 7.0,
    "Fault_PageAction" -> 1.0, "Fault_AcaStale" -> 0.0))

  private val ac = AcConfig(
    identity = AcId(UUID.fromString("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57")), kind = "follow", aca = "edge-1", ts = 2,
    inputs = Vector(AcInput("L", CmRef(Tag("LT-01")), "%")),
    outputs = Vector(AcOutput("S", CmRef(Tag("SC-01")), "%")))
  private val em = EquipmentModule("EM-01", "skid", controlModules = Vector(PrimitiveCM(CmType.AI, Tag("LT-01"), "level"),
    PrimitiveCM(CmType.AO, Tag("SC-01"), "speed"), PrimitiveCM(CmType.AC, Tag("AC-01"), "ctl", ac = Some(ac))))
  val project: SigmaProject = SigmaProject(cells = Vector(ProcessCell("Plant", "Plant", Vector(
    ProcessUnit("U-01", "u", ConditionCatalog(Map.empty), Vector(em),
      Phases(PhaseModelKind.StateMachine, Vector(Phase("run", PhaseSlot.Flat(), PhaseSlot.Flat()))))))))

  /** The controllers of [[project]]'s unit after one paused step of a real [[SimController]]. */
  def scanned(): Vector[it.grypho.scala.sigma.hmicore.SimAcNode] =
    val port = { val s = new java.net.ServerSocket(0); try s.getLocalPort finally s.close() }
    val sim  = new SimController(OpcTestClient(s"opc.tcp://127.0.0.1:$port/sigma"), () => project)
    sim.start("Plant", "U-01", "run") match
      case Right(()) => ()
      case Left(e)   => throw IllegalStateException(s"the run did not start: $e")
    try
      sim.pause()
      sim.step()
      sim.status.controllers
    finally sim.stop()
