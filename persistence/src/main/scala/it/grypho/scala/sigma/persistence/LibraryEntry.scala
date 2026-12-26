package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.Codecs.given
import upickle.default.*

/** Storage kind for a library entry. */
enum LibraryKind(val slug: String):
  case Unit extends LibraryKind("unit")
  case Em   extends LibraryKind("em")
  case Cm   extends LibraryKind("cm")
  case Cell extends LibraryKind("cell")

object LibraryKind:
  def fromSlug(s: String): Either[String, LibraryKind] =
    LibraryKind.values.find(_.slug == s)
      .toRight(s"unknown library kind '$s' (expected: ${LibraryKind.values.map(_.slug).mkString(", ")})")

/** Lightweight metadata for a library entry — no payload, used for listing. */
case class LibraryEntryMeta(
    kind:        LibraryKind,
    name:        String,
    description: String,
    version:     String,
    updatedAt:   Long
)

/** Self-contained unit-class bundle: the [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]] plus all [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]]es it references. */
case class UnitLibraryEntry(meta: LibraryEntryMeta, unitClass: UnitClass, emClasses: Map[String, EmClass])

/** A single [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]] library entry. */
case class EmLibraryEntry(meta: LibraryEntryMeta, emClass: EmClass)

/** A single [[it.grypho.scala.sigma.core.behavior.CmShape CmShape]] library entry. */
case class CmLibraryEntry(meta: LibraryEntryMeta, shape: CmShape)

/** Self-contained cell-class bundle (SIGMA F_0100): the [[it.grypho.scala.sigma.core.behavior.CellClass CellClass]], every
  * [[it.grypho.scala.sigma.core.behavior.UnitClass UnitClass]] its slots name and every
  * [[it.grypho.scala.sigma.core.behavior.EmClass EmClass]] those reach, inner slots included. */
case class CellLibraryEntry(
    meta:        LibraryEntryMeta,
    cellClass:   CellClass,
    unitClasses: Map[String, UnitClass],
    emClasses:   Map[String, EmClass])

/** JSON codecs for library entry types, and the bundles a save writes.  Requires `Codecs.given`
  * in scope (imported above). */
