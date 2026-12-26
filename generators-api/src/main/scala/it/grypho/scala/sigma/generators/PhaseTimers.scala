package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{OuterStateRegistry, Phase, PhaseSlot, PhaseTimer, TimerKind}

/** When a [[it.grypho.scala.sigma.core.behavior.PhaseTimer PhaseTimer]] counts, and what it is called, for every backend (SIGMA §1.20).
  *
  * The three PLC backends each emit a phase's timers into their own dialect, and
  * before this only `StGenerator` emitted them at all — while all three compiled
  * `Condition.TimerOver` to `timer_<name> >= N`. TIA and Rockwell therefore
  * produced SCL and L5X that referenced a variable they never declared: output
  * that fails to compile in TIA Portal and Studio 5000, naming a symbol the
  * engineer never wrote. Nothing caught it because no dialect test used a named
  * timer.
  *
  * The rule lives here rather than in each generator so that "when does a timer
  * count" is one answer. The *spelling* stays per-backend — each has its own
  * identifier normalisation and its own sigils — so this supplies the decision
  * and the variable name, not the emitted line.
  */
private[generators] object PhaseTimers:

  /** The variable name for `timer`, shared by every dialect.
    *
    * Normalised with [[PlcIdentifiers.ident]], the one identifier fold every backend uses:
    * `TimerOver` compiles through the same name in all three. Before SIGMA F_0126 the backends had
    * their own normalisers, and only ST's replaced `/`, so a timer whose name contained one
    * was declared under one spelling and read under another. */
  def varName(timer: PhaseTimer): String = varName(timer.name)

  /** The same, from a raw timer name: what `Condition.TimerOver` carries. The read side must
    * agree with the declaration. */
  def varName(timerRef: String): String = s"timer_${PlcIdentifiers.ident(timerRef)}"

  /** The state that zeroes accumulated time — [[it.grypho.scala.sigma.core.behavior.OuterStateRegistry.resetKey OuterStateRegistry.resetKey]],
    * which the runtime reads too. Every phase timer is cleared there, and PackTags'
    * `Admin.AccTimeSinceReset` follows the same rule rather than a second answer
    * to it (SIGMA F_0003 16d). */
  val resetState: String = OuterStateRegistry.resetKey

  /** Every timer a phase declares, in declaration order. */
  def all(ph: Phase): Vector[PhaseTimer] = ph.timers

  /** Whether `timer` counts while `ph` is in `stateKey`.
    *
    * `PhaseDuration` follows [[it.grypho.scala.sigma.core.behavior.OuterStateRegistry.runningKeySet OuterStateRegistry.runningKeySet]] — the phase is
    * in progress and not resting, being reset, or coming down. `StateDuration`
    * counts in exactly the state it names, whatever the running set says, since
    * naming a state is the author saying which one they meant. `SubstateDuration`
    * counts wherever the slot is an inner machine, and so has a sub-status to
    * measure (SIGMA §1.21); it is zeroed at each sub-status write, which is what makes
    * it *duration in the current sub-status* rather than in the machine.
    *
    * Takes the phase because the last of those three cannot be answered from the
    * state key alone — which is why the kind went unimplemented in generated code
    * while the runtime counted it.
    */
  def runsIn(ph: Phase, timer: PhaseTimer, stateKey: String): Boolean = timer.kind match
    case TimerKind.PhaseDuration    => OuterStateRegistry.runningKeySet(stateKey)
    case TimerKind.StateDuration(k) => stateKey == k
    case TimerKind.SubstateDuration => isMachine(ph, stateKey)

  private def isMachine(ph: Phase, stateKey: String): Boolean =
    ph.slot(stateKey) match
      case _: PhaseSlot.Machine => true
      case _                    => false

  /** The timers that count in `stateKey`, in declaration order. */
  def runningIn(ph: Phase, stateKey: String): Vector[PhaseTimer] =
    ph.timers.filter(runsIn(ph, _, stateKey))

  /** Variable names of the phase's sub-status timers (SIGMA §1.21).
    *
    * These are zeroed wherever a slot reassigns its sub-status, so the timer
    * reads time in the *current* sub-status rather than since the machine was
    * entered. Empty for a phase declaring none — which is every phase that never
    * used the kind, so their emitted output is byte-identical. */
  def substateVarNames(ph: Phase): Vector[String] =
    ph.timers.filter(_.kind == TimerKind.SubstateDuration).map(varName)
