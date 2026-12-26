package it.grypho.scala.sigma.generators

/** How one backend spells a generated phase file (M39.5).
  *
  * The three backends emit the *same structure* — a header naming the phase, a
  * `CASE … OF`, `N: (* OuterState *)` section headers, and device-state
  * assignment lines — and differ only in how a line is spelled and, for
  * Rockwell, in being wrapped in XML. Writing three parsers would have been
  * three copies of one scan loop, which is the shape that produced SIGMA §1.14,
  * SIGMA §1.15 and §1.16; instead [[PhaseFileParser]] owns the loop and a dialect
  * supplies the four things that actually vary.
  */
trait PhaseDialect:

  /** Name used in parse errors, so a message says which format was expected. */
  def name: String

  /** The extension of the files this dialect reads, lower case with its dot: how `reverse` and
    * the HMI's reverse import pick a dialect for a file (SIGMA F_0125). */
  def extension: String

  /** Whether `fileName`, found in a folder, is one of this dialect's phase files: a text format
    * writes one `phase_<name>` file a phase; an L5X holds them all, so any is. */
  def isPhaseFile(fileName: String): Boolean =
    fileName.startsWith("phase_") && fileName.toLowerCase(java.util.Locale.ROOT).endsWith(extension)

  /** The phase files `content` holds, each read on its own by [[PhaseFileParser]]. A text format
    * holds one; an L5X holds every phase routine of every unit's program (SIGMA F_0130). */
  def phases(content: String): Vector[String] = Vector(content)

  /** The lines to scan. Identity for text formats; L5X has to be unwrapped. */
  def linesOf(content: String): Vector[String] = content.linesIterator.toVector

  /** The generated (normalised) phase name, from the file's header.
    *
    * Takes the raw content rather than [[linesOf]]'s output because for L5X the
    * name lives in the XML wrapper, which `linesOf` deliberately discards. */
  def phaseNameOf(content: String): Option[String]

  /** True once the scan should begin — the top-level `CASE` line. */
  def isCaseStart(line: String): Boolean

  /** A device-state assignment, if this line is one. */
  def assignmentOf(line: String): Option[ParsedAssignment]

  /** The generator's own id normalisation, so the reverse lookup inverts the
    * same transformation the emitter applied. */
  def normalize(id: String): String

  /** The name [[phaseNameOf]] reads for the phase `phase` of `unitId`: its block, or for L5X its
    * routine and the program holding it, carries its unit (SIGMA F_0110, SIGMA F_0130). */
  def phaseKey(unitId: String, phase: String): String = UnitNames.phase(unitId, phase)

  /** The name an assignment's [[ParsedAssignment.normalizedEmId]] carries for the EM `path` of
    * `unitId`: its instance or state tag carries its unit (SIGMA F_0110). */
  def emKey(unitId: String, path: String): String = UnitNames.em(unitId, path)

/** What the dialects share. Each dialect is an object of its own, in its own file, beside its
  * backend (`StPhaseDialect` for Structured Text), and is reached through
  * its `Platform` (SIGMA F_0125, SIGMA F_0160). */
object PhaseDialect:

  /** Section header shared by all three: `  4:  (* Execute *)`. */
  private[generators] val OuterStateRe = """^\s*\d+:\s*\(\*\s*(\w+)\s*\*\)\s*$""".r
  private[generators] val AnyCaseOfRe  = """CASE\s+\S+\s+OF""".r
  private[generators] val EndCaseRe    = """END_CASE""".r
