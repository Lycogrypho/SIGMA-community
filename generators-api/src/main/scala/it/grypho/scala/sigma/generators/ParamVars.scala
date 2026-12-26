package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{
  CmType, CommandValue, CompositeCm, ConditionCatalog, EquipmentModule, ParamName, ParamNamespace, Parameter,
  ParameterKind, Phase, PrimitiveCM, ProcessCell, ProcessUnit, Validate
}

/** What a condition compiles against at one call site (SIGMA F_0004 step 4).
  *
  * The unit's catalog, for `Condition.Ref`, and how a parameter name reads *there*: a
  * bare name is a phase input inside that phase's block and nothing anywhere else; an
  * `emPath.x` is the EM's variable everywhere. One value rather than two parameters so
  * no call site can pass the catalog and forget the parameters — or take an empty
  * default for either, which is how SIGMA F_0043 lost its references.
  *
  * `io` is what a condition reads a field tag as, from [[TagReads]]: a primitive module's
  * effective value, a composite's channel, a tag no module declares (SIGMA F_0069, SIGMA F_0070). `None`
  * leaves the backend's own rule, which only a received signal still takes.
  *
  * `clock` is the unit's clock as this call site spells it, present when the unit uses a
  * temporal condition (SIGMA F_0132): see `PermitExpr.Temporal`.
  */
private[generators] final case class CondScope(
    catalog: ConditionCatalog,
    param:   String => Option[String],
    io:      String => Option[String] = _ => None,
    clock:   Option[PermitExpr.UnitClock] = None
)

/** The variables that hold parameter values in generated code (SIGMA F_0004 step 4;
  * SIGMA DesignNotes §5.45): one per EM parameter of a unit's whole tree and one per phase
  * parameter, declared RETAIN with the starting value, owned by no function block.
  *
  * The names are the one definition every backend uses: EM `<unit>_<emPath>_<x>` (SIGMA F_0110), phase
  * `<unit>_<phase>_<x>`, each through [[PlcIdentifiers.ident]].
  */
