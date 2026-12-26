package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.*
import it.grypho.scala.sigma.hmifrontend.AppState.*
import org.scalajs.dom

import scala.concurrent.ExecutionContext.Implicits.global

/** The create-forms, and the `(+)` that opens them (M30.6).
  *
  * They used to sit inline under the table each one fed. A unit page showing
  * three EMs rendered thirteen of them at once, and empty bordered inputs draw
  * the eye harder than filled data — which is why the page read as a wall of
  * forms rather than as a model.
  *
  * Collected here rather than left in their views for two reasons: the inspector
  * has to be able to render any of them, and a view importing every other view's
  * form internals would be worse than one file that owns the whole category.
  * Each form builds its own `Var`s per call, so a form opened twice starts empty
  * both times — previously they were view-level and remembered a half-typed
  * entry after the section had scrolled away.
  */
private[hmifrontend] object CreateForms:

  // ── foldable sections, with the (+) on their header ─────────────────────────

  /** A whole foldable section: header with fold marker and `(+)`, plus a body
    * that the marker hides (M29.5).
    *
    * `rows` is what the section currently holds. It decides the *default* fold
    * state — empty collapses, populated opens — and is shown in the header, so a
    * collapsed section still says how much is inside rather than hiding the fact
    * that there is anything to look at.
    *
    * `key` must identify the section across the whole project, since fold state is
    * persisted per project (SIGMA §5.24): `sec:<cell>/<unit>/<label>` and friends.
    */
  def section(key: String, label: String, opens: Inspector, rows: Int)(
      content: Modifier[HtmlElement]*): HtmlElement =
    foldable(key, label, opens, rows, sub = false)(content*)

  def subSection(key: String, label: String, opens: Inspector, rows: Int)(
      content: Modifier[HtmlElement]*): HtmlElement =
    foldable(key, label, opens, rows, sub = true)(content*)

  private def foldable(key: String, label: String, opens: Inspector, rows: Int, sub: Boolean)(
      content: Modifier[HtmlElement]*): HtmlElement =
    val emptyByDefault = rows == 0
    val parts: Seq[Modifier[HtmlElement]] = Seq(
      cls := (if sub then "section-sub" else "section-title"),
      Fold.marker(key, emptyByDefault),
      span(cls := "section-label", label, onClick --> { _ => Fold.toggle(key, emptyByDefault) }),
      span(cls := "section-count", if rows == 0 then "empty" else rows.toString),
      addButton(label, opens)
    )
    div(cls := "section",
      if sub then h4(parts) else h3(parts),
      Fold.body(key, "section-body", emptyByDefault)(content*)
    )

  /** The bare `(+)`, for sections whose header is not one of the two above —
    * the transitions panel hangs its own fold toggle there. */
  def addTo(label: String, opens: Inspector): HtmlElement = addButton(label, opens)

  // `label` not `title`: `title` is Laminar's HTML attribute and a parameter of
  // that name shadows it for the whole body — the same trap as InspectorPanel.
  private def addButton(label: String, opens: Inspector): HtmlElement =
    button(
      cls <-- inspectorVar.signal.map(i =>
        if i == opens then "btn-icon btn-section-add btn-config-active" else "btn-icon btn-section-add"
      ),
      "+",
      title := s"Add to $label",
      // Toggles, like the CM ⚙: pressing (+) on an open form closes it.
      onClick --> { _ => inspectorVar.update(i => if i == opens then Inspector.Empty else opens) }
    )

  // ── shared pieces ───────────────────────────────────────────────────────────

  private def submitRow(label: String)(onSubmit: () => Unit): HtmlElement =
    div(cls := "form-actions",
      button(cls := "btn btn-add", label, onClick --> { _ => onSubmit() }),
      button(cls := "btn btn-sm", "Cancel", onClick --> { _ => inspectorVar.set(Inspector.Empty) })
    )

  private def field(caption: String, el: HtmlElement): HtmlElement =
    div(cls := "form-field", span(cls := "form-label", caption), el)

  private def textInput(hint: String, v: Var[String], default: String = ""): HtmlElement =
    input(cls := "form-input", typ := "text", placeholder := hint,
      defaultValue := default, onInput.mapToValue --> v.writer)

  /** An optional number: `Some(None)` when blank, `Some(Some(v))` when it parses, `None`
    * when it is typed and is not a number — so a typo blocks the submit instead of
    * silently meaning "no starting value" (SIGMA F_0004 step 6). */
  private def optionalNum(v: Var[String]): Option[Option[Double]] =
    val t = v.now().trim
    if t.isEmpty then Some(None) else t.toDoubleOption.map(Some(_))

  private def numInput(hint: String, v: Var[String], default: String): HtmlElement =
    input(cls := "form-input", typ := "number", stepAttr := "any", placeholder := hint,
      defaultValue := default, onInput.mapToValue --> v.writer)

  /** A `<select>` bound to `v`, **showing `v`'s current value** rather than the first option.
    *
    * Marking the selected option is not cosmetic. Without it the control displayed option
    * zero while the form rendered the fields of whatever `v` actually held: the condition
    * form defaults `kindVar` to `Clock` but `conditionKinds` begins with `Expression`, so it
    * showed "Expression" above a period input. Seeding the form from an existing entry
    * (SIGMA F_0026) made the same bug show a stored `OverThreshold` as an `Expression`, which is
    * how it was finally noticed. */
  private def selectOf(options: Seq[String], v: Var[String]): HtmlElement =
    val current = v.now()
    select(cls := "form-input", onChange.mapToValue --> v.writer,
      options.map(o => option(value := o, selected := (o == current), o))
    )

  // ── a parameter's kind (SIGMA F_0014) ──────────────────────────────────────────────────────

  /** The kinds a parameter may be, as the server spells them. */
  private val ParamKinds: Vector[String] = Vector("Real", "Bool", "Str")

  /** The fields a parameter of `kind` takes (SIGMA F_0014; SIGMA DesignNotes §5.61): a `Real` its range and
    * an optional number, a `Bool` an off/on start, a `Str` a text. The start field is cleared
    * on a change of kind, so a number typed for a `Real` never travels as a `Str`'s text. One
    * definition for a module's parameter and a phase's. */
  private def kindFields(kind: Var[String], min: Var[String], max: Var[String], start: Var[String]): HtmlElement =
    div(
      kind.signal.changes --> { _ => start.set("") },
      child <-- kind.signal.map {
        case "Bool" => field("Start", selectOf(Vector("off", "on"), start))
        case "Str"  => field("Start", textInput("optional text", start))
        case _      => div(
          field("Min", numInput("min", min, min.now())),
          field("Max", numInput("max", max, max.now())),
          field("Start", numInput("optional", start, "")))
      }
    )

  /** The start a parameter form holds for its kind, as (number, text): `None` when a `Real`'s
    * is typed and is not a number, which blocks the submit as before. */
  private def startOf(kind: String, start: Var[String]): Option[(Option[Double], Option[String])] = kind match
    case "Bool" => Some((Some(if start.now() == "on" then 1.0 else 0.0), None))
    case "Str"  => Some((None, Option(start.now()).filter(_.nonEmpty)))
    case _      => optionalNum(start).map((_, None))

  /** Runs the mutation and closes the inspector, but only on success — a form
    * that vanished on a rejected mutation would take the user's typing with it. */
  private def commitAndClose(f: => scala.concurrent.Future[Either[MutationError, HierarchyResponse]]): Unit =
    f.foreach {
      case Right(h) =>
        hierVar.set(Some(h)); errorVar.set(None)
        inspectorVar.set(Inspector.Empty)
      case Left(e) => errorVar.set(Some(e.error))
    }

  // ── the forms ───────────────────────────────────────────────────────────────

  /** SIGMA F_0050 — an addition to a bound module lands on its class and in every instance,
    * so it asks first, as the edits in `EmDetail` do. */
  private def emOk(cell: String, unit: String, em: String, what: String): Boolean =
    Shared.confirmEmEdit(hierVar.now(), cell, unit, em, what)

  /** SIGMA F_0054 — the same for an addition to a class-bound unit, which lands on the unit's
    * class and in every unit bound to it. */
  private def unitOk(cell: String, unit: String, what: String): Boolean =
    Shared.confirmUnitEdit(hierVar.now(), cell, unit, what)

  def newCm(cell: String, unit: String, em: String): HtmlElement =
    // The types `addCm` creates. The four composites were offered too, and always refused:
    // one needs two tags (SIGMA F_0076).
    val types   = hierVar.now().fold(Vector(CmTypeNode("DO")))(_.cmTypes)
    val kindVar = Var("DO")
    val tagVar  = Var("")
    val descVar = Var("")
    // SIGMA F_0010 — the type's text fields, each a choice of what it may name: an accumulator is
    // refused without its trigger or source, so the form asks for it with the tag.
    val textVar = Var(Map.empty[String, String])
    def fieldsOf(kind: String) = types.find(_.name == kind).fold(Vector.empty[CmTypeFieldNode])(_.textFields)
    def options(f: CmTypeFieldNode): Vector[String] =
      val pairs = hierVar.now().flatMap(_.cells.find(_.name == cell)).flatMap(_.units.find(_.id == unit))
        .fold(Vector.empty[(String, EmNode)])(u => Shared.allEmPairs(u.ems))
      if f.refers == "state" then pairs.collect { case (p, n) if p == em => n.states.map(_.name) }.flatten
      else pairs.flatMap(_._2.cms).filter(c => f.moduleTypes.contains(c.kind)).flatMap(_.tags.headOption)
    // SIGMA F_0095 — a CM_AC is made with its configuration, and the gate wants it valid: a kind,
    // a declared ACA, and the analog output it drives. The rest is edited in the inspector.
    def advanced(kind: String) = types.exists(t => t.name == kind && t.advanced)
    val acas         = hierVar.now().fold(Vector.empty[String])(_.acas.map(_.name))
    val aos          = hierVar.now().flatMap(_.cells.find(_.name == cell)).flatMap(_.units.find(_.id == unit))
      .fold(Vector.empty[String])(u => Shared.allEmPairs(u.ems).flatMap(_._2.cms).filter(_.kind == "AO").flatMap(_.tags.headOption))
    // SIGMA F_0095 step 1 — AIACE's kinds, as the server read them from the vendored kinds.json.
    val acKinds      = hierVar.now().fold(Vector.empty[AcKindNode])(_.acContract.kinds)
    val acKindVar    = Var(acKinds.headOption.fold("")(_.id))
    val acAcaVar     = Var(acas.headOption.getOrElse(""))
    val outAliasVar  = Var("")
    val outTargetVar = Var(aos.headOption.getOrElse(""))
    def submit(): Unit =
      val tag  = tagVar.now().trim
      val text = textVar.now().filter((k, v) => v.nonEmpty && fieldsOf(kindVar.now()).exists(_.name == k))
      if tag.nonEmpty && emOk(cell, unit, em, s"The control module '$tag'") then
        if advanced(kindVar.now()) then
          val config = AcConfigNode(kind = acKindVar.now().trim, aca = acAcaVar.now(),
            kindVersion = acKinds.find(_.id == acKindVar.now()).fold(1)(_.version),
            outputs = Vector(AcOutputNode(outAliasVar.now().trim, outTargetVar.now())))
          commitAndClose(ProjectService.addAdvancedController(
            AddAdvancedControllerRequest(cell, unit, em, tag, descVar.now(), config)))
        else commitAndClose(ProjectService.addCm(AddCmRequest(cell, unit, em, kindVar.now(), tag, descVar.now(), text)))
    div(cls := "create-panel",
      field("Type", selectOf(types.map(_.name), kindVar)),
      kindVar.signal.changes --> { _ => textVar.set(Map.empty) },
      children <-- kindVar.signal.map(k => fieldsOf(k).map { f =>
        field(f.name, select(cls := "form-input cm-text-choice",
          onChange.mapToValue --> { v => textVar.update(_ + (f.name -> v)) },
          option(value := "", "—") +: options(f).map(o => option(value := o, o))))
      }),
      children <-- kindVar.signal.map(k => if !advanced(k) then Nil else List(
        // SIGMA F_0160 step 5a — with no contract the server sends no kind, and the kind is free text.
        field("Controller kind", if acKinds.isEmpty then textInput("", acKindVar) else selectOf(acKinds.map(_.id), acKindVar)),
        if acas.isEmpty then p(cls := "create-note", "Declare an ACA first: ACAs, +.")
        else field("ACA", selectOf(acas, acAcaVar)),
        field("Output alias", textInput("e.g. P1", outAliasVar)),
        if aos.isEmpty then p(cls := "create-note", "The unit has no AO module for it to drive.")
        else field("Output drives", selectOf(aos, outTargetVar))
      )),
      field("Tag", textInput("e.g. XV-01", tagVar)),
      field("Description", textInput("optional", descVar)),
      submitRow("Add CM")(submit)
    )

  def newParam(cell: String, unit: String, em: String): HtmlElement =
    val nameVar  = Var("")
    val kindVar  = Var("Real")
    val unitVar  = Var("")
    val minVar   = Var("0")
    val maxVar   = Var("100")
    val startVar = Var("")
    def submit(): Unit =
      val name = nameVar.now().trim
      if name.nonEmpty then
        for
          mn            <- minVar.now().toDoubleOption
          mx            <- maxVar.now().toDoubleOption
          (start, text) <- startOf(kindVar.now(), startVar)
          if emOk(cell, unit, em, s"The parameter '$name'")
        do commitAndClose(ProjectService.addParameter(
          ParameterMutationRequest(cell, unit, em, name, unitVar.now(), mn, mx, start, kindVar.now(), text)))
    div(cls := "create-panel",
      field("Name", textInput("name", nameVar)),
      field("Kind", selectOf(ParamKinds, kindVar)),
      field("Unit", textInput("e.g. degC", unitVar)),
      kindFields(kindVar, minVar, maxVar, startVar),
      submitRow("Add parameter")(submit)
    )

  def newInnerEm(cell: String, unit: String, em: String): HtmlElement =
    val idVar   = Var("")
    val roleVar = Var("")
    def submit(): Unit =
      val id = idVar.now().trim
      if id.nonEmpty && emOk(cell, unit, em, s"The inner equipment module '$id'") then
        commitAndClose(ProjectService.addInnerEm(AddInnerEmRequest(cell, unit, em, id, roleVar.now().trim)))
    div(cls := "create-panel",
      field("Id", textInput("inner EM id", idVar)),
      field("Role", textInput("role", roleVar)),
      submitRow("Add inner EM")(submit)
    )

  /** Add an equipment module — which means two different things (1.24f2b).
    *
    * To a **standalone** unit it adds a module: inline and empty, or stamped as an
    * independent copy of an EM class. To a **class-bound** unit it cannot add a module at
    * all, because the unit's structure is its class's: it adds an *EM slot* to that class,
    * which needs an EM class to point at and reaches every instance.
    *
    * Both paths were previously broken for a bound unit — "(no class)" produced an `addEm`
    * the server refused for want of a class, and choosing one produced an
    * `instantiateEmClass` it refused for the opposite reason, that an independent copy has
    * nowhere to go in a bound unit. */
  def newEm(cell: String, unit: String, h: HierarchyResponse): HtmlElement =
    val idVar    = Var("")
    val roleVar  = Var("")
    val classVar = Var("")
    val boundTo  = h.cells.find(_.name == cell).flatMap(_.units.find(_.id == unit)).flatMap(_.classRef)
    def submit(): Unit =
      val id     = idVar.now().trim
      val chosen = classVar.now().trim
      if id.nonEmpty then boundTo match
        case Some(_) =>
          // The class is not optional here, and the form says so; this guards the
          // Enter key, which does not read the note.
          if chosen.nonEmpty && unitOk(cell, unit, s"The EM slot '$id'") then
            commitAndClose(ProjectService.addEm(
              AddEmRequest(cell, unit, id, roleVar.now().trim, emClass = Some(chosen))))
        case None =>
          if chosen.nonEmpty then
            commitAndClose(ProjectService.instantiateEmClass(InstantiateEmClassRequest(cell, unit, id, chosen)))
          else
            commitAndClose(ProjectService.addEm(AddEmRequest(cell, unit, id, roleVar.now().trim)))
    div(cls := "create-panel",
      field("Id", textInput("EM id", idVar)),
      boundTo.map(cn => p(cls := "create-note",
        s"Unit is bound to class '$cn', so this adds a slot to that class and appears in " +
          "every unit bound to it. Choose the EM class the slot uses.")),
      // A class-bound element takes its role from the class (SIGMA §2.10), so the role
      // input disappears once a class is chosen rather than being ignored.
      field(if boundTo.isDefined then "EM class" else "From class",
        select(cls := "form-input", onChange.mapToValue --> classVar.writer,
          (if boundTo.isDefined then option(value := "", "(choose one)")
           else option(value := "", "(no class)")) +: h.classes.emClassNames.map(n => option(value := n, n))
        )),
      child <-- classVar.signal.map { chosen =>
        if chosen.isEmpty then field("Role", textInput("role", roleVar))
        else p(cls := "create-note", s"Role and structure come from '$chosen'.")
      },
      submitRow("Add EM")(submit)
    )

  def newTimer(cell: String, unit: String, phase: String): HtmlElement =
    val nameVar  = Var("")
    val kindVar  = Var("PhaseDuration")
    val stateVar = Var("execute")
    def submit(): Unit =
      val name = nameVar.now().trim
      val kind = kindVar.now()
      if name.nonEmpty && unitOk(cell, unit, s"The timer '$name'") then
        commitAndClose(ProjectService.addPhaseTimer(AddPhaseTimerRequest(
          cell, unit, phase, name, kind,
          if kind == "StateDuration" then Some(stateVar.now().trim) else None)))
    div(cls := "create-panel",
      field("Name", textInput("timer name", nameVar)),
      field("Kind", selectOf(Vector("PhaseDuration", "StateDuration", "SubstateDuration"), kindVar)),
      child <-- kindVar.signal.map {
        case "StateDuration" => field("State", selectOf(PhaseOuterState.allKeys, stateVar))
        case _               => span()
      },
      submitRow("Add timer")(submit)
    )

  /** Declare a phase parameter (M37.7) — the same shape as an EM parameter,
    * because it is the same `Parameter` type; only its owner differs. */
  def newPhaseParam(cell: String, unit: String, phase: String): HtmlElement =
    val nameVar  = Var("")
    val kindVar  = Var("Real")
    val unitVar  = Var("")
    val minVar   = Var("0")
    val maxVar   = Var("100")
    val startVar = Var("")
    def submit(): Unit =
      val name = nameVar.now().trim
      // Range parsed here rather than trusted: the server re-checks, but a
      // blank or mistyped bound should not travel as a silent 0.
      (name.nonEmpty, minVar.now().trim.toDoubleOption, maxVar.now().trim.toDoubleOption,
        startOf(kindVar.now(), startVar)) match
        case (true, Some(mn), Some(mx), Some((start, text))) if unitOk(cell, unit, s"The phase parameter '$name'") =>
          commitAndClose(ProjectService.addPhaseParam(
            AddPhaseParamRequest(cell, unit, phase, name, unitVar.now().trim, mn, mx, start, kindVar.now(), text)))
        case _ => ()
    div(cls := "create-panel",
      field("Name", textInput("parameter name", nameVar)),
      field("Kind", selectOf(ParamKinds, kindVar)),
      field("Unit", textInput("kg, degC, …", unitVar)),
      kindFields(kindVar, minVar, maxVar, startVar),
      p(cls := "form-hint",
        "Wire it to an EM parameter in the assignment table; one entry can reach several EMs."),
      submitRow("Add parameter")(submit)
    )

  def newTransition(cell: String, unit: String, phase: String, outerState: String,
                    u: UnitNode): HtmlElement =
    val slot = u.phases.find(_.name == phase).flatMap(_.slots.get(outerState))
    val subs = slot.map(_.subStatuses.map(_.name)).getOrElse(Vector.empty)
    // M32.3 — the two sentinels are offered alongside the catalog. They are not
    // catalog entries and never will be: a condition named "always" would be
    // renameable, deletable and per-unit, and these are none of those.
    //
    // `AlwaysTrue` has been honoured by the runtime and all three generators
    // since SIGMA §1.9, and until now the HMI simply could not author it — an
    // unconditional arc was expressible in the DSL and not in the editor.
    // `AlwaysFalse` is its counterpart (P18c): parking an arc with an explicit
    // "never" keeps its target and its place in the ordering, where deleting it
    // loses both and re-authoring it later is guesswork.
    val condChoices: Vector[(String, String)] =
      Vector(Sentinels.AlwaysTrue -> "always", Sentinels.AlwaysFalse -> "never") ++
        u.conditions.map(c => c.name -> c.name)
    // Consequently a transition can be authored with no catalog at all, which is
    // why this no longer refuses to render when `u.conditions` is empty.
    val condVar = Var(condChoices.head._1)
    val kindVar = Var("SubStatus")
    val nameVar = Var(subs.headOption.getOrElse(""))

    def targets(kind: String): Vector[String] = kind match
      case "SubStatus" => subs
      // Self-reference is legal (batch loop), so phases are offered unfiltered.
      case "Phase"     => u.phases.map(_.name)
      case _           => PhaseOuterState.allKeys

    def submit(): Unit =
      val name = nameVar.now().trim
      if name.nonEmpty && unitOk(cell, unit, s"The phase '$phase'") then
        commitAndClose(ProjectService.addTransition(AddTransitionRequest(
          cell, unit, phase, outerState, condVar.now().trim, kindVar.now(), name)))

    div(cls := "create-panel",
      field("When", select(cls := "form-input",
        onChange.mapToValue --> condVar.writer,
        // `ref`/`lbl`, not `value`/`label`: both are Laminar names and a lambda
        // parameter shadows them for the whole body.
        condChoices.map((ref, lbl) => option(value := ref, lbl))
      )),
      field("Go to", select(cls := "form-input",
        onChange.mapToValue --> { k =>
          kindVar.set(k)
          nameVar.set(targets(k).headOption.getOrElse(""))
        },
        option(value := "SubStatus",  "→ Sub-status"),
        option(value := "OuterState", "→ Outer state"),
        option(value := "Phase",      "→ Phase")
      )),
      child <-- kindVar.signal.map(k => field("Target", selectOf(targets(k), nameVar))),
      submitRow("Add transition")(submit)
    )

  // ── conditions ──────────────────────────────────────────────────────────────

  /** The payload half of a condition request, independent of what owns it.
    *
    * `ConditionMutationRequest` and `ClassConditionMutationRequest` differ only in
    * their first fields — `(cell, unit)` versus `className` — and carry identical
    * payloads. The eleven-way form that fills them was **duplicated verbatim**
    * between `UnitDetail` and `ClassDetail`, about 120 lines each, so a new
    * condition kind had to be added twice and could silently be added once. */
  private case class CondPayload(
      kind: String,
      tagField: Option[String]         = None,
      periodMs: Option[Long]           = None,
      dutyCycle: Option[Double]        = None,
      thresholdLiteral: Option[Double] = None,
      thresholdParam: Option[String]   = None,
      leftRef: Option[String]          = None,
      rightRef: Option[String]         = None,
      innerRef: Option[String]         = None,
      timerRef: Option[String]         = None,
      expr: Option[String]             = None
  )

  // M35.13 — "Expression" leads, because it is the only kind that can express a
  // nested condition; the per-kind forms below it remain the quick path for a
  // single leaf. `Negate`/`And`/`Or`/`Xor` stay too: they are one click for the
  // one-level case that was all the editor could do before.
  private val conditionKinds = Vector(
    "Expression",
    "Clock", "Status", "OverThreshold", "BelowThreshold", "SquareWave",
    "PeriodicPulse", "TimerOver", "Negate", "And", "Or", "Xor"
  )

  /** The shared condition form. `submit` receives the name and payload only when
    * both are valid, so each caller only builds its own request type.
    *
    * `editing` seeds every field from an existing entry and switches the form to *save*
    * rather than *add* (SIGMA F_0026). One form rather than two: the twelve kinds each have their
    * own fields, and a second copy would be a second place for a thirteenth kind to be
    * forgotten.
    *
    * Two consequences of editing worth knowing:
    *   - **The name is the key** both `updateCondition` and `updateClassCondition` look the
    *     entry up by, so it is shown read-only. Renaming a condition is a different
    *     operation, and one nothing offers yet.
    *   - **A condition may not reference itself**, so the entry being edited is excluded
    *     from the operand dropdowns. `Validate` would reject the cycle; not offering it
    *     beats refusing it afterwards.
    *
    * A condition authored as an *Expression* comes back with the kind it parsed to — `And`,
    * `Negate` and so on — not `"Expression"`, so opening it shows that kind's structured
    * fields. `ConditionNode.expr` is seeded regardless, so switching the kind back to
    * Expression re-offers the original text.
    */
  private def conditionForm(
      conditions: Vector[ConditionNode],
      timerNames: Vector[String],
      editing: Option[ConditionNode] = None
  )(submit: (String, CondPayload) => Unit): HtmlElement =
    val operands   = conditions.filterNot(c => editing.exists(_.name == c.name))
    val firstRef   = operands.headOption.map(_.name).getOrElse("")
    val nameVar    = Var(editing.map(_.name).getOrElse(""))
    val kindVar    = Var(editing.map(_.kind).getOrElse("Clock"))
    val tagVar     = Var(editing.flatMap(_.tagField).getOrElse(""))
    val periodVar  = Var(editing.flatMap(_.periodMs).fold("1000")(_.toString))
    val dcVar      = Var(editing.flatMap(_.dutyCycle).fold("0.5")(Doubles.render))
    val thrModeVar = Var(if editing.exists(_.thresholdParam.isDefined) then "param" else "literal")
    val thrLitVar  = Var(editing.flatMap(_.thresholdLiteral).fold("0.0")(Doubles.render))
    val thrParVar  = Var(editing.flatMap(_.thresholdParam).getOrElse(""))
    // `innerRef` for Negate, `leftRef` for the binary kinds — one Var serves both.
    val refAVar    = Var(editing.flatMap(c => c.innerRef.orElse(c.leftRef)).getOrElse(firstRef))
    val refBVar    = Var(editing.flatMap(_.rightRef).getOrElse(firstRef))
    val timerVar   = Var(editing.flatMap(_.timerRef).getOrElse(timerNames.headOption.getOrElse("")))
    val exprVar    = Var(editing.flatMap(_.expr).getOrElse(""))

    def threshold(unitHint: String, default: String): HtmlElement =
      div(
        field("Threshold", selectOf(Vector("literal", "param"), thrModeVar)),
        child <-- thrModeVar.signal.map {
          case "param" => field("Parameter", textInput("param name", thrParVar))
          case _       => field(unitHint, numInput("threshold", thrLitVar,
                                if editing.exists(_.thresholdLiteral.isDefined) then thrLitVar.now() else default))
        }
      )

    def payload(): Option[CondPayload] =
      val kind = kindVar.now()
      def thr(base: CondPayload): Option[CondPayload] =
        if thrModeVar.now() == "param" then
          val p = thrParVar.now().trim
          Option.when(p.nonEmpty)(base.copy(thresholdParam = Some(p)))
        else thrLitVar.now().toDoubleOption.map(v => base.copy(thresholdLiteral = Some(v)))
      kind match
        // Sent as text and parsed server-side (M35.11): the flat payload fields
        // cannot describe anything deeper than one level.
        case "Expression" =>
          val e = exprVar.now().trim
          Option.when(e.nonEmpty)(CondPayload("Expr", expr = Some(e)))
        case "Clock" | "PeriodicPulse" =>
          periodVar.now().toLongOption.map(ms => CondPayload(kind, periodMs = Some(ms)))
        case "Status" =>
          val t = tagVar.now().trim
          Option.when(t.nonEmpty)(CondPayload(kind, tagField = Some(t)))
        case "OverThreshold" | "BelowThreshold" =>
          val t = tagVar.now().trim
          if t.isEmpty then None else thr(CondPayload(kind, tagField = Some(t)))
        case "TimerOver" =>
          val r = timerVar.now().trim
          if r.isEmpty then None else thr(CondPayload(kind, timerRef = Some(r)))
        case "SquareWave" =>
          for
            ms <- periodVar.now().toLongOption
            dc <- dcVar.now().toDoubleOption
          yield CondPayload(kind, periodMs = Some(ms), dutyCycle = Some(dc))
        case "Negate" =>
          val a = refAVar.now().trim
          Option.when(a.nonEmpty)(CondPayload(kind, innerRef = Some(a)))
        case _ =>
          val a = refAVar.now().trim
          val b = refBVar.now().trim
          Option.when(a.nonEmpty && b.nonEmpty)(CondPayload(kind, leftRef = Some(a), rightRef = Some(b)))

    div(cls := "create-panel",
      field("Name", editing match
        case Some(c) => input(cls := "form-input", typ := "text", value := c.name, disabled := true,
                              title := "The name identifies the condition and cannot be changed here")
        case None    => textInput("name", nameVar)),
      field("Kind", selectOf(conditionKinds, kindVar)),
      child <-- kindVar.signal.map {
        case "Expression" =>
          div(
            field("Expression", textInput("(levelLow || tick) && !inletOpen", exprVar, exprVar.now())),
            // The names in scope, listed rather than hidden behind a dropdown:
            // the expression refers to them by name, and an editor that makes
            // you remember them is why this was a set of dropdowns before.
            if conditions.isEmpty then p(cls := "empty-msg", "No named conditions yet — use a leaf kind first.")
            else p(cls := "form-hint", "Names: " + conditions.map(_.name).mkString(", ")),
            p(cls := "form-hint", "Operators: ! && ^ ||  ·  leaves: status(TAG), over(TAG, 90), timer(name, 5), fault(TAG, Fault_AlmHH), commLost(name)")
          )
        case "Clock" | "PeriodicPulse" => field("Period (ms)", numInput("period ms", periodVar, periodVar.now()))
        case "Status"                  => field("Tag", textInput("tag", tagVar, tagVar.now()))
        case "OverThreshold" | "BelowThreshold" =>
          div(field("Tag", textInput("tag", tagVar, tagVar.now())), threshold("Value", "0.0"))
        case "TimerOver" =>
          if timerNames.isEmpty then p(cls := "empty-msg", "No timers defined in any phase.")
          else div(field("Timer", selectOf(timerNames, timerVar)), threshold("Seconds", "60.0"))
        case "SquareWave" =>
          div(
            field("Period (ms)", numInput("period ms", periodVar, periodVar.now())),
            field("Duty cycle", numInput("0–1", dcVar, dcVar.now()))
          )
        case "Negate" =>
          if operands.isEmpty then p(cls := "empty-msg", "No conditions to negate yet.")
          else field("Of", selectOf(operands.map(_.name), refAVar))
        case _ =>
          if operands.isEmpty then p(cls := "empty-msg", "Needs two existing conditions.")
          else div(
            field("Left", selectOf(operands.map(_.name), refAVar)),
            field("Right", selectOf(operands.map(_.name), refBVar))
          )
      },
      submitRow(if editing.isDefined then "Save condition" else "Add condition") { () =>
        // When editing, the name comes from the entry rather than the (disabled) input.
        val name = editing.map(_.name).getOrElse(nameVar.now().trim)
        if name.nonEmpty then payload().foreach(p => submit(name, p))
      }
    )

  def newCondition(cell: String, unit: String, u: UnitNode): HtmlElement =
    conditionForm(u.conditions, u.phases.flatMap(_.timers).map(_.name).distinct) { (name, p) =>
      if unitOk(cell, unit, s"The condition '$name'") then commitAndClose(ProjectService.addCondition(ConditionMutationRequest(
        cell, unit, name, p.kind, p.tagField, p.periodMs, p.dutyCycle,
        p.thresholdLiteral, p.thresholdParam, p.leftRef, p.rightRef, p.innerRef, p.timerRef, p.expr)))
    }

  /** Change an existing condition of a unit (SIGMA F_0026). The name is the key, so it is not
    * editable here and is sent back unchanged. */
  def editCondition(cell: String, unit: String, u: UnitNode, existing: ConditionNode): HtmlElement =
    conditionForm(u.conditions, u.phases.flatMap(_.timers).map(_.name).distinct, Some(existing)) { (name, p) =>
      if unitOk(cell, unit, s"The condition '$name'") then commitAndClose(ProjectService.updateCondition(ConditionMutationRequest(
        cell, unit, name, p.kind, p.tagField, p.periodMs, p.dutyCycle,
        p.thresholdLiteral, p.thresholdParam, p.leftRef, p.rightRef, p.innerRef, p.timerRef, p.expr)))
    }

  /** Change an existing condition of a unit *class* (SIGMA F_0026) — the same edit, one level up,
    * and it reaches every unit bound to that class. */
  def editClassCondition(unitClass: String, uc: UnitClassNode, existing: ConditionNode): HtmlElement =
    conditionForm(uc.conditions, uc.phases.flatMap(_.timers).map(_.name).distinct, Some(existing)) { (name, p) =>
      commitAndClose(ProjectService.updateClassCondition(ClassConditionMutationRequest(
        unitClass, name, p.kind, p.tagField, p.periodMs, p.dutyCycle,
        p.thresholdLiteral, p.thresholdParam, p.leftRef, p.rightRef, p.innerRef, p.timerRef, p.expr)))
    }

  def newClassCondition(unitClass: String, uc: UnitClassNode): HtmlElement =
    conditionForm(uc.conditions, uc.phases.flatMap(_.timers).map(_.name).distinct) { (name, p) =>
      commitAndClose(ProjectService.addClassCondition(ClassConditionMutationRequest(
        unitClass, name, p.kind, p.tagField, p.periodMs, p.dutyCycle,
        p.thresholdLiteral, p.thresholdParam, p.leftRef, p.rightRef, p.innerRef, p.timerRef, p.expr)))
    }

  def newClassEmSlot(unitClass: String, h: HierarchyResponse): HtmlElement =
    val nameVar = Var("")
    val ecVar   = Var(h.classes.emClassNames.headOption.getOrElse(""))
    if h.classes.emClasses.isEmpty then
      div(cls := "create-panel", p(cls := "empty-msg", "No EM classes in the catalog yet."))
    else
      def submit(): Unit =
        val name = nameVar.now().trim
        val ec   = ecVar.now().trim
        if name.nonEmpty && ec.nonEmpty then
          commitAndClose(ProjectService.addEmSlot(AddEmSlotRequest(unitClass, name, ec)))
      div(cls := "create-panel",
        field("Slot name", textInput("slot name", nameVar)),
        field("EM class", selectOf(h.classes.emClassNames, ecVar)),
        submitRow("Add slot")(submit)
      )

  def newCellClassUnitSlot(cellClass: String, h: HierarchyResponse): HtmlElement =
    val nameVar = Var("")
    val ucVar   = Var(h.classes.unitClasses.map(_.name).headOption.getOrElse(""))
    if h.classes.unitClasses.isEmpty then
      div(cls := "create-panel", p(cls := "empty-msg", "No unit classes in the catalog yet."))
    else
      def submit(): Unit =
        val name = nameVar.now().trim
        val uc   = ucVar.now().trim
        if name.nonEmpty && uc.nonEmpty then
          commitAndClose(ProjectService.addUnitSlot(AddUnitSlotRequest(cellClass, name, uc)))
      div(cls := "create-panel",
        field("Slot name", textInput("slot name", nameVar)),
        field("Unit class", selectOf(h.classes.unitClasses.map(_.name), ucVar)),
        submitRow("Add slot")(submit)
      )
