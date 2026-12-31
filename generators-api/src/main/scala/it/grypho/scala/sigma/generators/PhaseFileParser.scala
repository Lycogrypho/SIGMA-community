package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.OuterStateRegistry

/** A single device-status assignment extracted from a flat `PhaseSlot` block.
  *
  * `normalizedEmId` is the `\w+` portion of the `<unit>_<id>.State := …` statement: the EM's
  * instance, named with its unit (SIGMA F_0110) through [[UnitNames.em]], which
  * [[PhaseDialect.emKey]] inverts.  `stateName` is taken verbatim from the
  * trailing `(* stateName *)` comment, and is empty when the line sets the EM's state in a form
  * that says no name: seen, not read (F_0077). */
case class ParsedAssignment(normalizedEmId: String, stateName: String)

/** All device-status assignments found in one ISA-88 outer-state block. */
case class ParsedPhaseSlot(assignments: Vector[ParsedAssignment])

/** Parsed representation of a `phase_<name>.st` FUNCTION_BLOCK.
  *
  * `normalizedPhaseName` is the `<unit>_<name>` extracted from the
  * `FUNCTION_BLOCK FB_Phase_<unit>_<name>` header (SIGMA F_0110), which [[PhaseDialect.phaseKey]] inverts.
  *
  * `slots` maps ISA-88 outer-state keys (`"resetting"`, `"execute"`, …) to the
  * flat device-status assignments found in each block.  Only
  * [[it.grypho.scala.sigma.core.behavior.PhaseSlot.Flat]] assignments are
  * collected; inner `CASE … OF` sub-blocks (machine slots) are skipped. */
case class ParsedPhaseBlock(
    normalizedPhaseName: String,
    slots: Map[String, ParsedPhaseSlot]
)

/** The one scan loop every generated phase file is read with (M39.5).
  *
  * Extracted from `StPhaseParser` when TIA and Rockwell gained reverse imports.
  * The three formats share their structure exactly — header, `CASE … OF`,
  * `N: (* OuterState *)` sections, assignment lines, inner `CASE` blocks to skip
  * — and differ only in spelling, which is what a [[PhaseDialect]] supplies.
  * Three copies of this loop is the shape that produced SIGMA §1.14, §1.15 and §1.16;
  * one loop plus three small dialects is the same information stated once.
  *
  * Machine (sub-status) slots are tracked by nesting depth and their contents
  * ignored, for every dialect: SIGMA cannot read a sub-status edit back in any
  * format. M39.4 makes that omission visible in the preview rather than silent.
  */
object PhaseFileParser:

  /** Outer-state comment label → canonical project key. One map for all three
    * backends, because all three emit the same labels — and derived from
    * [[it.grypho.scala.sigma.core.behavior.OuterStateRegistry OuterStateRegistry]] since M42.7, because they emit them *from* it.
    *
    * Keying on the label rather than the number is what let M42 renumber to
    * PackML without touching this parser at all; had it keyed on `N`, the
    * renumber would have been a breaking change to reverse import as well. */
  private val outerStateLabels: Map[String, String] =
    OuterStateRegistry.all.map(s => s.label -> s.key).toMap

  /** Parse one generated phase file in `dialect`.
    *
    * @return the block, or why the file is not one — naming the format expected,
    *         since the commonest cause is handing over the wrong file.
    */
  /** Parse every phase file `content` holds in `dialect` (SIGMA F_0130): one for ST and SCL, every
    * unit's phase routine for L5X. All or nothing: the first that does not parse is the error. */
  def parseAll(dialect: PhaseDialect, content: String): Either[String, Vector[ParsedPhaseBlock]] =
    readAll(dialect, content).map(_.map(assigned))

  /** [[parseAll]] with what the reverse import needs besides (F_0077): a key for every state whose
    * section is in the file, without assignments when none is there, which is how a deleted one
    * differs from a section the file does not have; and the lines that set a state in a form not
    * read, with an empty name. */
  private[generators] def readAll(dialect: PhaseDialect, content: String): Either[String, Vector[ParsedPhaseBlock]] =
    dialect.phases(content) match
      case Vector() => Left(s"no ${dialect.name} phase header found — is this a generated phase file?")
      case files =>
        files.foldLeft[Either[String, Vector[ParsedPhaseBlock]]](Right(Vector.empty)) { (acc, f) =>
          acc.flatMap(bs => read(dialect, f).map(bs :+ _))
        }

  def parse(dialect: PhaseDialect, content: String): Either[String, ParsedPhaseBlock] =
    read(dialect, content).map(assigned)

  /** `block` with the assignments it could read, and the states that have one. */
  private def assigned(block: ParsedPhaseBlock): ParsedPhaseBlock =
    block.copy(slots = block.slots.view
      .mapValues(s => ParsedPhaseSlot(s.assignments.filter(_.stateName.nonEmpty)))
      .filter(_._2.assignments.nonEmpty).toMap)

  private def read(dialect: PhaseDialect, content: String): Either[String, ParsedPhaseBlock] =
    dialect.phaseNameOf(content) match
      case None => Left(s"no ${dialect.name} phase header found — is this a generated phase file?")
      case Some(name) =>
        val lines     = dialect.linesOf(content)
        val caseStart = lines.indexWhere(dialect.isCaseStart)
        if caseStart < 0 then Left(s"no top-level CASE block found in ${dialect.name} phase '$name'")
        else Right(scan(dialect, name, lines.drop(caseStart + 1)))

  private def scan(
      dialect:   PhaseDialect,
      phaseName: String,
      caseLines: Vector[String]
  ): ParsedPhaseBlock =
    var slots      = Map.empty[String, Vector[ParsedAssignment]]
    var currentKey = Option.empty[String]
    var subDepth   = 0

    caseLines.foreach { line =>
      if subDepth == 0 then
        PhaseDialect.OuterStateRe.findFirstMatchIn(line) match
          case Some(m) =>
            currentKey = outerStateLabels.get(m.group(1))
            currentKey.foreach(key => slots = slots.updated(key, slots.getOrElse(key, Vector.empty)))
          case None =>
            dialect.assignmentOf(line) match
              case Some(a) =>
                currentKey.foreach { key =>
                  slots = slots.updated(key, slots.getOrElse(key, Vector.empty) :+ a)
                }
              case None =>
                if PhaseDialect.AnyCaseOfRe.findFirstIn(line).isDefined then subDepth += 1
                else if PhaseDialect.EndCaseRe.findFirstIn(line).isDefined then
                  currentKey = None   // outer END_CASE reached; stop collecting
      else
        // Inside an inner sub-CASE block — track nesting depth only.
        if PhaseDialect.AnyCaseOfRe.findFirstIn(line).isDefined then subDepth += 1
        else if PhaseDialect.EndCaseRe.findFirstIn(line).isDefined then subDepth -= 1
    }

    ParsedPhaseBlock(phaseName, slots.map((k, v) => k -> ParsedPhaseSlot(v)))
