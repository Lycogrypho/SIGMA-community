package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.core.behavior.{
  Condition, ConditionCatalog, Duration, PhaseModelKind, Phases,
  ProcessCell, ProcessUnit, Tag, Validate
}
import it.grypho.scala.sigma.persistence.{Codecs, XmlCodecs, SigmaProject}
import it.grypho.scala.sigma.runtime.{ConditionEvaluator, SignalMap}
import it.grypho.scala.sigma.generators.MarkdownGenerator
import Codecs.given
import upickle.default.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M9 exit criterion — verifies expanded conditions and logical operators.
  *
  *   1. All 6 new Condition cases exist and can be constructed
  *   2. Operator methods produce the expected combinator types
  *   3. ConditionEvaluator handles all 6 new types correctly
  *   4. JSON codec round-trips all 6 new types (including nested combinators)
  *   5. XML codec round-trips all 6 new types (including nested combinators)
  *   6. MarkdownGenerator emits the correct Kind column for each new type
  *   7. ReferenceProjectExtended catalog contains the combinator condition
  *   8. CoreValidate passes the updated reference project
  */
class M9ExitCriterionSpec extends AnyFunSpec with Matchers:

  private val lt  = Tag("LT-01")
  private val xo  = Tag("XV-01")

  private val refCell    = ReferenceProjectExtended.tank
  private val refCatalog = refCell.units.head.conditions

  private def mdFor(name: String, cond: Condition): String =
    val unit = ProcessUnit("U-01", "", ConditionCatalog(Map(name -> cond)), Vector.empty,
      Phases(PhaseModelKind.StateMachine, Vector.empty))
    val proj = SigmaProject(cells = Vector(ProcessCell("c", "", Vector(unit))))
    MarkdownGenerator.generate(proj).head.content

  private def xmlRoundTrip(c: Condition): Either[?, SigmaProject] =
    val proj = SigmaProject(cells = Vector(ProcessCell("c", "", Vector(
      ProcessUnit("U-01", "", ConditionCatalog(Map("cond" -> c)), Vector.empty,
        Phases(PhaseModelKind.StateMachine, Vector.empty))
    ))))
    XmlCodecs.decodeXml(XmlCodecs.encodeXml(proj))

  private def extractCond(res: Either[?, SigmaProject]): Condition =
    res.toOption.get.cells.head.units.head.conditions.byName("cond")

  // ── 1. New Condition cases exist ─────────────────────────────────────────────

  describe("M9 new Condition cases"):

    it("SquareWave can be constructed"):
      val c: Condition.SquareWave = Condition.SquareWave(Duration(1000L), 0.5)
      assert(c.period == Duration(1000L))
      assert(c.dutyCycle == 0.5)

    it("PeriodicPulse can be constructed"):
      val c: Condition.PeriodicPulse = Condition.PeriodicPulse(Duration(500L))
      assert(c.period == Duration(500L))

    it("Negate can be constructed"):
      val inner = Condition.Clock(Duration(1000L))
      val neg: Condition.Negate = Condition.Negate(inner)
      assert(neg.inner == inner)

    it("And can be constructed"):
      val l = Condition.Status(lt)
      val r = Condition.Status(xo)
      val c: Condition.And = Condition.And(l, r)
      assert(c.left == l && c.right == r)

    it("Or can be constructed"):
      val l = Condition.Status(lt)
      val r = Condition.Status(xo)
      val c: Condition.Or = Condition.Or(l, r)
      assert(c.left == l && c.right == r)

    it("Xor can be constructed"):
      val l = Condition.Status(lt)
      val r = Condition.Status(xo)
      val c: Condition.Xor = Condition.Xor(l, r)
      assert(c.left == l && c.right == r)

  // ── 2. Operator methods ───────────────────────────────────────────────────────

  describe("M9 operator methods"):

    val a = Condition.Status(lt)
    val b = Condition.Status(xo)

    it("unary_! produces Negate"):
      (!a) shouldBe Condition.Negate(a)

    it("&& produces And"):
      (a && b) shouldBe Condition.And(a, b)

    it("|| produces Or"):
      (a || b) shouldBe Condition.Or(a, b)

    it("^ produces Xor"):
      (a ^ b) shouldBe Condition.Xor(a, b)

    it("operator precedence: ! > && > ^ > ||"):
      val c = Condition.Clock(Duration(100L))
      val d = Condition.PeriodicPulse(Duration(200L))
      val expr = !a && b ^ c || d
      expr shouldBe Condition.Or(Condition.Xor(Condition.And(Condition.Negate(a), b), c), d)

  // ── 3. Evaluator correctness ──────────────────────────────────────────────────

  describe("M9 ConditionEvaluator"):

    it("SquareWave is true during the high phase"):
      val c = Condition.SquareWave(Duration(1000L), 0.5)
      ConditionEvaluator.evaluate(c, SignalMap.empty, 249L) shouldBe true
      ConditionEvaluator.evaluate(c, SignalMap.empty, 500L) shouldBe false

    it("PeriodicPulse fires only at period multiples"):
      val c = Condition.PeriodicPulse(Duration(1000L))
      ConditionEvaluator.evaluate(c, SignalMap.empty, 0L)    shouldBe false
      ConditionEvaluator.evaluate(c, SignalMap.empty, 1000L) shouldBe true
      ConditionEvaluator.evaluate(c, SignalMap.empty, 1001L) shouldBe false

    it("Negate inverts the result"):
      val on = Condition.Status(xo)
      ConditionEvaluator.evaluate(Condition.Negate(on), SignalMap.of(xo.value -> 1.0), 0L) shouldBe false
      ConditionEvaluator.evaluate(Condition.Negate(on), SignalMap.empty, 0L) shouldBe true

    it("And is true only when both children are true"):
      val signals = SignalMap.of(lt.value -> 1.0, xo.value -> 1.0)
      val both    = Condition.And(Condition.Status(lt), Condition.Status(xo))
      ConditionEvaluator.evaluate(both, signals, 0L) shouldBe true
      ConditionEvaluator.evaluate(both, SignalMap.of(lt.value -> 1.0), 0L) shouldBe false

    it("Or is true when at least one child is true"):
      val either = Condition.Or(Condition.Status(lt), Condition.Status(xo))
      ConditionEvaluator.evaluate(either, SignalMap.of(lt.value -> 1.0), 0L) shouldBe true
      ConditionEvaluator.evaluate(either, SignalMap.empty, 0L) shouldBe false

    it("Xor is true for exactly one true child"):
      val xorCond = Condition.Xor(Condition.Status(lt), Condition.Status(xo))
      ConditionEvaluator.evaluate(xorCond, SignalMap.of(lt.value -> 1.0), 0L) shouldBe true
      ConditionEvaluator.evaluate(xorCond, SignalMap.of(lt.value -> 1.0, xo.value -> 1.0), 0L) shouldBe false

    it("nested combinator recurses correctly"):
      val nested = !Condition.Status(lt) && Condition.Status(xo)
      ConditionEvaluator.evaluate(nested, SignalMap.of(lt.value -> 1.0, xo.value -> 1.0), 0L) shouldBe false
      ConditionEvaluator.evaluate(nested, SignalMap.of(xo.value -> 1.0), 0L) shouldBe true

  // ── 4. JSON codec round-trips ─────────────────────────────────────────────────

  describe("M9 JSON codec round-trips"):

    def jsonRoundTrip(c: Condition): Condition = read[Condition](write(c))

    it("SquareWave round-trips"):
      val c = Condition.SquareWave(Duration(2000L), 0.3)
      jsonRoundTrip(c) shouldBe c

    it("PeriodicPulse round-trips"):
      val c = Condition.PeriodicPulse(Duration(500L))
      jsonRoundTrip(c) shouldBe c

    it("Negate round-trips"):
      val c = Condition.Negate(Condition.Status(lt))
      jsonRoundTrip(c) shouldBe c

    it("And round-trips"):
      val c = Condition.And(Condition.Status(lt), Condition.Status(xo))
      jsonRoundTrip(c) shouldBe c

    it("Or round-trips"):
      val c = Condition.Or(Condition.Status(lt), Condition.Status(xo))
      jsonRoundTrip(c) shouldBe c

    it("Xor round-trips"):
      val c = Condition.Xor(Condition.Status(lt), Condition.Status(xo))
      jsonRoundTrip(c) shouldBe c

    it("nested And(Negate, Status) round-trips"):
      val c = Condition.And(Condition.Negate(Condition.Status(lt)), Condition.Status(xo))
      jsonRoundTrip(c) shouldBe c

    it("JSON $type field is the short case name for SquareWave"):
      val json = ujson.read(write(Condition.SquareWave(Duration(1000L), 0.5)))
      json("$type").str shouldBe "SquareWave"
      json("dutyCycle").num shouldBe 0.5

    it("JSON $type field is Negate and inner is nested"):
      val json = ujson.read(write(Condition.Negate(Condition.Status(lt))))
      json("$type").str          shouldBe "Negate"
      json("inner")("$type").str shouldBe "Status"
      json("inner")("tag").str   shouldBe lt.value

  // ── 5. XML codec round-trips ──────────────────────────────────────────────────

  describe("M9 XML codec round-trips"):

    it("SquareWave XML round-trips"):
      extractCond(xmlRoundTrip(Condition.SquareWave(Duration(2000L), 0.3))) shouldBe
        Condition.SquareWave(Duration(2000L), 0.3)

    it("PeriodicPulse XML round-trips"):
      extractCond(xmlRoundTrip(Condition.PeriodicPulse(Duration(500L)))) shouldBe
        Condition.PeriodicPulse(Duration(500L))

    it("Negate XML round-trips"):
      val c = Condition.Negate(Condition.Status(lt))
      extractCond(xmlRoundTrip(c)) shouldBe c

    it("And XML round-trips"):
      val c = Condition.And(Condition.Status(lt), Condition.Status(xo))
      extractCond(xmlRoundTrip(c)) shouldBe c

    it("Or XML round-trips"):
      val c = Condition.Or(Condition.Status(lt), Condition.Status(xo))
      extractCond(xmlRoundTrip(c)) shouldBe c

    it("Xor XML round-trips"):
      val c = Condition.Xor(Condition.Status(lt), Condition.Status(xo))
      extractCond(xmlRoundTrip(c)) shouldBe c

    it("nested And(Negate, Status) XML round-trips"):
      val c = Condition.And(Condition.Negate(Condition.Status(lt)), Condition.Status(xo))
      extractCond(xmlRoundTrip(c)) shouldBe c

  // ── 6. MarkdownGenerator emits correct Kind column ────────────────────────────

  describe("M9 MarkdownGenerator condition rows"):

    it("SquareWave row contains 'SquareWave'"):
      mdFor("sw", Condition.SquareWave(Duration(1000L), 0.5)) should include("SquareWave")

    it("PeriodicPulse row contains 'PeriodicPulse'"):
      mdFor("pp", Condition.PeriodicPulse(Duration(500L))) should include("PeriodicPulse")

    it("Negate row contains 'Negate'"):
      mdFor("neg", Condition.Negate(Condition.Status(lt))) should include("Negate")

    it("And row contains 'And'"):
      mdFor("and", Condition.And(Condition.Status(lt), Condition.Status(xo))) should include("And")

    it("Or row contains 'Or'"):
      mdFor("or", Condition.Or(Condition.Status(lt), Condition.Status(xo))) should include("Or")

    it("Xor row contains 'Xor'"):
      mdFor("xor", Condition.Xor(Condition.Status(lt), Condition.Status(xo))) should include("Xor")

  // ── 7. Reference project catalog contains the combinator condition ─────────────

  describe("M9 ReferenceProjectExtended"):

    it("catalog contains 'Level in operating range' condition"):
      refCatalog.byName.keys should contain("Level in operating range")

    it("'Level in operating range' is an And combinator"):
      refCatalog.byName("Level in operating range") shouldBe a[Condition.And]

  // ── 8. Validation passes updated reference project ───────────────────────────

  describe("M9 Validate"):

    it("ReferenceProjectExtended.tank passes CoreValidate"):
      Validate.processCell(refCell).isRight shouldBe true
