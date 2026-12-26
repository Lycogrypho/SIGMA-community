package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*
// `execute` renamed: ScalaTest's suites have a method of that name, which would shadow it.
import it.grypho.scala.sigma.core.behavior.dsl.{device, emRef, execute as inExecute, phase, stateRef}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.util.UUID

/** SIGMA F_0096 steps 7 and 8 - a `CM_AC` in a run of its cell: its record starting as the download
  * leaves it, scanned on the run's clock after its EM's state writes it, its faults raised from
  * the record, and served under `ac/<tag>/<member>`, where a fake ACA (a constant target) closes
  * the loop through the run's own names: fallback, take, rate, stale return. */
class AcRunSpec extends AnyFunSpec with Matchers:

  private val ac = AcConfig(
    identity = AcId(UUID.fromString("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57")), kind = "follow", aca = "edge-1", ts = 2,
    inputs = Vector(AcInput("L", CmRef(Tag("LT-01")), "%", range = AcRange(0, 100))),
    outputs = Vector(AcOutput("S", CmRef(Tag("SC-01")), "%", AcRange(10, 90), rate = 5.0, AcRange(40, 60), 0.5)))
  private val controller = PrimitiveCM(CmType.AC, Tag("AC-01"), "ctl", ac = Some(ac))
  private val em = EquipmentModule("EM-01", "skid",
    controlModules = Vector(PrimitiveCM(CmType.AI, Tag("LT-01"), "level"), PrimitiveCM(CmType.AO, Tag("SC-01"), "speed"),
      controller),
    states = Vector(State("Running", Vector(
      Command(CmRef(Tag("AC-01")), "mode", Some(CommandValue.Literal(2))),
      Command(CmRef(Tag("SC-01")), "set", Some(CommandValue.Ac(Tag("AC-01"), "S", CommandValue.Literal(25))))))))
  private val unit = ProcessUnit("U-01", "u", ConditionCatalog(Map.empty), Vector(em),
    Phases(PhaseModelKind.StateMachine, Vector(phase("run")(inExecute(device(emRef("EM-01"), stateRef("Running")))))))
  private val cell = ProcessCell("A", "a", Vector(unit))

  /** The unit's source in Execute: a run starts Stopped, so Reset to Idle, then Start. */
  private def running(): (CellRun, RuntimeValueSource) =
    val run = CellRun(cell, UnitMode.standard).fold(e => fail(e), identity)
    val vs  = run.source("U-01").getOrElse(fail("no U-01"))
    Vector("Reset", "Start").foreach { c =>
      vs.write(vs.tag(RuntimeTags.cmd(c)), BoolSignal(true))
      (1 to 3).foreach(_ => run.stepOnce())
    }
    (run, vs)

  private def member(vs: RuntimeValueSource, m: String): Tag = vs.tag(RuntimeTags.acMember("AC-01", m))
  private def number(s: Option[SignalValue]): Double = s match
    case Some(IntSignal(i))  => i.toDouble
    case Some(RealSignal(f)) => f.toDouble
    case Some(BoolSignal(b)) => if b then 1.0 else 0.0
    case other               => fail(s"no number: $other")
  private def ao(run: CellRun): Double = number(run.read(Tag("SC-01")))

  /** The fake ACA, after a scan: on a new `Plc_Cycle`, the target, a heartbeat, its contract and
    * the cycle answered, each written through the run's names as an OPC client would. */
  private def answer(vs: RuntimeValueSource, target: Double): Unit =
    def rd(m: String) = number(vs.read(member(vs, m)))
    if rd("Plc_Cycle") != rd("Aca_Cycle") then
      vs.write(member(vs, "Output1_Target"), RealSignal(target.toFloat))
      vs.write(member(vs, "Aca_Heartbeat"), IntSignal(rd("Aca_Heartbeat").toInt + 1))
      vs.write(member(vs, "Aca_Contract"), IntSignal(AcContract.Major * 100))
      vs.write(member(vs, "Aca_Cycle"), IntSignal(rd("Plc_Cycle").toInt))

  /** A stand-in for the contract's checksum, which `runtime` cannot see (SIGMA F_0164): a DINT, negative,
    * that only this controller of this unit takes. */
  private object Checksum extends AcEntryChecksum:
    def checksum(c: ProcessCell, u: ProcessUnit, cm: PrimitiveCM, a: AcConfig): Int =
      if (c.name, u.id, cm.tag, a) == (cell.name, unit.id, controller.tag, ac) then -1234567890 else 0

  it("starts the record as the download leaves it, its checksum the port's, a DINT exact"):
    val (_, vs) = AcEntryChecksum.using(Checksum)(running())
    vs.read(member(vs, "Config_Checksum")) shouldBe Some(IntSignal(-1234567890))
    number(vs.read(member(vs, "Config_Ts"))) shouldBe 2.0

  it("is commanded by its EM's state; with no ACA its AO takes the fallback and the stale fault rises"):
    val (run, vs) = running()
    (1 to 10).foreach(_ => run.stepOnce())
    vs.acRecords("AC-01")("Mode") shouldBe 2.0
    ao(run) shouldBe 25.0
    number(run.read(Tag(RuntimeTags.cmFault("AC-01", "Fault_AcaStale")))) shouldBe 1.0

  it("drives its AO at its rate once an ACA answers, and gives it back when the ACA goes stale"):
    val (run, vs) = running()
    (1 to 20).foreach { _ => run.stepOnce(); answer(vs, 60) }
    vs.acRecords("AC-01").flag(AcRecord.Active) shouldBe true
    ao(run) shouldBe 60.0
    number(run.read(Tag(RuntimeTags.cmFault("AC-01", "Fault_AcaStale")))) shouldBe 0.0
    // a new target is taken in the scan after the ACA answers a cycle, one per Ts = 2 s
    (1 to 4).foreach { _ => run.stepOnce(); answer(vs, 70) }
    ao(run) should (be > 60.0 and be <= 70.0)
    (1 to 12).foreach(_ => run.stepOnce())
    vs.acRecords("AC-01").flag(AcRecord.Active) shouldBe false
    ao(run) shouldBe 25.0

  it("refuses a write to a member its record does not have"):
    val (_, vs) = running()
    vs.write(member(vs, "Bogus"), RealSignal(1f))
    vs.snapshot.refusal.map(_.reason) shouldBe Some("no controller of this run has this member")
