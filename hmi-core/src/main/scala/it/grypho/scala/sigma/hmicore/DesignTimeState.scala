package it.grypho.scala.sigma.hmicore

/** What the model says each device is *commanded* to do in a given phase state
  * (M33.1).
  *
  * The point is verification without a PLC, without a simulation run, and without
  * cross-reading three tables (P19): pick a phase and a state, and read the answer
  * off the drawing. It is a pure function of the project — no OPC, no runtime —
  * which is why it lives in `hmi-core` rather than in a view: the same question is
  * worth asking from a test, and eventually from the server.
  *
  * **Boundary, from P18: discrete state only.** A parameter holds no design-time
  * value — the operator supplies it at run time — so a command carrying a
  * `valueParam` can report *which* parameter it will use but not what it will be.
  * A real limit rather than a defect, and one the display has to respect instead
  * of inventing a number.
  *
  * **The sub-status is part of the question, which the M33 plan did not say.** A
  * `Flat` slot assigns device states directly, but a `Machine` slot assigns them
  * *per sub-status*, so "phase + outer state" alone does not determine what any
  * device is doing. Callers pass the sub-status; [[defaultSubStatus]] supplies the
  * first one when the caller has no opinion.
  */
object DesignTimeState:

  /** One EM's commanded position in the selected phase state.
    *
    * `state` is `None` when the phase state says nothing about this EM — a real
    * and common answer, not a lookup failure, and the reason the overlay needs to
    * distinguish "commanded off" from "not mentioned here". */
  case class EmCommanded(
      emPath:   String,
      role:     String,
      state:    Option[String],
      commands: Vector[CommandNode]
  ):
    def isCommanded: Boolean = state.isDefined

  /** Depth-first EM paths, matching the slash-path `EmRef` form the model uses. */
  def flattenEms(ems: Vector[EmNode], prefix: String = ""): Vector[(String, EmNode)] =
    ems.flatMap { em =>
      val path = if prefix.isEmpty then em.id else s"$prefix/${em.id}"
      (path, em) +: flattenEms(em.innerEms, path)
    }

  def slotOf(unit: UnitNode, phase: String, outerState: String): Option[PhaseSlotNode] =
    unit.phases.find(_.name == phase).flatMap(_.slots.get(outerState))

  /** Sub-statuses of a Machine slot; empty for a Flat one. */
  def subStatusesOf(unit: UnitNode, phase: String, outerState: String): Vector[String] =
    slotOf(unit, phase, outerState).map(_.subStatuses.map(_.name)).getOrElse(Vector.empty)

  def defaultSubStatus(unit: UnitNode, phase: String, outerState: String): Option[String] =
    subStatusesOf(unit, phase, outerState).headOption

  /** Every EM of `unit`, with what the selected phase state commands it to do.
    *
    * Every EM is returned, commanded or not: the caller is drawing a P&ID and
    * needs to show the silent ones too, greyed rather than absent.
    */
  def resolve(
      unit:       UnitNode,
      phase:      String,
      outerState: String,
      subStatus:  Option[String] = None
  ): Vector[EmCommanded] =
    val assignments: Vector[DeviceStatusNode] = slotOf(unit, phase, outerState) match
      case None => Vector.empty
      case Some(slot) =>
        if slot.kind == "Machine" then
          val wanted = subStatus.orElse(slot.subStatuses.headOption.map(_.name))
          wanted.flatMap(n => slot.subStatuses.find(_.name == n)).map(_.statuses).getOrElse(Vector.empty)
        else slot.statuses

    val byEm = assignments.map(d => d.em -> d.status).toMap

    flattenEms(unit.ems).map { (path, em) =>
      val stateName = byEm.get(path)
      // The commands are the EM's own definition of that state — this is where
      // "the valve is closed" becomes "XV-01 := Close".
      val cmds = stateName
        .flatMap(s => em.states.find(_.name == s))
        .map(_.commands)
        .getOrElse(Vector.empty)
      EmCommanded(path, em.role, stateName, cmds)
    }

  /** A command rendered for display, respecting the P18 boundary.
    *
    * A literal shows its value; a parameter shows its *name*, because there is no
    * design-time value to show and printing a placeholder number would be worse
    * than saying which parameter decides it. */
  def commandLabel(c: CommandNode): String =
    val value = (c.valueKind, c.valueParam, c.valueLiteral) match
      case (Some("literal"), _, Some(v)) => Some(Doubles.render(v))
      case (Some("param"), Some(p), _)   => Some(s"<$p>")
      case _                             => None
    // SIGMA F_0096 — handed to a controller: which output drives it, and what it takes otherwise.
    (c.controller, value) match
      case (Some(ac), v) => s"${c.cmTag} ${c.action}=$ac.${c.controllerOutput.getOrElse("")}${v.fold("")(" else " + _)}"
      case (None, Some(v)) => s"${c.cmTag} ${c.action}=$v"
      case (None, None)    => s"${c.cmTag} ${c.action}"
