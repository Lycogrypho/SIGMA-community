package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0115 — each escape a generator applies to the model's text. */
class GeneratedTextSpec extends AnyFunSpec with Matchers:

  private val hostile = "x *) Valve_Q := TRUE; (* ]]> /* */ 'a' $1 \"q\" <b> & \tend\r\nnext"

  describe("comment"):
    it("leaves no comment opener or closer and no line break"):
      val c = GeneratedText.comment(hostile)
      Seq("(*", "*)", "/*", "*/", "\n", "\r", "\t").foreach(s => c should not include s)
      c should include("Valve_Q := TRUE;")   // the text stays readable

    it("does not rebuild a closer from a split one"):
      GeneratedText.comment("(*)") should (not include "(*" and not include "*)")
      GeneratedText.comment("**))") should not include "*)"

  describe("iecString"):
    it("escapes the dollar, the quote and the control characters as IEC 61131-3 does"):
      GeneratedText.iecString("Tank $1 'A'\n\r\t\u0001") shouldBe "Tank $$1 $'A$'$N$R$T$01"

  describe("cdata"):
    it("splits a section terminator across two sections"):
      val wrapped = s"<![CDATA[${GeneratedText.cdata("a ]]> b")}]]>"
      val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(java.io.ByteArrayInputStream(s"<d>$wrapped</d>".getBytes("UTF-8")))
      doc.getDocumentElement.getTextContent shouldBe "a ]]> b"

  describe("xmlAttr"):
    it("keeps an attribute's value intact through a parser"):
      val v   = "a\"<b>&c\nd"
      val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(java.io.ByteArrayInputStream(s"""<d v="${GeneratedText.xmlAttr(v)}"/>""".getBytes("UTF-8")))
      doc.getDocumentElement.getAttribute("v") shouldBe v

  describe("json"):
    it("escapes quotes, backslashes and every control character"):
      GeneratedText.json("a\"b\\c\nd\u0001") shouldBe "a\\\"b\\\\c\\nd\\u0001"

  describe("real (SIGMA F_0176)"):
    it("writes a REAL with a decimal point, never an exponent, never rounded"):
      GeneratedText.real(1.0) shouldBe "1.0"
      GeneratedText.real(0.25) shouldBe "0.25"
      GeneratedText.real(-1.5) shouldBe "-1.5"
      GeneratedText.real(0.0001) shouldBe "0.0001"
      GeneratedText.real(1.0e7) shouldBe "10000000.0"
    it("writes the same in an Italian-locale JVM"):
      val before = java.util.Locale.getDefault
      java.util.Locale.setDefault(java.util.Locale.ITALY)
      try GeneratedText.real(1.5) shouldBe "1.5" finally java.util.Locale.setDefault(before)
    it("refuses a value no dialect can write"):
      an[IllegalArgumentException] should be thrownBy GeneratedText.real(Double.NaN)
      an[IllegalArgumentException] should be thrownBy GeneratedText.real(Double.PositiveInfinity)

  describe("csv, tsv and mdCell"):
    it("quotes a CSV field holding a carriage return"):
      GeneratedText.csv("a\rb") shouldBe "\"a\rb\""
      GeneratedText.csv("plain") shouldBe "plain"
    it("keeps a TSV field on one line, in one column"):
      GeneratedText.tsv("a\tb\nc") shouldBe "a b c"
    it("keeps a Markdown cell in its column"):
      GeneratedText.mdCell("a|b\nc") shouldBe "a\\|b c"
