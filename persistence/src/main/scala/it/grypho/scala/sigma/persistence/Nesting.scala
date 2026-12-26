package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.ConditionExpr

/** How deep a project document nests, measured on its text without recursing (SIGMA F_0147).
  *
  * Every reader after the parser recurses once a level: uPickle reading a `ujson.Value`, the
  * condition codecs, the migrations' walks, scala-xml's `\\`. A condition nested 20 000 deep (a
  * few hundred KB of `And`) overflowed the stack, and a `StackOverflowError` escapes every
  * `catch case e: Exception`, so it ended the HMI's request thread or the CLI instead of
  * answering `Left`. This runs first, as a loop, and refuses such a document.
  */
object Nesting:

  /** The deepest a project document may nest: a condition
    * [[it.grypho.scala.sigma.core.behavior.ConditionExpr.MaxDepth ConditionExpr.MaxDepth]] deep, plus
    * the levels a project puts above one (cell, unit, catalog, phase, guard, about a dozen). */
  val MaxDocumentDepth: Int = ConditionExpr.MaxDepth + 64

  /** `text` when it nests no deeper than `max`, else why not. */
  def check(text: String, xml: Boolean, max: Int = MaxDocumentDepth): Either[String, Unit] =
    val deepest = if xml then xmlDepth(text, max) else jsonDepth(text, max)
    Either.cond(deepest <= max, (), s"the document nests more than $max levels deep")

  /** The deepest `{`/`[` nesting of JSON text, outside strings; it stops counting past `max`. */
  private[persistence] def jsonDepth(s: String, max: Int): Int =
    var depth    = 0
    var deepest  = 0
    var inString = false
    var i        = 0
    while i < s.length && deepest <= max do
      val c = s.charAt(i)
      if inString then
        if c == '\\' then i += 1          // the escaped character cannot end the string
        else if c == '"' then inString = false
      else if c == '"' then inString = true
      else if c == '{' || c == '[' then
        depth += 1
        deepest = deepest.max(depth)
      else if c == '}' || c == ']' then depth -= 1
      i += 1
    deepest

  /** The deepest element nesting of XML text, skipping comments, CDATA, processing instructions
    * and declarations, a self-closing element adding none; it stops counting past `max`. */
  private[persistence] def xmlDepth(s: String, max: Int): Int =
    var depth   = 0
    var deepest = 0
    var i       = 0
    def skipPast(end: String): Unit =
      val j = s.indexOf(end, i)
      i = if j < 0 then s.length else j + end.length
    while i < s.length && deepest <= max do
      if s.charAt(i) != '<' then i += 1
      else if s.startsWith("<!--", i) then skipPast("-->")
      else if s.startsWith("<![CDATA[", i) then skipPast("]]>")
      else if s.startsWith("<?", i) then skipPast("?>")
      else if s.startsWith("<!", i) then skipPast(">")
      else if s.startsWith("</", i) then
        depth -= 1
        skipPast(">")
      else
        // An opening tag, to its `>` outside an attribute's quotes.
        var j     = i + 1
        var quote = Option.empty[Char]
        while j < s.length && !(quote.isEmpty && s.charAt(j) == '>') do
          val c = s.charAt(j)
          quote match
            case Some(q) => if c == q then quote = None
            case None    => if c == '"' || c == '\'' then quote = Some(c)
          j += 1
        if s.charAt(j - 1) != '/' then
          depth += 1
          deepest = deepest.max(depth)
        i = j + 1
    deepest
