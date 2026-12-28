package it.grypho.scala.sigma.core.behavior

/** Where a condition expression failed to parse, and why (M35.11).
  *
  * `position` is a character offset into the input, so an editor can point at
  * the problem instead of rejecting the whole line. Reported rather than
  * defaulted to a sentinel: an unparseable expression that silently became
  * "always true" would be an interlock that never blocks.
  */
final case class ExprError(message: String, position: Int):
  /** The input with a caret under the offending character. */
  def render(input: String): String =
    s"$input\n${" " * position.max(0)}^ $message"

/** Boolean condition expressions as text, and back (M35.11 / M35.12).
  *
  * {{{
  *   (levelLow || tick) && !inletOpen
  * }}}
  *
  * Precedence is `! > && > ^ > ||`, which is not a new decision — it is the
  * precedence [[Condition]]'s own operators already document.
  *
  * == Identifiers ==
  *
  * A bare identifier is a [[Condition.Ref]]: the name of another entry in the
  * same catalog. Condition names routinely contain spaces (`"Level over
  * minimum"`), so identifiers are matched by **longest known name** at the
  * current position rather than by a character class — which is why [[parse]]
  * needs the set of names in scope. A name that is not in that set is an error
  * with a position, never a silently-created reference.
  *
  * A name containing an operator character, a parenthesis or a backtick is
  * written in backticks. Rare, but without it `render` could emit text that
  * `parse` reads as something else, and the round-trip below would not hold.
  *
  * == Leaves ==
  *
  * A catalog entry is usually a named reference, but an operand may also be a
  * literal leaf, so every [[Condition]] kind has a surface form:
  *
  * {{{
  *   status(XV-01)          over(LT-01, 90.0)      below(LT-01, \$MinLevel)
  *   clock(1000)            pulse(250)             square(1000, 0.5)
  *   timer(dwell, 5.0)      fault(TT-01, Fault_AlmHH)                 commLost(Feed)
  * }}}
  *
  * == The contract ==
  *
  * `parse(render(c), names) == Right(c)` for every `c`. A parser without a
  * renderer would give a create-only editor — opening an existing condition
  * would show an empty box — so the two are written and tested as a pair.
  */
