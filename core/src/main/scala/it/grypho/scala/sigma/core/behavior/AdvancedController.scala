package it.grypho.scala.sigma.core.behavior

import java.nio.charset.StandardCharsets
import java.util.UUID
import scala.util.Try
import scala.util.matching.Regex

/** What SIGMA knows of AIACE's `CM_AC` contract (SIGMA F_0095; SIGMA DesignNotes §5.65): the alias grammar,
  * the roles and the codes, read through the contract port ([[AcContractPort.current]], SIGMA F_0160
  * step 5a) — never retyped. The kinds and their parameters are [[AcKinds]].
  */
object AcContract:

  /** The contract major SIGMA generates against, read from the contract's version (`2` of `2.0`),
    * never typed beside it (SIGMA F_0106); 0 with no contract. An ACA refuses another major, naming both. */
  def Major: Int = AcContractPort.current.major

  /** At most this many inputs, CVs and outputs, each (the design review's point 9). Written into the
    * configuration, so the ACA never assumes it. SIGMA's own limit, not the contract's. */
  val Capacity: Int = 5

  /** The contract's version, `MAJOR.MINOR`: `2.0`; empty with no contract. */
  def Version: String = AcContractPort.current.version.getOrElse("")

  /** A member's alias is a Leonardo identifier (contract item 6): `^[A-Za-z][A-Za-z0-9_]*$`; none
    * with no contract. */
  def AliasPattern: Option[Regex] = AcContractPort.current.aliasPattern

  /** The names an alias may not be: Leonardo's reserved words and constants (257 at 1.0). */
  def Reserved: Set[String] = AcContractPort.current.reserved

  /** The roles an input and a CV may have, as the contract spells them. A kind may accept fewer
    * ([[AcKind.inputRoles]], [[AcKind.cvRoles]]). */
  def InputRoles: Vector[String] = AcContractPort.current.inputRoles
  def CvRoles: Vector[String]    = AcContractPort.current.cvRoles

  /** An alias's grammar with no contract to give one (F_0012): an alias is written into generated
    * code, so it is an identifier whatever is installed. An installed contract's own pattern
    * replaces this one. */
  private val Identifier: Regex = "[A-Za-z][A-Za-z0-9_]*".r

  /** Whether `s` is an alias: one the contract accepts, or an identifier with no contract. */
  def isAlias(s: String): Boolean    = AliasPattern.getOrElse(Identifier).matches(s)
  def isReserved(s: String): Boolean = Reserved(s)

  /** A code list of the contract — `mode`, `station`, `phase`, `refusal`, `event`, `result` or
    * `exit` — as code and name, in the file's order; empty for a list it does not hold, and for
    * every list with no contract. */
  def codes(list: String): Vector[(Int, String)] = AcContractPort.current.codes(list)

/** The role of a controller input, spelled as the contract spells it. */
enum AcInputRole(val wire: String):
  /** An actual value of a process variable — the only role a kind accepts today. */
  case Measured extends AcInputRole("measured")
  /** Reserved by the contract: no kind accepts it yet. */
  case Disturbance extends AcInputRole("disturbance")

object AcInputRole:
  def fromWire(s: String): Option[AcInputRole] = values.find(_.wire == s)

/** The role of a controlled variable: held at a setpoint, or kept under, over or within limits. */
enum AcCvRole(val wire: String):
  case Setpoint extends AcCvRole("setpoint")
  case Upper    extends AcCvRole("upper")
  case Lower    extends AcCvRole("lower")
  case Within   extends AcCvRole("within")

  /** A limit rather than a setpoint: the CV carries learning limits. */
  def isLimit: Boolean = this != AcCvRole.Setpoint

  /** The learning limits it may have (SIGMA F_0104): an `upper` CV's upper one, a `lower` CV's lower
    * one, a `within` CV's either or both, a setpoint's none. */
  def takesLower: Boolean = this == AcCvRole.Lower || this == AcCvRole.Within
  def takesUpper: Boolean = this == AcCvRole.Upper || this == AcCvRole.Within

object AcCvRole:
  def fromWire(s: String): Option[AcCvRole] = values.find(_.wire == s)

