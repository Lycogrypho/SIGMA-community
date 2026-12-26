package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.ProjectService

import scala.concurrent.ExecutionContext.Implicits.global

/** Helpers used by more than one view.
  *
  * Extracted from `App` in SIGMA §2.13.3, ahead of the views themselves: these are
  * pure (or, for [[createEntityForm]], self-contained — it closes over nothing
  * but its own arguments), so moving them carries no risk of disturbing the
  * order in which reactive subscriptions are registered.
  *
  * Anything that reads shared state belongs in a view file instead; this object
  * deliberately does not import `AppState`.
  */
private[hmifrontend] object Shared:

  /** Mirror of `NodePaths.tagSegment`, the fold `Validate.normalizedName` (`-`, `.`, ` ` and,
    * since SIGMA F_0142, `/` → `_`), so the browser can reconstruct the OPC node-id path for a CM tag
    * without a server round-trip. The frontend cannot see `core`, hence the copy. */
  def normalizeTag(tag: String): String =
    tag.replace('-', '_').replace('.', '_').replace(' ', '_').replace('/', '_')

  /** Compact rendering of a live value: whole numbers without a decimal point. */
  def fmtLive(d: Double): String =
    if d == d.toLong.toDouble then d.toLong.toString else f"$d%.2f"

  /** The human-readable right-hand side of a condition row (1.24f2c).
    *
    * One definition: the unit's conditions table and the unit *class*'s conditions table
    * are the same table over the same node type, and this twelve-case match was written
    * out in both. A thirteenth `Condition` arm added to one copy and not the other would
    * render as an empty cell rather than failing — the quiet kind of drift.
    */
  def conditionDetail(cn: ConditionNode): String =
    def threshold = cn.thresholdLiteral.map(Doubles.render).orElse(cn.thresholdParam).getOrElse("?")
    cn.kind match
      case "Clock"          => cn.periodMs.fold("")(ms => s"period ${ms}ms")
      case "Status"         => cn.tagField.getOrElse("")
      case "OverThreshold"  => s"${cn.tagField.getOrElse("")} > $threshold"
      case "BelowThreshold" => s"${cn.tagField.getOrElse("")} < $threshold"
      case "SquareWave"     => s"period ${cn.periodMs.fold("")(_.toString)}ms dc ${cn.dutyCycle.fold("")(Doubles.render)}"
      case "PeriodicPulse"  => cn.periodMs.fold("")(ms => s"period ${ms}ms")
      case "Negate"         => s"NOT ${cn.innerRef.getOrElse("?")}"
      case "And"            => s"${cn.leftRef.getOrElse("?")} AND ${cn.rightRef.getOrElse("?")}"
      case "Or"             => s"${cn.leftRef.getOrElse("?")} OR ${cn.rightRef.getOrElse("?")}"
      case "Xor"            => s"${cn.leftRef.getOrElse("?")} XOR ${cn.rightRef.getOrElse("?")}"
      case "TimerOver"      => s"timer:${cn.timerRef.getOrElse("?")} >= $threshold"
      // SIGMA F_0101 — a fault or a lost link, which has no form of its own: its text.
      case "Expression"     => cn.expr.getOrElse("")
      case _                => ""

  /** The ▲/▼ pair for one row of an ordered list (1.24f2c).
    *
    * `index` and `total` are 1-based, matching `ConditionNode.index` and the 1-based
    * `fromIndex`/`toIndex` the reorder mutations take — so no off-by-one translation
    * happens at any call site. The button at each end is rendered disabled rather than
    * hidden, so the column does not change width from row to row.
    */
  def reorderButtons(index: Int, total: Int)(move: Int => Unit): Seq[HtmlElement] =
    Seq(
      button(cls := "btn-icon", "▲", title := "Move up",
        disabled := index <= 1, onClick --> { _ => if index > 1 then move(index - 1) }),
      button(cls := "btn-icon", "▼", title := "Move down",
        disabled := index >= total, onClick --> { _ => if index < total then move(index + 1) })
    )

  // ── editing a class through one of its instances (1.24f2) ─────────────────────

  /** Ask before a structural edit that reaches every instance of a class.
    *
    * The decision behind this (SIGMA §1.24, Q1) was *confirm once per edit, naming the instance
    * count* — rejecting silent propagation, because an edit that changes units the user is
    * not looking at is the error hardest to notice, and rejecting a forced choice between
    * "edit the class" and "fork", because the common case is deliberately editing the class
    * and a decision every time would tax it.
    *
    * Returns `true` when the edit should proceed. A class with **one** instance asks
    * nothing: there is no surprise to warn about, and a dialog on every edit of a
    * single-instance class is how a confirmation becomes something users click through
    * without reading — which would cost the warning its value in the case that matters.
    *
    * @param what   the edit, phrased for the end of "this changes …" — e.g. `"the state 'open'"`
    * @param cls    the class the edit lands on
    * @param count  how many instances it has, from `UnitClassNode`/`EmClassNode.instanceCount`
    * @param kind   `"unit"` or `"equipment module"`, for the sentence
    */
  def confirmClassEdit(what: String, cls: String, count: Int, kind: String): Boolean =
    count <= 1 || org.scalajs.dom.window.confirm(
      s"$what is defined by class '$cls'.\n\n" +
      s"This change applies to all $count ${kind}s bound to it, not just this one.\n\n" +
      "To change only this one, cancel and use Fork Class first.")

  /** [[confirmClassEdit]] for an edit addressed to equipment module `em` (a top-level id
    * or a slash path) of `unit` — the one place every view asks before an edit that the
    * server routes to an EM class (SIGMA F_0050). Silent for an inline module, and when the
    * hierarchy is not loaded, since there is then nothing to count.
    *
    * It was `EmDetail.boundOk`, private to that view, so the edits made elsewhere — the
    * add forms, the CM configuration panel — and even one row of `EmDetail` itself went
    * to the class without asking. */
  def confirmEmEdit(h: Option[HierarchyResponse], cell: String, unit: String, em: String, what: String): Boolean =
    h.forall { hier =>
      val pairs = hier.cells.find(_.name == cell).flatMap(_.units.find(_.id == unit))
        .fold(Vector.empty[(String, EmNode)])(u => allEmPairs(u.ems))
      // By path, or by bare id — `EmDetail` renders an inner module under its own id.
      val node = pairs.collectFirst { case (path, n) if path == em => n }
        .orElse(pairs.collectFirst { case (_, n) if n.id == em => n })
      node.flatMap(_.classRef).forall { cn =>
        confirmClassEdit(what, cn,
          hier.classes.emClasses.find(_.name == cn).map(_.instanceCount).getOrElse(1),
          "equipment module")
      }
    }

  /** [[confirmClassEdit]] for a structural edit addressed to `unit` — a phase, a slot, a
    * timer, a phase parameter, a transition, a condition, an EM slot — which the server
    * routes to the unit's class when it has one (SIGMA F_0054). Silent for a standalone unit,
    * and when the hierarchy is not loaded.
    *
    * It was `UnitDetail.boundOk`, which only the phase tabs called: everything inside a
    * phase, the condition table and the unit-level add forms reached the class without
    * asking — the gap SIGMA F_0050 closed for equipment modules. */
  def confirmUnitEdit(h: Option[HierarchyResponse], cell: String, unit: String, what: String): Boolean =
    h.forall { hier =>
      hier.cells.find(_.name == cell).flatMap(_.units.find(_.id == unit)).flatMap(_.classRef).forall { cn =>
        confirmClassEdit(what, cn,
          hier.classes.unitClasses.find(_.name == cn).map(_.instanceCount).getOrElse(1), "unit")
      }
    }

  /** Which controller `cell` — or its `unit`, when given — runs on (SIGMA F_0048): the project's
    * controllers, after `inherited`, the label of what runs it when none is chosen. Absent
    * while the project declares none, as there is nothing to choose. */
  def controllerPicker(
      h: HierarchyResponse, cell: String, unit: Option[String], current: Option[String], inherited: String
  ): Option[HtmlElement] =
    val names = h.controllers.map(_.name)
    Option.when(names.nonEmpty)(
      span(cls := "controller-picker",
        span(cls := "label", "Runs on"),
        select(cls := "form-input",
          option(value := "", selected := current.isEmpty, inherited) +:
            names.map(n => option(value := n, selected := current.contains(n), n)),
          onChange.mapToValue --> { v =>
            it.grypho.scala.sigma.hmifrontend.AppState.commit(
              ProjectService.assignController(AssignControllerRequest(cell, unit, Option(v).filter(_.nonEmpty))))
          })))

  /** Unit `unit` of `cell`'s root in the simulation's OPC UA address space,
    * `<controller>/<cell>/<unit>` (SIGMA F_0048) — read from the hierarchy, which the server fills
    * from the one definition (`NodePaths`), rather than rebuilt here: the copy the SCADA
    * exports kept had lost the unit segment (SIGMA F_0058). Empty when the unit is not in `h`. */
  def nodeRoot(h: Option[HierarchyResponse], cell: String, unit: String): String =
    h.flatMap(_.cells.find(_.name == cell)).flatMap(_.units.find(_.id == unit)).fold("")(_.nodePath)

  // ── EM tree helpers (M26) ──────────────────────────────────────────────────────

  /** Depth-first flattening of an EmNode tree, yielding (slash-path, node) pairs.
    * Top-level EM "arbiter" → ("arbiter", node).  Inner "pump01" → ("arbiter/pump01", node).
    *
    * Delegates to `hmi-core` since M33.1, which needed the same walk for the
    * design-time query and is the more natural home: it is a fact about the model,
    * not about the views. */
  def allEmPairs(ems: Vector[EmNode], prefix: String = ""): Vector[(String, EmNode)] =
    DesignTimeState.flattenEms(ems, prefix)

  // `findEmByPath` lived here until M29.2. It resolved a slash-path EmRef back to
  // its node, which only the old add-a-row phase forms needed: they started from a
  // path the user had picked in a dropdown. The pre-populated tables walk the EM
  // tree with `allEmPairs` instead, so they hold the node already and the lookup
  // had no callers left. Recoverable from git history if a path-first view returns.

  /** A grammar cell read back: the action, its value (a literal or a parameter) and, for an AO
    * handed to an advanced controller (SIGMA F_0096), the controller and its output, the value then
    * being what the AO takes while the controller is inactive. */
  final case class GrammarCell(
      action: String, valueKind: Option[String] = None, valueParam: Option[String] = None,
      valueLiteral: Option[Double] = None, controller: Option[String] = None, controllerOutput: Option[String] = None
  )

  /** `action`, `action=value`, or `action=<controller>.<output> else value` (SIGMA F_0096): an
    * output's alias holds no dot, so the last one before `else` splits the two. */
  def parseGrammarCell(text: String): GrammarCell =
    val parts  = text.split("=", 2)
    val action = parts(0).trim
    def value(v: String) = v.toDoubleOption match
      case Some(d) => GrammarCell(action, Some("literal"), None, Some(d))
      case None    => GrammarCell(action, Some("param"), Some(v), None)
    if parts.length == 1 then GrammarCell(action)
    else
      val vStr = parts(1).trim
      vStr.split("\\s+else\\s+", 2) match
        case Array(handed, otherwise) if handed.contains('.') =>
          val dot = handed.lastIndexOf('.')
          value(otherwise.trim).copy(controller = Some(handed.take(dot).trim), controllerOutput = Some(handed.drop(dot + 1).trim))
        case _ => value(vStr)

  /** The text a grammar cell shows for `c`, which [[parseGrammarCell]] reads back. */
  def grammarCellText(c: CommandNode): String =
    val value = (c.valueKind, c.valueParam, c.valueLiteral) match
      case (Some("literal"), _, Some(l)) => Some(Doubles.render(l))
      case (Some("param"), Some(p), _)   => Some(p)
      case _                             => None
    (c.controller, value) match
      case (Some(ac), Some(v)) => s"${c.action}=$ac.${c.controllerOutput.getOrElse("")} else $v"
      case (_, Some(v))        => s"${c.action}=$v"
      case _                   => c.action

  // ── inline create form (SIGMA §2.10) ─────────────────────────────────────────────────

  /** Inline "create a cell / unit / EM" form, optionally instantiating from a class.
    *
    * The class `select` carries an explicit "(no …)" first entry so a plain
    * create and an instantiate-from-class are one choice rather than two
    * prompts.  The role input appears only for a plain create, because a
    * class-bound element takes its role from the class.
    *
    * @param onCreate (id, chosen class or None for a plain create, role)
    */
  def createEntityForm(
      idPlaceholder: String,
      idDefault:     String,
      classes:       Vector[String],
      classNoun:     String,
      onCreate:      (String, Option[String], String) => Unit,
      onCancel:      () => Unit
  ): HtmlElement =
    val idVar    = Var(idDefault)
    val roleVar  = Var("")
    val classVar = Var("")            // "" = no class → plain create
    def submit(): Unit =
      val id = idVar.now().trim
      if id.nonEmpty then
        val chosen = classVar.now().trim
        onCreate(id, Option.when(chosen.nonEmpty)(chosen), roleVar.now().trim)
    div(cls := "create-form",
      input(cls := "create-id", typ := "text", placeholder := idPlaceholder,
        defaultValue := idDefault,
        onInput.mapToValue --> idVar.writer,
        onKeyDown --> { e => if e.key == "Enter" then submit() }
      ),
      if classes.isEmpty then span()
      else select(cls := "create-class",
        onChange.mapToValue --> classVar.writer,
        option(value := "", s"(no $classNoun)") +: classes.map(n => option(value := n, s"from $n"))
      ),
      child <-- classVar.signal.map { chosen =>
        if chosen.isEmpty then
          input(cls := "create-role", typ := "text", placeholder := "role",
            onInput.mapToValue --> roleVar.writer,
            onKeyDown --> { e => if e.key == "Enter" then submit() }
          )
        else span(cls := "create-note", s"role and structure come from '$chosen'")
      },
      button(cls := "btn btn-add", "Create", onClick --> { _ => submit() }),
      button(cls := "btn btn-sm", "Cancel", onClick --> { _ => onCancel() })
    )
