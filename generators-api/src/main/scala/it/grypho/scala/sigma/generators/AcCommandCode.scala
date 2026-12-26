package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*

/** What an EM state's command to a `CM_AC` writes in generated code (SIGMA F_0096 step 5, DECISION B;
  * SIGMA DesignNotes J.11): the same lines in the three dialects, which differ only in how a record, a
  * value and a REAL turned DINT are spelt.
  *
  * A code, a version and a CV's value are written while the guards hold and kept otherwise; a
  * permission and a request follow the guards, as a digital output does (SIGMA F_0044), so a failing
  * guard withdraws them.
  */
private[generators] object AcCommandCode:

  /** A dialect's spellings: a controller's record by its tag, a fixed value, a REAL as a DINT. */
  final case class Dialect(rec: Tag => String, fixed: CommandValue.Fixed => String, dint: String => String)

  /** The lines `cmd` writes into its controller's record, `a` its configuration; none for a
    * command validation refuses. */
  def lines(cmd: Command, a: AcConfig, permit: Option[String], d: Dialect): Vector[String] =
    val rec   = d.rec(cmd.target.tag)
    val value = cmd.value.collect { case v: CommandValue.Fixed => v }
    def whole(v: CommandValue.Fixed) = v match
      case CommandValue.Literal(x) => math.rint(x).toLong.toString
      case p: CommandValue.Param   => d.dint(d.fixed(p))
    def gated(line: String) = permit.fold(line)(p => s"IF $p THEN $line END_IF;")
    AcCommand.resolve(cmd.action, a).toOption.toVector.flatMap {
      case AcCommand.Code(_, m, _) => value.map(v => gated(s"$rec.$m := ${whole(v)};")).toVector
      case AcCommand.CvValue(_, m) => value.map(v => gated(s"$rec.$m := ${d.fixed(v)};")).toVector
      case AcCommand.Flag(_, m) => value.map {
          case CommandValue.Literal(x) => CommandGuards.digital(s"$rec.$m", x != 0, permit)
          case p: CommandValue.Param   => CommandGuards.follows(s"$rec.$m", d.fixed(p), permit)
        }.toVector
      case AcCommand.Request(_, m, version) =>
        version.flatMap(vm => value.map(v => gated(s"$rec.$vm := ${whole(v)};"))).toVector :+
          CommandGuards.digital(s"$rec.$m", on = true, permit)
    }

  /** The request members some state of `em` commands, written FALSE before the states: a request
    * is held only while its state lasts, so entering the state again is a new request. */
  def requestDefaults(em: EquipmentModule, rec: Tag => String): Vector[String] =
    val acs = em.controlModules.collect { case c: PrimitiveCM if c.cmType == CmType.AC => c.tag -> c.ac }.toMap
    (for
      st  <- em.states
      cmd <- st.commands
      a   <- acs.get(cmd.target.tag).flatten.toVector
      case AcCommand.Request(_, m, _) <- AcCommand.resolve(cmd.action, a).toOption.toVector
    yield s"${rec(cmd.target.tag)}.$m := FALSE;").distinct