/** A closed interval, `lo` to `hi`, in the member's unit. */
final case class AcRange(lo: Double, hi: Double)

object AcRange:
  /** A percentage, the range a member starts with until it is engineered. */
  val Default: AcRange = AcRange(0.0, 100.0)

/** A controller input: the value of analog input module `source`, known to the controller as
  * `alias`.
  *
  * @param range its initial range: a PLC parameter, which the PLC holds once commissioned
  */
final case class AcInput(
    alias: String, source: CmRef, unit: String = "", role: AcInputRole = AcInputRole.Measured,
    range: AcRange = AcRange.Default
)

/** A controlled variable: a linear combination of inputs (`dP = PT1 − PT2`), held or bounded.
  *
  * The learning limits are initial PLC parameters (SIGMA F_0104, AIACE's SIGMA F_0162): how far Learn may
  * take the CV, per side. A one-limit CV has the side its role names — the ACA's
  * `cv.<alias>.learnLimit`; a `within` CV either or both — `cv.<alias>.learnLimit.lower` and
  * `.upper` — a side it lacks being unbounded.
  *
  * @param terms      each input alias combined, with its coefficient
  * @param range      its initial range (a PLC parameter)
  * @param learnLower its initial lower learning limit: a `lower` or `within` CV's
  * @param learnUpper its initial upper learning limit: an `upper` or `within` CV's
  */
final case class AcCv(
    alias: String, unit: String, terms: Map[String, Double], role: AcCvRole = AcCvRole.Setpoint,
    range: AcRange = AcRange.Default, learnLower: Option[Double] = None, learnUpper: Option[Double] = None
)

/** A controller output, driving analog output module `target`. Every value but the alias, the
  * module and the unit is an initial PLC parameter (the design review's sixth round): the PLC holds the
  * truth once commissioned, and `CM_AC`'s logic enforces it.
  *
  * @param rate      its rate limit, in its unit per second; 0 for none
  * @param learnBand the band Learn's excitation stays in, narrower than `range`
  * @param deadBand  a change smaller than this is not applied
  */
final case class AcOutput(
    alias: String, target: CmRef, unit: String = "", range: AcRange = AcRange.Default,
    rate: Double = 0.0, learnBand: AcRange = AcRange.Default, deadBand: Double = 0.0
)

/** An engineered parameter's value, as the kind's schema types it: a number or a text. */
enum AcValue:
  case Num(value: Double)
  case Text(value: String)

/** A `CM_AC`'s identity: made once, kept across renames and moves, new on a copy. The
  * ACA keys the controller's learned state by it. */
final case class AcId(value: UUID):
  override def toString: String = value.toString

object AcId:

  def random(): AcId = AcId(UUID.randomUUID())

  /** An identity read back: a UUID in its canonical form, either case. */
  def parse(s: String): Option[AcId] =
    Try(UUID.fromString(s)).toOption.filter(_.toString == s.toLowerCase).map(AcId(_))

  /** The identity of the instance at `path` of a class whose `CM_AC` is `of`: the same on every
    * flattening, so the ACA keeps each instance's learned state, and distinct per instance — a
    * multi-unit cell has one controller per unit (SIGMA CLAUDE.md §1). */
  def derived(of: AcId, path: String): AcId =
    AcId(UUID.nameUUIDFromBytes(s"$of/$path".getBytes(StandardCharsets.UTF_8)))

/** A `CM_AC`'s design-time configuration (SIGMA F_0095): what the ACA's configuration file carries for
  * it, and the initial values of its PLC parameters.
  *
  * @param kind        one of AIACE's controller kinds, chosen at design time (decision 10)
  * @param kindVersion the version of the kind's schema the parameters follow
  * @param aca         the [[AcaInstance]] that runs it
  * @param ts          its sample time, in seconds; the PLC is the clock (E4)
  * @param parameters  the engineered parameters, by name, as the kind's schema types them
  * @param hypothesis  the name of its hypothesis, a file beside the ACA's configuration: a
  *                    `fuzzy` controller's rule base, which its kind requires (SIGMA F_0158); the
  *                    kind's `hypothesis` key says whether it is required, optional or refused
  */
