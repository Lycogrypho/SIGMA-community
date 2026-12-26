package it.grypho.scala.sigma.guards

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class UiLiteralsSpec extends AnyFunSpec with Matchers:

  describe("UiLiterals.extract"):

    it("collects double- and single-quoted literals, deduplicated and sorted"):
      UiLiterals.extract("""a("btn"); b('x'); c("btn")""") shouldBe Vector("\"btn\"", "'x'")

    it("keeps escapes raw, so two distinct literals never collapse"):
      UiLiterals.extract("""x("a\"b"); y("a\\b")""") should have size 2

    it("drops SIGMA's own module names, which a pure split adds"):
      UiLiterals.extract("""f("it.grypho.scala.sigma.hmifrontend.views.Foo$"); g("Save")""") shouldBe
        Vector("\"Save\"")

    // The semantics of the regex the baseline was built with, which the scanner
    // must reproduce exactly or every literal count shifts.
    it("skips an opening quote that never closes, resuming at the next character"):
      UiLiterals.extract("""don't stop "here" """) shouldBe Vector("\"here\"")

    // The baseline was built by this regex; the scanner replaced it only because
    // the regex overflows the stack on long input. On short input both must agree.
    it("agrees with the regex the baseline was built by, on input short enough for it"):
      val reference = """"(?:[^"\\\n]|\\.)*"|'(?:[^'\\\n]|\\.)*'""".r
      val samples = Seq(
        """don't stop "here" """, "a(\"broken\nb(\"ok\")", """x("say \"hi\"")""",
        """'it''s' "" '' "a'b" 'c"d'""", "\"esc\\\nline\" 'tail", "\"cr\rinside\"",
        """"trailing backslash\""", """q("\u2028") '\\' "\\\\" """, "\"\"\"triple\"\"\""
      )
      samples.foreach { s =>
        withClue(s.replace("\n", "\\n").replace("\r", "\\r")) {
          UiLiterals.extract(s) shouldBe reference.findAllIn(s).toVector.distinct.sorted
        }
      }

    it("ends a literal unclosed at a newline"):
      UiLiterals.extract("a(\"broken\nb(\"ok\")") shouldBe Vector("\"ok\"")

    it("lets an escaped quote stay inside the literal"):
      UiLiterals.extract("""x("say \"hi\"")""") shouldBe Vector(""""say \"hi\""""")

    it("handles a literal far longer than a regex engine's stack allows"):
      val long = "a\\\"" * 200000                      // 200k escapes: the case that overflowed
      UiLiterals.extract(s"""f("$long")""") should have size 1

    it("keeps a label that merely mentions the package"):
      UiLiterals.extract("""f("see it.grypho docs")""") shouldBe Vector("\"see it.grypho docs\"")

  describe("UiLiterals.compare"):

    it("is silent when the sets agree"):
      UiLiterals.compare(Set("a", "b"), Set("b", "a")) shouldBe None

    it("names what went missing before what was added"):
      val report = UiLiterals.compare(Set("gone", "kept"), Set("kept", "new")).getOrElse(fail("no report"))
      report should include("MISSING (1)")
      report should include("ADDED (1)")
      report.indexOf("MISSING") should be < report.indexOf("ADDED")

  describe("snapshot and readBaseline"):

    it("round-trip to the set extract produces"):
      val js = """f("one"); g("two")"""
      UiLiterals.readBaseline(UiLiterals.snapshot(js)) shouldBe UiLiterals.extract(js).toSet
