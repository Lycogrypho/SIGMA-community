package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** Judging an address list before it is applied (M36b.6).
  *
  * Import is two steps because an address list **overwrites commissioning
  * data**. SIGMA §3.39 records the same concern about regeneration — that it must
  * never silently discard hand-made edits — and an import is the other way the
  * same loss happens. So: parse, say what would change, and write only when the
  * user has seen it.
  *
  * [[preview]] is pure and touches no project state; [[apply]] replays a
  * previewed set through [[it.grypho.scala.sigma.hmi.project.ProjectMutations.setIoAddress ProjectMutations.setIoAddress]], so an import is
  * subject to exactly the checks a hand edit is.
  */
object IoImport:

  /** Classify every row against `proj`, mutating nothing. */
  def preview(proj: SigmaProject, rows: Vector[IoImportRowNode]): IoImportPreview =
    val known   = IoInventory.tags(proj.cells)
    val current = proj.ioMap.getOrElse(IoMaps())

    val judged = rows.map { r =>
      val tag = Tag(r.tag)
      // Order matters: an unknown tag is reported as such even when its address
      // is also malformed, because the tag is the more useful correction.
      if !known.contains(r.tag) then
        IoImportRowPreview(r.tag, r.address, r.unchecked, IoImportVerdict.UnknownTag, "",
          "no control module or condition in this project uses this tag", r.controller)
      // SIGMA F_0143 — the row's controller: the sheet's, or the one the tag is a signal of.
      else ProjectMutations.ioControllerOf(proj, tag, r.controller) match
        case Left(why) =>
          IoImportRowPreview(r.tag, r.address, r.unchecked, IoImportVerdict.Malformed, "", why, r.controller)
        case Right(c) =>
          val now = current.get(c, tag).map(_.value).getOrElse("")
          if r.address.trim.isEmpty then
            IoImportRowPreview(r.tag, r.address, r.unchecked, IoImportVerdict.Malformed, now,
              "no address given", c)
          else proj.addressGrammarOf(c).filterNot(_ => r.unchecked).filterNot(_.isValid(IOAddress(r.address.trim))) match
            case Some(g) =>
              IoImportRowPreview(r.tag, r.address, r.unchecked, IoImportVerdict.Malformed, now,
                s"expected ${g.describe}", c)
            case None =>
              val verdict =
                if now == r.address.trim && current.isUnchecked(c, tag) == r.unchecked then IoImportVerdict.Unchanged
                else if now.nonEmpty then IoImportVerdict.Overwrite
                else IoImportVerdict.Set
              IoImportRowPreview(r.tag, r.address, r.unchecked, verdict, now, controller = c)
    }

    IoImportPreview(judged, judged.count(isApplicable))

  /** Rows [[apply]] would write: the ones that change something and can. */
  private def isApplicable(r: IoImportRowPreview): Boolean =
    r.verdict == IoImportVerdict.Set || r.verdict == IoImportVerdict.Overwrite

  /** Apply every applicable row, or change nothing.
    *
    * All-or-nothing by folding over `Either`: a half-applied address list is
    * worse than a rejected one, because the user cannot tell from the table
    * which half arrived.
    */
  def apply(proj: SigmaProject, rows: Vector[IoImportRowNode]): Either[String, SigmaProject] =
    preview(proj, rows).rows
      .filter(isApplicable)
      .foldLeft[Either[String, SigmaProject]](Right(proj)) { (acc, r) =>
        acc.flatMap { p =>
          ProjectMutations
            .setIoAddress(p, r.tag, r.address, r.controller)
            .flatMap(next =>
              // Only touch the flag when the sheet asks for it, so an import that
              // omits the column cannot silently clear an exemption set by hand.
              if r.unchecked then ProjectMutations.setIoUnchecked(next, r.tag, true, r.controller)
              else Right(next))
        }
      }
