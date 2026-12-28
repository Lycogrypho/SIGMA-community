package it.grypho.scala.sigma.guards

import java.nio.file.{Files, Path}

/** A release's notes: the tag's own section of `CHANGELOG.md` (D_0005), so the GitHub Release and
  * the file cannot differ. `release.yml` asks for them twice: before publishing, when a missing
  * section can still stop the release, and again to create the GitHub Release.
  */
object ReleaseNotes:

  /** The body under `## <version>`, up to the next `## ` heading, trimmed; `None` when there is no
    * such section or it says nothing. The heading may carry more after a space, such as a date. */
  def section(changelog: String, version: String): Option[String] =
    val heading = s"## $version"
    val body = changelog.linesIterator
      .dropWhile(l => l != heading && !l.startsWith(heading + " "))
      .drop(1)
      .takeWhile(l => !l.startsWith("## "))
      .mkString("\n")
      .trim
    Option.when(body.nonEmpty)(body)

  /** Writes `version`'s notes from `root`'s changelog to `out`, or says why there are none. */
  def write(root: Path, version: String, out: Path): Either[String, String] =
    val file = root.resolve("CHANGELOG.md")
    if !Files.exists(file) then Left(s"releaseNotes: no CHANGELOG.md in $root")
    else
      section(Files.readString(file), version) match
        case None =>
          Left(s"releaseNotes: CHANGELOG.md has no text under '## $version'; write the section before tagging")
        case Some(notes) =>
          Option(out.toAbsolutePath.getParent).foreach(Files.createDirectories(_))
          Files.writeString(out, notes + "\n")
          Right(s"releaseNotes: ${notes.linesIterator.size} lines for $version → $out")
