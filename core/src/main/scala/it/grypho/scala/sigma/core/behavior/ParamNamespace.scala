package it.grypho.scala.sigma.core.behavior

/** What a `param(x)` in a unit condition names (SIGMA F_0004; SIGMA DesignNotes §5.44).
  *
  * Decided 2026-10-12, option 3: `param(emPath.x)` is a parameter of that
  * equipment module, defined whenever the unit runs; a bare `param(x)` is a parameter
  * of the phase running when the condition is evaluated, and has no value where no
  * phase runs. Before this, `Validate`, the simulation and the PLC compilers held three
  * different answers.
  */
enum ParamName:
  /** A parameter of the equipment module at `emPath` (slash-separated for an inner EM). */
  case OfEm(emPath: String, name: String)
  /** A parameter of the running phase. */
  case OfPhase(name: String)

/** The one definition of [[ParamName]] resolution, read by `Validate`, `Flatten`, the
  * simulation and (SIGMA F_0004 step 4) the PLC compilers. */
object ParamNamespace:

  /** The name an EM parameter is written and looked up under: `arbiter/pump01.setpoint`. */
  def emKey(emPath: String, name: String): String = s"$emPath.$name"

  /** Classify `ref` against the unit's EM parameters (EM path → parameter names).
    *
    * EM-qualified when some prefix before a `.` is an EM path that declares the rest as a
    * parameter; otherwise bare. Matched against the model rather than split at a fixed
    * dot, because parameter names carry spaces and dots (`Min level`) and nothing forbids
    * a dot in an EM id — a fixed split would misread real projects. */
  def resolve(ref: String, emParams: Map[String, Set[String]]): ParamName =
    ref.indices.iterator.filter(ref(_) == '.')
      .map(i => (ref.take(i), ref.drop(i + 1)))
      .collectFirst { case (path, name) if emParams.get(path).exists(_(name)) => ParamName.OfEm(path, name) }
      .getOrElse(ParamName.OfPhase(ref))

  /** EM path → the names of its parameters, over the whole tree: what [[resolve]] reads.
    * Derived from the walk `Validate` checks wiring against, so the two cannot disagree. */
  def emParams(ems: Vector[EquipmentModule]): Map[String, Set[String]] =
    emDeclarations(ems).view.mapValues(_.keySet).toMap

  /** EM path → its parameters by name, over the whole tree: the same walk as [[emParams]],
    * carrying the declarations — what the simulation seeds its retained values from. */
  def emDeclarations(ems: Vector[EquipmentModule]): Map[String, Map[String, Parameter]] =
    Validate.buildEmParamMap(ems)

  /** `catalog` with every EM-qualified name under `from` — that EM or one beneath it —
    * moved under `to`: the condition-side twin of the phase `EmRef` rewrite, for an EM
    * renamed or moved within its unit. `emParams` describes the tree *before* the change.
    * Bare names, and names that resolve to no EM, are left as they are. */
  def repointEm(
      catalog: ConditionCatalog, emParams: Map[String, Set[String]], from: String, to: String
  ): ConditionCatalog =
    def path(p: String) =
      if p == from then to else if p.startsWith(s"$from/") then to + p.drop(from.length) else p
    catalog.copy(byName = catalog.byName.view.mapValues(c => mapRefs(c) { ref =>
      resolve(ref, emParams) match
        case ParamName.OfEm(p, n) => emKey(path(p), n)
        case ParamName.OfPhase(_) => ref
    }).toMap)

  /** Every parameter name `c` reads, in order — references are not followed. */
  def refs(c: Condition): List[String] = c match
    case Condition.OverThreshold(_, Threshold.Param(p))  => List(p.name)
    case Condition.BelowThreshold(_, Threshold.Param(p)) => List(p.name)
    case Condition.TimerOver(_, Threshold.Param(p))      => List(p.name)
    case Condition.Negate(inner)                         => refs(inner)
    case Condition.And(l, r)                             => refs(l) ++ refs(r)
    case Condition.Or(l, r)                              => refs(l) ++ refs(r)
    case Condition.Xor(l, r)                             => refs(l) ++ refs(r)
    case _                                               => Nil

  /** `c` with every parameter name passed through `f` — how `Flatten` turns a class's
    * `slotName.x` into the instance's `instanceId.x`, and how the migration qualifies a
    * bare name. */
  def mapRefs(c: Condition)(f: String => String): Condition =
    def th(t: Threshold): Threshold = t match
      case Threshold.Param(p) => Threshold.Param(ParamRef(f(p.name)))
      case lit                => lit
    c match
      case Condition.OverThreshold(t, x)  => Condition.OverThreshold(t, th(x))
      case Condition.BelowThreshold(t, x) => Condition.BelowThreshold(t, th(x))
      case Condition.TimerOver(r, x)      => Condition.TimerOver(r, th(x))
      case Condition.Negate(inner)        => Condition.Negate(mapRefs(inner)(f))
      case Condition.And(l, r)            => Condition.And(mapRefs(l)(f), mapRefs(r)(f))
      case Condition.Or(l, r)             => Condition.Or(mapRefs(l)(f), mapRefs(r)(f))
      case Condition.Xor(l, r)            => Condition.Xor(mapRefs(l)(f), mapRefs(r)(f))
      case other                          => other

  /** The catalog entries reachable from `roots` through [[Condition.Ref]], roots included
    * when they exist. A cycle stops at the first repeat; `Validate` reports it elsewhere. */
  def reachable(roots: Set[String], catalog: ConditionCatalog): Set[String] =
    def refsOf(c: Condition): List[String] = c match
      case Condition.Ref(n)       => List(n)
      case Condition.Negate(inner) => refsOf(inner)
      case Condition.And(l, r)    => refsOf(l) ++ refsOf(r)
      case Condition.Or(l, r)     => refsOf(l) ++ refsOf(r)
      case Condition.Xor(l, r)    => refsOf(l) ++ refsOf(r)
      case _                      => Nil
    @annotation.tailrec
    def go(todo: List[String], seen: Set[String]): Set[String] = todo match
      case Nil => seen
      case n :: rest =>
        if seen(n) then go(rest, seen)
        else catalog.byName.get(n) match
          case Some(c) => go(refsOf(c) ++ rest, seen + n)
          case None    => go(rest, seen)
    go(roots.toList, Set.empty)
