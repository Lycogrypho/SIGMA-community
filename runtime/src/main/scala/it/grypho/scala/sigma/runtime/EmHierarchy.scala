package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.EquipmentModule

/** Command down the equipment-module hierarchy, one level at a time (SIGMA F_0074; SIGMA DesignNotes §5.60):
  * a phase commands the unit's top-level EMs, and an EM's active state puts its direct children
  * in the states it names, passing its parameters into theirs. A child its parent's state does
  * not name keeps its last state, as a PLC's `State` variable does. The generated code does the
  * same from the parent's `CASE` branch; this is the simulation's one copy of the rule. */
object EmHierarchy:

  /** `top` — the phase's activations of top-level EMs — with every inner EM's below them: the
    * state its parent's active state names, carrying the wired parameter values, else its
    * activation in `previous`, held without re-pushing. `paramOf(emPath, name)` is an EM
    * parameter's current value, the parent's as the phase has just pushed it. */
  def expand(
      ems:      Vector[EquipmentModule],
      top:      Vector[EmActivation],
      previous: Vector[EmActivation],
      paramOf:  (String, String) => Option[Double]
  ): Vector[EmActivation] =
    val held  = previous.map(a => a.emId -> a).toMap
    val byTop = top.map(a => a.emId -> a).toMap
    def below(parentPath: String, parent: EquipmentModule, active: Option[EmActivation]): Vector[EmActivation] =
      val state = active.flatMap(_.activeState).flatMap(s => parent.states.find(_.name == s))
      parent.equipmentModules.flatMap { child =>
        val path = s"$parentPath/${child.id}"
        val activation = state.flatMap(_.children.find(_.device.id == child.id)) match
          case Some(ds) =>
            Some(EmActivation(path, Some(ds.status.name),
              ds.params.flatMap((from, to) => paramOf(parentPath, from).map(to -> _))))
          case None => held.get(path).map(_.copy(params = Map.empty))
        activation.toVector ++ below(path, child, activation)
      }
    top ++ ems.flatMap(em => below(em.id, em, byTop.get(em.id)))
