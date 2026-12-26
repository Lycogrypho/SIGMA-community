package it.grypho.scala.sigma.generators

/** The one definition of each escape a generator applies to text that came from the model
  * (SIGMA F_0115). A description, a role, a state's or a condition's name is the user's text: written
  * raw into a comment it can close the comment and become code; into a CDATA section, close it;
  * into a string literal, a CSV, TSV or JSON field, break it. Every backend reaches these, never
  * a hand-rolled `replace`.
  */
object GeneratedText:

  /** `s` safe inside an IEC 61131-3 comment, block or line, in any of the three dialects: the
    * openers and closers `(*`, `*)`, `/*`, `*/` lose their meaning, and a line break or another
    * control character becomes a space, so a `//` comment ends where SIGMA ends it. */
  def comment(s: String): String =
    oneLine(s).replace("(*", "( *").replace("*)", "* )").replace("/*", "/ *").replace("*/", "* /")

  /** `s` as the body of an IEC 61131-3 string literal between single quotes, as ST, SCL and
    * Logix read one: `$` and `'` escaped with `$`, line breaks and tabs by their letter, any
    * other control character by its hex code. */
  def iecString(s: String): String =
    s.flatMap {
      case '$'  => "$$"
      case '\'' => "$'"
      case '\n' => "$N"
      case '\r' => "$R"
      case '\t' => "$T"
      case c if c.isControl => f"$$${c.toInt}%02X"
      case c    => c.toString
    }

  /** `v` as a REAL literal every dialect reads, ST, SCL and Logix alike (SIGMA F_0176): `1.0`, `0.25`,
    * `0.0001` — a decimal point whatever the JVM's locale, never an exponent, never rounded. A
    * NaN or an infinity has no literal and is refused. */
  def real(v: Double): String =
    if v.isNaN || v.isInfinite then throw IllegalArgumentException(s"$v has no REAL literal")
    if v.isWhole then String.format(java.util.Locale.ROOT, "%.1f", v)
    else java.math.BigDecimal.valueOf(v).stripTrailingZeros.toPlainString

  /** `s` as the content of a CDATA section: a `]]>` in it is split across two sections. */
  def cdata(s: String): String = s.replace("]]>", "]]]]><![CDATA[>")

  /** `s` as an XML attribute value between double quotes. */
  def xmlAttr(s: String): String =
    s.flatMap {
      case '&'  => "&amp;"
      case '<'  => "&lt;"
      case '>'  => "&gt;"
      case '"'  => "&quot;"
      case '\n' => "&#10;"
      case '\r' => "&#13;"
      case '\t' => "&#9;"
      case c    => c.toString
    }

  /** `s` as the body of a JSON string between double quotes (RFC 8259 §7). */
  def json(s: String): String =
    s.flatMap {
      case '"'  => "\\\""
      case '\\' => "\\\\"
      case '\n' => "\\n"
      case '\r' => "\\r"
      case '\t' => "\\t"
      case c if c < ' ' => f"\\u${c.toInt}%04x"
      case c    => c.toString
    }

  /** `s` as one CSV field, quoted when it holds the delimiter, a quote or a line break. */
  def csv(s: String, delimiter: Char = ','): String =
    if s.exists(c => c == delimiter || c == '"' || c == '\n' || c == '\r') then "\"" + s.replace("\"", "\"\"") + "\""
    else s

  /** `s` as one field of a tab-separated file, which has no quoting: a tab, a line break or
    * another control character becomes a space. */
  def tsv(s: String): String = oneLine(s)

  /** `s` as one Markdown table cell: `|` escaped, line breaks become spaces. */
  def mdCell(s: String): String = oneLine(s).replace("|", "\\|")

  /** Every control character of `s`, a line break or a tab included, as a space. */
  private def oneLine(s: String): String = s.map(c => if c.isControl then ' ' else c)
