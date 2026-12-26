package it.grypho.scala.sigma.core.behavior

/** A kind parameter's scope: the whole controller, each CV, or each output. A member's parameter
  * is listed once, as a template naming the member (`w_<cv>`, `gain_<mv>`). */
enum AcScope(val wire: String, val placeholder: String):
  case Kind extends AcScope("kind", "")
  case Cv   extends AcScope("cv", "<cv>")
  case Mv   extends AcScope("mv", "<mv>")

/** Who sets a parameter (AIACE's `contract.md`): an engineered one is the configuration's
  * alone; a tuned one takes its starting value from the configuration, then autotuning or an
  * engineer changes it and the ACA keeps it across reloads; a learnt one is the controller's,
  * from data (none yet), and is never configured. */
enum AcParamClass(val wire: String):
  case Engineered extends AcParamClass("engineered")
  case Tuned      extends AcParamClass("tuned")
  case Learnt     extends AcParamClass("learnt")

/** How a parameter's value is typed. A flag is held as the number 0 or 1, as a PLC holds a BOOL;
  * the configuration writes it as JSON's `true` or `false` (SIGMA F_0098). */
enum AcParamType(val wire: String):
  case Real    extends AcParamType("real")
  case Integer extends AcParamType("integer")
  case Flag    extends AcParamType("flag")
  case Choice  extends AcParamType("choice")

/** Whether a kind's entry names a hypothesis (contract 2.3's `hypothesis` key): `fuzzy` requires
  * its rule base, `mpc` may name one, the others take none. */
enum AcHypothesis(val wire: String):
  case Required extends AcHypothesis("required")
  case Optional extends AcHypothesis("optional")
  case Absent   extends AcHypothesis("none")

/** How a `requires` rule pairs a parameter with the one it needs (contract 2.4): the same member's,
  * or one whose value is the output the first one's value names. */
enum AcRuleMatch(val wire: String):
  case SameMember    extends AcRuleMatch("sameMember")
  case ValueIsOutput extends AcRuleMatch("valueIsOutput")

/** One of a kind's structural rules, as `kinds.json` states it (contract 2.4, SIGMA F_0171): what the ACA
  * refuses beyond each parameter's own type and range, with the message it refuses it with. Every
  * template is a parameter name, a member's with its placeholder (`loop_<cv>`); a message fills
  * `<cv>`, `<mv>` and `<value>`. SIGMA states none of these itself: validation evaluates them.
  */
enum AcRule:
  /** At least one parameter of any of `templates` is set. */
  case AtLeastOne(templates: Vector[String], message: String)
  /** CV-scoped `template` exists only for a CV whose role is one of `roles`. */
  case CvRole(template: String, roles: Vector[String], message: String)
  /** Each set parameter of `template` needs one of `needs`, matched as `matching` says. */
  case Requires(template: String, needs: String, matching: AcRuleMatch, message: String)
  /** A rule of a type, or with a match, this reader does not know: a newer contract minor, which
    * validation reports rather than skip. */
  case Unknown(ruleType: String)

/** One parameter of a kind, as `kinds.json` describes it.
  *
  * @param options     a choice's options, when the file lists them
  * @param optionsNote a choice's options described rather than listed (the MPC's `priority`,
  *                    `follow`'s `source_<mv>`, the PID's `loop_<cv>`): a non-empty text, which
  *                    [[AcKinds.aliasRefusal]] checks against the controller's aliases
  * @param default     its default, if the file gives one; none (`null`) means optional, written
  *                    only when an engineer sets it (AIACE/SIGMA F_0166)
  */
