package it.grypho.scala.sigma.generators

/** Line-by-line parser for IEC 61131-3 ST phase function blocks emitted by
  * [[StGenerator]].
  *
  * The parser recognises the structure laid down by `StGenerator.phaseFunctionBlock`:
  * 1. A `FUNCTION_BLOCK FB_Phase_<name>` header.
  * 2. A single top-level `CASE State OF … END_CASE` block.
  * 3. Inside that block, `N:  (* OuterStateName *)` section headers.
  * 4. Within each recognised outer-state section,
  *    `        FB_<id>.State := <i>;  (* <stateName> *)` assignment lines.
  *
  * Lines that do not match any of the above patterns (boilerplate `IF … THEN
  * State := …`, timers, etc.) are silently skipped.  Inner `CASE … OF` blocks
  * (emitted for machine sub-status slots, M17) are tracked by nesting depth and
  * their contents ignored — deferred to M20b.
  */
object StPhaseParser:

  /** Parse the content of a single `phase_<name>.st` file.
    *
    * Kept as the ST-named entry point its callers already use; the scan itself
    * moved to [[PhaseFileParser]] when M39.5 added SCL and L5X, which share it
    * exactly (see [[PhaseDialect]]).
    *
    * @return `Right(ParsedPhaseBlock)` on success, or `Left(errorMessage)` if
    *         the required structural markers are absent. */
  def parse(content: String): Either[String, ParsedPhaseBlock] =
    PhaseFileParser.parse(StPhaseDialect, content)
