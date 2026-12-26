package it.grypho.scala.sigma.generators

/** A single file produced by a [[Generator]].
  *
  * @param path    relative path of the file to write, e.g. `"docs/tank_cell.md"`
  *                or `"plc/globals.st"`.  Directory separators are always `/`.
  * @param content full text content of the file, UTF-8.
  */
final case class GeneratedFile(path: String, content: String)
