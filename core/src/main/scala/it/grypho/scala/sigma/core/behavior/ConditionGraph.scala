package it.grypho.scala.sigma.core.behavior

import scala.collection.mutable

/** The references between a catalog's conditions, walked once per entry (F_0013).
  *
  * A [[Condition.Ref]] is expanded wherever it is used: the simulation evaluates the target again
  * at each use, and a PLC backend writes it again. Entries that each read the one below twice
  * therefore double at every step, and 60 of them are 2^30^ terms. Validation bounds the expansion,
  * so neither the simulation nor a backend needs a limit of its own; it computes the expansion's
  * size without expanding, each entry from those it reads.
  */
private[behavior] object ConditionGraph:

  /** The most terms a condition may have once expanded: operators, references and leaves.
    *
    * Measured on JDK 25, 2026-12-28: 4 093 terms take 0.3 ms to evaluate and 38 KB of Structured
    * Text, 65 533 take 3.4 ms and 606 KB, 262 141 take 89 ms and 2.4 MB. At this limit a hundred
    * such conditions evaluate in about 30 ms. */
  val MaxSize: Int = 4096

  /** The most levels a condition may have once expanded, a reference being one: the limit a single
    * entry has. On a 1 MB stack the evaluator and the generators' compiler take 2 001 levels and
    * overflow at 4 001 (same measurement). */
  val MaxDepth: Int = ConditionExpr.MaxDepth

  /** The most reference cycles reported at once. A catalog can hold more than could be listed, each
    * as long as the catalog; mending the reported ones shows the next. */
  val MaxCycles: Int = 20

  /** What a depth-first walk of a catalog finds.
    *
    * @param cycles   up to [[MaxCycles]] loops, each as the names along it, the first repeated last
    * @param finished every entry, each after the ones it reads (cycles aside)
    */
  final case class Walk(cycles: Vector[Vector[String]], finished: Vector[String])

  /** Every [[Condition.Ref]] name directly inside `cond`, not through a reference. */
  def directRefs(cond: Condition): List[String] = cond match
    case Condition.Ref(n)        => List(n)
    case Condition.Negate(inner) => directRefs(inner)
    case Condition.And(l, r)     => directRefs(l) ++ directRefs(r)
    case Condition.Or(l, r)      => directRefs(l) ++ directRefs(r)
    case Condition.Xor(l, r)     => directRefs(l) ++ directRefs(r)
    case _                       => Nil

  /** Walks `catalog` in its order, on a stack of its own: a chain is as long as the user makes it.
    * A reference to an entry still open closes a cycle; one to a finished entry is not followed
    * again. So every group of entries that read each other shows at least one cycle, though not
    * each of the ways round it. An unknown name is skipped, being reported on its own. */
  def walk(catalog: ConditionCatalog): Walk =
    val cycles   = Vector.newBuilder[Vector[String]]
    var found    = 0
    val finished = Vector.newBuilder[String]
    val seen     = mutable.Set.empty[String]
    // The chain from the start entry, each with the references it has still to follow, and the
    // position of each name on it.
    val chain    = mutable.ArrayBuffer.empty[(String, Iterator[String])]
    val position = mutable.Map.empty[String, Int]

    def open(name: String): Unit =
      catalog.byName.get(name).foreach { cond =>
        seen += name
        position(name) = chain.size
        chain += name -> directRefs(cond).distinct.iterator
      }

    catalog.orderedEntries.foreach { (start, _) =>
      if !seen(start) then open(start)
      while chain.nonEmpty do
        val (name, refs) = chain.last
        if refs.hasNext then
          val next = refs.next()
          position.get(next) match
            case Some(from) if found < MaxCycles =>
              cycles += chain.drop(from).map(_._1).toVector :+ next
              found += 1
            case Some(_)            => ()
            case None if seen(next) => ()
            case None               => open(next)
        else
          chain.dropRightInPlace(1)
          position -= name
          finished += name
    }
    Walk(cycles.result(), finished.result())

  /** The size and depth of one entry once expanded. */
  private final case class Extent(size: Long, depth: Int)

  /** Far past every limit, and small enough that adding two never overflows. */
  private val Saturated = 1L << 40

  /** The entries of `catalog` past a limit, with the reason, in the order of `finished` (a
    * [[walk]]'s). Only where the limit is passed: an entry reading one already named is not named
    * for it. Meant for a catalog without cycles; in one, the reference closing it counts as a leaf. */
  def tooLarge(catalog: ConditionCatalog, finished: Vector[String]): Vector[(String, String)] =
    val extents = mutable.Map.empty[String, Extent]

    def over(l: Extent, r: Extent) =
      Extent(math.min(Saturated, 1 + l.size + r.size), 1 + math.max(l.depth, r.depth))
    def under(x: Extent) = Extent(math.min(Saturated, 1 + x.size), 1 + x.depth)
    def measure(c: Condition): Extent = c match
      case Condition.Ref(n)        => extents.get(n).fold(Extent(1, 1))(under)
      case Condition.Negate(inner) => under(measure(inner))
      case Condition.And(l, r)     => over(measure(l), measure(r))
      case Condition.Or(l, r)      => over(measure(l), measure(r))
      case Condition.Xor(l, r)     => over(measure(l), measure(r))
      case _                       => Extent(1, 1)

    def reason(x: Extent): Option[String] =
      if x.size > MaxSize then Some(s"has more than $MaxSize terms once the conditions it refers to are written out")
      else Option.when(x.depth > MaxDepth)(
        s"is more than $MaxDepth levels deep once the conditions it refers to are written out")

    finished.flatMap { name =>
      catalog.byName.get(name).flatMap { cond =>
        val x = measure(cond)
        extents(name) = x
        reason(x).filterNot(_ => directRefs(cond).exists(r => extents.get(r).exists(reason(_).isDefined))).map(name -> _)
      }
    }
