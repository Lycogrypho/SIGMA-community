package it.grypho.scala.sigma.hmifrontend

/** What the inspector column is showing (M30.4).
  *
  * Deliberately *not* folded into [[Selection]]. Opening a CM's configuration
  * must not deselect the unit whose table the CM sits in — the workspace has to
  * stay on screen behind it — so this qualifies the selection rather than
  * competing with it. The two are orthogonal, and one `Var` holding both would
  * have to encode "unit selected, and also this CM" as a product anyway.
  *
  * M30.6 adds the create-form cases, which is why this is an ADT rather than an
  * `Option[CmRef]`: the inspector is about to host several unrelated things.
  */
enum Inspector:
  case Empty
  case Cm(cell: String, unit: String, em: String, tag: String)

  // ── create-forms (M30.6) ──────────────────────────────────────────────────
  // One case per form rather than a `Create(kind, Map[String, String])`: each
  // carries exactly the context its mutation needs, so a form cannot be opened
  // without it and the compiler checks the panel handles every kind.
  case NewCm(cell: String, unit: String, em: String)
  case NewParam(cell: String, unit: String, em: String)
  case NewInnerEm(cell: String, unit: String, em: String)
  case NewEm(cell: String, unit: String)
  case NewCondition(cell: String, unit: String)
  /** Edit an existing condition rather than add one (SIGMA F_0026). Carries the name because the
    * node itself is looked up from the current hierarchy at render time — holding the node
    * would pin a stale copy across a mutation. */
  case EditCondition(cell: String, unit: String, name: String)
  case NewTimer(cell: String, unit: String, phase: String)
  /** M37.7 — a value the operator sets when this phase runs. */
  case NewPhaseParam(cell: String, unit: String, phase: String)
  case NewTransition(cell: String, unit: String, phase: String, outerState: String)
  case NewClassCondition(unitClass: String)
  case EditClassCondition(unitClass: String, name: String)
  case NewClassEmSlot(unitClass: String)
  case NewCellClassUnitSlot(cellClass: String)

  // ── controllers and interfaces (SIGMA F_0056) ───────────────────────────────────────────────
  /** A controller's ID, PLC and connection data. */
  case Controller(name: String)
  /** An interface: its ends, protocol, timing and the member tree. */
  case Interface(name: String)
  case NewInterface
  /** An interface unit class `unitClass` declares: its name and members (SIGMA F_0062). */
  case ClassInterface(unitClass: String, name: String)
  case NewClassInterface(unitClass: String)
  /** A class-bound unit's wiring of its class's interface `name` (SIGMA F_0062). */
  case InterfaceWiring(cell: String, unit: String, name: String)
  /** An interface to a device outside the project: its ends, mechanism and points (SIGMA F_0063). */
  case DeviceInterface(name: String)
  case NewDeviceInterface

object Inspector:
  extension (i: Inspector)

    def isEmpty: Boolean = i match
      case Empty => true
      case _     => false

    /** True when this inspector is showing exactly that CM — used by the table row
      * to mark itself, so the highlight and the panel cannot disagree. */
    def isCm(cell: String, unit: String, em: String, tag: String): Boolean = i match
      case Cm(c, u, e, t) => c == cell && u == unit && e == em && t == tag
      case _              => false
