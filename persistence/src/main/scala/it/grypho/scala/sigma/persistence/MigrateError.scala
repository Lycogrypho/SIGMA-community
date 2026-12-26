package it.grypho.scala.sigma.persistence

/** Structured failure returned by [[Migration.migrateJson]] and [[Migration.migrateXml]]. */
sealed trait MigrateError:
  def message: String

object MigrateError:

  /** No migration path exists from `from` to `to`: a downgrade, or a version below 1.
    * Every upgrade to the current version has a path.
    */
  final case class UnsupportedMigration(from: Int, to: Int) extends MigrateError:
    def message: String =
      s"No migration path from format version $from to $to: migration only upgrades, " +
      s"from version 1 to ${SigmaProject.CurrentFormatVersion}."

  /** The input could not be parsed (malformed JSON or XML, or missing version field). */
  final case class ParseError(message: String) extends MigrateError
