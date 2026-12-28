package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M35.11 / M35.12 — condition expressions parse and render as an exact pair.
  *
  * The round-trip is the contract, so it is asserted over a table of shapes
  * rather than a handful of examples: a renderer that drops a bracket produces
  * text that still parses, just into a different tree, and only comparing the
  * trees catches it.
  */
class ConditionExprSpec extends AnyFunSpec with Matchers:

  private val names = Set("a", "b", "c", "levelHigh", "Level over minimum", "tick")

  private def parse(s: String) = ConditionExpr.parse(s, names)
  private def ref(n: String)   = Condition.Ref(n)

  // Every shape the ADT can take, including the ones where precedence and
  // associativity are load-bearing.
  private val shapes: Vector[Condition] = Vector(
    ref("a"),
    Condition.Negate(ref("a")),
    Condition.And(ref("a"), ref("b")),
    Condition.Or(ref("a"), ref("b")),
    Condition.Xor(ref("a"), ref("b")),
    // Left- vs right-leaning: same operands, different trees, must not collapse.
    Condition.And(Condition.And(ref("a"), ref("b")), ref("c")),
    Condition.And(ref("a"), Condition.And(ref("b"), ref("c"))),
    Condition.Or(Condition.Or(ref("a"), ref("b")), ref("c")),
    Condition.Or(ref("a"), Condition.Or(ref("b"), ref("c"))),
    // Precedence: the bracket around the Or is required, the one around And is not.
    Condition.And(Condition.Or(ref("a"), ref("b")), Condition.Negate(ref("c"))),
    Condition.Or(Condition.And(ref("a"), ref("b")), ref("c")),
    Condition.Xor(Condition.And(ref("a"), ref("b")), Condition.Or(ref("b"), ref("c"))),
    Condition.Negate(Condition.Or(ref("a"), ref("b"))),
    Condition.Negate(Condition.Negate(ref("a"))),
    // A name with spaces, matched by longest-known-name.
    Condition.And(ref("Level over minimum"), ref("tick")),
    // Literal leaves, one of each kind.
    Condition.Status(Tag("XV-01")),
    Condition.OverThreshold(Tag("LT-01"), Threshold.Literal(90.0)),
    Condition.OverThreshold(Tag("LT-01"), Threshold.Param(ParamRef("MinLevel"))),
    // SIGMA F_0004: an EM-qualified name, with an inner-EM path and a space.
    Condition.OverThreshold(Tag("LT-01"), Threshold.Param(ParamRef("SKID-01/P-01.Min level"))),
    Condition.BelowThreshold(Tag("LT-01"), Threshold.Literal(5.5)),
    Condition.Clock(Duration(1000L)),
    Condition.PeriodicPulse(Duration(250L)),
    Condition.SquareWave(Duration(1000L), 0.5),
    Condition.TimerOver("dwell", Threshold.Literal(5.0)),
    Condition.And(Condition.Status(Tag("XV-01")), Condition.Negate(ref("a")))
  )

  describe("parse(render(c)) == c"):

    it("holds for every shape"):
      shapes.foreach { c =>
        val text = ConditionExpr.render(c)
        withClue(s"$c rendered as '$text': ") {
          parse(text) shouldBe Right(c)
        }
      }

  describe("rendering"):

    it("brackets only what precedence requires"):
      ConditionExpr.render(Condition.And(ref("a"), ref("b")))            shouldBe "a && b"
      ConditionExpr.render(Condition.Or(Condition.And(ref("a"), ref("b")), ref("c"))) shouldBe "a && b || c"
      ConditionExpr.render(Condition.And(Condition.Or(ref("a"), ref("b")), ref("c"))) shouldBe "(a || b) && c"
      ConditionExpr.render(Condition.Negate(ref("a")))                   shouldBe "!a"
      ConditionExpr.render(Condition.Negate(Condition.Or(ref("a"), ref("b")))) shouldBe "!(a || b)"

    // Left-associative parsing means a right-leaning tree needs its bracket, or
    // it would read back as the left-leaning one.
    it("keeps the bracket a right-leaning tree depends on"):
      ConditionExpr.render(Condition.And(Condition.And(ref("a"), ref("b")), ref("c"))) shouldBe "a && b && c"
      ConditionExpr.render(Condition.And(ref("a"), Condition.And(ref("b"), ref("c")))) shouldBe "a && (b && c)"

    it("backticks a name that would otherwise be ambiguous"):
      val odd = Condition.Ref("a && b")
      val text = ConditionExpr.render(odd)
      text shouldBe "`a && b`"
      ConditionExpr.parse(text, Set("a && b")) shouldBe Right(odd)

  describe("parsing"):

    it("applies the documented precedence: ! > && > ^ > ||"):
      parse("a || b && c") shouldBe Right(Condition.Or(ref("a"), Condition.And(ref("b"), ref("c"))))
      parse("a && b || c") shouldBe Right(Condition.Or(Condition.And(ref("a"), ref("b")), ref("c")))
      parse("!a && b")     shouldBe Right(Condition.And(Condition.Negate(ref("a")), ref("b")))
      parse("a ^ b || c")  shouldBe Right(Condition.Or(Condition.Xor(ref("a"), ref("b")), ref("c")))
      parse("a && b ^ c")  shouldBe Right(Condition.Xor(Condition.And(ref("a"), ref("b")), ref("c")))

    it("is whitespace-tolerant"):
      parse("  a   &&    b  ") shouldBe Right(Condition.And(ref("a"), ref("b")))
      parse("a&&b")            shouldBe Right(Condition.And(ref("a"), ref("b")))
      parse("!(a||b)")         shouldBe Right(Condition.Negate(Condition.Or(ref("a"), ref("b"))))

    it("matches the longest known name, so names may contain spaces"):
      parse("Level over minimum") shouldBe Right(ref("Level over minimum"))
      parse("Level over minimum && a") shouldBe
        Right(Condition.And(ref("Level over minimum"), ref("a")))

    // The whole reason identifiers are checked at parse time: a typo must not
    // become a dangling reference discovered later by Validate — or, worse, a
    // silent sentinel that changes what an interlock does.
    it("rejects an unknown name, naming it and where it is"):
      parse("a && nope") match
        case Left(e) =>
          e.message should include("nope")
          e.position should be > 0
        case Right(c) => fail(s"expected a parse error, got $c")

    it("rejects unbalanced parentheses and a trailing operator"):
      parse("(a && b")  shouldBe a[Left[?, ?]]
      parse("a && b)")  shouldBe a[Left[?, ?]]
      parse("a &&")     shouldBe a[Left[?, ?]]
      parse("")         shouldBe a[Left[?, ?]]
      parse("!")        shouldBe a[Left[?, ?]]

    // F_0014 — toDoubleOption reads all of these, and a comparison with NaN never holds.
    it("rejects a number that is not finite"):
      Seq("NaN", "Infinity", "-Infinity", "1e999").foreach { n =>
        Seq(s"over(LT-01, $n)", s"below(LT-01, $n)", s"timer(dwell, $n)", s"square(1000, $n)").foreach { text =>
          withClue(s"$text: ")(parse(text) shouldBe a[Left[?, ?]])
        }
      }

    it("points at the offending character"):
      val err = parse("a && )").left.getOrElse(fail("expected an error"))
      err.render("a && )") should include("^")

    // A catalog entry may legitimately be called "timer"; only `timer(` is the
    // leaf-call syntax.
    it("treats a leaf keyword as a name when it is not applied"):
      ConditionExpr.parse("timer", Set("timer")) shouldBe Right(ref("timer"))
      ConditionExpr.parse("timer(dwell, 5.0)", Set("timer")) shouldBe
        Right(Condition.TimerOver("dwell", Threshold.Literal(5.0)))

  describe("leaf syntax"):

    it("reads each leaf kind"):
      parse("status(XV-01)")        shouldBe Right(Condition.Status(Tag("XV-01")))
      parse("over(LT-01, 90.0)")    shouldBe Right(Condition.OverThreshold(Tag("LT-01"), Threshold.Literal(90.0)))
      parse("below(LT-01, $Min)")   shouldBe Right(Condition.BelowThreshold(Tag("LT-01"), Threshold.Param(ParamRef("Min"))))
      parse("clock(1000)")          shouldBe Right(Condition.Clock(Duration(1000L)))
      parse("pulse(250)")           shouldBe Right(Condition.PeriodicPulse(Duration(250L)))
      parse("square(1000, 0.5)")    shouldBe Right(Condition.SquareWave(Duration(1000L), 0.5))
      parse("timer(dwell, 5.0)")    shouldBe Right(Condition.TimerOver("dwell", Threshold.Literal(5.0)))

    it("reports a malformed leaf rather than guessing"):
      parse("clock(soon)")     shouldBe a[Left[?, ?]]
      parse("square(1000)")    shouldBe a[Left[?, ?]]
      parse("over(LT-01)")     shouldBe a[Left[?, ?]]

  // SIGMA F_0087: the text arrives from an HMI request, so its nesting is user-driven. Past the cap the
  // answer is an ExprError with a position, never a StackOverflowError from the parser or from
  // whatever later walks the tree (render, Validate, the generators).
  describe("nesting depth (SIGMA F_0087)"):

    import ConditionExpr.MaxDepth

    def tooDeep(text: String): ExprError =
      parse(text) match
        case Left(e)  => e
        case Right(_) => fail("expected a depth refusal, got a condition")

    /** Runs `f` on a thread with a 1 MB stack, the JVM's default for the HMI's worker threads. */
    def onDefaultStack[A](f: => A): A =
      var result: Either[Throwable, A] = Left(IllegalStateException("not run"))
      val t = new Thread(null, () => result = scala.util.Try(f).toEither, "depth", 1L << 20)
      t.start(); t.join()
      result.fold(throw _, identity)

    it("refuses brackets nested past the cap, pointing at the first bracket too many"):
      val n = 100000
      val e = tooDeep("(" * n + "a" + ")" * n)
      e.message should include("nested too deeply")
      e.position shouldBe MaxDepth

    it("refuses negations nested past the cap"):
      val e = tooDeep("!" * 200000 + "a")
      e.message should include("nested too deeply")

    // A flat chain never recurses in the parser, but it builds a tree as deep as the chain, and
    // every later traversal of that tree recurses once per level.
    it("refuses an operator chain whose tree would be deeper than the cap, at the operator"):
      val text = "a" + " && a" * MaxDepth
      val e = tooDeep(text)
      e.message should include("nested too deeply")
      text.substring(e.position) should startWith("&&")

    it("accepts every shape exactly at the cap, and renders it back, on a 1 MB stack"):
      val atCap = Vector(
        "(" * MaxDepth + "a" + ")" * MaxDepth,
        "!" * (MaxDepth - 1) + "a",
        "a" + " && a" * (MaxDepth - 1),
        "a" + " || (b" * (MaxDepth - 1) + ")" * (MaxDepth - 1)
      )
      atCap.foreach { text =>
        withClue(text.take(40)) {
          onDefaultStack {
            val c = parse(text).fold(e => fail(e.render(text).take(200)), identity)
            parse(ConditionExpr.render(c)) shouldBe Right(c)
          }
        }
      }
