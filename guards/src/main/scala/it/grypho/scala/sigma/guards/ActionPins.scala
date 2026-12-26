package it.grypho.scala.sigma.guards

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Every action a workflow uses is pinned by commit, with its tag in a comment (SIGMA D_0081).
  *
  * A tag can be moved to other code after review; a commit cannot. The tag comment is what tells
  * a reader — and Dependabot, which rewrites the SHA and the comment together — which release the
  * SHA is. The convention had held for `sbt/setup-sbt` alone while GitHub's own actions were pinned
  * by tag, and nothing noticed until their Node 20 runtime was deprecated under them.
  *
  * Local actions (`./…`) and `docker://` images are not GitHub releases and are not checked;
  * neither is a commented-out line.
  */
object ActionPins:

  private val Uses       = """^\s*-?\s*uses:\s*(\S+)(.*)$""".r
  private val CommitPin  = """[\w.-]+/[\w.-]+(/[\w./-]+)?@[0-9a-f]{40}""".r
  private val TagComment = """\s+#\s*v\d+(\.\d+)*\b.*""".r

  private def exempt(ref: String): Boolean = ref.startsWith("./") || ref.startsWith("docker://")

  /** Each `uses:` of `text` not pinned by commit with its tag, as `name:line: ref`. */
  def violations(name: String, text: String): Vector[String] =
    text.linesIterator.zipWithIndex.collect {
      case (Uses(ref, rest), i)
          if !exempt(ref) && !(CommitPin.matches(ref) && TagComment.matches(rest)) =>
        s"$name:${i + 1}: $ref"
    }.toVector

  /** The workflows under `root/.github/workflows`, sorted by name. */
  def workflows(root: Path): Vector[Path] =
    val dir = root.resolve(".github").resolve("workflows")
    if !Files.isDirectory(dir) then Vector.empty
    else
      Using.resource(Files.list(dir)) { files =>
        files.iterator.asScala
          .filter(p => Files.isRegularFile(p) && (p.toString.endsWith(".yml") || p.toString.endsWith(".yaml")))
          .toVector.sortBy(_.getFileName.toString)
      }

  /** The guard: `Right` with the success line, `Left` naming every violation — or the absence of
    * any workflow, since a check that read nothing has proved nothing. */
  def check(root: Path): Either[String, String] =
    val files = workflows(root)
    if files.isEmpty then Left(s"checkActionPins: no workflow under ${root.resolve(".github/workflows")}")
    else
      val found = files.flatMap(f => violations(f.getFileName.toString, Files.readString(f)))
      if found.nonEmpty then
        Left(s"checkActionPins: ${found.size} action(s) not pinned by commit with its tag (SIGMA D_0081):\n  " +
             found.mkString("\n  ") +
             "\nPin each as `owner/repo@<40-hex SHA>  # vX.Y.Z`.")
      else Right(s"checkActionPins: every action of ${files.size} workflow(s) is pinned by commit, its tag beside it")
