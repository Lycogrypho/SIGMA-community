package it.grypho.scala.sigma.runtime

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.{EquipmentModule, Parameter, Phase, PhaseSlot}

/** SIGMA F_0004 step 3 — the rules a simulation's parameter values follow, without a run. */
class ParamValuesSpec extends AnyFunSpec with Matchers:

  private val pump  = EquipmentModule("pump01", "pump", parameters = Vector(Parameter("speed", "%", 0.0, 100.0, Some(40.0))))
  private val arb   = EquipmentModule("arbiter", "arbiter",
                        parameters       = Vector(Parameter("Min level", "%", 5.0, 50.0)),
                        equipmentModules = Vector(pump))
  private val fill  = Phase("fill", PhaseSlot.Flat(), PhaseSlot.Flat(),
                        parameters = Vector(Parameter("rate", "%", 10.0, 90.0, Some(30.0))))
  private val drain = Phase("drain", PhaseSlot.Flat(), PhaseSlot.Flat(),
                        parameters = Vector(Parameter("rate", "%", 0.0, 100.0)))

  private val seeded = ParamValues.seed(Vector(fill, drain), Vector(arb))

  private val speed   = ParamKey.OfEm("arbiter/pump01", "speed")
  private val minLvl  = ParamKey.OfEm("arbiter", "Min level")
  private val fillRate = ParamKey.OfPhase("fill", "rate")

  describe("seeding"):

    it("holds every phase and EM parameter, inner EMs included, at its starting value"):
      seeded.values shouldBe Map(
        speed                           -> 40.0,
        minLvl                          -> 5.0,   // no initial: the minimum
        fillRate                        -> 30.0,
        ParamKey.OfPhase("drain", "rate") -> 0.0)

  describe("the names a condition reads"):

    it("gives the running phase's bare and every EM's qualified"):
      seeded.forPhase("fill") shouldBe Map(
        "rate" -> 30.0, "arbiter/pump01.speed" -> 40.0, "arbiter.Min level" -> 5.0)

    it("never shows another phase's value under a bare name"):
      seeded.forPhase("drain")("rate") shouldBe 0.0

    it("lets an EM key win a collision with a bare name, as ParamNamespace.resolve does"):
      val clash = ParamValues(
        Map(ParamKey.OfPhase("p", "a.x") -> Parameter("a.x", "", 0, 9), ParamKey.OfEm("a", "x") -> Parameter("x", "", 0, 9)),
        Map(ParamKey.OfPhase("p", "a.x") -> 1.0, ParamKey.OfEm("a", "x") -> 2.0))
      clash.forPhase("p")("a.x") shouldBe 2.0

  describe("a push from an activation"):

    it("lands each wired value in the EM's parameter"):
      val after = seeded.pushed(Vector(EmActivation("arbiter/pump01", Some("run"), Map("speed" -> 75.0))))
      after.get(speed) shouldBe Some(75.0)

    it("ignores a name the EM does not declare, rather than inventing a parameter"):
      seeded.pushed(Vector(EmActivation("arbiter", Some("run"), Map("ghost" -> 1.0)))) shouldBe seeded

  describe("an operator write"):

    it("is applied inside the range"):
      seeded.written(fillRate, 90.0).map(_.get(fillRate)) shouldBe Right(Some(90.0))

    it("is refused outside the range, naming the range"):
      seeded.written(fillRate, 95.0).left.map(_.contains("10.0..90.0")) shouldBe Left(true)

    it("is refused for NaN and for an undeclared parameter"):
      seeded.written(fillRate, Double.NaN).isLeft                         shouldBe true
      seeded.written(ParamKey.OfPhase("fill", "ghost"), 1.0).isLeft       shouldBe true

  describe("carrying values into a rebuilt run"):

    it("keeps what is still declared and in range, and drops the rest"):
      val earlier = seeded.copy(values = seeded.values ++ Map(fillRate -> 80.0, speed -> 55.0))
      // The edit narrowed `rate` to 10..50 and removed the pump.
      val narrowed = ParamValues.seed(
        Vector(fill.copy(parameters = Vector(Parameter("rate", "%", 10.0, 50.0, Some(20.0))))),
        Vector(arb.copy(equipmentModules = Vector.empty)))
      val rebuilt = narrowed.carrying(earlier)
      rebuilt.get(fillRate) shouldBe Some(20.0)   // 80 is out of the new range
      rebuilt.get(speed)    shouldBe None         // no longer declared
      rebuilt.get(minLvl)   shouldBe Some(5.0)
