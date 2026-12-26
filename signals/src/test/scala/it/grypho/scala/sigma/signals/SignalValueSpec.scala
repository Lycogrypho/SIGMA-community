package it.grypho.scala.sigma.signals

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0191 — a value as every numeric reading takes it, the one definition. */
class SignalValueSpec extends AnyFunSpec with Matchers:

  private val values: Vector[SignalValue] =
    Vector(BoolSignal(true), BoolSignal(false), RealSignal(2.5f), RealSignal(-0.4f), RealSignal(0.0f),
      IntSignal(-3), IntSignal(0), TextSignal("on"))

  describe("SignalValue's readings"):

    it("take a value as true when it is not zero, and a text as false"):
      values.map(_.asBool) shouldBe Vector(true, false, true, true, false, true, false, false)

    it("take a bool as 0 or 1 and a text as 0"):
      values.map(_.asDouble) shouldBe Vector(1.0, 0.0, 2.5, -0.4f.toDouble, 0.0, -3.0, 0.0, 0.0)
      values.map(_.asFloat) shouldBe Vector(1.0f, 0.0f, 2.5f, -0.4f, 0.0f, -3.0f, 0.0f, 0.0f)

    it("round a REAL to the nearest integer"):
      values.map(_.asInt) shouldBe Vector(1, 0, 3, 0, 0, -3, 0, 0)
      RealSignal(-2.5f).asInt shouldBe -2   // half rounds up, as Math.round does
