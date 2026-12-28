package it.grypho.scala.sigma.core.behavior

/** Finds the numbers of a model that are NaN or infinite (F_0014).
  *
  * It walks the case classes and collections themselves instead of naming each number, so a field
  * added to the model later is covered without being listed here. */
private[sigma] object FiniteNumbers:

  /** One error per non-finite number under `root`, which `where` names; each says the path to it,
    * such as `units/'U-01'/conditions/byName/'high'/threshold/value`. */
  def errors(where: String, root: Any): List[ValidationError] =
    found(root, Nil).toList.map((path, v) =>
      ValidationError.NonFiniteNumber(where, path.reverse.mkString("/"), v.toString))

  /** The non-finite numbers under `x`, each with its path, innermost step first. */
  private def found(x: Any, path: List[String]): Vector[(List[String], Double)] = x match
    case d: Double       => if java.lang.Double.isFinite(d) then Vector.empty else Vector(path -> d)
    case o: Option[?]    => o.toVector.flatMap(found(_, path))
    case m: Map[?, ?]    => m.toVector.map((k, v) => k.toString -> v).sortBy(_._1).flatMap((k, v) => found(v, s"'$k'" :: path))
    // Before Product: a non-empty List is both.
    case xs: Iterable[?] => xs.toVector.zipWithIndex.flatMap((v, i) => found(v, label(v, i) :: path))
    case p: Product      => p.productElementNames.zip(p.productIterator).toVector.flatMap((n, v) => found(v, n :: path))
    case _               => Vector.empty

  /** The fields that name an element among its siblings. A `Tag` is a `String` at run time. */
  private val Names = Set("name", "id", "tag", "alias", "slotName", "slotTag", "instanceId")

  /** What to call element `i` of a collection: by its name when it has one, else by position. */
  private def label(x: Any, i: Int): String = x match
    case p: Product =>
      p.productElementNames.zip(p.productIterator)
        .collectFirst { case (n, v: String) if Names(n) => s"'$v'" }.getOrElse(s"[$i]")
    case _ => s"[$i]"