final case class AcConfig(
    identity: AcId, kind: String, aca: String, kindVersion: Int = 1, ts: Double = 1.0,
    inputs: Vector[AcInput] = Vector.empty, cvs: Vector[AcCv] = Vector.empty,
    outputs: Vector[AcOutput] = Vector.empty, parameters: Map[String, AcValue] = Map.empty,
    hypothesis: Option[String] = None
):
  /** Every alias, inputs then CVs then outputs: unique across the three (contract item 6). */
  def aliases: Vector[String] = inputs.map(_.alias) ++ cvs.map(_.alias) ++ outputs.map(_.alias)

  /** The modules it names: its inputs' sources, then its outputs' targets. */
  def modules: Vector[Tag] = inputs.map(_.source.tag) ++ outputs.map(_.target.tag)

  /** Each module it names renamed through `rename` — a class slot to the tag bound to it, or
    * back — and one `rename` does not know kept, for validation to report: the rule
    * [[CmFieldRegistry.renameModuleRefs]] applies to the accumulators' text fields. */
  def renameModules(rename: Tag => Option[Tag]): AcConfig =
    def r(ref: CmRef) = CmRef(rename(ref.tag).getOrElse(ref.tag))
    copy(inputs = inputs.map(i => i.copy(source = r(i.source))),
         outputs = outputs.map(o => o.copy(target = r(o.target))))

/** What validation refuses of a project's `CM_AC`s and ACAs (SIGMA F_0095): everything AIACE's
  * contract settles — capacity, aliases and reserved words, a CV's terms, and against the kind's
  * entry in `kinds.json` its version, least sample time, roles and parameters (step 1) — and
  * what the model does — the modules a controller reads and drives, its ranges, its ACA, its
  * identity.
  *
  * Read over the **flattened** cells, by both gates, as `Validate.controllers` is: a class's
  * `CM_AC` is checked in each instance, wired to that instance's modules, with the identity
  * [[Flatten.cell]] derived for it.
  */
