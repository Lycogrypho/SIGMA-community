package it.grypho.scala.sigma.hmifrontend

/** What the navigator has selected — exactly one thing, by construction (M30.4).
  *
  * Replaces four mutually-exclusive `Var`s (`selCellVar`, `selUnitVar`,
  * `selClassVar`, `selCellClassVar`) that every call site had to clear by hand:
  * selecting a unit class meant three `set(None)` calls, and forgetting one left
  * two workspaces claiming to be selected at once. The dispatch in `App` then
  * encoded the priority order — cell class, then unit class, then unit — as the
  * order of its match cases, so exclusivity lived in a tuple pattern rather than
  * in the state. Here it is unrepresentable instead.
  *
  * [[it.grypho.scala.sigma.hmifrontend.Selection.Cell Cell]] is a real state, not a placeholder: a cell with no units is selected
  * on load, and M31.3 gives it a workspace of its own.
  *
  * Sub-selection within a workspace — which phase tab, which outer state, which
  * CM's config is open — is deliberately *not* modelled here. Those are not
  * alternatives to each other and coexist with whatever is selected.
  */
enum Selection:
  case Empty
  case Cell(name: String)
  case Unit(cell: String, unit: String)
  /** An equipment module, selected in its own right (M31.2).
    *
    * `em` is the slash-path `EmRef` form, so an inner EM is `arbiter/pump01` and
    * addresses uniquely without a second field. */
  case Em(cell: String, unit: String, em: String)
  case UnitClass(name: String)
  case CellClass(name: String)
  case EmClass(name: String)

object Selection:

  /** Read-side accessors, so a view that cares about one facet does not have to
    * match every case. Deliberately `Option`-returning rather than boolean tests:
    * nearly every call site needs the value, not just its presence. */
  extension (s: Selection)

    def isEmpty: Boolean = s match
      case Empty => true
      case _     => false

    /** The owning cell — of a cell, a unit inside one, or an EM inside that. */
    def cellName: Option[String] = s match
      case Cell(n)      => Some(n)
      case Unit(c, _)   => Some(c)
      case Em(c, _, _)  => Some(c)
      case _            => None

    /** The owning unit, **including when an EM is selected**.
      *
      * Load-bearing for M31.4: the phase and outer state a unit workspace was
      * left in are remembered per unit, and an EM selection has to resolve to the
      * same unit so that unit → EM → unit returns to where it was. */
    def unitId: Option[String] = s match
      case Unit(_, u)  => Some(u)
      case Em(_, u, _) => Some(u)
      case _           => None

    /** The slash-path of a selected EM. */
    def emPath: Option[String] = s match
      case Em(_, _, e) => Some(e)
      case _           => None

    /** The unit this selection belongs to, cell included — the key M31.4 stores
      * per-unit workspace context under. */
    def unitKey: Option[String] = (cellName, unitId) match
      case (Some(c), Some(u)) => Some(s"$c/$u")
      case _                  => None

    def isEm(cell: String, unit: String, em: String): Boolean = s match
      case Em(c, u, e) => c == cell && u == unit && e == em
      case _           => false

    def unitClassName: Option[String] = s match
      case UnitClass(n) => Some(n)
      case _            => None

    def cellClassName: Option[String] = s match
      case CellClass(n) => Some(n)
      case _            => None

    def emClassName: Option[String] = s match
      case EmClass(n) => Some(n)
      case _          => None

    /** True when this is the given unit, cell included.
      *
      * The cell half matters: unit ids are unique within a cell, not across the
      * project, so matching on the id alone highlighted a same-named unit in
      * every cell at once. */
    def isUnit(cell: String, unit: String): Boolean = s match
      case Unit(c, u) => c == cell && u == unit
      case _          => false
