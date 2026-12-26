package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*

/** What every backend's PackTags declaration shares (M42.16a): which members a
  * structure has, how large each array is in this cell, and the comment each
  * member carries. All of it is read from [[PackTagRegistry]] and
  * [[PackTagLayout]]; only the *spelling* — type names, array syntax, comment
  * delimiters — is each backend's own, as `stType` / `tiaType` / `l5xType`
  * already are.
  *
  * A stub's reason is **rendered, never restated**: the text an integrator reads
  * beside `MachSpeed` in a generated UDT is the registry's string, so the code and
  * `PackTagRegistry.stubs` cannot drift apart.
  */
private[generators] object PackTagsEmit:

  /** The structures, in declaration order. The descriptor precedes them, since
    * `Parameter[]` members refer to it. */
  val groups: Vector[PackTagGroup] = PackTagGroup.values.toVector

  /** Whether a cell gets PackTags at all: only when it has a phased unit to host them. */
  def wanted(cell: ProcessCell): Boolean = PackTagLayout.phasedUnits(cell).nonEmpty

  /** The comment beside a member: `SIGMA:TODO <reason>` for a stub, the source
    * for a derived member. Made safe inside an IEC `(* … *)` comment. */
  def comment(tag: PackTag): String =
    val text = tag.source match
      case PackTagSource.Stub(reason)  => s"SIGMA:TODO $reason"
      case PackTagSource.Derived(from) => s"from $from"
    safe(text)

  /** The member's extents in this cell, outermost first; empty for a scalar. */
  def extents(tag: PackTag, counts: PackTagLayout.Counts): Vector[Int] =
    tag.dims.map(counts.of)

  /** `1..n` per dimension, comma-separated — the IEC range list ST and SCL share. */
  def iecRanges(tag: PackTag, counts: PackTagLayout.Counts): String =
    extents(tag, counts).map(n => s"1..$n").mkString(", ")

  // ── The unit host's handshake (SIGMA F_0003 16c) ──────────────────────────────────

  /** How one backend spells what the unit host's PackTags logic touches. The
    * logic itself is written once, below: ST, SCL and Logix ST all accept the
    * IEC statement forms it uses (`IF … END_IF;`, `(* … *)`), so the backends
    * differ only in how a member, a local and a constant are named.
    *
    * @param command    a member of the unit's `Command` instance
    * @param status     a member of the unit's `Status` instance
    * @param admin      a member of the unit's `Admin` instance
    * @param local      a unit-host variable: `Cmd` (the command handed to the
    *                   active phase this scan), `UnitState` (its state), `Tick_1s`,
    *                   and the accumulator indices of [[hostLocals]]
    * @param constant   a named constant from [[hostConstants]]
    * @param firstIndex the first array index — 1 in IEC, 0 in Logix
    * @param strings    whether the dialect accepts a string literal in an
    *                   assignment; Logix ST does not
    * @param flat2D     whether a two-dimensional member is declared flattened
    *                   row-major, as Logix UDT members must be (M42.16a)
    * @param phaseVar   a phase parameter's retained variable, by phase and name (SIGMA F_0004)
    * @param emVar      an EM parameter's retained variable, by EM path and name (SIGMA F_0004)
    */
  final case class HostNames(
      command:    String => String,
      status:     String => String,
      admin:      String => String,
      local:      String => String,
      constant:   String => String,
      firstIndex: Int,
      strings:    Boolean,
      phaseVar:   (String, String) => String,
      emVar:      (String, String) => String,
      flat2D:     Boolean = false
  )

  /** The integer locals the unit host declares for the `Admin` accumulators
    * (SIGMA F_0003 16d): the 1-based position of the mode in force among the declared
    * modes and of the current state in [[it.grypho.scala.sigma.core.behavior.OuterStateRegistry.all OuterStateRegistry.all]], and both as of
    * the previous scan, which is how a change is noticed. */
  val hostLocals: Vector[String] = Vector("ModeIdx", "StateIdx", "PrevModeIdx", "PrevStateIdx")

  /** The REAL locals the unit host declares, one per `Command.Parameter[]` slot (SIGMA F_0045):
    * the value each slot last took, so a command takes only the slots the line changed
    * (decided 2026-10-15, SIGMA DesignNotes §5.49). Empty for a unit without phase parameters. */
  def paramShadows(unit: ProcessUnit): Vector[String] =
    PackTagLayout.phaseSlots(unit).indices.toVector.map(i => s"ParamTaken${i + 1}")

  /** A REAL literal every dialect reads (SIGMA F_0176). */
  private def iecReal(v: Double): String = GeneratedText.real(v)

  /** `target := v`, a REAL from parameter `p`'s variable `v`: a `Bool` as 1.0 or 0.0 (SIGMA F_0014),
    * spelled as an `IF` every dialect reads — none converts a BOOL to a REAL the same way. */
  private def toReal(target: String, p: Parameter, v: String): String =
    if p.kind == ParameterKind.Bool then s"IF $v THEN $target := 1.0; ELSE $target := 0.0; END_IF;"
    else s"$target := $v;"

  /** `text` made safe inside an IEC `(* … *)` comment (SIGMA F_0115, SIGMA F_0181). */
  private def safe(text: String): String = GeneratedText.comment(text)

  def stateConst(key: String): String  = s"STATE_${key.toUpperCase}"
  /** A unit mode's constant: its name folded by `PlcIdentifiers.ident`, upper-cased. The one
    * spelling, which every backend's declarations, mode handshake and command arcs read (SIGMA F_0137);
    * `Validate.unitModes` refuses two names that fold to one. */
  def modeConst(m: UnitMode): String   = s"MODE_${PlcIdentifiers.ident(m.name).toUpperCase(java.util.Locale.ROOT)}"
  def cmdConst(command: String): String = s"CMD_${command.toUpperCase}"

  /** The named constants the host logic refers to: states, modes, commands. */
  def hostConstants(modes: Vector[UnitMode]): Vector[(String, Int)] =
    OuterStateRegistry.all.map(s => stateConst(s.key) -> s.plcIndex) ++
      modes.map(m => modeConst(m) -> m.number) ++
      CommandRegistry.commands.map(c => cmdConst(c) -> CommandRegistry.cntrlCmd(c))

  /** `Status.UnitSupportedModes` — [[it.grypho.scala.sigma.core.behavior.UnitMode.supportedModesMask UnitMode.supportedModesMask]], shared with
    * the simulation (M42.17). */
  def supportedModesMask(modes: Vector[UnitMode]): Long = UnitMode.supportedModesMask(modes)

  /** An IEC string literal (SIGMA F_0115, SIGMA F_0181). */
  private def iecString(s: String): String = s"'${GeneratedText.iecString(s)}'"

  private def anyOf(tests: Vector[String]): String =
    if tests.isEmpty then "FALSE" else tests.mkString(" OR ")

  /** The mode and command handshakes, run before the dispatch so the active
    * phase sees this scan's mode and command.
    *
    * Mode (decision 1(a)): `Command.UnitModeChangeRequest` latches a
    * *declared* `Command.UnitMode` into `Status.UnitModeRequested`; the change is
    * applied to `Status.UnitModeCurrent` once the machine is in a state the
    * requested mode accepts a change in — [[it.grypho.scala.sigma.core.behavior.UnitMode.acceptsChangeIn UnitMode.acceptsChangeIn]], the rule
    * the simulation's `ModeController` follows. Requesting the mode in force
    * clears a pending request, as in the simulation.
    *
    * Command (DECISION 2): `Command.CmdChangeRequest` hands `Command.CntrlCmd` to
    * the active phase for exactly one scan and clears itself, and
    * `Status.StateRequested` records where [[it.grypho.scala.sigma.core.behavior.CommandRegistry CommandRegistry]]'s arc leads.
    *
    * Parameters (SIGMA F_0045, SIGMA DesignNotes §5.49): a taken command first takes every
    * `Command.Parameter[]` slot the line changed since it last took one — into the phase
    * parameter's retained variable, when within its range — so the phase runs on it this
    * scan. The first scan makes the array and its [[paramShadows]] a copy of the
    * variables, so nothing is taken until the line writes. */
  def beforeDispatch(unit: ProcessUnit, modes: Vector[UnitMode], n: HostNames): Vector[String] =
    val slots    = PackTagLayout.phaseSlots(unit).zip(paramShadows(unit).map(n.local))
    def value(i: Int) = n.command(s"Parameter[${i + n.firstIndex}].Value")
    val sync = slots.zipWithIndex.flatMap { case ((s, shadow), i) =>
      val v = n.phaseVar(s.phase, s.param.name)
      Vector(s"    ${toReal(value(i), s.param, v)}", s"    ${toReal(shadow, s.param, v)}")
    }
    val take = slots.zipWithIndex.flatMap { case ((s, shadow), i) =>
      // SIGMA F_0014 — a Bool slot takes any non-zero value as on; a Real one only within its range.
      val apply =
        if s.param.kind == ParameterKind.Bool then s"        ${n.phaseVar(s.phase, s.param.name)} := $shadow <> 0.0;"
        else s"        IF $shadow >= ${iecReal(s.param.min)} AND $shadow <= ${iecReal(s.param.max)} THEN " +
          s"${n.phaseVar(s.phase, s.param.name)} := $shadow; END_IF;"
      Vector(
        s"    IF ${value(i)} <> $shadow THEN  (* ${safe(s.name)}: written by the line since last taken *)",
        s"        $shadow := ${value(i)};",
        apply,
        "    END_IF;")
    }
    val ms       = if modes.isEmpty then UnitMode.standard else modes
    val first    = n.constant(modeConst(ms.head))
    val inState  = (key: String) => s"${n.local("UnitState")} = ${n.constant(stateConst(key))}"
    val declared = ms.map(m => s"${n.command("UnitMode")} = ${n.constant(modeConst(m))}")
    val permitted = ms.flatMap { m =>
      val states = OuterStateRegistry.all.map(_.key).filter(m.acceptsChangeIn)
      Option.when(states.nonEmpty)(
        s"(${n.status("UnitModeRequested")} = ${n.constant(modeConst(m))} AND (${states.map(inState).mkString(" OR ")}))")
    }
    val arcs = CommandRegistry.arcs.map { a =>
      s"        IF ${n.local("Cmd")} = ${n.constant(cmdConst(a.command))} AND ${inState(a.from)} THEN " +
        s"${n.status("StateRequested")} := ${n.constant(stateConst(a.to))}; END_IF;"
    }
    Vector(
      "(* PackML mode handshake (SIGMA F_0003 16c): a requested mode is held until the machine is in",
      "   a state that mode accepts a change in, then put in force. *)",
      s"IF ${n.status("UnitModeCurrent")} = 0 THEN  (* first scan: the first declared mode is in force *)",
      s"    ${n.status("UnitModeCurrent")} := $first;",
      s"    ${n.status("UnitModeRequested")} := $first;"
    ) ++ (if sync.isEmpty then Vector.empty
          else "    (* Command.Parameter[] starts as a copy of the retained values (SIGMA F_0045) *)" +: sync
    ) ++ Vector(
      "END_IF;",
      s"IF ${n.command("UnitModeChangeRequest")} THEN",
      s"    ${n.command("UnitModeChangeRequest")} := FALSE;",
      s"    IF ${anyOf(declared)} THEN  (* only a declared mode is taken *)",
      s"        ${n.status("UnitModeRequested")} := ${n.command("UnitMode")};",
      s"        ${n.status("UnitModeChangeInProcess")} := ${n.command("UnitMode")} <> ${n.status("UnitModeCurrent")};",
      "    END_IF;",
      "END_IF;",
      s"IF ${n.status("UnitModeChangeInProcess")} AND (${anyOf(permitted)}) THEN",
      s"    ${n.status("UnitModeCurrent")} := ${n.status("UnitModeRequested")};",
      s"    ${n.status("UnitModeChangeInProcess")} := FALSE;",
      "END_IF;",
      s"${n.status("UnitSupportedModes")} := ${supportedModesMask(ms)};  (* bit n per declared mode number n *)",
      "",
      "(* PackML command handshake (SIGMA F_0003 16c): CmdChangeRequest hands CntrlCmd to the active",
      "   phase for one scan, after taking the parameters the line changed (SIGMA F_0045). *)",
      s"IF ${n.command("CmdChangeRequest")} THEN"
    ) ++ take ++ Vector(
      s"    ${n.local("Cmd")} := ${n.command("CntrlCmd")};",
      s"    ${n.command("CmdChangeRequest")} := FALSE;"
    ) ++ arcs ++ Vector(
      "ELSE",
      s"    ${n.local("Cmd")} := 0;",
      "END_IF;"
    )

  /** The `Admin` time accumulators (SIGMA F_0003 16d), run after the dispatch.
    *
    * Counted in seconds, on `Tick_1s`. A *current* time is zeroed when its mode —
    * or its state within the mode — is entered; a *cumulative* one is never
    * zeroed by the machine, since PackML's external reset of these counters is not
    * modelled. `AccTimeSinceReset` is zeroed in [[PhaseTimers.resetState]], the
    * state that clears every phase timer, and counts everywhere else.
    *
    * The arrays are indexed by position — the mode's among the declared modes,
    * the state's in the registry — because that is how [[PackTagLayout]] sizes
    * them; a mode or state *number* is not an index. */
  def timeAccumulators(modes: Vector[UnitMode], n: HostNames): Vector[String] =
    val ms       = if modes.isEmpty then UnitMode.standard else modes
    val states   = OuterStateRegistry.all
    val (mi, si) = (n.local("ModeIdx"), n.local("StateIdx"))
    def at1(member: String): String =
      s"${n.admin(member)}[${if n.firstIndex == 1 then mi else s"$mi - ${1 - n.firstIndex}"}]"
    def at2(member: String): String =
      if n.flat2D then s"${n.admin(member)}[($mi - 1) * ${states.size} + $si - ${1 - n.firstIndex}]"
      else s"${n.admin(member)}[$mi, $si]"
    def bump(element: String): String = s"        $element := $element + 1;"
    Vector(
      "",
      "(* PackML Admin time accumulators, in seconds (SIGMA F_0003 16d) *)"
    ) ++ ms.zipWithIndex.map { (m, i) =>
      s"IF ${n.status("UnitModeCurrent")} = ${n.constant(modeConst(m))} THEN $mi := ${i + 1}; END_IF;"
    } ++ Vector(s"CASE ${n.local("UnitState")} OF") ++ states.zipWithIndex.map { (s, j) =>
      s"    ${s.plcIndex}: $si := ${j + 1};  (* ${s.label} *)"
    } ++ Vector(
      "END_CASE;",
      s"IF $mi <> ${n.local("PrevModeIdx")} THEN ${at1("ModeCurrentTime")} := 0; END_IF;",
      s"IF $mi <> ${n.local("PrevModeIdx")} OR $si <> ${n.local("PrevStateIdx")} THEN ${at2("StateCurrentTime")} := 0; END_IF;",
      s"IF ${n.local("UnitState")} = ${n.constant(stateConst(PhaseTimers.resetState))} THEN ${n.admin("AccTimeSinceReset")} := 0; END_IF;",
      s"IF ${n.local("Tick_1s")} THEN",
      bump(at1("ModeCurrentTime")),
      bump(at1("ModeCumulativeTime")),
      bump(at2("StateCurrentTime")),
      bump(at2("StateCumulativeTime")),
      s"    IF ${n.local("UnitState")} <> ${n.constant(stateConst(PhaseTimers.resetState))} THEN",
      bump(n.admin("AccTimeSinceReset")),
      "    END_IF;",
      "END_IF;",
      s"${n.local("PrevModeIdx")} := $mi;",
      s"${n.local("PrevStateIdx")} := $si;"
    )

  /** What is read back after the dispatch: whether the machine is between stable
    * states, and the parameter descriptors — `Status.Parameter[]` per (phase,
    * parameter), `Admin.Parameter[]` per EM parameter, in the order
    * [[it.grypho.scala.sigma.core.behavior.PackTagLayout PackTagLayout]] defines
    * (SIGMA F_0004 step 5; SIGMA DesignNotes §5.47). `Value` is copied from the retained variable
    * every scan, so a phase push or an operator write shows at once. */
  def afterDispatch(unit: ProcessUnit, n: HostNames): Vector[String] =
    val transitional = OuterStateRegistry.all.filter(_.isTransitional)
      .map(s => s"${n.local("UnitState")} = ${n.constant(stateConst(s.key))}")
    /** One descriptor array: `member` names an element, a slot is (name, unit, value);
      * no value for `Command`, whose `Value` the line writes (SIGMA F_0045). */
    def descriptors(member: String => String, slots: Vector[(String, Parameter, Option[String])]): Vector[String] =
      slots.zipWithIndex.flatMap { case ((name, p, value), i) =>
        val at = s"Parameter[${i + n.firstIndex}]"
        val id = s"${member(s"$at.ID")} := ${i + 1};"
        val described =
          if n.strings then Vector(id,
            s"${member(s"$at.Name")} := ${iecString(name)};",
            s"${member(s"$at.Unit")} := ${iecString(p.unit)};")
          else Vector(s"$id  (* ${GeneratedText.comment(name)} [${GeneratedText.comment(p.unit)}]: SIGMA:TODO Name and Unit — Logix ST has no string literals *)")
        described ++ value.map(v => toReal(member(s"$at.Value"), p, v))
      }
    val status = descriptors(n.status, PackTagLayout.phaseSlots(unit).map(s =>
      (s.name, s.param, Some(n.phaseVar(s.phase, s.param.name)))))
    val command = descriptors(n.command, PackTagLayout.phaseSlots(unit).map(s => (s.name, s.param, None)))
    val admin = descriptors(n.admin, PackTagLayout.emSlots(unit).map(s =>
      (s.name, s.param, Some(n.emVar(s.emPath, s.param.name)))))
    Vector(
      "",
      "(* PackML state reporting (SIGMA F_0003 16c) *)",
      s"${n.status("StateChangeInProcess")} := ${anyOf(transitional)};"
    ) ++ (if status.isEmpty then Vector.empty
          else "(* Phase parameters, one per phase and name, with their retained values (SIGMA F_0004) *)" +: status
    ) ++ (if command.isEmpty then Vector.empty
          else "(* The same slots offered to the line: Value is the line's, taken at a command (SIGMA F_0045) *)" +: command
    ) ++ (if admin.isEmpty then Vector.empty
          else "(* Equipment-module parameters, with their retained values (SIGMA F_0004) *)" +: admin)