final case class AcParamSpec(
    name: String, scope: AcScope, paramClass: AcParamClass, paramType: AcParamType, unit: String = "",
    options: Vector[String] = Vector.empty, optionsNote: Option[String] = None,
    min: Option[Double] = None, max: Option[Double] = None, default: Option[AcValue] = None,
    description: String = ""
):
  /** The parameter's name for member `alias`; a kind-scoped one's own name. */
  def nameFor(alias: String): String =
    if scope == AcScope.Kind then name else name.replace(scope.placeholder, alias)

  /** Why `v` is not a value of this parameter, or `None` when it is. */
  def refusal(v: AcValue): Option[String] =
    def range(n: Double) =
      Option.when(min.exists(n < _) || max.exists(n > _))(
        s"${AcKinds.render(n)} is outside ${min.fold("")(AcKinds.render)}..${max.fold("")(AcKinds.render)}")
    (paramType, v) match
      case (AcParamType.Real, AcValue.Num(n))    => range(n)
      case (AcParamType.Integer, AcValue.Num(n)) =>
        if n != math.rint(n) then Some(s"${AcKinds.render(n)} is not a whole number") else range(n)
      case (AcParamType.Flag, AcValue.Num(n))    => Option.when(n != 0 && n != 1)(s"${AcKinds.render(n)} is no flag: 0 or 1")
      case (AcParamType.Choice, AcValue.Text(t)) =>
        if options.nonEmpty then Option.when(!options.contains(t))(s"'$t' is not one of ${options.mkString(", ")}")
        else Option.when(t.trim.isEmpty)("is empty")
      case (AcParamType.Choice, _) => Some("takes a text")
      case (_, AcValue.Text(t))    => Some(s"'$t' is no number")

/** One of AIACE's controller kinds, as `kinds.json` describes it.
  *
  * @param minimumTs   the least sample time, in seconds; `None` for no least (`hold`, `follow`)
  * @param minimumTsBy a larger least for a parameter's value: the MPC's 3 s in design (c),
  *                    keyed parameter name, then value
  * @param hypothesis  whether an entry of this kind names a hypothesis; `Absent` when the file
  *                    does not say, as before contract 2.3
  * @param rules       its structural rules (contract 2.4), in the file's order
  */
final case class AcKind(
    id: String, name: String, version: Int, minimumTs: Option[Double],
    minimumTsBy: Map[String, Map[String, Double]], inputRoles: Vector[String], cvRoles: Vector[String],
    parameters: Vector[AcParamSpec], hypothesis: AcHypothesis = AcHypothesis.Absent,
    rules: Vector[AcRule] = Vector.empty
):
  /** Whether CV `c` takes CV-scoped parameter `p`: every CV, unless a `cvRole` rule of the kind
    * names the roles that do (the PID's `loop_<cv>` a setpoint CV only, AIACE/SIGMA F_0166). */
  def takes(p: AcParamSpec, c: AcCv): Boolean =
    rules.forall:
      case AcRule.CvRole(t, roles, _) if t == p.name => roles.contains(c.role.wire)
      case _                                       => true

  /** The least sample time of a controller of this kind with `params`. */
  def leastTs(params: Map[String, AcValue]): Option[Double] =
    val raised = minimumTsBy.toVector.flatMap: (p, byValue) =>
      params.get(p) match
        case Some(AcValue.Text(v)) => byValue.get(v)
        case _                     => None
    (minimumTs.toVector ++ raised).maxOption

  /** Every parameter `c` may set, by its concrete name: the kind's own, then each member's for
    * each CV and each output alias. */
  def parametersOf(c: AcConfig): Vector[(String, AcParamSpec)] =
    parameters.flatMap(p => p.scope match
      case AcScope.Kind => Vector(p.name -> p)
      case AcScope.Cv   => c.cvs.filter(takes(p, _)).map(cv => p.nameFor(cv.alias) -> p)
      case AcScope.Mv   => c.outputs.map(o => p.nameFor(o.alias) -> p))

/** AIACE's controller kinds, read from the vendored `kinds.json` (SIGMA F_0095 step 1): the only list of
  * them in SIGMA, through the contract port ([[AcContractPort]], SIGMA F_0160 step 5a). */
