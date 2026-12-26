package it.grypho.scala.sigma.guards

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** METHODOLOGY §12.5 as a check that fails (SIGMA F_0021, SIGMA F_0088): no `Option.get`, no
  * `null` and no `Option` compared with `==` in main sources, except where a
  * line says why.
  *
  * A convention that can be violated without anything failing is half-fixed
  * until the next violation; the 2026-09-25 survey found thirteen `.get` sites,
  * several added *after* the convention existed, each guarded by a test a later
  * edit could separate from it.
  *
  * **The rules are textual**, so they work on code that does not compile and
  * need no SemanticDB:
  *  - `.get` not followed by `(` or an identifier character. That is `Option.get`
  *    and its kin, and also `Map.get` passed as a function (`flatMap(m.get)`),
  *    which is safe — such a line carries `// get-ok: <why>`.
  *  - the keyword `null`. A Java API that demands it (scala-xml's "no prefix",
  *    Milo's `indexRange`) is legitimate at the boundary, and that line carries
  *    `// null-ok: <why>`. Everything else wraps with `Option(...)`.
  *  - `==` or `!=` followed by `Some(` or `None` (SIGMA F_0088): `.contains(x)`,
  *    `.isEmpty` and `.isDefined` say the same and are checked by the compiler
  *    for the element type, which `== Some(x)` is not. No marker: no API needs it.
  *
  * Comments and string contents are blanked first, so prose and messages never
  * count, while code inside `${...}` interpolations does — several of the
  * original `.get`s lived in error messages.
  */
object SourceRules:

  final case class Violation(file: String, line: Int, rule: String, text: String):
    override def toString = s"$file:$line: $rule — ${text.trim}"

  private val OptionGet = """\.get\b(?![\w(])""".r
  private val NullLit   = """\bnull\b""".r
  private val OptionEq  = """[!=]=\s*(Some\(|None\b)""".r

  /** Violations in one file's text; `file` is only used for reporting. */
  def violations(file: String, text: String): Vector[Violation] =
    val original = text.split("\n", -1)
    val code     = codeOnly(text).split("\n", -1)
    code.indices.flatMap { i =>
      val src = original(i)
      val get  = Option.when(OptionGet.findFirstIn(code(i)).isDefined && !src.contains("// get-ok:"))(
                   Violation(file, i + 1, "Option.get (use a match, fold or toRight; or mark `// get-ok: <why>`)", src))
      val nul  = Option.when(NullLit.findFirstIn(code(i)).isDefined && !src.contains("// null-ok:"))(
                   Violation(file, i + 1, "null (wrap with Option(...); or mark `// null-ok: <why>`)", src))
      val eq   = Option.when(OptionEq.findFirstIn(code(i)).isDefined)(
                   Violation(file, i + 1, "Option== (use .contains(x), .isEmpty or .isDefined)", src))
      get.toList ++ nul.toList ++ eq.toList
    }.toVector

  /** `text` with comments and string-literal contents replaced by spaces, line
    * structure preserved, and the code inside `${...}` kept. */
  private[guards] def codeOnly(text: String): String =
    val out = new StringBuilder(text.length)
    def blank(c: Char): Unit = out += (if c == '\n' then '\n' else ' ')

    enum Mode:
      case Code, LineComment, BlockComment, Str, TripleStr, CharLit
    import Mode.*

    var mode       = Code
    var blockDepth = 0
    // Open `${` interpolations, innermost first: the string mode to return to,
    // and the brace depth whose closing `}` ends the interpolation.
    var interp     = List.empty[(Mode, Int)]
    var braces     = 0
    var i          = 0
    def at(s: String) = text.startsWith(s, i)
    def charLiteralStarts =
      i + 2 < text.length && (text(i + 2) == '\'' || text(i + 1) == '\\')

    while i < text.length do
      val c = text(i)
      mode match
        case Code =>
          if at("//") then { mode = LineComment; blank(c); i += 1 }
          else if at("/*") then { mode = BlockComment; blockDepth = 1; out ++= "  "; i += 2 }
          else if at("\"\"\"") then { mode = TripleStr; out ++= "\"\"\""; i += 3 }
          else if c == '"' then { mode = Str; out += c; i += 1 }
          else if c == '\'' && charLiteralStarts then { mode = CharLit; out += c; i += 1 }
          else if c == '{' then { braces += 1; out += c; i += 1 }
          else if c == '}' then
            interp match
              case (back, depth) :: rest if depth == braces => mode = back; interp = rest
              case _                                       => ()
            braces -= 1; out += c; i += 1
          else { out += c; i += 1 }
        case LineComment =>
          if c == '\n' then { mode = Code; out += c } else blank(c)
          i += 1
        case BlockComment =>
          if at("/*") then { blockDepth += 1; out ++= "  "; i += 2 }
          else if at("*/") then
            blockDepth -= 1; out ++= "  "; i += 2
            if blockDepth == 0 then mode = Code
          else { blank(c); i += 1 }
        case Str | TripleStr =>
          val close = if mode == Str then "\"" else "\"\"\""
          if mode == Str && c == '\\' && i + 1 < text.length then { out ++= "  "; i += 2 }
          else if at("${") then
            interp = (mode, braces + 1) :: interp; braces += 1; mode = Code; out ++= "${"; i += 2
          else if at(close) then { mode = Code; out ++= close; i += close.length }
          else if mode == Str && c == '\n' then { mode = Code; out += c; i += 1 } // unterminated: recover
          else { blank(c); i += 1 }
        case CharLit =>
          if c == '\\' && i + 1 < text.length then { out ++= "  "; i += 2 }
          else if c == '\'' then { mode = Code; out += c; i += 1 }
          else { blank(c); i += 1 }
    out.result()

  /** Every `<module>/src/main/scala` under `root`: discovered, not listed, so a
    * new module is covered the day it is added. The one definition of what is
    * scanned (SIGMA F_0020). */
  def scannedRoots(root: Path): Vector[Path] =
    Using.resource(Files.list(root)) { s =>
      s.iterator.asScala.toVector
        .flatMap(m => Vector(m.resolve("src/main/scala"), m.resolve(".jvm/src/main/scala"), m.resolve(".js/src/main/scala")))
        .filter(Files.isDirectory(_))
        .sortBy(_.toString)
    }

  /** The guard's answer. `Left` on a violation, and also when `root` has no
    * source root at all: a check that read nothing has proved nothing (SIGMA F_0156),
    * and a guard started in the wrong directory would otherwise pass. */
  def check(root: Path): Either[String, String] =
    val roots = scannedRoots(root)
    if roots.isEmpty then
      Left(s"checkSourceRules: no <module>/src/main/scala under $root, so nothing was checked")
    else
      val found = scanIn(root, roots)
      if found.nonEmpty then
        Left(s"checkSourceRules: ${found.size} violation(s) of METHODOLOGY §12.5 in main sources:\n  " +
             found.mkString("\n  "))
      else Right(s"checkSourceRules: no Option.get, null or Option == in the main sources of ${roots.size} source root(s)")

  def scan(root: Path): Vector[Violation] = scanIn(root, scannedRoots(root))

  private def scanIn(root: Path, roots: Vector[Path]): Vector[Violation] =
    roots.flatMap { dir =>
      Using.resource(Files.walk(dir)) { s =>
        s.iterator.asScala.filter(_.toString.endsWith(".scala")).toVector.sortBy(_.toString)
      }.flatMap(f => violations(root.relativize(f).toString.replace('\\', '/'), Files.readString(f)))
    }
