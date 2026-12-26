package it.grypho.scala.sigma.guards

/** The frontend bundle's string-literal set, compared against a baseline (SIGMA §2.13.1).
  *
  * CSS class names, button labels and `/api/...` paths survive Scala.js linking
  * verbatim, so a literal missing from the linked bundle reliably means a view
  * that stopped being reachable. Compared as a set: the linker reorders and
  * renames freely, so ordering carries no signal.
  *
  * This guards the *move*; it cannot see wiring. A view that renders the right
  * markup but subscribes to the wrong `Var` passes — that is what the render
  * tests (SIGMA §2.13b) are for.
  *
  * Moved out of `build.sbt` by SIGMA F_0020, unchanged in behaviour, so that it is
  * compiled against something and tested.
  */
object UiLiterals:

  /** Every JS string literal in `js`, deduplicated and sorted.
    *
    * Escapes are kept raw rather than decoded: the result is only ever compared
    * against another run of this same function, and decoding could collapse two
    * distinct literals onto one.
    *
    * Scala.js emits each module object's own fully-qualified name as a literal,
    * so splitting one object into several *adds* one per new object — pure
    * structure, nothing a user can see. Dropping SIGMA's own package names is
    * what lets a behaviour-preserving move demand an empty diff. Only our own
    * package is filtered, so a real label can never be swallowed. */
  def extract(js: String): Vector[String] =
    literals(js)
      .filterNot(_.startsWith("\"it.grypho."))
      .distinct.sorted

  /** The literals, in order of appearance.
    *
    * A hand scanner with exactly the semantics of the regex the build used,
    * `"(?:[^"\\\n]|\\.)*"|'(?:[^'\\\n]|\\.)*'`: a newline ends a literal
    * unclosed, a backslash escapes any character but a line terminator, and an
    * opening quote that never closes is skipped *alone*, the search resuming at
    * the next character. The regex itself cannot be used here: Java's engine
    * recurses once per iteration of `(?:A|B)*`, and on the bundle's long literals
    * that overflowed the forked guard's stack. It only ever worked inside sbt,
    * whose JVM runs with `-Xss4M` (observed, SIGMA F_0020). */
  private def literals(js: String): Vector[String] =
    def lineTerminator(c: Char) = c == '\n' || c == '\r' || c == '\u0085' || c == ' ' || c == ' '
    /** End (exclusive) of the literal opening at `start`, or -1 if it never closes. */
    def end(start: Int): Int =
      val quote = js(start)
      var i     = start + 1
      var found = -2
      while found == -2 do
        if i >= js.length then found = -1
        else
          val c = js(i)
          if c == quote then found = i + 1
          else if c == '\n' then found = -1
          else if c == '\\' then
            if i + 1 < js.length && !lineTerminator(js(i + 1)) then i += 2 else found = -1
          else i += 1
      found
    val out = Vector.newBuilder[String]
    var i   = 0
    while i < js.length do
      val c = js(i)
      if c == '"' || c == '\'' then
        val e = end(i)
        if e > 0 then { out += js.substring(i, e); i = e } else i += 1
      else i += 1
    out.result()

  /** `None` when the sets agree; otherwise the report to print. Missing is
    * listed first and named: it is the failure this check exists to catch. */
  def compare(expected: Set[String], actual: Set[String]): Option[String] =
    val missing = (expected -- actual).toVector.sorted
    val added   = (actual -- expected).toVector.sorted
    Option.when(missing.nonEmpty || added.nonEmpty) {
      val m = if missing.isEmpty then ""
              else missing.mkString(s"\n  MISSING (${missing.size}) — a view or label is no longer in the bundle:\n    ", "\n    ", "")
      val a = if added.isEmpty then "" else added.mkString(s"\n  ADDED (${added.size}):\n    ", "\n    ", "")
      s"checkUiLiterals: the linked UI bundle's literal set changed.$m$a\n" +
        "  A pure move must not change this set. If the change is intended, re-baseline with `sbt uiLiteralSnapshot`."
    }

  /** The baseline file's content for `js`: one literal per line. */
  def snapshot(js: String): String = extract(js).mkString("", "\n", "\n")

  /** The literals recorded in a baseline file's content. */
  def readBaseline(text: String): Set[String] = text.linesIterator.filter(_.nonEmpty).toSet
