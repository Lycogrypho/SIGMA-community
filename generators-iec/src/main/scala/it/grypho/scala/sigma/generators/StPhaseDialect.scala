package it.grypho.scala.sigma.generators

/** IEC 61131-3 ST, as `StGenerator` emits it (`phase_<name>.st`). */
object StPhaseDialect extends PhaseDialect:
  val name = "ST"
  val extension = ".st"
  private val header     = """FUNCTION_BLOCK\s+FB_Phase_(\w+)""".r
  private val assignment = """^\s*(?:FB_)?(\w+)\.State\s*:=\s*\d+;\s*\(\*\s*(.+?)\s*\*\)\s*$""".r
  // Any other line that sets a module's state, an inner one's (`U1_EM.inner.State`) included (F_0077).
  private val unread     = """(?<![\w.])([\w.]+)\.State\s*:=""".r
  private val comments   = """\(\*.*?\*\)|//.*""".r
  private val caseStart  = """CASE\s+State\s+OF""".r

  def phaseNameOf(content: String): Option[String] =
    header.findFirstMatchIn(content).map(_.group(1))
  def isCaseStart(line: String): Boolean = caseStart.findFirstIn(line).isDefined
  def assignmentOf(line: String): Option[ParsedAssignment] =
    assignment.findFirstMatchIn(line).map(m => ParsedAssignment(m.group(1), m.group(2).trim))
      .orElse(unread.findFirstMatchIn(comments.replaceAllIn(line, " ")).map(m => ParsedAssignment(m.group(1), "")))
  def normalize(id: String): String = PlcIdentifiers.ident(id)
