package it.grypho.scala.sigma.runtime

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class RuntimeModelSpec extends AnyFunSpec with Matchers:

  describe("PhaseState"):
    it("covers all 17 PackML states"):
      val states = PhaseState.values.toSet
      states should contain allOf (
        PhaseState.Clearing, PhaseState.Stopped, PhaseState.Starting,
        PhaseState.Idle, PhaseState.Suspended, PhaseState.Execute,
        PhaseState.Stopping, PhaseState.Aborting, PhaseState.Aborted,
        PhaseState.Holding, PhaseState.Held, PhaseState.Unholding,
        PhaseState.Suspending, PhaseState.Unsuspending, PhaseState.Resetting,
        PhaseState.Completing, PhaseState.Complete
      )
      states.size shouldBe 17

  describe("PhaseCommand"):
    // Nine PackML commands plus Done, SIGMA's name for Execute's state-complete
    // signal. Restart became Unhold in M42.4; Suspend and Unsuspend are new.
    it("covers the 9 PackML commands plus Done"):
      PhaseCommand.values.size shouldBe 10
      PhaseCommand.values.map(_.toString).toSet shouldBe Set(
        "Start", "Stop", "Reset", "Hold", "Unhold",
        "Suspend", "Unsuspend", "Abort", "Clear", "Done")

  describe("SignalValue"):
    it("treats 0.0 as OFF and any non-zero as ON"):
      SignalValue(0.0).isOff shouldBe true
      SignalValue(0.0).isOn  shouldBe false
      SignalValue(1.0).isOn  shouldBe true
      SignalValue(-0.1).isOn shouldBe true

    it("preserves the numeric value for analog signals"):
      SignalValue(98.6).value shouldBe 98.6

  describe("SignalMap"):
    val sm = SignalMap.of("TT-01" -> 85.0, "XV-01" -> 1.0, "LT-01" -> 0.0)

    it("looks up present tags"):
      sm.get("TT-01") shouldBe Some(SignalValue(85.0))
      sm.get("XV-01") shouldBe Some(SignalValue(1.0))

    it("returns None for absent tags"):
      sm.get("GHOST") shouldBe None

    it("returns OFF (0.0) for absent tags via getOrOff"):
      sm.getOrOff("GHOST") shouldBe SignalValue(0.0)
      sm.getOrOff("TT-01") shouldBe SignalValue(85.0)

    it("empty map has no readings"):
      SignalMap.empty.readings shouldBe empty
      SignalMap.empty.get("any") shouldBe None

  describe("EmActivation"):
    it("active constructor sets Some state"):
      EmActivation.active("EM-01", "heating").activeState shouldBe Some("heating")

    it("idle constructor sets None"):
      EmActivation.idle("EM-02").activeState shouldBe None

  describe("RuntimeSnapshot"):
    it("initial snapshot starts Stopped with no activations at t=0"):
      val snap = RuntimeSnapshot.initial()
      snap.phaseState  shouldBe PhaseState.Stopped
      snap.activations shouldBe empty
      snap.elapsedMs   shouldBe 0L

    it("initial snapshot accepts a pre-filled signal map"):
      val signals = SignalMap.of("LT-01" -> 500.0)
      val snap    = RuntimeSnapshot.initial(signals)
      snap.signals.get("LT-01") shouldBe Some(SignalValue(500.0))

    it("snapshot fields are accessible and correct after construction"):
      val snap = RuntimeSnapshot(
        phaseState  = PhaseState.Execute,
        activations = Vector(EmActivation.active("EM-01", "heating")),
        signals     = SignalMap.of("TT-01" -> 72.0),
        elapsedMs   = 3000L
      )
      snap.phaseState            shouldBe PhaseState.Execute
      snap.activations.head.emId shouldBe "EM-01"
      snap.elapsedMs             shouldBe 3000L
