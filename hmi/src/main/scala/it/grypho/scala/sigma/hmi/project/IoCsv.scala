package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.hmicore.{IoImportRowNode, IoRowNode}

/** The `controller,tag,address,unchecked` interchange format (M36b.5 / M36b.6, SIGMA F_0143).
  *
  * CSV rather than `.xlsx` deliberately: every spreadsheet reads and writes it,
  * it costs no dependency and no workbook-parsing surface, and it diffs in git —
  * which matters, because an address list is exactly the artefact whose history
  * someone will want to read (SIGMA DesignNotes.md §5.26).
  *
  * Deliberately a small hand-rolled reader rather than a CSV library. The
  * grammar is three columns of text with no embedded newlines, and quoting is
  * supported only so a value containing a comma survives a round trip; anything
  * more would be a dependency for a format SIGMA both writes and reads.
  */
object IoCsv:

  /** SIGMA F_0143 — a controller column first: a tag names one point per controller. */
  val Header: String = "controller,tag,address,unchecked"

  /** The header before SIGMA F_0143, still read: a sheet without the column names no controller,
    * which an import resolves while each of its tags is a signal of one controller only. */
  val LegacyHeader: String = "tag,address,unchecked"

  /** Every row, including unaddressed ones.
    *
    * The empty rows are the point: the sheet that goes back to the electrical
    * designer is a **work list**, and omitting the unbound tags omits exactly
    * the ones still needing attention. */
  def render(rows: Vector[IoRowNode]): String =
    (Header +: rows.map(r => s"${quote(r.controller)},${quote(r.tag)},${quote(r.address)},${r.unchecked}"))
      .mkString("\n") + "\n"

  /** Parse `text` into rows, or report every malformed line at once.
    *
    * Reports all failures rather than stopping at the first: a hand-edited sheet
    * usually has one *kind* of mistake repeated, and fixing them one run at a
    * time is how a five-minute job becomes an afternoon.
    */
  def parse(text: String): Either[List[String], Vector[IoImportRowNode]] =
    val lines = text.linesIterator.zipWithIndex
      .map((l, i) => (l.trim, i + 1))
      .filter((l, _) => l.nonEmpty)
      .toVector

    // A header is optional: a sheet saved by a designer may well not have one,
    // and refusing it would be pedantry about a file we can read perfectly well.
    // SIGMA F_0143 — the header says whether a controller column leads; without one, a line of four
    // fields has it and a shorter one does not.
    val (body, withController) = lines.headOption match
      case Some((l, _)) if l.equalsIgnoreCase(Header)       => (lines.tail, Some(true))
      case Some((l, _)) if l.equalsIgnoreCase(LegacyHeader) => (lines.tail, Some(false))
      case _                                                => (lines, None)

    val parsed = body.map { (line, no) =>
      val all = fields(line)
      val led = withController.getOrElse(all.size >= 4)
      val (controller, cols) = if led then (all.headOption.getOrElse("").trim, all.drop(1)) else ("", all)
      cols match
        case tag +: rest if tag.trim.nonEmpty =>
          val address   = rest.headOption.getOrElse("").trim
          val uncheckedField = rest.drop(1).headOption.getOrElse("").trim
          parseFlag(uncheckedField) match
            case Some(u) => Right(IoImportRowNode(tag.trim, address, u, controller))
            case None    =>
              // SIGMA F_0192 — most likely a hand-made `controller,tag,address` row: say how it is read.
              val hint = if withController.isEmpty && !led then
                "; without a header, three fields read as tag,address,unchecked: name the controller in a " +
                  s"fourth field, $Header, or start the sheet with that header"
              else ""
              Left(s"line $no: '$uncheckedField' is not true or false$hint")
        case _ =>
          Left(s"line $no: expected '${if led then "controller," else ""}tag,address[,unchecked]'")
    }

    val errors = parsed.collect { case Left(e) => e }.toList
    if errors.nonEmpty then Left(errors) else Right(parsed.collect { case Right(r) => r })

  private def parseFlag(s: String): Option[Boolean] = s.toLowerCase match
    case "" | "false" | "0" | "no"  => Some(false)
    case "true" | "1" | "yes"       => Some(true)
    case _                          => None

  /** Split one line on commas, honouring `"…"` quoting with `""` as an escape. */
  private def fields(line: String): Vector[String] =
    val out   = Vector.newBuilder[String]
    val cur   = new StringBuilder
    var inQ   = false
    var i     = 0
    while i < line.length do
      val c = line.charAt(i)
      if inQ then
        if c == '"' then
          if i + 1 < line.length && line.charAt(i + 1) == '"' then { cur += '"'; i += 1 }
          else inQ = false
        else cur += c
      else if c == '"' then inQ = true
      else if c == ',' then { out += cur.toString; cur.clear() }
      else cur += c
      i += 1
    out += cur.toString
    out.result()

  /** Quote only when the value would otherwise not survive the round trip. */
  private def quote(s: String): String =
    if s.exists(c => c == ',' || c == '"') then "\"" + s.replace("\"", "\"\"") + "\"" else s
