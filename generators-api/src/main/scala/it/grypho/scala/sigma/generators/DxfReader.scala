package it.grypho.scala.sigma.generators

/** A single entity from the ENTITIES section of an ASCII DXF file.
  *
  * `groups` holds only the **first** occurrence of each group code — the
  * convention used by all entity types relevant to P&ID import (INSERT, TEXT,
  * MTEXT, ATTRIB).  For SEQEND, `groups` is always empty; it acts purely as a
  * boundary marker that terminates an INSERT's attribute chain.
  *
  * Convenience accessors:
  * - [[group]] — safe `Option` lookup
  * - [[x]] / [[y]] — group-code 10/20 as `Double` (default 0.0)
  */
case class DxfEntity(entityType: String, groups: Map[Int, String]):
  def group(code: Int): Option[String] = groups.get(code)
  def x: Double = groups.get(10).flatMap(_.toDoubleOption).getOrElse(0.0)
  def y: Double = groups.get(20).flatMap(_.toDoubleOption).getOrElse(0.0)

/** Minimal reader for ASCII-format DXF files.
  *
  * Reads only the ENTITIES section and emits only the entity types that matter
  * for P&ID import: INSERT, TEXT, MTEXT, ATTRIB, and SEQEND.  All other types
  * (LINE, ARC, CIRCLE, DIMENSION, …) are silently skipped.  The HEADER, TABLES,
  * BLOCKS, and OBJECTS sections are completely ignored.
  *
  * Supports both LF and CRLF line endings. Lines alternate strictly, code then value, and a
  * blank line is a value, the empty one: an ATTRIB with no text is written so (SIGMA F_0144), and
  * dropping it would swap codes and values from there on. A group-code line is trimmed; a value
  * keeps its own spaces, except an entity type's (code 0), which is a keyword.
  */
object DxfReader:

  private val IncludedTypes: Set[String] =
    Set("INSERT", "TEXT", "MTEXT", "ATTRIB", "SEQEND")

  def read(content: String): Vector[DxfEntity] =
    val pairs      = toPairs(content)
    val inEntities = entitiesSection(pairs)
    collectEntities(inEntities)

  // ── Internals ─────────────────────────────────────────────────────────────

  private[generators] def toPairs(content: String): Vector[(Int, String)] =
    // -1 keeps a final empty value; the empty line after the last one is then unpaired.
    val lines = content.split("\r?\n", -1).toVector
    lines.grouped(2).flatMap {
      case Seq(codeStr, value) => codeStr.trim.toIntOption.map(c => c -> (if c == 0 then value.trim else value))
      case _                   => None
    }.toVector

  private def entitiesSection(pairs: Vector[(Int, String)]): Vector[(Int, String)] =
    var i = 0
    var start = -1
    while i < pairs.length - 1 && start < 0 do
      if pairs(i) == (0, "SECTION") && pairs(i + 1)._1 == 2 && pairs(i + 1)._2.trim == "ENTITIES" then
        start = i + 2
      i += 1
    if start < 0 then return Vector.empty
    val fromStart = pairs.drop(start)
    val end = fromStart.indexWhere { case (0, "ENDSEC") => true; case _ => false }
    if end < 0 then fromStart else fromStart.take(end)

  private def collectEntities(pairs: Vector[(Int, String)]): Vector[DxfEntity] =
    var result = Vector.empty[DxfEntity]
    var etype  = ""
    var groups = Map.empty[Int, String]

    for (code, value) <- pairs do
      if code == 0 then
        flush(etype, groups).foreach(e => result = result :+ e)
        etype  = value
        groups = Map.empty
      else if !groups.contains(code) then
        groups = groups + (code -> value)

    flush(etype, groups).foreach(e => result = result :+ e)
    result

  private def flush(etype: String, groups: Map[Int, String]): Option[DxfEntity] =
    Option.when(IncludedTypes.contains(etype))(DxfEntity(etype, groups))
