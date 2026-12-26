package it.grypho.scala.sigma.hmifrontend

import it.grypho.scala.sigma.hmicore.Doubles
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0089 — `Doubles.render` on Scala.js. The same table runs on the JVM in
  * `hmicore.DoublesSpec`; the two must agree, which is the point. */
class DoublesRenderSpec extends AnyFunSpec with Matchers:

  private val table = Vector(
    1.0 -> "1", -40.0 -> "-40", -0.0 -> "0", 0.25 -> "0.25", 123.456 -> "123.456",
    1.0e-5 -> "0.00001", 1.23e-5 -> "0.0000123", 1.0e-7 -> "1E-7", (0.1 + 0.2) -> "0.30000000000000004",
    2.5e15 -> "2.5E+15", 1.5e20 -> "1.5E+20",
    Double.NaN -> "NaN", Double.PositiveInfinity -> "Infinity", Double.NegativeInfinity -> "-Infinity")

  it("spells every value as the JVM does"):
    table.map((d, _) => Doubles.render(d)) shouldBe table.map(_._2)

  it("differs from the browser's toString exactly where the platforms disagree"):
    1.0e-5.toString shouldBe "0.00001"
    1.5e20.toString shouldBe "150000000000000000000"
    Doubles.render(1.5e20) shouldBe "1.5E+20"
