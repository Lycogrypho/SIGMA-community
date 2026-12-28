package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0014 — every number of a project is finite. NaN compares false with everything, so an interlock
  * against it never trips and a range holding it refuses nothing; neither it nor an infinity has a
  * literal in the generated code. */
class FiniteNumbersSpec extends AnyFunSpec with Matchers:

  import Double.{NaN, NegativeInfinity, PositiveInfinity}

  private val noPhases = Phases(PhaseModelKind.StateMachine, Vector.empty)

  private def cell(em: EquipmentModule, conditions: (String, Condition)*) =
    ProcessCell("C", "c", Vector(ProcessUnit("U-01", "u", ConditionCatalog(conditions.toMap), Vector(em), noPhases)))

  private def nonFinite(errors: Either[List[ValidationError], ?]): List[(String, String)] =
    errors.left.getOrElse(Nil).collect { case ValidationError.NonFiniteNumber(_, field, value) => field -> value }

  private val plain = EquipmentModule("EM", "em")

  describe("Validate.processCell"):

    it("refuses a non-finite threshold at any depth of a condition, naming the condition"):
      val high = Condition.OverThreshold(Tag("LT-01"), Threshold.Literal(NaN))
      val errors = nonFinite(Validate.processCell(cell(plain, "high" -> Condition.Negate(Condition.And(high, high)))))
      errors should have size 2
      errors.foreach { (field, value) =>
        field should include("'U-01'")
        field should include("'high'")
        value shouldBe "NaN"
      }

    it("refuses a non-finite duty cycle"):
      nonFinite(Validate.processCell(cell(plain, "sq" -> Condition.SquareWave(Duration(1000), NaN)))) should have size 1

    it("refuses a parameter whose minimum, maximum or start is not finite"):
      val em = plain.copy(parameters = Vector(Parameter("speed", "rpm", NegativeInfinity, PositiveInfinity, Some(NaN))))
      nonFinite(Validate.processCell(cell(em))).map(_._2) should contain theSameElementsAs
        Seq("-Infinity", "Infinity", "NaN")

    it("refuses a non-finite module setting, naming the module and the setting"):
      val cm = PrimitiveCM(CmType.AI, Tag("LT-01"), "level", configParams = Map("Config_Max" -> NaN))
      nonFinite(Validate.processCell(cell(plain.copy(controlModules = Vector(cm))))) match
        case List((field, _)) =>
          field should include("'LT-01'")
          field should include("'Config_Max'")
        case other => fail(s"one finding expected, got $other")

    it("accepts the largest finite numbers"):
      val em = plain.copy(parameters = Vector(Parameter("x", "", -Double.MaxValue, Double.MaxValue, Some(0.0))))
      nonFinite(Validate.processCell(cell(em))) shouldBe empty

  describe("Validate.classCatalog"):

    it("refuses a non-finite number in a class nothing instantiates"):
      val ec = EmClass("Valve", Vector(Parameter("speed", "rpm", 0, NaN)),
        Vector(CmShape(CmType.DO, "cmd", "v")), Vector.empty)
      val errors = nonFinite(Validate.classCatalog(ClassCatalog(emClasses = Map("Valve" -> ec))))
      errors should have size 1
      errors.foreach((field, _) => field should include("'Valve'"))

  describe("Validate.scenarios"):

    it("refuses a non-finite injected value"):
      val sc = Scenario(name = "fill", cell = "C", starts = Vector.empty, ticks = 5,
        injections = Vector(ScenarioInjection(1, Tag("LT-01"), PositiveInfinity)))
      nonFinite(Validate.scenarios(Vector(sc), Vector(cell(plain)))).map(_._2) shouldBe List("Infinity")
