package it.grypho.scala.sigma.core.behavior

import scala.annotation.tailrec

/** A JSON value: just enough to read the two files of AIACE's contract that SIGMA vendors
  * (SIGMA F_0095 step 1). `core` depends on no library (SIGMA CLAUDE.md §1), and the files are small and
  * well-formed, so a reader of RFC 8259's grammar is the whole need — no writer, no streaming.
  * An object keeps its members' order, as the files list kinds and parameters in an order the
  * HMI shows.
  */
private[behavior] enum AcJson:
  case Obj(members: Vector[(String, AcJson)])
  case Arr(elements: Vector[AcJson])
  case Str(value: String)
  case Num(value: Double)
  case Bool(value: Boolean)
  case Null

  /** Member `key` of an object; [[AcJson.Null]] when absent or when this is no object. */
  def apply(key: String): AcJson = this match
    case Obj(fs) => fs.find(_._1 == key).fold(AcJson.Null)(_._2)
    case _       => AcJson.Null

  def str: Option[String] = this match
    case Str(s) => Some(s)
    case _      => None

  def num: Option[Double] = this match
    case Num(n) => Some(n)
    case _      => None

  def items: Vector[AcJson] = this match
    case Arr(xs) => xs
    case _       => Vector.empty

  def fields: Vector[(String, AcJson)] = this match
    case Obj(fs) => fs
    case _       => Vector.empty

  /** The strings of an array, in order; anything else among them dropped. */
  def strings: Vector[String] = items.flatMap(_.str)

private[behavior] object AcJson:

  /** `text` read as one JSON value, or the first fault, located by character offset. */
  def parse(text: String): Either[String, AcJson] =
    val r = new Reader(text)
    try
      val v = r.value()
      r.space()
      if r.at < text.length then Left(s"unexpected '${text(r.at)}' at ${r.at}") else Right(v)
    catch case Reader.Fault(msg) => Left(msg)

  private final class Reader(s: String):
    var at = 0

    def fail(what: String): Nothing = throw Reader.Fault(s"$what at $at")

    @tailrec def space(): Unit =
      if at < s.length && " \t\r\n".contains(s(at)) then { at += 1; space() }

    def expect(c: Char): Unit =
      space()
      if at < s.length && s(at) == c then at += 1 else fail(s"'$c' expected")

    def value(): AcJson =
      space()
      if at >= s.length then fail("a value expected")
      s(at) match
        case '{' => obj()
        case '[' => arr()
        case '"' => Str(string())
        case 't' => word("true", Bool(true))
        case 'f' => word("false", Bool(false))
        case 'n' => word("null", Null)
        case c if c == '-' || c.isDigit => number()
        case c => fail(s"unexpected '$c'")

    private def word(w: String, v: AcJson): AcJson =
      if s.startsWith(w, at) then { at += w.length; v } else fail(s"'$w' expected")

    private def obj(): AcJson =
      expect('{')
      space()
      if at < s.length && s(at) == '}' then { at += 1; Obj(Vector.empty) }
      else
        val b = Vector.newBuilder[(String, AcJson)]
        var more = true
        while more do
          space()
          if at >= s.length || s(at) != '"' then fail("a member name expected")
          val k = string()
          expect(':')
          b += k -> value()
          space()
          if at < s.length && s(at) == ',' then at += 1 else { expect('}'); more = false }
        Obj(b.result())

    private def arr(): AcJson =
      expect('[')
      space()
      if at < s.length && s(at) == ']' then { at += 1; Arr(Vector.empty) }
      else
        val b = Vector.newBuilder[AcJson]
        var more = true
        while more do
          b += value()
          space()
          if at < s.length && s(at) == ',' then at += 1 else { expect(']'); more = false }
        Arr(b.result())

    private def string(): String =
      at += 1 // the opening quote
      val b = new StringBuilder
      var open = true
      while open do
        if at >= s.length then fail("an unterminated string")
        s(at) match
          case '"' => at += 1; open = false
          case '\\' =>
            if at + 1 >= s.length then fail("an unterminated escape")
            s(at + 1) match
              case '"'  => b += '"'
              case '\\' => b += '\\'
              case '/'  => b += '/'
              case 'b'  => b += '\b'
              case 'f'  => b += '\f'
              case 'n'  => b += '\n'
              case 'r'  => b += '\r'
              case 't'  => b += '\t'
              case 'u' =>
                val hex = s.slice(at + 2, at + 6)
                if hex.length < 4 || !hex.forall(c => Character.digit(c, 16) >= 0) then fail("a \\u escape expected")
                b += Integer.parseInt(hex, 16).toChar
                at += 4
              case c => fail(s"an unknown escape '\\$c'")
            at += 2
          case c if c < ' ' => fail("a control character in a string")
          case c => b += c; at += 1
      b.result()

    private def number(): AcJson =
      val start = at
      while at < s.length && "+-0123456789.eE".contains(s(at)) do at += 1
      s.substring(start, at).toDoubleOption.fold(fail(s"a number expected from $start"))(Num(_))

  private object Reader:
    final case class Fault(msg: String) extends RuntimeException(msg)