object AcKinds:

  /** Every kind, in the file's order: `mpc`, `pid`, `fuzzy`, `hold`, `follow` at contract 2.4. */
  def all: Vector[AcKind] = AcContractPort.current.kinds

  def find(id: String): Option[AcKind] = all.find(_.id == id)

  /** Why text `t`, the value of a choice whose options `kinds.json` describes in words, is not one
    * the ACA accepts for controller `a` (AIACE's outbox of 2026-12-08, items 2 and 6), `member` the
    * alias a member-scoped parameter is named for. The ACA refuses the whole file otherwise, so
    * SIGMA refuses it first, at both gates. The one reading of those descriptions:
    *
    *  - `priority`: every CV's alias exactly once, in any order, joined by `" > "`;
    *  - `source_<mv>`: one of the controller's inputs;
    *  - `loop_<cv>`, `override_<cv>`: one of its outputs;
    *  - `position_<mv>`: one of its outputs other than `member`.
    */
  def aliasRefusal(p: AcParamSpec, member: String, t: String, a: AcConfig): Option[String] =
    def oneOf(what: String, among: Vector[String]) =
      Option.when(!among.contains(t))(s"'$t' is not one of the controller's $what: ${among.mkString(", ")}")
    p.name match
      case "priority" =>
        val cvs = a.cvs.map(_.alias)
        Option.when(t.split(" > ", -1).toVector.sorted != cvs.sorted)(
          s"'$t' does not name every CV once, joined by ' > ', as in '${cvs.mkString(" > ")}'")
      case "source_<mv>"                 => oneOf("inputs", a.inputs.map(_.alias))
      case "loop_<cv>" | "override_<cv>" => oneOf("outputs", a.outputs.map(_.alias))
      case "position_<mv>"               => oneOf("other outputs", a.outputs.map(_.alias).filterNot(_ == member))
      case _                             => None

  /** A number as the messages and the HMI show it: whole numbers without a fraction. */
  private[behavior] def render(n: Double): String =
    if n == math.rint(n) && math.abs(n) < 1e15 then n.toLong.toString else n.toString

  /** A kind as `kinds.json` describes it, for the contract-backed port. */
  private[behavior] def read(j: AcJson): AcKind =
    val ts = j("minimumTs")
    AcKind(
      id          = j("id").str.getOrElse(""),
      name        = j("name").str.getOrElse(""),
      version     = j("version").num.fold(0)(_.toInt),
      minimumTs   = ts("default").num,
      minimumTsBy = ts.fields.collect { case (p, AcJson.Obj(vs)) => p -> vs.flatMap((v, t) => t.num.map(v -> _)).toMap }.toMap,
      inputRoles  = j("roles")("input").strings,
      cvRoles     = j("roles")("cv").strings,
      parameters  = j("parameters").items.flatMap(param),
      hypothesis  = j("hypothesis").str.flatMap(h => AcHypothesis.values.find(_.wire == h)).getOrElse(AcHypothesis.Absent),
      rules       = j("rules").items.map(rule))

  /** A rule; one of a type or match this reader does not know is kept as [[AcRule.Unknown]]. */
  private def rule(j: AcJson): AcRule =
    val typ     = j("type").str.getOrElse("")
    val message = j("message").str.getOrElse("")
    val known = typ match
      case "atLeastOne" => Some(AcRule.AtLeastOne(j("templates").strings, message))
      case "cvRole"     => j("template").str.map(AcRule.CvRole(_, j("roles").strings, message))
      case "requires"   =>
        for
          t <- j("template").str
          n <- j("needs").str
          m <- j("match").str.flatMap(w => AcRuleMatch.values.find(_.wire == w))
        yield AcRule.Requires(t, n, m, message)
      case _ => None
    known.getOrElse(AcRule.Unknown(typ))

  /** A parameter, or none when the file names a scope, class or type this reader does not know —
    * a newer contract minor, which a new copy of the files and of this reader brings together. */
  private def param(j: AcJson): Option[AcParamSpec] =
    for
      scope <- j("scope").str.flatMap(s => AcScope.values.find(_.wire == s))
      cls   <- j("class").str.flatMap(s => AcParamClass.values.find(_.wire == s))
      typ   <- j("type").str.flatMap(s => AcParamType.values.find(_.wire == s))
    yield AcParamSpec(
      name        = j("name").str.getOrElse(""),
      scope       = scope,
      paramClass  = cls,
      paramType   = typ,
      unit        = j("unit").str.getOrElse(""),
      options     = j("options").strings,
      optionsNote = j("options").str,
      min         = j("min").num,
      max         = j("max").num,
      default     = value(j("default")),
      description = j("description").str.getOrElse(""))

  private def value(j: AcJson): Option[AcValue] = j match
    case AcJson.Num(n)  => Some(AcValue.Num(n))
    case AcJson.Str(s)  => Some(AcValue.Text(s))
    case AcJson.Bool(b) => Some(AcValue.Num(if b then 1.0 else 0.0))
    case _              => None