object AcValidation:

  def errors(cells: Vector[ProcessCell], acas: Vector[AcaInstance]): Vector[ValidationError] =
    val declared = acas.map(_.name).toSet
    val units    = for c <- cells; u <- c.units yield (s"${c.name}/${u.id}", u)
    val moduleErrors = units.flatMap((loc, u) => unitErrors(loc, u, declared))
    val acaErrors = acas.zipWithIndex.flatMap { (a, i) =>
      if a.name.trim.isEmpty then Some(problem(s"ACA '${a.name}'", "an ACA needs a name"))
      else Option.when(acas.take(i).exists(_.name == a.name))(problem(s"ACA '${a.name}'", "declared twice"))
    }
    val identified = units.flatMap((loc, u) => modules(u).flatMap((p, cm) => cm.ac.map(a => s"$loc/$p" -> a.identity)))
    val identityErrors = identified.zipWithIndex.flatMap { case ((loc, id), i) =>
      identified.take(i).find(_._2 == id).map((first, _) =>
        problem(loc, s"identity $id is also '$first''s; a copy needs a new one"))
    }
    moduleErrors ++ acaErrors ++ identityErrors

  private def problem(loc: String, reason: String) = ValidationError.AdvancedControllerProblem(loc, reason)

  /** Every primitive module of `u`'s EM tree, with its path `<em>/<inner em>/<tag>`. */
  def modules(u: ProcessUnit): Vector[(String, PrimitiveCM)] =
    def walk(ems: Vector[EquipmentModule], prefix: String): Vector[(String, PrimitiveCM)] =
      ems.flatMap { em =>
        val path = s"$prefix${em.id}"
        em.controlModules.collect { case cm: PrimitiveCM => s"$path/${cm.tag.value}" -> cm } ++
          walk(em.equipmentModules, s"$path/")
      }
    walk(u.equipmentModules, "")

  private def unitErrors(loc: String, u: ProcessUnit, declared: Set[String]): Vector[ValidationError] =
    val mods  = modules(u)
    val types = mods.map((_, cm) => cm.tag.value -> cm.cmType).toMap
    val perModule = mods.flatMap((p, cm) => (cm.cmType, cm.ac) match
      case (CmType.AC, None)    => Vector(problem(s"$loc/$p", "a CM_AC needs its advanced-controller configuration"))
      case (CmType.AC, Some(a)) => configErrors(s"$loc/$p", a, types, declared)
      case (_, Some(_))         => Vector(problem(s"$loc/$p", "only a CM_AC takes an advanced-controller configuration"))
      case _                    => Vector.empty)
    // Safety is the PLC's: an output with two masters has none (the design review's point 8).
    val drivers = mods.flatMap((_, cm) => cm.ac.toVector.flatMap(_.outputs.map(_.target.tag.value -> cm.tag.value)))
    val driven  = drivers.groupMap(_._1)(_._2).toVector.sortBy(_._1).collect { case (ao, by) if by.size > 1 =>
      problem(loc, s"'$ao' is driven by ${by.mkString("'", "' and '", "'")}; one CM_AC drives an output")
    }
    perModule ++ driven

  private def configErrors(
      loc: String, a: AcConfig, types: Map[String, CmType], declared: Set[String]
  ): Vector[ValidationError] =
    def p(reason: String) = problem(loc, reason)
    val cap    = AcContract.Capacity
    val inputs = a.inputs.map(_.alias).toSet
    def article(t: CmType) = if "AEIOU".contains(t.toString.head) then "an" else "a"
    def ref(what: String, verb: String, alias: String, tag: Tag, wanted: CmType) = types.get(tag.value) match
      case None => Some(p(s"$what '$alias' $verb '${tag.value}', no control module of its unit"))
      case Some(t) if t != wanted =>
        Some(p(s"$what '$alias' $verb '${tag.value}', ${article(t)} $t module, where $wanted is expected"))
      case Some(_) => None
    def empty(what: String, label: String, r: AcRange) =
      Option.when(!(r.lo < r.hi))(p(s"$what: $label ${r.lo}..${r.hi} is empty"))
    def negative(what: String, label: String, v: Double) = Option.when(!(v >= 0))(p(s"$what: $label $v is negative"))

    val basics = Vector(
      Option.when(a.kind.trim.isEmpty)(p("names no controller kind")),
      Option.when(a.kindVersion < 1)(p(s"kind version ${a.kindVersion}, where 1 or more is expected")),
      Option.when(!(a.ts > 0))(p(s"sample time ${a.ts} s, where more than 0 is expected")),
      // SIGMA F_0096 — the PLC paces a CM_AC on the one-second tick every backend supplies (J.11).
      Option.when(a.ts > 0 && a.ts != math.rint(a.ts))(p(
        s"sample time ${AcKinds.render(a.ts)} s is not a whole number of seconds: the PLC paces a CM_AC on its one-second tick"))
    ).flatten
    val capacity = Vector("inputs" -> a.inputs.size, "CVs" -> a.cvs.size, "outputs" -> a.outputs.size)
      .collect { case (what, n) if n > cap => p(s"$n $what, where at most $cap fit") } ++
      Option.when(a.outputs.isEmpty)(p("drives no output"))
    val aliases =
      a.aliases.filterNot(AcContract.isAlias).distinct
        .map(x => p(s"alias '$x' is not an identifier: a letter, then letters, digits or '_'")) ++
      a.aliases.filter(AcContract.isReserved).distinct
        .map(x => p(s"alias '$x' is a reserved word of AIACE's expression language")) ++
      a.aliases.diff(a.aliases.distinct).distinct.map(x => p(s"alias '$x' is used twice"))
    // SIGMA F_0160 step 5a — with no contract there is no kind to check the configuration against.
    val kind = if a.kind.trim.isEmpty || !AcContractPort.current.present then Vector.empty else AcKinds.find(a.kind) match
      case None    => Vector(p(s"kind '${a.kind}' is none of AIACE's: ${AcKinds.all.map(_.id).mkString(", ")}"))
      case Some(k) => kindErrors(a, k, p)
    val cvs = a.cvs.flatMap { c =>
      (if c.terms.isEmpty then Vector(p(s"CV '${c.alias}' combines no input"))
       else c.terms.keys.toVector.sorted.filterNot(inputs)
         .map(t => p(s"CV '${c.alias}' combines '$t', which is none of its inputs"))) ++
        (if !c.role.isLimit then
           Option.when(c.learnLower.isDefined || c.learnUpper.isDefined)(
             p(s"CV '${c.alias}' is a setpoint, which takes no learning limit"))
         else
           Option.when(c.learnLower.isDefined && !c.role.takesLower)(
             p(s"CV '${c.alias}' is an upper limit, which takes no lower learning limit")) ++
           Option.when(c.learnUpper.isDefined && !c.role.takesUpper)(
             p(s"CV '${c.alias}' is a lower limit, which takes no upper learning limit")) ++
           c.learnLower.zip(c.learnUpper).collect { case (lo, hi) if !(lo < hi) =>
             p(s"CV '${c.alias}': learning limits ${AcKinds.render(lo)}..${AcKinds.render(hi)} are empty")
           })
    }
    val wiring = a.inputs.flatMap(i => ref("input", "reads", i.alias, i.source.tag, CmType.AI)) ++
      a.outputs.flatMap(o => ref("output", "drives", o.alias, o.target.tag, CmType.AO))
    val ranges = a.inputs.flatMap(i => empty(s"input '${i.alias}'", "range", i.range)) ++
      a.cvs.flatMap(c => empty(s"CV '${c.alias}'", "range", c.range)) ++
      a.outputs.flatMap { o =>
        val what = s"output '${o.alias}'"
        val (r, lb) = (o.range, o.learnBand)
        empty(what, "range", r) ++ empty(what, "learn band", lb) ++
          Option.when(lb.lo < r.lo || lb.hi > r.hi)(
            p(s"$what: learn band ${lb.lo}..${lb.hi} leaves its range ${r.lo}..${r.hi}")) ++
          negative(what, "rate", o.rate) ++ negative(what, "dead-band", o.deadBand)
      }
    val aca = Option.when(!declared(a.aca))(p(s"names ACA '${a.aca}', which the project does not declare"))
    basics ++ capacity ++ aliases ++ kind ++ cvs ++ wiring ++ ranges ++ aca

  /** What kind `k`'s entry in AIACE's `kinds.json` refuses of `a` (SIGMA F_0095 step 1): another
    * version, a sample time below its least, a role it does not accept, a parameter it does not
    * have, learns rather than takes, or types otherwise, and what its rules refuse (SIGMA F_0171). */
  private[behavior] def kindErrors(a: AcConfig, k: AcKind, p: String => ValidationError): Vector[ValidationError] =
    // A version under 1 and a sample time not over 0 are refused already, kind or none.
    val version = Option.when(a.kindVersion >= 1 && a.kindVersion != k.version)(
      p(s"kind '${k.id}' version ${a.kindVersion}, where AIACE publishes version ${k.version}"))
    // SIGMA F_0158: the kind's `hypothesis` key decides; the name is a file beside the configuration.
    val hypothesis = (k.hypothesis, a.hypothesis) match
      case (AcHypothesis.Required, None) =>
        Some(p(s"kind '${k.id}' requires a hypothesis, the name of its rule base"))
      case (AcHypothesis.Absent, Some(h)) =>
        Some(p(s"hypothesis '$h': kind '${k.id}' takes none"))
      // SIGMA F_0186 — `.` and `..` are directories; a padded name is not the one the HMI shows.
      case (_, Some(h)) if h.trim.isEmpty || h != h.trim || h == "." || h == ".." || h.exists(c => c == '/' || c == '\\') =>
        Some(p(s"hypothesis '$h' is not a file name beside the configuration: blank, padded, '.' or '..', or a path"))
      case _ => None
    val ts = k.leastTs(a.parameters).filter(least => a.ts > 0 && a.ts < least).map(least =>
      p(s"sample time ${AcKinds.render(a.ts)} s, below kind '${k.id}''s least of ${AcKinds.render(least)} s"))
    def accepts(roles: Vector[String]) = if roles.isEmpty then "none" else roles.mkString(", ")
    val roles =
      a.inputs.filterNot(i => k.inputRoles.contains(i.role.wire)).map(i =>
        p(s"input '${i.alias}' has role '${i.role.wire}', which kind '${k.id}' does not accept (it accepts ${accepts(k.inputRoles)})")) ++
      a.cvs.filterNot(c => k.cvRoles.contains(c.role.wire)).map(c =>
        p(s"CV '${c.alias}' has role '${c.role.wire}', which kind '${k.id}' does not accept (it accepts ${accepts(k.cvRoles)})"))
    val known = k.parametersOf(a).toMap
    // SIGMA F_0171 — a CV's parameter its `cvRole` rule refuses is refused with the rule's message.
    val cvRefused = (for
      case AcRule.CvRole(t, _, msg) <- k.rules
      spec <- k.parameters.find(_.name == t).toVector
      cv   <- a.cvs if !k.takes(spec, cv)
    yield spec.nameFor(cv.alias) -> msg.replace("<cv>", cv.alias)).toMap
    val params = a.parameters.toVector.sortBy(_._1).flatMap { (name, v) =>
      known.get(name) match
        case None => Some(p(cvRefused.get(name).fold(s"parameter '$name' is not one of kind '${k.id}''s")(m => s"kind '${k.id}': $m")))
        // contract.md: an engineered parameter is the file's alone, a tuned one's starting value
        // is the file's, a learnt one the controller's from data — never configured.
        case Some(spec) if spec.paramClass == AcParamClass.Learnt =>
          Some(p(s"parameter '$name' is learnt by the controller from data, not configured"))
        case Some(spec) =>
          val member = name.stripPrefix(spec.name.takeWhile(_ != '<'))
          spec.refusal(v).orElse(v match
            case AcValue.Text(t) if spec.optionsNote.isDefined => AcKinds.aliasRefusal(spec, member, t, a)
            case _                                             => None
          ).map(r => p(s"parameter '$name': $r"))
    }
    version.toVector ++ hypothesis ++ ts ++ roles ++ params ++ ruleErrors(a, k).map(p)

  /** What kind `k`'s structural rules (contract 2.4, SIGMA F_0171) refuse of `a`, each with the rule's
    * own message, placeholders filled. `cvRole` is not here: [[AcKind.parametersOf]] reads it,
    * and an unknown parameter is refused above. */
  private def ruleErrors(a: AcConfig, k: AcKind): Vector[String] =
    // A template's set instances: the member it names (a kind-scoped one's none) and its value.
    def set(template: String): Vector[(String, AcValue)] =
      k.parameters.find(_.name == template).toVector.flatMap { spec =>
        val members = spec.scope match
          case AcScope.Kind => Vector("")
          case AcScope.Cv   => a.cvs.filter(k.takes(spec, _)).map(_.alias)
          case AcScope.Mv   => a.outputs.map(_.alias)
        members.flatMap(m => a.parameters.get(spec.nameFor(m)).map(m -> _))
      }
    def fill(msg: String, template: String, member: String) =
      k.parameters.find(_.name == template).map(_.scope.placeholder).filter(_.nonEmpty)
        .fold(msg)(msg.replace(_, member))
    k.rules.flatMap {
      case AcRule.AtLeastOne(ts, msg) =>
        Option.when(ts.forall(set(_).isEmpty))(s"kind '${k.id}': $msg").toVector
      case AcRule.CvRole(_, _, _) => Vector.empty
      case AcRule.Requires(t, needs, AcRuleMatch.SameMember, msg) =>
        val have = set(needs).map(_._1).toSet
        set(t).collect { case (m, _) if !have(m) => s"kind '${k.id}': ${fill(msg, t, m)}" }
      case AcRule.Requires(t, needs, AcRuleMatch.ValueIsOutput, msg) =>
        val moved = set(needs).map(_._2).toSet
        set(t).collect { case (m, v @ AcValue.Text(out)) if !moved(v) =>
          s"kind '${k.id}': ${fill(msg, t, m).replace("<value>", out)}" }
      case AcRule.Unknown(typ) =>
        Vector(s"kind '${k.id}' states a rule of type '$typ', which this SIGMA does not read")
    }

/** An instance of AIACE's Advanced Controller Application: the application running on one
  * device (SIGMA DesignNotes §5.65). SIGMA generates one configuration file per ACA, holding its
  * controllers and the PLCs they need — derived from them, never stored. */
final case class AcaInstance(name: String, description: String = "")
