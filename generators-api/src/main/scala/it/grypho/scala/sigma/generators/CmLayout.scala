package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{CmType, EquipmentModule, PrimitiveCM, ProcessCell}

/** How a PLC backend lays out its primitive control modules (SIGMA F_0011; SIGMA DesignNotes §5.6, §5.62). */
enum CmLayout:
  /** One named record and one FB instance per module, SIGMA §5.6's option (a): the default. */
  case PerInstance
  /** One record array and one FB instance per type, scanned in a `FOR` loop: SIGMA §5.6's option
    * (b), for a controller with hundreds of modules of one type. */
  case Batched

object CmLayout:
  /** The spelling `generate --cm-layout` and the HMI's `cmLayout` take. */
  def name(l: CmLayout): String = l match
    case PerInstance => "per-instance"
    case Batched     => "batched"

  def parse(s: String): Option[CmLayout] = CmLayout.values.find(name(_) == s.trim.toLowerCase)

  /** The layout a run of `gen` (for `platform`) asked for — per instance when it asked for none —
    * or why it cannot have it. One rule for the CLI and the HMI. */
  def select(gen: Generator, platform: String, requested: Option[String]): Either[String, CmLayout] =
    requested.fold(Right(PerInstance)) { r =>
      parse(r).toRight(s"unknown control-module layout '$r' (expected ${values.map(name).mkString(" or ")})")
        .filterOrElse(gen.cmLayouts, s"platform '$platform' has no ${r.trim.toLowerCase} control-module layout")
    }

/** What a generation run is given beside the project (SIGMA F_0011).
  *
  * @param cmLayout how the ST and SCL backends lay out control modules; a backend that has one
  *                 shape only lists it in [[Generator.cmLayouts]], and its caller refuses the other
  * @param previous the content of a file the previous run left under the output root, by its path
  *                 relative to that root — where a batched layout finds the indices it must keep.
  *                 A generator stays pure: the caller reads, the generator only asks.
  */
final case class GenerateOptions(
    cmLayout: CmLayout                 = CmLayout.PerInstance,
    previous: String => Option[String] = _ => None
)

/** A batched controller's record indices: for each type, its array's slots in order, each holding
  * the PLC identifier of the module it belongs to, or `None` for a spare (SIGMA F_0011; SIGMA DesignNotes
  * §5.62).
  *
  * **An index never moves while the layout file remembers it.** A record carries retained operator
  * tuning, and a CODESYS online change hands an element's tuning to whatever module now sits at
  * its index — so a module keeps its slot, a new one is appended, and a removed one leaves a spare
  * rather than letting the next one slide down. A fresh output folder starts from identifier order.
  */
final case class CmSlots(slots: Map[CmType, Vector[Option[String]]]):

  /** The 1-based index of module `id` in its type's array. */
  def index(t: CmType, id: String): Option[Int] =
    slots.get(t).map(_.indexOf(Some(id))).filter(_ >= 0).map(_ + 1)

  /** How many records type `t`'s array holds, spares included. */
  def size(t: CmType): Int = slots.get(t).fold(0)(_.size)

  /** Type `t`'s slots with their 1-based indices. */
  def entries(t: CmType): Vector[(Int, Option[String])] =
    slots.getOrElse(t, Vector.empty).zipWithIndex.map((s, i) => (i + 1, s))

  /** The layout file: one `<type> <index> <identifier>` line a slot, a spare with no identifier. */
  def render: String =
    val lines = CmType.values.toVector.flatMap(t => entries(t).map((i, s) => s"$t $i ${s.getOrElse("")}".trim))
    (CmSlots.Header +: lines).mkString("", "\n", "\n")

object CmSlots:

  /** Written into each batched controller's output folder, beside the code it indexes. */
  val FileName = "cm_layout.txt"

  private val Header =
    "# SIGMA batched control-module layout (SIGMA F_0011): <type> <index> <module>; no module is a spare slot.\n" +
    "# Regeneration keeps every module at its index, so retained record data stays with its device."

  /** A layout file read back: malformed and comment lines are ignored, so a damaged file costs
    * stability, never a generation.
    *
    * So is an index beyond the type's rows in the file plus `room`, the modules of that type there
    * are now: the renderer writes every slot, spares included, so no file it wrote has one, and a
    * hand-edited `50000000` built an array that size (SIGMA F_0124). */
  def parse(text: String, room: Map[CmType, Int] = Map.empty): Map[CmType, Vector[Option[String]]] =
    val rows = text.linesIterator.map(_.trim).filterNot(l => l.isEmpty || l.startsWith("#")).flatMap { l =>
      l.split("\\s+").toVector match
        case Vector(t, i)     => typeAndIndex(t, i).map((ct, n) => (ct, n, None))
        case Vector(t, i, id) => typeAndIndex(t, i).map((ct, n) => (ct, n, Some(id)))
        case _                => None
    }.toVector
    rows.groupBy(_._1).flatMap { (t, rs) =>
      val bound   = rs.size + room.getOrElse(t, 0)
      val byIndex = rs.collect { case (_, n, id) if n <= bound => n -> id }.toMap
      Option.when(byIndex.nonEmpty)(t -> (1 to byIndex.keys.max).toVector.map(byIndex.get(_).flatten))
    }

  private def typeAndIndex(t: String, i: String): Option[(CmType, Int)] =
    for
      ct <- CmType.values.find(_.toString == t)
      n  <- i.toIntOption.filter(_ > 0)
    yield (ct, n)

  /** The slots of controller `cell`, generated into `dir`, when `options` ask for a batched
    * layout; `None` per instance. The previous layout is the one the last run left in `dir`. */
  def of(cell: ProcessCell, dir: String, options: GenerateOptions): Option[CmSlots] =
    Option.when(options.cmLayout == CmLayout.Batched) {
      val current = (for
        unit    <- cell.units
        (_, em) <- EquipmentModule.tree(unit.equipmentModules)
        cm      <- em.controlModules.collect { case p: PrimitiveCM => p }
      yield cm.cmType -> PlcIdentifiers.ident(cm.tag.value)).groupMap(_._1)(_._2)
      val room    = current.map((t, ids) => t -> ids.size)
      assign(options.previous(s"$dir/$FileName").fold(Map.empty)(parse(_, room)), current)
    }

  /** The slots for `current` (each type's module identifiers) given the `previous` layout: a
    * module keeps its slot, a vanished one leaves a spare, a new one is appended in identifier
    * order. A type with no module now has no array, and so no slots. */
  def assign(previous: Map[CmType, Vector[Option[String]]], current: Map[CmType, Vector[String]]): CmSlots =
    CmSlots(current.collect { case (t, ids) if ids.nonEmpty =>
      val live  = ids.toSet
      // A module named twice in a damaged file keeps its first slot only.
      val kept  = previous.getOrElse(t, Vector.empty).foldLeft(Vector.empty[Option[String]]) { (acc, s) =>
        acc :+ s.filter(id => live(id) && !acc.contains(Some(id)))
      }
      val known = kept.flatten.toSet
      t -> (kept ++ ids.filterNot(known).distinct.sorted.map(Some(_)))
    })
