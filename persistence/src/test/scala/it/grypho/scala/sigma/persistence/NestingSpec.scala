package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0147: a project document nested deeper than its readers can recurse is refused with a
  * `Left`, never a `StackOverflowError`; a condition deeper than the expression parser accepts
  * is refused by name; one at the limit reads back. */
class NestingSpec extends AnyFunSpec with Matchers:

  private val leaf = Condition.Status(Tag("X"))

  private def project(deep: Condition): SigmaProject =
    val unit = ProcessUnit("U-01", "", ConditionCatalog(byName = Map("deep" -> deep), order = Vector("deep")), Vector.empty,
      Phases(PhaseModelKind.StateMachine, Vector.empty))
    SigmaProject(cells = Vector(ProcessCell("C", "Cell", Vector(unit))))

  /** `n` levels: negations around the leaf. */
  private def negations(n: Int): Condition = (1 until n).foldLeft[Condition](leaf)((c, _) => Condition.Negate(c))

  /** The project's JSON with its condition `n` levels deep, spliced as text: encoding one that
    * deep would itself overflow. */
  private def deepJson(n: Int): String =
    import Codecs.given
    val plain   = SigmaProject.encode(project(leaf))
    // `encode` writes with indent 0, upickle's newline-per-member form, the same at every depth.
    val leafJs  = upickle.default.write[Condition](leaf, indent = 0)
    val nested  = """{"$type":"Negate","inner":""" * (n - 1) + leafJs + "}" * (n - 1)
    plain.indexOf(leafJs) should be >= 0
    plain.replace(leafJs, nested)

  private def deepXml(n: Int): String =
    val plain  = SigmaProject.encodeXml(project(leaf), indent = 0)
    val entry  = """<condition name="deep" type="Status" tag="X"/>"""
    val nested = """<condition name="deep" type="Negate">""" + """<cond type="Negate">""" * (n - 2) +
      """<cond type="Status" tag="X"/>""" + "</cond>" * (n - 2) + "</condition>"
    plain.indexOf(entry) should be >= 0
    plain.replace(entry, nested)

  describe("a document nested 20 000 deep"):

    it("is refused by the JSON decoder, the migration and readAnyVersion, as a Left"):
      val text = deepJson(20000)
      SigmaProject.decode(text).left.map(_.message.contains("nests more than")) shouldBe Left(true)
      Migration.migrateJson(text).isLeft shouldBe true
      SigmaProject.readAnyVersion(text, xml = false).left.map(_.contains("nests more than")) shouldBe Left(true)

    it("is refused by the XML decoder, the migration and readAnyVersion, as a Left"):
      val text = deepXml(20000)
      SigmaProject.decodeXml(text).left.map(_.message.contains("nests more than")) shouldBe Left(true)
      Migration.migrateXml(text).isLeft shouldBe true
      SigmaProject.readAnyVersion(text, xml = true).left.map(_.contains("nests more than")) shouldBe Left(true)

  describe("a condition one level past ConditionExpr.MaxDepth"):

    val over = ConditionExpr.MaxDepth + 1

    it("is refused by name in JSON"):
      SigmaProject.decode(deepJson(over)).left.map(_.message.contains("nested more than 256 levels")) shouldBe
        Left(true)

    it("is refused by name in XML"):
      SigmaProject.decodeXml(deepXml(over)).left.map(_.message.contains("nested more than 256 levels")) shouldBe
        Left(true)

  describe("a condition at ConditionExpr.MaxDepth"):

    val atLimit = project(negations(ConditionExpr.MaxDepth))

    it("reads back from JSON and from XML"):
      SigmaProject.decode(SigmaProject.encode(atLimit)) shouldBe Right(atLimit)
      SigmaProject.decodeXml(SigmaProject.encodeXml(atLimit)).map(_.cells) shouldBe Right(atLimit.cells)

  describe("Nesting's scans"):

    it("count JSON brackets outside strings only"):
      Nesting.jsonDepth("""{"a":[1,{"b":"{[{["}]}""", 100) shouldBe 3
      Nesting.jsonDepth("""{"a":"x\"{{{"}""", 100) shouldBe 1

    it("count XML elements, not comments, CDATA, declarations or self-closing ones"):
      val xml = """<?xml version="1.0"?><!-- <a><b> --><a x="1>2"><b/><c><![CDATA[<d><e>]]></c></a>"""
      Nesting.xmlDepth(xml, 100) shouldBe 2

    it("stop counting past the limit"):
      Nesting.jsonDepth("[" * 100000, 10) shouldBe 11
      Nesting.check("[" * 400, xml = false).isLeft shouldBe true