object ConditionExpr:

  /** The deepest a parsed condition may nest (SIGMA F_0087): brackets and negations open on the
    * parser's path, and levels of the tree it builds. A leaf is one level.
    *
    * The text comes from an HMI request, so its depth is the user's to choose, and both the
    * parser and every later walk of the tree recurse once per level. Measured on a 1 MB thread
    * stack — the JVM's default for the HMI server's workers — JDK 25, 2026-12-03, cold JIT: the
    * parser overflowed at 3 125 nested brackets and 10 938 negations, and [[render]] at 7 032
    * levels of a chain. 256 sits twelve times under the worst of those, and far above any
    * interlock a person writes. */
  val MaxDepth = 256

  // ── rendering ───────────────────────────────────────────────────────────────

  /** Render `c` as an expression, parenthesised only where precedence requires.
    *
    * Minimal parenthesisation is not cosmetic: the expression is what the
    * operator reads and edits, and `((a) && ((b)))` is noise that hides the
    * structure the brackets are supposed to show.
    */
  def render(c: Condition): String = render(c, 0)

  private def prec(c: Condition): Int = c match
    case Condition.Or(_, _)  => 1
    case Condition.Xor(_, _) => 2
    case Condition.And(_, _) => 3
    case Condition.Negate(_) => 4
    case _                   => 5

  private def render(c: Condition, minPrec: Int): String =
    val p = prec(c)
    val body = c match
      // Right operand at `p + 1`, so a right-leaning tree keeps its brackets:
      // `And(a, And(b, c))` must not render as `a && b && c`, which parses back
      // left-associatively into a different tree.
      case Condition.Or(l, r)     => s"${render(l, p)} || ${render(r, p + 1)}"
      case Condition.Xor(l, r)    => s"${render(l, p)} ^ ${render(r, p + 1)}"
      case Condition.And(l, r)    => s"${render(l, p)} && ${render(r, p + 1)}"
      case Condition.Negate(i)    => s"!${render(i, p)}"
      case Condition.Ref(n)       => name(n)
      case Condition.Status(t)    => s"status(${t.value})"
      case Condition.OverThreshold(t, th)  => s"over(${t.value}, ${threshold(th)})"
      case Condition.BelowThreshold(t, th) => s"below(${t.value}, ${threshold(th)})"
      case Condition.Clock(d)         => s"clock(${d.millis})"
      case Condition.PeriodicPulse(d) => s"pulse(${d.millis})"
      case Condition.SquareWave(d, dc) => s"square(${d.millis}, $dc)"
      case Condition.TimerOver(r, th)  => s"timer($r, ${threshold(th)})"
      case Condition.CmFault(t, m)     => s"fault(${t.value}, $m)"
      case Condition.CommLost(i)       => s"commLost($i)"
    if p < minPrec then s"($body)" else body

  private def threshold(t: Threshold): String = t match
    case Threshold.Literal(v) => v.toString
    case Threshold.Param(p)   => s"$$${p.name}"

  /** Backtick a name only when leaving it bare would be ambiguous. */
  private def name(n: String): String =
    if n.isEmpty || n.exists(c => "&|^!()`,$".contains(c)) then s"`${n.replace("`", "``")}`"
    else n

  // ── parsing ─────────────────────────────────────────────────────────────────

  /** Parse `input` into a [[Condition]].
    *
    * @param knownNames the catalog entries an identifier may refer to. An
    *                   identifier outside this set is an error, so a typo cannot
    *                   become a dangling reference that only `Validate` catches.
    */
  def parse(input: String, knownNames: Set[String]): Either[ExprError, Condition] =
    val p = new Parser(input, knownNames)
    for
      c <- p.expr()
      _ <- p.expectEnd()
    yield c

  /** Levels of `c`, a leaf being one. Recursive, so the parser calls it only on subtrees it has
    * already bounded by [[MaxDepth]]. */
  private def depth(c: Condition): Int = c match
    case Condition.Negate(x) => 1 + depth(x)
    case Condition.And(l, r) => 1 + depth(l).max(depth(r))
    case Condition.Or(l, r)  => 1 + depth(l).max(depth(r))
    case Condition.Xor(l, r) => 1 + depth(l).max(depth(r))
    case _                   => 1

  private final class Parser(in: String, names: Set[String]):
    private var i = 0
    /** Brackets and negations open on the current recursion path. */
    private var open = 0

    private def tooDeep(at: Int): ExprError =
      ExprError(s"nested too deeply (more than $MaxDepth levels)", at)

    /** `body` one recursion level deeper, refused before the stack could be exhausted. */
    private def deeper[A](at: Int)(body: => Either[ExprError, A]): Either[ExprError, A] =
      if open >= MaxDepth then Left(tooDeep(at))
      else
        open += 1
        try body
        finally open -= 1

    /** `c`, unless it is deeper than the cap; the refusal points at `at`. */
    private def bounded(c: Condition, at: Int): Either[ExprError, Condition] =
      if depth(c) > MaxDepth then Left(tooDeep(at)) else Right(c)

    private def ws(): Unit = while i < in.length && in(i).isWhitespace do i += 1
    private def peek(s: String): Boolean = in.startsWith(s, i)
    private def err(msg: String): Left[ExprError, Nothing] = Left(ExprError(msg, i))

    def expectEnd(): Either[ExprError, Unit] =
      ws()
      if i >= in.length then Right(())
      else err(s"unexpected '${in.charAt(i)}'")

    /** or := xor ('||' xor)* — lowest precedence, so the outermost loop. */
    def expr(): Either[ExprError, Condition] = binary(1)

    private def binary(level: Int): Either[ExprError, Condition] =
      // Typed on a plain variable, then destructured: Scala 3.9 no longer accepts a
      // type ascription after a tuple pattern (SIGMA F_0038).
      val operator: (String, (Condition, Condition) => Condition) = level match
        case 1 => ("||", Condition.Or.apply)
        case 2 => ("^",  Condition.Xor.apply)
        case _ => ("&&", Condition.And.apply)
      val (op, build) = operator
      def next(): Either[ExprError, Condition] =
        if level >= 3 then unary() else binary(level + 1)
      next().flatMap { first =>
        var acc: Either[ExprError, Condition] = Right(first)
        var go = true
        while go do
          ws()
          // `^` must not swallow the `^` of nothing; `||` is checked before `|`
          // is ever considered, and a single `|` is simply not an operator here.
          // A chain builds depth here, in a loop, not by recursion: the cap is checked on the
          // tree, at the operator that would take it past MaxDepth.
          if acc.isRight && peek(op) then
            val at = i
            i += op.length
            acc = acc.flatMap(l => next().flatMap(r => bounded(build(l, r), at)))
          else go = false
        acc
      }

    private def unary(): Either[ExprError, Condition] =
      ws()
      if peek("!") then
        val at = i
        deeper(at) {
          i += 1
          unary().flatMap(x => bounded(Condition.Negate(x), at))
        }
      else primary()

    private def primary(): Either[ExprError, Condition] =
      ws()
      if i >= in.length then err("unexpected end of expression")
      else if peek("(") then
        deeper(i) {
          i += 1
          expr().flatMap { c =>
            ws()
            if peek(")") then { i += 1; Right(c) } else err("expected ')'")
          }
        }
      else if peek("`") then quotedName()
      else leafOrName()

    private def quotedName(): Either[ExprError, Condition] =
      val start = i
      i += 1
      val sb = StringBuilder()
      var closed = false
      while i < in.length && !closed do
        if in(i) == '`' then
          if i + 1 < in.length && in(i + 1) == '`' then { sb += '`'; i += 2 }
          else { i += 1; closed = true }
        else { sb += in(i); i += 1 }
      if !closed then { i = start; err("unterminated `name`") }
      else
        val n = sb.toString
        if names(n) then Right(Condition.Ref(n))
        else { i = start; err(s"unknown condition '$n'") }

    /** A leaf call (`status(...)`) or a bare catalog name. */
    private def leafOrName(): Either[ExprError, Condition] =
      leafCall() match
        case Some(r) => r
        case None    => bareName()

    private val leafNames = Set("status", "over", "below", "clock", "pulse", "square", "timer", "fault", "commLost")

    private def leafCall(): Option[Either[ExprError, Condition]] =
      val start = i
      var j = i
      while j < in.length && (in(j).isLetter) do j += 1
      val word = in.substring(i, j)
      // A leaf keyword only counts when it is *applied*: a catalog entry named
      // "timer" stays reachable as long as it is written without parentheses.
      var k = j
      while k < in.length && in(k).isWhitespace do k += 1
      if !leafNames(word) || k >= in.length || in(k) != '(' then None
      else
        i = k + 1
        val args = argList()
        args match
          case Left(e) => i = start; Some(Left(e))
          case Right(as) => Some(buildLeaf(word, as, start))

    /** Raw comma-separated argument text up to the matching ')'. */
    private def argList(): Either[ExprError, Vector[String]] =
      val sb = StringBuilder()
      var depth = 1
      while i < in.length && depth > 0 do
        in(i) match
          case '(' => depth += 1; sb += '('; i += 1
          case ')' => depth -= 1; if depth > 0 then sb += ')'; i += 1
          case c   => sb += c; i += 1
      if depth != 0 then Left(ExprError("expected ')'", i))
      else Right(sb.toString.split(',').toVector.map(_.trim).filter(_.nonEmpty))

    private def buildLeaf(word: String, as: Vector[String], start: Int): Either[ExprError, Condition] =
      def bad(msg: String) = { i = start; Left(ExprError(msg, start)) }
      // F_0014 — `toDoubleOption` also reads "NaN", "Infinity" and a number too large for a Double.
      def num(s: String): Option[Double] = s.toDoubleOption.filter(java.lang.Double.isFinite(_))
      def thr(s: String): Option[Threshold] =
        if s.startsWith("$") then Some(Threshold.Param(ParamRef(s.drop(1))))
        else num(s).map(Threshold.Literal.apply)
      (word, as) match
        case ("status", Vector(t)) => Right(Condition.Status(Tag(t)))
        case ("over", Vector(t, v)) =>
          thr(v).map(x => Condition.OverThreshold(Tag(t), x))
            .toRight(ExprError(s"'$v' is not a threshold", start))
        case ("below", Vector(t, v)) =>
          thr(v).map(x => Condition.BelowThreshold(Tag(t), x))
            .toRight(ExprError(s"'$v' is not a threshold", start))
        case ("clock", Vector(ms)) =>
          ms.toLongOption.map(x => Condition.Clock(Duration(x)))
            .toRight(ExprError(s"'$ms' is not a duration in ms", start))
        case ("pulse", Vector(ms)) =>
          ms.toLongOption.map(x => Condition.PeriodicPulse(Duration(x)))
            .toRight(ExprError(s"'$ms' is not a duration in ms", start))
        case ("square", Vector(ms, dc)) =>
          (ms.toLongOption, num(dc)) match
            case (Some(m), Some(d)) => Right(Condition.SquareWave(Duration(m), d))
            case _                  => bad(s"square(ms, dutyCycle) expects two numbers")
        case ("timer", Vector(r, v)) =>
          thr(v).map(x => Condition.TimerOver(r, x))
            .toRight(ExprError(s"'$v' is not a threshold", start))
        // SIGMA F_0101 — whether the module has that fault, and whether the controller has the
        // interface, is the gates' to say: they know the configuration and the layout.
        case ("fault", Vector(t, m))  => Right(Condition.CmFault(Tag(t), m))
        case ("commLost", Vector(n)) => Right(Condition.CommLost(n))
        case _ => bad(s"$word(…) got ${as.length} argument(s)")

    /** Longest known catalog name at the cursor. */
    private def bareName(): Either[ExprError, Condition] =
      val candidates = names.filter(n => n.nonEmpty && in.startsWith(n, i))
      if candidates.isEmpty then
        // Show the token the user probably meant, up to the next operator.
        val stop = in.indexWhere(c => "&|^!()".contains(c), i) match
          case -1 => in.length
          case n  => n
        val token = in.substring(i, stop).trim
        if token.isEmpty then err("expected a condition name")
        else err(s"unknown condition '$token'")
      else
        val best = candidates.maxBy(_.length)
        i += best.length
        Right(Condition.Ref(best))
