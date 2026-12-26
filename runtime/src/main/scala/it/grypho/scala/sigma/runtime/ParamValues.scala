package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.{EquipmentModule, ParamNamespace, Parameter, ParameterKind, Phase}

/** One parameter a simulation holds a value for (SIGMA F_0004 step 3). */
enum ParamKey:
  /** A parameter of the equipment module at `emPath` (slash-separated for an inner EM). */
  case OfEm(emPath: String, name: String)
  /** A parameter of phase `phase`. */
  case OfPhase(phase: String, name: String)

/** The parameter values a simulation holds (SIGMA F_0004 step 3; SIGMA DesignNotes §5.44).
  *
  * **Retained runtime state with an initial value**, as settled on 2026-10-04:
  * seeded from each declaration's [[it.grypho.scala.sigma.core.behavior.Parameter.initialOrMin initialOrMin]],
  * changed by an operator write or by a phase pushing a value into an EM through
  * `DeviceStatus.params`, and never reset by a phase starting, ending or handing off.
  * Before this nothing held a value at all, so every wiring omitted its input and a
  * condition reading a parameter threw.
  *
  * Immutable: [[RuntimeValueSource]] holds the current one and replaces it, so a test
  * can exercise the rules without a running simulation.
  *
  * @param declared every parameter of the unit's phases and EMs — fixed for a run, and
  *                 what a write is checked against
  * @param values   the current value of each declared `Real` and `Bool` parameter, a `Bool`
  *                 as 0 or 1
  * @param texts    the current text of each declared `Str` parameter (SIGMA F_0014) — beside the
  *                 numbers rather than among them, since no condition, command or wiring
  *                 computation reads one (SIGMA DesignNotes §5.61)
  */
final case class ParamValues(
    declared: Map[ParamKey, Parameter], values: Map[ParamKey, Double], texts: Map[ParamKey, String] = Map.empty
):

  def get(key: ParamKey): Option[Double] = values.get(key)

  /** A `Str` parameter's current text (SIGMA F_0014). */
  def text(key: ParamKey): Option[String] = texts.get(key)

  /** The values a condition and a wiring read while `phase` runs, under the names
    * [[it.grypho.scala.sigma.core.behavior.ParamNamespace ParamNamespace]] resolves:
    * every EM's as `emPath.x`, the running phase's bare. An EM key wins a collision with a
    * bare name, as `ParamNamespace.resolve` decides it — two readings of one name would
    * be the three answers SIGMA F_0004 removed. */
  def forPhase(phase: String): Map[String, Double] =
    val ofPhase = values.collect { case (ParamKey.OfPhase(`phase`, n), v) => n -> v }
    val ofEm    = values.collect { case (ParamKey.OfEm(p, n), v) => ParamNamespace.emKey(p, n) -> v }
    ofPhase ++ ofEm

  /** The values after `activations` were commanded: each wired phase value lands in its
    * EM's parameter, as the generated code writes the EM function block's input on every
    * scan the assignment is in force (M37). A name the EM does not declare is ignored —
    * `Validate` rejects that wiring, and the runtime does not invent a parameter. */
  def pushed(activations: Iterable[EmActivation]): ParamValues =
    val writes = for
      a      <- activations
      (n, v) <- a.params
      key     = ParamKey.OfEm(a.emId, n)
      if declared.contains(key)
    yield key -> v
    if writes.isEmpty then this else copy(values = values ++ writes)

  /** `key` set to `value` by an operator, or why not: an undeclared parameter, or a value
    * outside the declared range. Refused rather than clamped — a value the operator did
    * not ask for is worse than being told the one they asked for is out of range. */
  def written(key: ParamKey, value: Double): Either[String, ParamValues] =
    declared.get(key) match
      case None => Left(s"no parameter ${ParamValues.describe(key)}")
      case Some(p) if p.kind == ParameterKind.Str => Left(s"${ParamValues.describe(key)} holds text, not a number")
      // SIGMA F_0014 — a Bool takes any number as on or off, as an OPC Boolean write does.
      case Some(p) if p.kind == ParameterKind.Bool && !value.isNaN =>
        Right(copy(values = values + (key -> (if value != 0.0 then 1.0 else 0.0))))
      case Some(p) if value.isNaN || value < p.min || value > p.max =>
        Left(s"${ParamValues.describe(key)} = $value is outside ${p.min}..${p.max} ${p.unit}".trim)
      case Some(_) => Right(copy(values = values + (key -> value)))

  /** `key` set to `text` by an operator, or why not: not a `Str` parameter, or too long a text
    * (SIGMA F_0014). */
  def writtenText(key: ParamKey, text: String): Either[String, ParamValues] =
    declared.get(key) match
      case None => Left(s"no parameter ${ParamValues.describe(key)}")
      case Some(p) if p.kind != ParameterKind.Str => Left(s"${ParamValues.describe(key)} is ${p.kind}, not text")
      case Some(_) if text.length > ParameterKind.MaxTextLength =>
        Left(s"${ParamValues.describe(key)}: ${text.length} characters, more than ${ParameterKind.MaxTextLength}")
      case Some(_) => Right(copy(texts = texts + (key -> text)))

  /** These values with `earlier`'s kept wherever the parameter is still declared, of the same
    * kind, and the value still in its range — how a reload rebuilt from an edited model keeps
    * what the operator set, since nothing but the operator or the phase may change a value. */
  def carrying(earlier: ParamValues): ParamValues =
    copy(
      values = values ++ earlier.values.filter { (k, v) =>
        declared.get(k).exists(p => p.isNumeric && v >= p.min && v <= p.max)
      },
      texts = texts ++ earlier.texts.filter((k, _) => declared.get(k).exists(_.kind == ParameterKind.Str))
    )

object ParamValues:

  val empty: ParamValues = ParamValues(Map.empty, Map.empty)

  /** Every parameter of `phases` and of the EM tree `ems`, each at its starting value. */
  def seed(phases: Vector[Phase], ems: Vector[EquipmentModule]): ParamValues =
    val ofEm = for
      (path, ps) <- ParamNamespace.emDeclarations(ems).toVector
      (n, p)     <- ps
    yield (ParamKey.OfEm(path, n): ParamKey) -> p
    val ofPhase = for
      ph <- phases
      p  <- ph.parameters
    yield (ParamKey.OfPhase(ph.name, p.name): ParamKey) -> p
    val declared = (ofEm ++ ofPhase).toMap
    val (numeric, text) = declared.partition((_, p) => p.isNumeric)
    ParamValues(declared, numeric.view.mapValues(_.initialOrMin).toMap, text.view.mapValues(_.initialTextOrEmpty).toMap)

  /** How a key reads in a message: the name a condition would write for it. */
  def describe(key: ParamKey): String = key match
    case ParamKey.OfEm(p, n)    => s"'${ParamNamespace.emKey(p, n)}'"
    case ParamKey.OfPhase(ph, n) => s"'$n' of phase '$ph'"