private[generators] object ParamVars:

  /** One parameter's variable. `origin` names it as a model author would. */
  final case class Var(ident: String, param: Parameter, origin: String)

  def emIdent(unitId: String, emPath: String, name: String): String =
    s"${UnitNames.em(unitId, emPath)}_${PlcIdentifiers.ident(name)}"

  def phaseIdent(unitId: String, phase: String, name: String): String =
    s"${PlcIdentifiers.ident(unitId)}_${PlcIdentifiers.ident(phase)}_${PlcIdentifiers.ident(name)}"

  /** Every EM and phase of `cell`, refusing two that generate one identifier — `A/B_C` and
    * `A_B/C`, or unit `T_1` with EM `X` and unit `T` with EM `1_X` — as [[forCell]] refuses two
    * parameters: a backend naming its blocks, files or tags from them (SIGMA F_0073, SIGMA F_0110) would
    * otherwise emit one for two. Sibling ids are `Validate`'s. */
  def checkEmIdents(cell: ProcessCell): Unit =
    refuseShared("Equipment modules", cell.units.flatMap(u =>
      EquipmentModule.tree(u.equipmentModules).map((p, _) => UnitNames.em(u.id, p) -> s"'${u.id}/$p'")))
    refuseShared("Phases", cell.units.flatMap(u =>
      u.phases.phases.map(ph => UnitNames.phase(u.id, ph.name) -> s"'${u.id}/${ph.name}'")))

  /** SIGMA F_0178 — refuses the first group of `named`, `(identifier, what it names)`, whose
    * identifiers fall together under
    * [[it.grypho.scala.sigma.core.behavior.Validate.collisionKey Validate.collisionKey]]: a PLC
    * reads `U_Tank_level_SP` and `U_Tank_Level_SP` as one identifier, since IEC 61131-3 and Logix
    * ignore case. */
  private def refuseShared(what: String, named: Vector[(String, String)]): Unit =
    named.groupBy(n => Validate.collisionKey(n._1)).values.filter(_.size > 1).toVector
      .sortBy(_.map(_._1).min).headOption.foreach { ns =>
        val ids  = ns.map(_._1).distinct.sorted
        val note = if ids.size > 1 then ", one to a PLC, which ignores case" else ""
        throw IllegalArgumentException(s"$what ${ns.map(_._2).sorted.mkString(" and ")} would share the PLC " +
          s"identifier ${ids.mkString("'", "' / '", "'")}$note; rename one")
      }

  /** EM path → the parameters something writes into that EM (M37.5): a phase's assignment, or
    * (SIGMA F_0074) a state of its parent. Over every slot, sub-statuses included, so an EM's inputs
    * cover any state that may write them. One definition for every backend; each kept its own,
    * keyed by top-level id, until SIGMA F_0073. */
  def wiredParams(unit: ProcessUnit): Map[String, Set[String]] =
    val byParents = for
      (path, em) <- EquipmentModule.tree(unit.equipmentModules)
      st         <- em.states
      c          <- st.children
    yield s"$path/${c.device.id}" -> c.params.values.toSet
    (unit.phases.phases.flatMap(_.allAssignments).map(ds => ds.device.id -> ds.params.values.toSet) ++ byParents)
      .groupMapReduce(_._1)(_._2)(_ ++ _)

  /** The parameters an EM's block takes as inputs: those a command reads — an analog output's
    * `Real`, a digital output's `Bool` (SIGMA F_0014), a composite's command channel's alike — plus
    * any wired into it (M37.5): the union rather than every declared one, so an EM whose
    * parameters are neither commanded nor wired emits the block it always did. One definition
    * for the declaration and every call that feeds it (SIGMA F_0004). */
  def emInputs(em: EquipmentModule, wired: Set[String]): Vector[String] =
    val outputs = em.controlModules.collect { case cm: PrimitiveCM => cm.tag -> cm.cmType }.toMap ++
                  CompositeCm.commandChannels(em.controlModules)
    val commanded = for
      st   <- em.states
      cmd  <- st.commands
      t    <- outputs.get(cmd.target.tag)
      if t == CmType.AO || t == CmType.DO
      name <- cmd.value.flatMap(_.param).map(_.name)
    yield name
    (commanded ++ wired.toVector.sorted).distinct

  def emVars(unit: ProcessUnit): Vector[Var] =
    for
      (path, em) <- EquipmentModule.tree(unit.equipmentModules)
      p          <- em.parameters
    yield Var(emIdent(unit.id, path, p.name), p, s"'${ParamNamespace.emKey(path, p.name)}' in ${unit.id}")

  def phaseVars(unit: ProcessUnit): Vector[Var] =
    for
      ph <- unit.phases.phases
      p  <- ph.parameters
    yield Var(phaseIdent(unit.id, ph.name, p.name), p, s"'${p.name}' of phase '${ph.name}' in ${unit.id}")

  /** Every parameter variable of `cell`.
    *
    * @throws IllegalArgumentException when two parameters normalise to one identifier —
    *         `a/b` + `c` and `a` + `b c` both become `a_b_c`. Refused rather than emitted,
    *         since one variable for two values is the confident wrong answer. */
  def forCell(cell: ProcessCell): Vector[Var] =
    val all = cell.units.flatMap(u => emVars(u) ++ phaseVars(u))
    refuseShared("Parameters", all.map(v => v.ident -> v.origin))
    all

  /** A comment describing `p` for a declaration: unit, range and where it comes from. */
  def describe(v: Var): String =
    val unit = if v.param.unit.isEmpty then "" else s"${v.param.unit}, "
    v.param.kind match
      case ParameterKind.Real => s"$unit${v.param.min}..${v.param.max} — ${v.origin}"
      case _                  => s"$unit${range(v.param)} — ${v.origin}"

  /** What values `p` takes, for a phase input's comment: `unit, min..max` for a `Real`, and
    * for the other kinds what they hold (SIGMA F_0014). */
  def range(p: Parameter): String = p.kind match
    case ParameterKind.Real => s"${p.unit}, ${p.min}..${p.max}"
    case ParameterKind.Bool => "on/off"
    case ParameterKind.Str  => s"text, at most ${ParameterKind.MaxTextLength} characters"

  /** The scope of a condition compiled in `unit`, inside `phase` when given.
    *
    * @param em      how the backend writes an EM variable (path, name → expression)
    * @param ofPhase how it writes the running phase's parameter, by bare name */
  def scope(
      unit:    ProcessUnit,
      phase:   Option[Phase],
      em:      (String, String) => String,
      ofPhase: String => String
  ): CondScope =
    val emParams = ParamNamespace.emParams(unit.equipmentModules)
    CondScope(unit.conditions, ref =>
      ParamNamespace.resolve(ref, emParams) match
        case ParamName.OfEm(path, n) => Some(em(path, n))
        case ParamName.OfPhase(n)    => phase.filter(_.parameters.exists(_.name == n)).map(_ => ofPhase(n))
    )

  /** The text a parameter that resolves nowhere compiles to. `Validate` refuses such a
    * model; the compiled form *denies*, so a broken reference cannot quietly permit. */
  def unresolved(name: String): String = s"FALSE (* SIGMA:TODO unknown parameter '${GeneratedText.comment(name)}' *)"
