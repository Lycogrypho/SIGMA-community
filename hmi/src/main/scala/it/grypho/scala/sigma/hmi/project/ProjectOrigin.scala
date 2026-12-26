package it.grypho.scala.sigma.hmi.project

import java.nio.file.Path

/** Where the open project came from, and therefore what `Save` means (M34.4).
  *
  * Before M34 this was inferred from two nullable paths, and `newProject` cleared
  * both — so **"new, never saved" and "imported from a legacy file" were the same
  * state**. They need different treatment: an import has a file it came from and
  * must not be written back to it, while a new project has nothing at all. Making
  * the distinction a type rather than a pair of `None`s is what lets `Save` say
  * something accurate in each case.
  */
enum ProjectOrigin:

  /** Created in the session and never saved. `Save` must ask where. */
  case New

  /** Loaded from a legacy single-file `.json` / `.xml` (M34.4).
    *
    * Fully editable, but **not a project folder**: the file is a source, never a
    * target. `Save` behaves as `Save As` and leaves the original untouched. */
  case Imported(from: Path)

  /** The normal case: a project folder. `Save` writes into it. */
  case Folder(dir: Path)

  /** The folder this project lives in, if it lives in one.
    *
    * The single question the P&ID and layout endpoints ask, so both an import and
    * a new project answer `None` — the same answer for different reasons, which
    * is fine here and precisely why the reasons are kept apart above. */
  def folder: Option[Path] = this match
    case Folder(dir) => Some(dir)
    case _           => None

  /** The file the project was read from, for display. Never a save target. */
  def sourceFile: Option[Path] = this match
    case Imported(f) => Some(f)
    case Folder(dir) => Some(it.grypho.scala.sigma.persistence.ProjectFolder.projectFile(dir))
    case New         => None

  /** True when `Save` has nowhere to write and must become `Save As`. */
  def needsDestination: Boolean = folder.isEmpty

  /** What to tell the user about the state they are in. */
  def describe: String = this match
    case New            => "new project — not yet saved"
    case Imported(f)    => s"imported from ${f.getFileName} — not yet a project folder"
    case Folder(dir)    => it.grypho.scala.sigma.persistence.ProjectFolder.projectName(dir)
