package it.grypho.scala.sigma.core.behavior

/** What an EM state's command to a `CM_AC` writes (SIGMA F_0096 step 5, DECISION B; SIGMA DesignNotes J.11):
  * its action is the contract's member path, resolved against the controller to the record member
  * it sets. The one vocabulary the validation, the three backends and the simulation read.
  */
enum AcCommand(val path: String, val member: String):
  /** `mode` or `station`: one of the contract's codes, a literal or a `Real` parameter. */
  case Code(override val path: String, override val member: String, codes: Vector[(Int, String)])
      extends AcCommand(path, member)
  /** `excitation.allowed` or `adaptation.allowed`: 0 or 1, or a `Bool` parameter. */
  case Flag(override val path: String, override val member: String) extends AcCommand(path, member)
  /** `autotune.request` or `restore.request`: `member` is held TRUE while the state lasts, its rising
    * edge one request, and FALSE in every other state of the EM. `restore.request` also writes the
    * version to restore, 0 the best, into `version`. */
  case Request(override val path: String, override val member: String, version: Option[String])
      extends AcCommand(path, member)
  /** `cv.<alias>.setpoint|limit|lower|upper`: a value into the CV's slot member, the one its role reads. */
  case CvValue(override val path: String, override val member: String) extends AcCommand(path, member)

  /** Whether it takes a value: every command but `autotune.request`. */
  def takesValue: Boolean = this match
    case Request(_, _, None) => false
    case _                   => true

object AcCommand:

  /** The paths of no slot, in the contract's order. */
  val Paths: Vector[String] =
    Vector("mode", "station", "excitation.allowed", "adaptation.allowed", "autotune.request", "restore.request")

  /** The record member holding the contract's role path `role`, from [[AcRecord]]. */
  private def scalar(role: String): String =
    AcRecord.scalars.find(_.role.contains(role)).fold(role)(_.pattern)

  /** `action` against `a`: the command it is, or why it is none. */
  def resolve(action: String, a: AcConfig): Either[String, AcCommand] = action.trim match
    case p @ ("mode" | "station")                          => Right(Code(p, scalar(p), AcContract.codes(p)))
    case p @ ("excitation.allowed" | "adaptation.allowed") => Right(Flag(p, scalar(p)))
    case p @ "autotune.request"                            => Right(Request(p, "Commands_Autotune", None))
    case p @ "restore.request"                             => Right(Request(p, "Commands_Restore", Some(scalar("restore.version"))))
    case p if p.startsWith("cv.") && p.count(_ == '.') == 2 =>
      val Array(_, alias, side) = p.split('.'): @unchecked
      a.cvs.indexWhere(_.alias == alias) match
        case -1 => Left(s"'$alias' is none of its CVs${a.cvs.map(_.alias).mkString(": ", ", ", "")}")
        case k  =>
          val role = a.cvs(k).role
          val reads = role match
            case AcCvRole.Setpoint => Vector("setpoint")
            case AcCvRole.Within   => Vector("lower", "upper")
            case _                 => Vector("limit")
          AcRecord.cvMembers.find(_.role.contains(s"cv.{alias}.$side")) match
            case None => Left(s"'$side' is no member of a CV: setpoint, limit, lower or upper")
            case Some(_) if !reads.contains(side) =>
              Left(s"CV '$alias' is a ${role.wire} CV, which takes ${reads.mkString(" and ")}, not $side")
            case Some(m) => Right(CvValue(p, m.name(k + 1)))
    case p => Left(s"'$p' is no command of a CM_AC: ${(Paths :+ "cv.<alias>.setpoint|limit|lower|upper").mkString(", ")}")
