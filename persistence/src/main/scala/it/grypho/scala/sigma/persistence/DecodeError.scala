package it.grypho.scala.sigma.persistence

/** Structured failure returned by [[it.grypho.scala.sigma.persistence.SigmaProject.decode SigmaProject.decode]].
  *
  * Using a sealed type instead of exceptions lets callers handle every failure
  * mode without a try/catch.
  */
sealed trait DecodeError:
  def message: String

object DecodeError:

  /** The document's `sigmaFormatVersion` is outside the range `[1, CurrentFormatVersion]`.
    * Either the file was written by a future release or it is an invalid zero/negative version.
    */
  final case class UnsupportedVersion(found: Int) extends DecodeError:
    def message: String = SigmaProject.versionError(found)

  /** The JSON is syntactically malformed or structurally incompatible with
    * [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]] (e.g. a required field is missing or has the wrong type).
    */
  final case class ParseError(message: String) extends DecodeError
