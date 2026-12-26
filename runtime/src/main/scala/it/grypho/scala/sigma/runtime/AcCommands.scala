package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*

/** What an EM's active state writes into each of its `CM_AC`s' records in a tick (SIGMA F_0096 step 5,
  * DECISION B), as the generated EM block writes it (`AcCommandCode`): a code, a version or a CV's
  * value while the command's guards hold, kept otherwise; a permission and a request following the
  * guards; and every request some state of the EM makes FALSE unless the active state makes it, so
  * entering the state again is a new request. A member it does not name is absent: it keeps its
  * value.
  *
  * `holds` says whether a command's guards hold; `value` resolves a fixed value, a parameter as
  * the commanding EM reads it.
  */
object AcCommands:

  def writes(
      em: EquipmentModule, active: Option[State], holds: Command => Boolean, value: CommandValue.Fixed => Double
  ): Map[Tag, Map[String, Double]] =
    def flag(b: Boolean) = if b then 1.0 else 0.0
    val acs = em.controlModules.collect { case c: PrimitiveCM if c.cmType == CmType.AC => c.tag -> c.ac }
      .collect { case (t, Some(a)) => t -> a }.toMap
    def commands(of: Vector[State]) = for
      st  <- of
      cmd <- st.commands
      a   <- acs.get(cmd.target.tag).toVector
      c   <- AcCommand.resolve(cmd.action, a).toOption.toVector
    yield (cmd, c)
    val defaults = commands(em.states).collect { case (cmd, AcCommand.Request(_, m, _)) => cmd.target.tag -> (m -> 0.0) }
    val written = commands(active.toVector).flatMap { (cmd, c) =>
      val ok = holds(cmd)
      val v  = cmd.value.collect { case f: CommandValue.Fixed => value(f) }
      val kv = c match
        case AcCommand.Code(_, m, _)          => v.filter(_ => ok).map(x => m -> math.rint(x)).toVector
        case AcCommand.CvValue(_, m)          => v.filter(_ => ok).map(m -> _).toVector
        case AcCommand.Flag(_, m)             => Vector(m -> flag(ok && v.exists(_ != 0)))
        case AcCommand.Request(_, m, version) =>
          version.flatMap(vm => v.filter(_ => ok).map(x => vm -> math.rint(x))).toVector :+ (m -> flag(ok))
      kv.map(cmd.target.tag -> _)
    }
    (defaults ++ written).groupMap(_._1)(_._2).view.mapValues(_.toMap).toMap
