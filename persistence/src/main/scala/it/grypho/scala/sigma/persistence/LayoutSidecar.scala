package it.grypho.scala.sigma.persistence

import upickle.default.*

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

/** A single overlay bound to an equipment module in the P&ID canvas.
  *
  * Coordinates `x` / `y` are **fractional image coordinates** in [0, 1]:
  * `x = clickPixelX / imageNaturalWidth`, `y = clickPixelY / imageNaturalHeight`.
  * This makes positions independent of display resolution or browser window size.
  *
  * M21 binds overlays to EMs only (discrete state value → color).
  * CM overlays are deferred to M21b.
  */
case class OverlayObject(
    id:       String,
    cellName: String,
    unitName: String,
    emId:     String,
    x:        Double,
    y:        Double
) derives ReadWriter

/** Sidecar that stores **view state** alongside a SIGMA project folder.
  *
  * Lives at `<project-folder>/layout.json`.  Never merged into `SigmaProject`:
  * that is the generation input, and anything inside it can reach a PLC, so a
  * fold state there would mean a format-version bump and a field every generator
  * has to remember to ignore.  Rationale and the general rule: SIGMA DesignNotes.md §5.24.
  *
  * Started as P&ID overlay positions (M21) and grew fold state in M29.5, which is
  * why the name is narrower than the contents.  Worth renaming if a third kind of
  * view state arrives; not worth it for two.
  */
case class LayoutSidecar(
    overlays: Vector[OverlayObject] = Vector.empty,
    /** Sections the user has explicitly folded or unfolded, by section key.
      *
      * Only *explicit* choices are stored.  A section absent from this map takes
      * the default — empty sections collapsed, populated ones expanded — so the
      * default keeps working as a project grows, and a fresh `layout.json`
      * written by an older SIGMA simply has no entry (uPickle fills the default,
      * so no migration is needed). */
    folds: Map[String, Boolean] = Map.empty
) derives ReadWriter

object LayoutSidecar:
  val empty: LayoutSidecar = LayoutSidecar()

  def encode(layout: LayoutSidecar, indent: Int = 2): String =
    write(layout, indent)

  def decode(json: String): Either[String, LayoutSidecar] =
    try Right(read[LayoutSidecar](json))
    catch case e: Exception => Left(e.getMessage)

  /** Follow an equipment module that moved to another unit (M41.7).
    *
    * An overlay is keyed by where its module *is* — cell, unit, id — so a move
    * leaves the key naming a place that no longer holds it, and the marker simply
    * stops being drawn. The equipment did not move on the drawing, only in the
    * model tree, so the placement is still the right one and is carried across.
    *
    * Pure, and here rather than in the mutation layer: `ProjectMutations` is a
    * function of `SigmaProject` alone, and view state is deliberately not part of
    * it (SIGMA §5.24). The HTTP layer owns both sides and does the two writes. */
  def followEm(
      layout: LayoutSidecar,
      fromCell: String, fromUnit: String, emId: String,
      toCell: String, toUnit: String
  ): LayoutSidecar =
    layout.copy(overlays = layout.overlays.map { o =>
      if o.cellName == fromCell && o.unitName == fromUnit && o.emId == emId then
        o.copy(cellName = toCell, unitName = toUnit)
      else o
    })

  /** Follow a unit that moved to another cell (M41.7): every overlay of every one
    * of its modules moves with it. */
  def followUnit(layout: LayoutSidecar, fromCell: String, toCell: String, unitId: String): LayoutSidecar =
    layout.copy(overlays = layout.overlays.map { o =>
      if o.cellName == fromCell && o.unitName == unitId then o.copy(cellName = toCell) else o
    })

/** Reads and writes the view-state sidecar inside a project folder.
  *
  * Lives at `.sigma/layout.json` since M34 — dotted, because it is SIGMA's own
  * bookkeeping rather than something to hand-edit. Folders written before M34
  * keep it at the root, so [[read]] accepts either location and [[write]] emits
  * only the new one; the stale root copy is removed on the next successful save
  * by `ProjectFolder.save`, never on open.
  */
object LayoutStore:

  private val FileName = "layout.json"

  /** Where the sidecar is written: `.sigma/layout.json`. */
  def preferredPath(folderPath: Path): Path =
    folderPath.resolve(".sigma").resolve(FileName)

  /** Pre-M34 location, still read. */
  private def legacyPath(folderPath: Path): Path = folderPath.resolve(FileName)

  /** Read the sidecar, preferring the current location.
    * Returns [[LayoutSidecar.empty]] if neither exists. Never throws. */
  def read(folderPath: Path): LayoutSidecar =
    List(preferredPath(folderPath), legacyPath(folderPath))
      .find(Files.exists(_))
      .flatMap(p => LayoutSidecar.decode(Files.readString(p, StandardCharsets.UTF_8)).toOption)
      .getOrElse(LayoutSidecar.empty)

  /** Write the sidecar to `.sigma/layout.json`, creating `.sigma/` if needed. */
  def write(folderPath: Path, layout: LayoutSidecar): Unit =
    val target = preferredPath(folderPath)
    Files.createDirectories(target.getParent)
    AtomicFile.writeString(target, LayoutSidecar.encode(layout))

  /** Remove a pre-M34 root `layout.json`. Called only *after* a successful write,
    * so a failed save never destroys the only copy. */
  def removeLegacy(folderPath: Path): Unit =
    val legacy = legacyPath(folderPath)
    if Files.exists(legacy) then Files.deleteIfExists(legacy)
