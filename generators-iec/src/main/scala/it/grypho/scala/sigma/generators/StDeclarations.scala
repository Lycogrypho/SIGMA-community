package it.grypho.scala.sigma.generators

import java.util.Locale

/** Refuses code that declares one variable twice (F_0073): a phase parameter called `State` stood
  * beside the block's own `State`, and the block did not compile.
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

  /** `files` as they are, or the refusal naming each block and what it would declare twice. */
  def checked(cellName: String, files: Vector[GeneratedFile]): Vector[GeneratedFile] =
    val bad = files.filter(_.path.endsWith(".st")).flatMap(f => repeated(f.path, f.content))
    if bad.nonEmpty then
      throw IllegalArgumentException(
        s"the code of cell '$cellName' would declare a variable twice, since Structured Text ignores case: " +
          bad.map((where, names) => s"${names.map(n => s"'$n'").mkString(" and ")} in $where").mkString(", ") +
          ". Rename what the project calls by that name")
    files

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