object LibraryEntry:

  /** Every EM class `roots` reach in `catalog`, following `EmClass.innerEmSlots`
    * (SIGMA F_0100). The one walk both bundles use: the unit bundle once collected the unit's own
    * slots only, so an inner EM's class arrived in another project as a dangling name. A name
    * the catalog lacks is refused rather than dropped, for the same reason. */
  def reachedEmClasses(roots: Iterable[String], catalog: Map[String, EmClass]): Either[String, Map[String, EmClass]] =
    @annotation.tailrec
    def go(todo: List[String], acc: Map[String, EmClass]): Either[String, Map[String, EmClass]] = todo match
      case Nil                         => Right(acc)
      case n :: rest if acc.contains(n) => go(rest, acc)
      case n :: rest => catalog.get(n) match
        case None     => Left(s"EM class '$n' is not in the catalog")
        case Some(ec) => go(ec.innerEmSlots.map(_.emClassName).toList ::: rest, acc + (n -> ec))
    go(roots.toList, Map.empty)

  /** Unit class `name` of `classes` with every EM class it reaches. */
  def unitBundle(classes: ClassCatalog, name: String, meta: LibraryEntryMeta): Either[String, UnitLibraryEntry] =
    for
      uc  <- classes.unitClasses.get(name).toRight(s"unit class '$name' not found")
      ems <- reachedEmClasses(uc.emSlots.map(_.emClassName), classes.emClasses)
    yield UnitLibraryEntry(meta, uc, ems)

  /** Cell class `name` of `classes` with the unit classes its slots name and every EM class they reach (SIGMA F_0100). */
  def cellBundle(classes: ClassCatalog, name: String, meta: LibraryEntryMeta): Either[String, CellLibraryEntry] =
    for
      cc <- classes.cellClasses.get(name).toRight(s"cell class '$name' not found")
      names = cc.unitSlots.map(_.unitClassName).distinct
      _ <- names.find(n => !classes.unitClasses.contains(n))
             .map(n => s"cell class '$name' names unit class '$n', which is not in the catalog").toLeft(())
      ucs = names.flatMap(n => classes.unitClasses.get(n).map(n -> _)).toMap
      ems <- reachedEmClasses(ucs.values.flatMap(_.emSlots.map(_.emClassName)), classes.emClasses)
    yield CellLibraryEntry(meta, cc, ucs, ems)

  private def readMeta(kind: LibraryKind, json: ujson.Value): LibraryEntryMeta =
    val obj = json.obj
    LibraryEntryMeta(
      kind        = kind,
      name        = obj("name").str,
      description = obj.get("description").map(_.str).getOrElse(""),
      version     = obj.get("version").map(_.str).getOrElse("1.0"),
      updatedAt   = obj("updatedAt").num.toLong
    )

  given ReadWriter[UnitLibraryEntry] = readwriter[ujson.Value].bimap[UnitLibraryEntry](
    e => ujson.Obj(
      "kind"        -> ujson.Str(e.meta.kind.slug),
      "name"        -> ujson.Str(e.meta.name),
      "description" -> ujson.Str(e.meta.description),
      "version"     -> ujson.Str(e.meta.version),
      "updatedAt"   -> ujson.Num(e.meta.updatedAt.toDouble),
      "unitClass"   -> writeJs[UnitClass](e.unitClass),
      "emClasses"   -> writeJs[Map[String, EmClass]](e.emClasses)
    ),
    json => UnitLibraryEntry(
      meta      = readMeta(LibraryKind.Unit, json),
      unitClass = read[UnitClass](json("unitClass")),
      emClasses = read[Map[String, EmClass]](json("emClasses"))
    )
  )

  given ReadWriter[EmLibraryEntry] = readwriter[ujson.Value].bimap[EmLibraryEntry](
    e => ujson.Obj(
      "kind"        -> ujson.Str(e.meta.kind.slug),
      "name"        -> ujson.Str(e.meta.name),
      "description" -> ujson.Str(e.meta.description),
      "version"     -> ujson.Str(e.meta.version),
      "updatedAt"   -> ujson.Num(e.meta.updatedAt.toDouble),
      "emClass"     -> writeJs[EmClass](e.emClass)
    ),
    json => EmLibraryEntry(
      meta    = readMeta(LibraryKind.Em, json),
      emClass = read[EmClass](json("emClass"))
    )
  )

  given ReadWriter[CmLibraryEntry] = readwriter[ujson.Value].bimap[CmLibraryEntry](
    e => ujson.Obj(
      "kind"        -> ujson.Str(e.meta.kind.slug),
      "name"        -> ujson.Str(e.meta.name),
      "description" -> ujson.Str(e.meta.description),
      "version"     -> ujson.Str(e.meta.version),
      "updatedAt"   -> ujson.Num(e.meta.updatedAt.toDouble),
      "shape"       -> writeJs[CmShape](e.shape)
    ),
    json => CmLibraryEntry(
      meta  = readMeta(LibraryKind.Cm, json),
      shape = read[CmShape](json("shape"))
    )
  )

  given ReadWriter[CellLibraryEntry] = readwriter[ujson.Value].bimap[CellLibraryEntry](
    e => ujson.Obj(
      "kind"        -> ujson.Str(e.meta.kind.slug),
      "name"        -> ujson.Str(e.meta.name),
      "description" -> ujson.Str(e.meta.description),
      "version"     -> ujson.Str(e.meta.version),
      "updatedAt"   -> ujson.Num(e.meta.updatedAt.toDouble),
      "cellClass"   -> writeJs[CellClass](e.cellClass),
      "unitClasses" -> writeJs[Map[String, UnitClass]](e.unitClasses),
      "emClasses"   -> writeJs[Map[String, EmClass]](e.emClasses)
    ),
    json => CellLibraryEntry(
      meta        = readMeta(LibraryKind.Cell, json),
      cellClass   = read[CellClass](json("cellClass")),
      unitClasses = read[Map[String, UnitClass]](json("unitClasses")),
      emClasses   = read[Map[String, EmClass]](json("emClasses"))
    )
  )
