package it.grypho.scala.sigma.hmicore

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0089 — `Doubles.render` on the JVM. The same table runs on Scala.js in
  * `hmifrontend.DoublesRenderSpec`; the two must agree, which is the point. */
class DoublesSpec extends AnyFunSpec with Matchers:

  private val table = Vector(
    1.0 -> "1", -40.0 -> "-40", -0.0 -> "0", 0.25 -> "0.25", 123.456 -> "123.456",
    1.0e-5 -> "0.00001", 1.23e-5 -> "0.0000123", 1.0e-7 -> "1E-7", (0.1 + 0.2) -> "0.30000000000000004",
    2.5e15 -> "2.5E+15", 1.5e20 -> "1.5E+20",
    Double.NaN -> "NaN", Double.PositiveInfinity -> "Infinity", Double.NegativeInfinity -> "-Infinity")

  it("spells every value as the browser does"):
    table.map((d, _) => Doubles.render(d)) shouldBe table.map(_._2)

  it("differs from the JVM's toString exactly where the platforms disagree"):
    1.0.toString shouldBe "1.0"
    Doubles.render(1.0) shouldBe "1"
