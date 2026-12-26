package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** What the three PLC backends share of the SCADA blocks (SIGMA F_0066; SIGMA DesignNotes §5.59): which
  * blocks a controller holds, the copy routines' names and statements. Each backend supplies
  * how it spells a block member, and what a member mirrors as a variable it can read and
  * write — `None` where nothing holds that variable, which the copy says rather than skips
  * silently. Since SIGMA F_0073 every backend spells the whole EM tree, so none should be.
  *
  * The copies follow the interfaces' (SIGMA F_0056): the block the SCADA reads is filled at the end
  * of the scan, so it leaves complete; the block it writes is applied at the start, a member
  * only when it changed, so a value the logic or an operator set stands until the SCADA writes
  * another. On the first scan the block and its shadow take each target's value, so nothing is
  * applied before the SCADA writes, a zero included. A module command is edge-triggered in its
  * template: the SCADA pulses it.
  */
private[generators] object ScadaEmit:

  /** The SCADA blocks of `cell` — a controller laid out as a cell — in `project`. */
  def blocks(project: SigmaProject, cell: ProcessCell): Vector[ScadaBlock] =
    val controller = ControllerTargets.controllerOf(cell)
    ScadaBlocks.all(Vector(cell), project.wiring.ids, project.interfaces, project.deviceInterfaces)
      .filter(_.controller == controller)

  /** The copy routine of `b`: `<block>_Out` filling a block the SCADA reads, `<block>_In`
    * applying one it writes. */
  def copyName(b: ScadaBlock): String = b.direction match
    case ScadaDirection.ToScada   => s"${b.name}_Out"
    case ScadaDirection.FromScada => s"${b.name}_In"

  /** The copy instance holding interface `block`'s statuses on its controller: its input copy,
    * or a device link's output copy where the controller sends to the device (SIGMA F_0063). One
    * rule for the copies and the alarms. */
  def statusHolder(links: Vector[InterfaceLayout], block: String): String =
    val half = links.find(_.block == block).flatMap(_.device).fold("In")(d => if d.receives then "In" else "Out")
    s"${block}_$half"

  /** `t` as IEC 61131-3 and Logix declare it; TIA title-cases it. A text is `STRING` — 80
    * characters by default in IEC, 82 in Logix — and TIA's, whose default is 254, says 80
    * (SIGMA F_0014). */
  def iecType(t: ScadaType): String = t match
    case ScadaType.Bool => "BOOL"
    case ScadaType.Int  => "DINT"
    case ScadaType.Real => "REAL"
    case ScadaType.Text => "STRING"

  def tiaType(t: ScadaType): String = t match
    case ScadaType.Bool => "Bool"
    case ScadaType.Int  => "DInt"
    case ScadaType.Real => "Real"
    case ScadaType.Text => s"String[${ParameterKind.MaxTextLength}]"

  /** What a member mirrors, for its declaration's comment. */
  def describe(s: ScadaSource): String = s match
    case ScadaSource.ModuleValue(t)        => s"'$t'"
    case ScadaSource.ModuleMember(t, m)    => s"'$t' $m"
    case ScadaSource.ModuleCommand(t, m)   => s"'$t' $m"
    case ScadaSource.EmState(p)            => s"state of '$p'"
    case ScadaSource.UnitState             => "the unit's PackML state"
    case ScadaSource.UnitMode              => "the unit's mode in force"
    case ScadaSource.PhaseParam(ph, x)     => s"parameter '$x' of phase '$ph'"
    case ScadaSource.EmParam(p, x)         => s"parameter '$p.$x'"
    case ScadaSource.PackCommand(m)        => s"PackTags Command.$m"
    case ScadaSource.InterfaceStatus(b, s) => s"$s of $b"

  private def todo(m: ScadaMember): String =
    s"(* SIGMA:TODO ${GeneratedText.comment(m.name)}: nothing in this program holds what it mirrors. *)"

  /** The output copy of `b`: every member from what it mirrors. `at` spells a block member,
    * `spell` what a source is read as in `b`'s unit. */
  def outCopy(b: ScadaBlock, at: String => String, spell: (Option[String], ScadaSource) => Option[String]): Vector[String] =
    b.members.map(m => spell(b.unit, m.source).fold(todo(m))(e => s"${at(m.name)} := $e;"))

  /** The input copy of `b`. `last` spells a member's shadow, `started` the first-scan flag. */
  def inCopy(
      b: ScadaBlock, at: String => String, last: String => String, started: String,
      spell: (Option[String], ScadaSource) => Option[String]
  ): Vector[String] =
    val live = b.members.flatMap(m => spell(b.unit, m.source).map(m -> _))
    val said = b.members.filterNot(m => live.exists(_._1 == m)).map(todo)
    val sync = live.flatMap((m, t) => Vector(s"    ${at(m.name)} := $t;", s"    ${last(m.name)} := $t;"))
    val apply = live.flatMap { (m, t) =>
      Vector(s"IF ${at(m.name)} <> ${last(m.name)} THEN", s"    $t := ${at(m.name)};",
        s"    ${last(m.name)} := ${at(m.name)};", "END_IF;")
    }
    ("(* On the first scan, take what is in force: nothing is applied until the SCADA writes. *)" +:
      s"IF NOT $started THEN" +: sync) ++ Vector(s"    $started := TRUE;", "END_IF;",
      "(* Then a member only when it changed: a value set here stands until the SCADA writes another. *)") ++
      apply ++ said
