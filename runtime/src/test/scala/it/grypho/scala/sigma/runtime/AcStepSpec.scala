package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.util.UUID

/** SIGMA F_0096 step 8 - one `CM_AC` scan as the template runs it, the loop closed in-process by a fake
  * ACA of the trivial kind `follow` (each target the gain times its source plus the offset, as
  * AIACE's `follow` sets it): pacing, the fallback, the take on `aca.cycle`, clamp, rate, dead-band,
  * the Learn band, the staged edit, the counters and the latched reports. */
class AcStepSpec extends AnyFunSpec with Matchers:

  private val ac = AcConfig(
    identity = AcId(UUID.fromString("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57")), kind = "follow", aca = "edge-1", ts = 2,
    inputs = Vector(AcInput("L", CmRef(Tag("LT-01")), "%", range = AcRange(0, 100))),
    outputs = Vector(AcOutput("S", CmRef(Tag("SC-01")), "%", AcRange(10, 90), rate = 5.0, AcRange(40, 60), 0.5)))

  /** The fake ACA: on every new `plc.cycle`, each target is `gain` times its input plus `offset`,
    * written before `aca.cycle` answers the cycle; the heartbeat moves each time. */
  private final case class FollowAca(gain: Double, offset: Double, contract: Double = Major * 100.0,
                                     alive: Boolean = true):
    def respond(s: AcRecordState): AcRecordState =
      if !alive || s("Plc_Cycle") == s("Aca_Cycle") then s
      else s.set("Output1_Target", gain * s("Input1_Value") + offset)
        .set("Aca_Heartbeat", s("Aca_Heartbeat") + 1).set("Aca_Contract", contract)
        .set("Aca_Cycle", s("Plc_Cycle"))

  /** `seconds` scans each with the tick, the plant reading `level` and the AO at `ao`; the ACA
    * answers after each scan, as it would within the next one. */
  private def run(s0: AcRecordState, seconds: Int, aca: FollowAca, level: Double = 50, ao: Double = 30): AcRecordState =
    (1 to seconds).foldLeft(s0) { (s, _) =>
      val read: Tag => Double = t => if t == Tag("LT-01") then level else ao
      aca.respond(AcStep.scan(AcStep.wire(s, ac, read), tick = true))
    }

  /** The record's contract major. `runtime`'s tests see no contract (SIGMA F_0164), which leaves it 0;
    * the scan is the same for any major, so the spec sets the one AIACE publishes. */
  private val Major = 2

  private val start = AcStep.initial(ac, 42).set("Config_ContractMajor", Major.toDouble)
  private val on    = start.set("Mode", 2.0)

  it("starts from the configuration's values"):
    (start("Config_Checksum"), start("Config_Ts"), start("Output1_Rate"), start("Edit_Output1_LearnLo")) shouldBe
      (42.0, 2.0, 5.0, 40.0)

  describe("pacing"):

    it("beats every second and publishes every Ts, the inputs latched"):
      val s = run(start, 5, FollowAca(1, 0, alive = false), level = 33)
      (s("Plc_Heartbeat"), s("Plc_Cycle"), s("Input1_Value")) shouldBe (5.0, 2.0, 33.0)
      AcStep.scan(start, tick = false)("Plc_Heartbeat") shouldBe 0.0

  describe("inactive"):

    it("tracks its AO, in mode Off, so the return is bumpless"):
      val s = run(start, 4, FollowAca(1, 0), ao = 30)
      (s.flag("Status_Active"), s("Output1_Applied"), s("Output1_Taken")) shouldBe (false, 30.0, 30.0)

    it("in Manual, with a stale ACA or another contract major, and with a refusal"):
      run(on.set("Station", 1.0), 4, FollowAca(1, 0)).flag("Status_Active") shouldBe false
      // the last heartbeat is seen in the first quiet scan; stale after StaleCycles x Ts = 6 more
      val stale = run(run(on, 4, FollowAca(1, 0)), 7, FollowAca(1, 0, alive = false))
      (stale.flag("Status_Active"), stale.flag("Fault_AcaStale"), stale("Output1_Applied")) shouldBe (false, true, 30.0)
      val other = run(on, 4, FollowAca(1, 0, contract = (Major - 1) * 100.0 + 1))
      (other.flag("Status_Active"), other.flag("Fault_Contract")) shouldBe (false, true)
      val refusing = run(on.set("Status_Refusal", 8.0), 4, FollowAca(1, 0))
      (refusing.flag("Status_Active"), refusing.flag("Fault_Refused")) shouldBe (false, true)

  describe("active"):

    it("takes the target in the scan aca.cycle changes and ramps to it at its rate"):
      // the ACA first answers the cycle published in scan 2, so scan 3 is the first active one
      run(on, 2, FollowAca(1, 0), level = 50).flag("Status_Active") shouldBe false
      val first = run(on, 3, FollowAca(1, 0), level = 50)
      (first.flag("Status_Active"), first("Output1_Taken"), first("Output1_Applied")) shouldBe (true, 50.0, 35.0)
      val ramped = run(first, 3, FollowAca(1, 0), level = 50)
      ramped("Output1_Applied") should be > first("Output1_Applied")
      ramped("Output1_Applied") - first("Output1_Applied") should be <= 15.0
      run(ramped, 10, FollowAca(1, 0), level = 50)("Output1_Applied") shouldBe 50.0

    it("clamps the target to its range, and to its Learn band while the ACA excites"):
      run(on, 30, FollowAca(2, 0), level = 50)("Output1_Applied") shouldBe 90.0
      run(on.set("Status_Phase", 2.0), 30, FollowAca(2, 0), level = 50)("Output1_Applied") shouldBe 60.0

    it("applies no change inside its dead-band"):
      val settled = run(on, 30, FollowAca(1, 0), level = 50)
      run(settled, 6, FollowAca(1, 0.4), level = 50)("Output1_Applied") shouldBe 50.0
      run(settled, 6, FollowAca(1, 0.6), level = 50)("Output1_Applied") shouldBe 50.6

    it("falls back to its AO when the ACA goes quiet, and returns from where the AO is"):
      val driving = run(on, 30, FollowAca(1, 0), level = 50)
      val fallen  = run(driving, 7, FollowAca(1, 0, alive = false), ao = 20)
      (fallen.flag("Status_Active"), fallen("Output1_Applied")) shouldBe (false, 20.0)
      val back = run(fallen, 2, FollowAca(1, 0), level = 50, ao = 20)
      back.flag("Status_Active") shouldBe true
      back("Output1_Applied") shouldBe 25.0 +- 1e-9

  describe("the staged edit"):

    it("is applied whole on its command, advancing the revision"):
      val edited = start.set("Edit_Output1_Rate", 1.0).set("Edit_Input1_RangeHi", 80.0).set("Commands_ParamApply", true)
      val s = AcStep.scan(edited, tick = false)
      (s("Output1_Rate"), s("Input1_RangeHi"), s("Param_Revision"), s.flag("Fault_ParamRefused")) shouldBe (1.0, 80.0, 1.0, false)
      s.flag("Commands_ParamApply") shouldBe false

    it("is refused whole when a check fails, the live set kept"):
      val bad = start.set("Edit_Output1_Rate", 1.0).set("Edit_Output1_LearnHi", 95.0).set("Commands_ParamApply", true)
      val s = AcStep.scan(bad, tick = false)
      (s("Output1_Rate"), s("Param_Revision"), s.flag("Fault_ParamRefused")) shouldBe (5.0, 0.0, true)

  describe("requests and reports"):

    it("advances a request counter once per rising edge, however long the command is held"):
      val held = (1 to 3).foldLeft(start)((s, _) => AcStep.scan(s.set("Commands_Autotune", true), tick = false))
      held("Autotune_Request") shouldBe 1.0
      AcStep.scan(AcStep.scan(held, tick = false).set("Commands_Autotune", true), tick = false)("Autotune_Request") shouldBe 2.0

    it("latches a page action and a model change no request answered, from the second aca.cycle, until acknowledged"):
      def cycle(s: AcRecordState, c: Double) = AcStep.scan(s.set("Aca_Cycle", c), tick = false)
      val first = cycle(start.set("Event_Count", 7.0).set("Event_Code", 18.0).set("Model_Version", 3.0), 1)
      (first.flag("Fault_PageAction"), first.flag("Fault_ModelUnasked")) shouldBe (false, false)
      val page = cycle(first.set("Event_Count", 8.0).set("Model_Version", 4.0), 2)
      (page.flag("Fault_PageAction"), page.flag("Fault_ModelUnasked")) shouldBe (true, true)
      val answered = cycle(first.set("Model_Version", 4.0).set("Autotune_Answered", 1.0), 2)
      answered.flag("Fault_ModelUnasked") shouldBe false
      val acked = AcStep.scan(page.set("Commands_AlmAck", true), tick = false)
      (acked.flag("Fault_PageAction"), acked.flag("Fault_ModelUnasked")) shouldBe (false, false)

    describe("a model change"):

      /** The second `aca.cycle` after one that carried model 3 and event 7: the model moves to 4, with
        * what `more` writes beside it. */
      def moved(more: (String, Double | Boolean)*): AcRecordState =
        def put(s: AcRecordState, fields: Seq[(String, Double | Boolean)]): AcRecordState =
          fields.foldLeft(s) { case (r, (name, value)) => value match
            case d: Double  => r.set(name, d)
            case b: Boolean => r.set(name, b)
          }
        val first = AcStep.scan(put(start, Seq("Adaptation_Allowed" -> false, "Event_Count" -> 7.0,
          "Event_Code" -> 19.0, "Model_Version" -> 3.0, "Aca_Cycle" -> 1.0)), tick = false)
        AcStep.scan(put(first, Seq("Model_Version" -> 4.0, "Aca_Cycle" -> 2.0) ++ more), tick = false)

      def unasked(more: (String, Double | Boolean)*): Boolean = moved(more*).flag("Fault_ModelUnasked")

      it("is unasked in control or off, with no event"):
        unasked("Status_Mode" -> 2.0) shouldBe true
        unasked("Status_Mode" -> 0.0) shouldBe true

      it("is expected while the ACA learns, alone or in hybrid"):
        unasked("Status_Mode" -> 1.0) shouldBe false
        unasked("Status_Mode" -> 3.0) shouldBe false

      it("is expected with a request answered"):
        unasked("Status_Mode" -> 2.0, "Autotune_Answered" -> 1.0) shouldBe false
        unasked("Status_Mode" -> 2.0, "Restore_Answered" -> 1.0) shouldBe false

      it("is expected with the PLC's own parameter edit (event 19), in any mode"):
        unasked("Status_Mode" -> 2.0, "Event_Code" -> 19.0, "Event_Count" -> 8.0) shouldBe false
        unasked("Status_Mode" -> 0.0, "Event_Code" -> 19.0, "Event_Count" -> 8.0) shouldBe false

      it("is unasked when event 19 stands from an earlier cycle"):
        unasked("Status_Mode" -> 2.0, "Event_Code" -> 19.0) shouldBe true

      it("is expected with a tuning (event 12) only where the PLC allows adaptation"):
        unasked("Status_Mode" -> 2.0, "Event_Code" -> 12.0, "Event_Count" -> 8.0, "Adaptation_Allowed" -> true) shouldBe false
        unasked("Status_Mode" -> 2.0, "Event_Code" -> 12.0, "Event_Count" -> 8.0) shouldBe true
        unasked("Status_Mode" -> 2.0, "Event_Code" -> 12.0, "Adaptation_Allowed" -> true) shouldBe true

      it("made from the page while learning is reported as the page action alone"):
        val s = moved("Status_Mode" -> 1.0, "Event_Code" -> 18.0, "Event_Count" -> 8.0)
        (s.flag("Fault_PageAction"), s.flag("Fault_ModelUnasked")) shouldBe (true, false)

    it("flags an input out of its range"):
      run(start, 1, FollowAca(1, 0), level = 120).flag("Fault_InputRange") shouldBe true
      run(start, 1, FollowAca(1, 0), level = 99).flag("Fault_InputRange") shouldBe false
