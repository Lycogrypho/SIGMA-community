package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.*
import it.grypho.scala.sigma.hmifrontend.AppState.*

import scala.concurrent.ExecutionContext.Implicits.global

/** A `CM_AC`'s configuration in the inspector (SIGMA F_0095): its kind, ACA and sample time, then its
  * inputs, controlled variables, outputs and engineered parameters, each a card of labelled
  * fields — the column is too narrow for a table nine values wide.
  *
  * The whole configuration is one draft, saved at once: a controller is valid or not as a
  * whole (an output's learn band against its range, a CV's terms against the inputs), so an
  * edit posted field by field would be refused half-way. The server's gate judges the save and
  * names every fault; the editor refuses only what it cannot send — a number that does not
  * parse, a CV's terms that do not read. The identity is shown, never edited.
  *
  * The contract's capacity, roles and kinds come with the hierarchy (`acContract`), read by the
  * server from AIACE's contract files, so the editor keeps no copy of them. The kind is picked
  * among AIACE's, which sets its version; a parameter's name is picked among the kind's
  * engineered and tuned parameters, a member's named for each CV or output (SIGMA F_0095 step 1). */
private[hmifrontend] object AcEditor:

  def render(
      cell: String, unit: String, em: String, tag: String, ac: AcConfigNode, h: HierarchyResponse,
      configOk: () => Boolean
  ): HtmlElement =
    val draft    = Var(ac)
    // Bumped when a card is added or removed, or the draft reverted: a field's typing updates
    // the draft without re-rendering, which would take the caret away.
    val shape    = Var(0)
    val problems = Var(Map.empty[String, String])
    val ctx      = Ctx(draft, problems, h.acContract, modulesOf(h, cell, unit, "AI"), modulesOf(h, cell, unit, "AO"),
      (h.acas.map(_.name) :+ ac.aca).filter(_.nonEmpty).distinct)
    def bump(f: AcConfigNode => AcConfigNode): Unit = { draft.update(f); shape.update(_ + 1) }
    def save(): Unit =
      problems.now().values.headOption match
        case Some(p) => errorVar.set(Some(p))
        case None =>
          if configOk() then
            commit(ProjectService.setAdvancedController(SetAdvancedControllerRequest(cell, unit, em, tag, draft.now())))
    div(cls := "ac-editor",
      div(cls := "ac-identity", title := "Kept by every edit, rename and move; a copy gets a new one",
        s"Identity ${ac.identity}"),
      child <-- shape.signal.map(_ => body(ctx, bump)),
      div(cls := "form-actions",
        button(cls := "btn btn-add", "Save", onClick --> { _ => save() }),
        button(cls := "btn btn-sm", "Revert", onClick --> { _ =>
          draft.set(ac); problems.set(Map.empty); shape.update(_ + 1)
        })
      )
    )

  /** What every field writes to and offers. */
  private final case class Ctx(
      draft: Var[AcConfigNode], problems: Var[Map[String, String]], contract: AcContractNode,
      ais: Vector[String], aos: Vector[String], acas: Vector[String]
  )

  /** The first tag of each module of `kind` in the unit. */
  private def modulesOf(h: HierarchyResponse, cell: String, unit: String, kind: String): Vector[String] =
    h.cells.find(_.name == cell).flatMap(_.units.find(_.id == unit))
      .fold(Vector.empty[String])(u => Shared.allEmPairs(u.ems).flatMap(_._2.cms).filter(_.kind == kind).flatMap(_.tags.headOption))

  private def body(ctx: Ctx, bump: (AcConfigNode => AcConfigNode) => Unit): HtmlElement =
    val c   = ctx.draft.now()
    val cap = ctx.contract.capacity
    def set(f: AcConfigNode => AcConfigNode): Unit = ctx.draft.update(f)
    val kind = ctx.contract.kinds.find(_.id == c.kind)
    // The kind's configurable parameters by concrete name — engineered ones and tuned ones'
    // starting values, never a learnt one — a member's once per CV or output.
    val params: Vector[(String, AcParamSpecNode)] = kind.toVector.flatMap(_.parameters).filter(_.paramClass != "learnt")
      .flatMap(p => p.scope match
        case "cv" => c.cvs.map(cv => p.name.replace("<cv>", cv.alias) -> p)
        case "mv" => c.outputs.map(o => p.name.replace("<mv>", o.alias) -> p)
        case _    => Vector(p.name -> p))
    div(
      div(cls := "ac-member",
        // SIGMA F_0160 step 5a — with no contract the server sends no kind, and the kind is free text.
        fieldLabel("Kind"), if ctx.contract.kinds.isEmpty then textField(c.kind)(v => set(_.copy(kind = v.trim)))
        else choiceField((ctx.contract.kinds.map(_.id) :+ c.kind).filter(_.nonEmpty).distinct, c.kind)(v =>
          bump(x => x.copy(kind = v, kindVersion = ctx.contract.kinds.find(_.id == v).fold(x.kindVersion)(_.version)))),
        fieldLabel("Kind version"), intField(ctx, "kindVersion", c.kindVersion)(v => set(_.copy(kindVersion = v))),
        fieldLabel("ACA"), choiceField(ctx.acas, c.aca)(v => set(_.copy(aca = v))),
        fieldLabel("Sample time (s)"), numField(ctx, "ts", c.ts)(v => set(_.copy(ts = v))),
        // SIGMA F_0158 - the hypothesis, where the kind takes one (or one is set, so it can be cleared).
        Option.when(kind.exists(_.hypothesis != "none") || c.hypothesis.isDefined)(Seq[Modifier[HtmlElement]](
          fieldLabel(s"Hypothesis (${kind.fold("none")(_.hypothesis)}): a file beside the ACA's configuration"),
          textField(c.hypothesis.getOrElse(""))(v => set(_.copy(hypothesis = Option(v.trim).filter(_.nonEmpty))))
        )).toSeq.flatten
      ),
      group(s"Inputs (${c.inputs.size}/$cap)", c.inputs.size < cap, "input",
        bump(x => x.copy(inputs = x.inputs :+ AcInputNode("", ctx.ais.headOption.getOrElse(""))))),
      c.inputs.zipWithIndex.map { (in, i) =>
        def upd(f: AcInputNode => AcInputNode) = set(x => x.copy(inputs = x.inputs.updated(i, f(x.inputs(i)))))
        card(s"input $i", bump(x => x.copy(inputs = x.inputs.patch(i, Nil, 1))))(
          fieldLabel("Alias"), textField(in.alias)(v => upd(_.copy(alias = v))),
          fieldLabel("Reads"), choiceField((ctx.ais :+ in.source).filter(_.nonEmpty).distinct, in.source)(v => upd(_.copy(source = v))),
          fieldLabel("Unit"), textField(in.unit)(v => upd(_.copy(unit = v))),
          fieldLabel("Role"), choiceField(ctx.contract.inputRoles, in.role)(v => upd(_.copy(role = v))),
          fieldLabel("Range from"), numField(ctx, s"input $i lo", in.range.lo)(v => upd(x => x.copy(range = x.range.copy(lo = v)))),
          fieldLabel("Range to"), numField(ctx, s"input $i hi", in.range.hi)(v => upd(x => x.copy(range = x.range.copy(hi = v))))
        )
      },
      group(s"Controlled variables (${c.cvs.size}/$cap)", c.cvs.size < cap, "CV",
        bump(x => x.copy(cvs = x.cvs :+ AcCvNode("")))),
      c.cvs.zipWithIndex.map { (cv, i) =>
        def upd(f: AcCvNode => AcCvNode) = set(x => x.copy(cvs = x.cvs.updated(i, f(x.cvs(i)))))
        card(s"CV $i", bump(x => x.copy(cvs = x.cvs.patch(i, Nil, 1))))(
          fieldLabel("Alias"), textField(cv.alias)(v => upd(_.copy(alias = v))),
          fieldLabel("Unit"), textField(cv.unit)(v => upd(_.copy(unit = v))),
          fieldLabel("Role"), choiceField(ctx.contract.cvRoles, cv.role)(v => upd(_.copy(role = v))),
          fieldLabel("Combines"), terms(ctx, s"CV $i terms", cv.terms)(v => upd(_.copy(terms = v))),
          fieldLabel("Range from"), numField(ctx, s"CV $i lo", cv.range.lo)(v => upd(x => x.copy(range = x.range.copy(lo = v)))),
          fieldLabel("Range to"), numField(ctx, s"CV $i hi", cv.range.hi)(v => upd(x => x.copy(range = x.range.copy(hi = v)))),
          fieldLabel("Learning limit, lower"), optNum(ctx, s"CV $i lower learning limit", cv.learnLower)(v => upd(_.copy(learnLower = v))),
          fieldLabel("Learning limit, upper"), optNum(ctx, s"CV $i upper learning limit", cv.learnUpper)(v => upd(_.copy(learnUpper = v)))
        )
      },
      group(s"Outputs (${c.outputs.size}/$cap)", c.outputs.size < cap, "output",
        bump(x => x.copy(outputs = x.outputs :+ AcOutputNode("", ctx.aos.headOption.getOrElse(""))))),
      c.outputs.zipWithIndex.map { (out, i) =>
        def upd(f: AcOutputNode => AcOutputNode) = set(x => x.copy(outputs = x.outputs.updated(i, f(x.outputs(i)))))
        card(s"output $i", bump(x => x.copy(outputs = x.outputs.patch(i, Nil, 1))))(
          fieldLabel("Alias"), textField(out.alias)(v => upd(_.copy(alias = v))),
          fieldLabel("Drives"), choiceField((ctx.aos :+ out.target).filter(_.nonEmpty).distinct, out.target)(v => upd(_.copy(target = v))),
          fieldLabel("Unit"), textField(out.unit)(v => upd(_.copy(unit = v))),
          fieldLabel("Range from"), numField(ctx, s"output $i lo", out.range.lo)(v => upd(x => x.copy(range = x.range.copy(lo = v)))),
          fieldLabel("Range to"), numField(ctx, s"output $i hi", out.range.hi)(v => upd(x => x.copy(range = x.range.copy(hi = v)))),
          fieldLabel("Rate (/s)"), numField(ctx, s"output $i rate", out.rate)(v => upd(_.copy(rate = v))),
          fieldLabel("Learn band from"), numField(ctx, s"output $i learn lo", out.learnBand.lo)(v =>
            upd(x => x.copy(learnBand = x.learnBand.copy(lo = v)))),
          fieldLabel("Learn band to"), numField(ctx, s"output $i learn hi", out.learnBand.hi)(v =>
            upd(x => x.copy(learnBand = x.learnBand.copy(hi = v)))),
          fieldLabel("Dead-band"), numField(ctx, s"output $i dead-band", out.deadBand)(v => upd(_.copy(deadBand = v)))
        )
      },
      group(s"Parameters (${c.parameters.size})", true, "parameter",
        bump(x => x.copy(parameters = x.parameters :+
          AcParamNode(params.map(_._1).find(n => !x.parameters.exists(_.name == n)).getOrElse(""), text = Some(""))))),
      c.parameters.zipWithIndex.map { (pm, i) =>
        def upd(f: AcParamNode => AcParamNode) = set(x => x.copy(parameters = x.parameters.updated(i, f(x.parameters(i)))))
        val spec = params.find(_._1 == pm.name).map(_._2)
        card(s"parameter $i", bump(x => x.copy(parameters = x.parameters.patch(i, Nil, 1))))(
          fieldLabel("Name"), choiceField((params.map(_._1) :+ pm.name).filter(_.nonEmpty).distinct, pm.name)(v =>
            bump(x => x.copy(parameters = x.parameters.updated(i, x.parameters(i).copy(name = v))))),
          fieldLabel("Value"), input(cls := "form-input", typ := "text",
            defaultValue := pm.number.map(Doubles.render).orElse(pm.text).getOrElse(""),
            placeholder := spec.fold("")(hint), title := spec.fold("")(_.description),
            // A value that reads as a number is one; anything else is a text (AcValue).
            onInput.mapToValue --> { v =>
              upd(_.copy(number = v.trim.toDoubleOption, text = Option.when(v.trim.toDoubleOption.isEmpty)(v)))
            })
        )
      }
    )

  /** What a parameter takes, shown in its empty value field: `a | b | c`, `0..200`, `0 or 1`. */
  private def hint(p: AcParamSpecNode): String =
    val takes = p.paramType match
      case "choice" => if p.options.nonEmpty then p.options.mkString(" | ") else p.note
      case "flag"   => "0 or 1"
      case _        => s"${p.min.fold("")(Doubles.render)}..${p.max.fold("")(Doubles.render)}"
    if p.default.isEmpty then takes else s"$takes (default ${p.default})"

  private def fieldLabel(caption: String): HtmlElement = span(cls := "form-label", caption)

  private def group(heading: String, canAdd: Boolean, noun: String, add: => Unit): HtmlElement =
    div(cls := "ac-section", span(heading),
      Option.when(canAdd)(button(cls := "btn-icon", "+", title := s"Add $noun", onClick --> { _ => add })))

  private def card(what: String, remove: => Unit)(fields: HtmlElement*): HtmlElement =
    div(cls := "ac-member",
      fields,
      span(), button(cls := "btn-icon btn-del ac-remove", "✕", title := s"Remove $what", onClick --> { _ => remove }))

  private def textField(current: String)(onSet: String => Unit): HtmlElement =
    input(cls := "form-input", typ := "text", defaultValue := current, onInput.mapToValue --> { v => onSet(v) })

  private def choiceField(options: Vector[String], current: String)(onSet: String => Unit): HtmlElement =
    select(cls := "form-input", onChange.mapToValue --> { v => onSet(v) },
      options.map(o => option(value := o, selected := (o == current), o)))

  /** A number field; while it does not parse, `key` names it among the problems Save reports. */
  private def numField(ctx: Ctx, key: String, current: Double)(onSet: Double => Unit): HtmlElement =
    parsed(ctx, key, Doubles.render(current))(_.toDoubleOption.map(onSet))

  private def intField(ctx: Ctx, key: String, current: Int)(onSet: Int => Unit): HtmlElement =
    parsed(ctx, key, current.toString)(_.toIntOption.map(onSet))

  /** Blank is none. */
  private def optNum(ctx: Ctx, key: String, current: Option[Double])(onSet: Option[Double] => Unit): HtmlElement =
    parsed(ctx, key, current.fold("")(Doubles.render))(s =>
      if s.isEmpty then Some(onSet(None)) else s.toDoubleOption.map(v => onSet(Some(v))))

  /** `PT1=1, PT2=-1`: each input alias with its coefficient. */
  private def terms(ctx: Ctx, key: String, current: Map[String, Double])(onSet: Map[String, Double] => Unit): HtmlElement =
    val shown = current.toVector.sortBy(_._1).map((a, k) => s"$a=${Doubles.render(k)}").mkString(", ")
    parsed(ctx, key, shown, "PT1=1, PT2=-1") { s =>
      val pairs = s.split(',').toVector.map(_.trim).filter(_.nonEmpty).map(_.split('=').map(_.trim))
      Option.when(pairs.forall(p => p.length == 2 && p(0).nonEmpty && p(1).toDoubleOption.isDefined))(
        onSet(pairs.map(p => p(0) -> p(1).toDouble).toMap))
    }

  /** A text field `read` turns into an edit, or `None` when it cannot. */
  private def parsed(ctx: Ctx, key: String, shown: String, hint: String = "")(read: String => Option[Unit]): HtmlElement =
    input(cls := "form-input", typ := "text", defaultValue := shown, placeholder := hint,
      onInput.mapToValue --> { v =>
        read(v.trim) match
          case Some(_) => ctx.problems.update(_ - key)
          case None    => ctx.problems.update(_ + (key -> s"$key: '$v' does not read"))
      })
