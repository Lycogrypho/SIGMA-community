package it.grypho.scala.sigma.core.behavior

/** The names a value source publishes a unit's runtime state under, and the scope that
  * makes them the unit's own (SIGMA F_0046).
  *
  * A *local* name — `phase/state`, `phase/cmd/Start`, `em/arbiter/pump01/state`, and the
  * PackTags paths of [[PackTagRegistry.runtimeTag]] — means "of the unit". On the wire it
  * is prefixed by [[unitScope]], `<cell>/<unit>/`, the unit's own OPC path, so several
  * units — and later several controllers (SIGMA F_0048) — can be served side by side. Before
  * SIGMA F_0046 the names were unscoped and two units' nodes collapsed onto one tag: the last
  * unit's nodes showed the simulated unit's state and every unit's command node commanded
  * it. Field-signal tags (`TT-01`) are not runtime names and stay unscoped.
  *
  * One definition, read by `RuntimeValueSource` and the OPC namespace; it used to be two
  * hand-written copies.
  */
object RuntimeTags:

  /** The prefix that makes a local name a unit's: `<cell>/<unit>/`, its OPC path. */
  def unitScope(cellName: String, unitId: String): String = s"$cellName/$unitId/"

  /** The ISA-88 outer-state ordinal, read-only. */
  val phaseState: String = "phase/state"

  /** The unit mode in force, by PackML mode number, writable (M42.12). */
  val phaseMode: String = "phase/mode"

  /** Prefix of the write-only command triggers. */
  val cmdPrefix: String = "phase/cmd/"

  /** Writing true triggers the named command: `phase/cmd/Start`. */
  def cmd(command: String): String = s"$cmdPrefix$command"

  /** 1.0 while the EM at `emPath` (slash-separated for an inner EM) is active. */
  def emState(emPath: String): String = s"em/$emPath/state"

  /** The unit's outer state as generated code numbers it — [[OuterState.plcIndex]], PackML's
    * — read-only: what a SCADA block's `UnitState` mirrors (SIGMA F_0066). [[phaseState]] is the
    * runtime's own 0-based ordinal, kept for the clients that read it. */
  val unitState: String = "unit/state"

  /** The index of the state the EM at `emPath` is in, as generated code holds it in the EM's
    * `State` — 0, its first, while no state is assigned — read-only: what a SCADA block's
    * `EM_<path>_State` mirrors (SIGMA F_0066). */
  def emIndex(emPath: String): String = s"em/$emPath/index"

  /** Prefix of the parameter-value names (SIGMA F_0004). */
  val paramPrefix: String = "param/"

  /** An EM parameter's retained value: `param/em/<emPath>.<name>`, the name a condition
    * writes for it. Never split back into its parts — a name may hold a dot or a slash —
    * but looked up in a table built from the declarations. */
  def paramEm(emPath: String, name: String): String = s"${paramPrefix}em/${ParamNamespace.emKey(emPath, name)}"

  /** A phase parameter's retained value: `param/phase/<phase>/<name>`. */
  def paramPhase(phase: String, name: String): String = s"${paramPrefix}phase/$phase/$name"

  /** Prefix of a control module's operator names (SIGMA F_0066). */
  val cmPrefix: String = "cm/"

  /** 1.0 while output module `tag` runs in auto, 0.0 in manual — the templates'
    * `Status_Auto`, writable: the operator's `EnableAutoCmd` and `EnableManCmd`. */
  def cmAuto(tag: String): String = s"$cmPrefix$tag/auto"

  /** The value output module `tag` takes in manual — the templates' `Commands_ManIn` of a
    * DO, `Val_ManIn` of an AO — writable. */
  def cmManIn(tag: String): String = s"$cmPrefix$tag/manIn"

  /** 1.0 while control module `tag` has fault `member` (SIGMA F_0101): what a
    * [[Condition.CmFault]] reads. Unscoped, as a field signal is: a module's tag is unique in
    * its cell, and the unit owning the module publishes it. Writable — a written 1.0 forces
    * the fault, whatever its cause, until 0.0 is written. */
  def cmFault(tag: String, member: String): String = s"fault/$tag/$member"

  /** 1.0 while interface `interface` is lost (SIGMA F_0101): what a [[Condition.CommLost]] reads. A
    * simulated link is never lost, so it is FALSE until written or injected; unscoped, so
    * one write reaches every unit of the run. */
  def commLost(interface: String): String = s"iface/$interface/CommLost"

  /** Writing true resets internal module `tag` — the template's `Commands_Reset`, write-only
    * (SIGMA F_0010). */
  def cmReset(tag: String): String = s"$cmPrefix$tag/reset"

  /** Prefix of a `CM_AC`'s record members (SIGMA F_0096). */
  val acPrefix: String = "ac/"

  /** Member `member` of `CM_AC` `tag`'s record: every [[AcRecord]] member, typed as the record
    * types it (a DINT an integer, a BOOL a flag), in the unit's scope as a `cm/` name is.
    * Writable, as the PLC's record is: what an ACA writes (`Aca_*`, the targets, the answers) and
    * what an operator writes; a member the EM's active state commands is written again each
    * scan. */
  def acMember(tag: String, member: String): String = s"$acPrefix$tag/$member"
