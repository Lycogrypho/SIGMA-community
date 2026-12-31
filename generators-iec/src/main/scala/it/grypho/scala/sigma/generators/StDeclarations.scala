package it.grypho.scala.sigma.generators

import java.util.Locale

/** Refuses code that declares one variable twice (F_0073): a phase parameter called `State` stood
  * beside the block's own `State`, and the block did not compile. Refuses too a block that reads or
  * writes a global which one of its own variables hides (F_0093): the block would use its own.
  *
  * The names are read from the generated text, so whatever a block comes to declare is covered
  * without a second list to keep in step. A PLC compiler ignores case, and so does this.
  */
private[generators] object StDeclarations:

  // Comments and strings, whose text is no declaration.
  private val Skipped  = raw"(?s)\(\*.*?\*\)|'(?:\$$.|[^'$$]++)*+'|//[^\n]*".r
  private val Block    = raw"(?ms)^(FUNCTION_BLOCK|PROGRAM|FUNCTION|CONFIGURATION)\s+(\w+)(.*?)^\s*END_\1\b".r
  private val Section  = raw"(?s)\bVAR(?:_[A-Z_]+)?\b(?:\s+(?:CONSTANT|RETAIN|PERSISTENT)\b)*(.*?)\bEND_VAR\b".r
  private val Declared = raw"(?s)\s*([A-Za-z_]\w*(?:\s*,\s*[A-Za-z_]\w*)*)\s*(?:\bAT\b[^:]*)?:(?!=).*".r

  // Stands before a name that means a global. A Unicode noncharacter, so no text of a project holds it.
  private val Mark   = "\uFFFF"
  private val Marked = raw"$Mark(\w+)".r
  // A name, but not a member after its dot.
  private val Name   = raw"(?<![\w.])(?=[A-Za-z_])".r

  /** `spelling` with each variable in it marked as a global, for [[checked]] to compare with what the
    * block around it declares, and to unmark (F_0093). */
  def global(spelling: String): String = Name.replaceAllIn(spelling, Mark)

  /** `files` without their marks, or the refusal naming each block and what it would declare twice
    * or hide. */
  def checked(cellName: String, files: Vector[GeneratedFile]): Vector[GeneratedFile] =
    val st = files.filter(_.path.endsWith(".st"))
    refuse(st.flatMap(f => repeated(f.path, f.content)))(where =>
      s"the code of cell '$cellName' would declare a variable twice, since Structured Text ignores case: $where")
    refuse(st.flatMap(f => hidden(f.content)))(where =>
      s"the code of cell '$cellName' would use a block's own variable in place of the project's of the same name: $where")
    files.map(f => f.copy(content = f.content.replace(Mark, "")))

  private def refuse(bad: Vector[(String, Vector[String])])(message: String => String): Unit =
    if bad.nonEmpty then
      throw IllegalArgumentException(
        message(bad.map((where, names) => s"${names.map(n => s"'$n'").mkString(" and ")} in $where").mkString(", ")) +
          ". Rename what the project calls by that name")

  /** Each block of `text` with the globals it uses, as marked, that it also declares. */
  private def hidden(text: String): Vector[(String, Vector[String])] =
    Block.findAllMatchIn(Skipped.replaceAllIn(text, " ")).toVector.flatMap { m =>
      val own  = declared(m.group(3)).map(_.toUpperCase(Locale.ROOT)).toSet
      val used = Marked.findAllMatchIn(m.group(3)).map(_.group(1)).toVector.distinct
      Some(used.filter(n => own(n.toUpperCase(Locale.ROOT)))).filter(_.nonEmpty).map(m.group(2) -> _)
    }

  /** Each scope of `text` with the spellings of a name it declares more than once: a block is one
    * scope, and the globals outside any block are the file's. */
  private[generators] def repeated(path: String, text: String): Vector[(String, Vector[String])] =
    val code   = Skipped.replaceAllIn(text, " ")
    val blocks = Block.findAllMatchIn(code).map(m => m.group(2) -> m.group(3)).toVector
    (blocks :+ (path -> Block.replaceAllIn(code, ""))).flatMap { (where, body) =>
      declared(body).groupBy(_.toUpperCase(Locale.ROOT)).toVector.sortBy(_._1)
        .collect { case (_, names) if names.sizeIs > 1 => where -> names.distinct }
    }

  private def declared(body: String): Vector[String] =
    Section.findAllMatchIn(body).flatMap(_.group(1).split(';')).collect { case Declared(names) =>
      names.split(',').map(_.trim).toVector
    }.flatten.toVector
