package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmicore.*
import it.grypho.scala.sigma.hmifrontend.*
import it.grypho.scala.sigma.hmifrontend.AppState.*

import scala.concurrent.ExecutionContext.Implicits.global

/** The right-hand inspector column (M30.4).
  *
  * The directive was that detail panels open *beside* their table rather
  * than inside it. The defect being fixed is positional, not decorative: the CM
  * config panel used to render between the CM table and everything after it, so
  * opening one pushed the rest of the workspace down by the panel's height and
  * the reader lost their place — and closing it moved everything back.
  *
  * The column is always present, so opening and closing an inspector never
  * changes the workspace's width either. An empty inspector shows a hint rather
  * than collapsing, for the same reason: a layout that reflows on selection is
  * the thing being removed.
  */
private[hmifrontend] object InspectorPanel:

  def render: HtmlElement =
    div(cls := "inspector",
      child <-- inspectorVar.signal.combineWith(hierVar.signal).map {
        case (_, None)                             => empty
        case (Inspector.Empty, _)                  => empty
        case (Inspector.Cm(c, u, e, tag), Some(h)) => cmConfig(c, u, e, tag, h)

        // Create-forms (M30.6). Each needs a title and its own model context; a
        // form whose context has gone — the EM deleted while its form is open —
        // falls through to `gone` rather than posting into nothing.
        case (Inspector.NewCm(c, u, e), Some(h)) =>
          framed("New control module", s"$e", CreateForms.newCm(c, u, e))
        case (Inspector.NewParam(c, u, e), Some(h)) =>
          framed("New parameter", s"$e", CreateForms.newParam(c, u, e))
        case (Inspector.NewInnerEm(c, u, e), Some(h)) =>
          framed("New inner EM", s"$e", CreateForms.newInnerEm(c, u, e))
        case (Inspector.NewEm(c, u), Some(h)) =>
          framed("New equipment module", u, CreateForms.newEm(c, u, h))
        case (Inspector.NewCondition(c, u), Some(h)) =>
          unitOf(c, u, h) match
            case Some(un) => framed("New condition", u, CreateForms.newCondition(c, u, un))
            case None     => gone(u)
        case (Inspector.EditCondition(c, u, n), Some(h)) =>
          unitOf(c, u, h).flatMap(un => un.conditions.find(_.name == n).map(un -> _)) match
            case Some((un, cn)) => framed("Edit condition", s"$u · $n", CreateForms.editCondition(c, u, un, cn))
            case None           => gone(n)
        case (Inspector.NewTimer(c, u, ph), Some(h)) =>
          framed("New timer", s"$u · $ph", CreateForms.newTimer(c, u, ph))
        case (Inspector.NewPhaseParam(c, u, ph), Some(h)) =>
          framed("New phase parameter", s"$u · $ph", CreateForms.newPhaseParam(c, u, ph))
        case (Inspector.NewTransition(c, u, ph, st), Some(h)) =>
          unitOf(c, u, h) match
            case Some(un) => framed("New transition", s"$ph / $st", CreateForms.newTransition(c, u, ph, st, un))
            case None     => gone(u)
        case (Inspector.NewClassCondition(uc), Some(h)) =>
          h.classes.unitClasses.find(_.name == uc) match
            case Some(node) => framed("New condition", uc, CreateForms.newClassCondition(uc, node))
            case None       => gone(uc)
        case (Inspector.EditClassCondition(uc, n), Some(h)) =>
          h.classes.unitClasses.find(_.name == uc).flatMap(node => node.conditions.find(_.name == n).map(node -> _)) match
            case Some((node, cn)) => framed("Edit condition", s"$uc · $n", CreateForms.editClassCondition(uc, node, cn))
            case None             => gone(n)
        case (Inspector.NewClassEmSlot(uc), Some(h)) =>
          framed("New EM slot", uc, CreateForms.newClassEmSlot(uc, h))
        case (Inspector.NewCellClassUnitSlot(cc), Some(h)) =>
          framed("New unit slot", cc, CreateForms.newCellClassUnitSlot(cc, h))

        // SIGMA F_0056 — controllers and interfaces.
        case (Inspector.Controller(n), Some(h)) =>
          h.controllers.find(_.name == n) match
            case Some(c) => framed("Controller", n, InterfaceViews.controller(c, h))
            case None    => gone(n)
        case (Inspector.Interface(n), Some(h)) =>
          h.interfaces.find(_.name == n) match
            case Some(i) => framed("Interface", n, InterfaceViews.interface(Some(i), h))
            case None    => gone(n)
        case (Inspector.NewInterface, Some(h)) =>
          framed("New interface", "between controllers", InterfaceViews.interface(None, h))
        // SIGMA F_0062 — a unit class's interfaces, and an instance's wiring of one.
        case (Inspector.ClassInterface(uc, n), Some(h)) =>
          h.classes.unitClasses.find(_.name == uc).flatMap(node => node.interfaces.find(_.name == n).map(node -> _)) match
            case Some((node, ci)) => framed("Class interface", s"$uc · $n", InterfaceViews.classInterface(node, Some(ci), h))
            case None             => gone(n)
        case (Inspector.NewClassInterface(uc), Some(h)) =>
          h.classes.unitClasses.find(_.name == uc) match
            case Some(node) => framed("New class interface", uc, InterfaceViews.classInterface(node, None, h))
            case None       => gone(uc)
        // SIGMA F_0063 — interfaces to devices.
        case (Inspector.DeviceInterface(n), Some(h)) =>
          h.deviceInterfaces.find(_.name == n) match
            case Some(d) => framed("Device interface", n, InterfaceViews.device(Some(d), h))
            case None    => gone(n)
        case (Inspector.NewDeviceInterface, Some(h)) =>
          framed("New device interface", "to a device outside the project", InterfaceViews.device(None, h))
        case (Inspector.InterfaceWiring(c, u, n), Some(h)) =>
          unitOf(c, u, h) match
            case Some(un) => framed("Interface wiring", s"$u · $n", InterfaceViews.wiring(c, un, n, h))
            case None     => gone(u)
      }
    )

  private def empty: HtmlElement =
    div(cls := "inspector-empty",
      p("Nothing selected."),
      p(cls := "create-note", "Open a control module's ⚙, or a section's ＋, to work on it here.")
    )

  private def unitOf(cell: String, unit: String, h: HierarchyResponse): Option[UnitNode] =
    h.cells.find(_.name == cell).flatMap(_.units.find(_.id == unit))

  /** A create-form under its own header, so every inspector body looks the same
    * and closes the same way. */
  private def framed(heading: String, subtitle: String, body: HtmlElement): HtmlElement =
    div(header(heading, subtitle), body)

  private def gone(what: String): HtmlElement =
    div(
      header(what, "no longer available"),
      p(cls := "empty-msg", "What this form was for has been removed.")
    )

  // `heading`, not `title`: `title` is Laminar's HTML attribute, and a parameter
  // of that name shadows it for the whole method body.
  private def header(heading: String, subtitle: String): HtmlElement =
    div(cls := "inspector-head",
      div(
        div(cls := "inspector-title", heading),
        div(cls := "inspector-sub", subtitle)
      ),
      button(cls := "btn-icon", "✕",
        title := "Close inspector",
        onClick --> { _ => inspectorVar.set(Inspector.Empty) }
      )
    )

  /** CM configuration parameters (M25.6, rehomed here by M30.5). */
  private def cmConfig(cellName: String, unitId: String, emId: String, tag: String,
                       h: HierarchyResponse): HtmlElement =
    // SIGMA F_0050 — a CM's configuration on a bound module is its class's; ask as EmDetail does.
    def configOk(): Boolean = Shared.confirmEmEdit(Some(h), cellName, unitId, emId, s"The configuration of '$tag'")
    // SIGMA F_0055 — by path: an inner module's CM was looked for among the top-level modules
    // and always reported gone.
    val cmOpt = h.cells.find(_.name == cellName)
      .flatMap(_.units.find(_.id == unitId))
      .flatMap(u => Shared.allEmPairs(u.ems).collectFirst { case (path, n) if path == emId => n })
      .flatMap(_.cms.find(cm => cm.tags.contains(tag) && cm.configurable))

    cmOpt match
      // The CM can vanish under the inspector — deleted, or its EM renamed — and
      // a stale panel editing a tag that no longer exists would post mutations
      // that fail. Say so instead.
      case None =>
        div(
          header(tag, s"$emId — no longer available"),
          p(cls := "empty-msg", "This control module is gone, or has no configuration.")
        )
      case Some(cm) =>
        div(
          header(tag, s"$emId · ${cm.kind}"),
          // SIGMA F_0095 — a CM_AC's configuration, edited as one draft.
          cm.ac.map(a => AcEditor.render(cellName, unitId, emId, tag, a, h, () => configOk())),
          Option.when(cm.configText.nonEmpty)(textConfig(cellName, unitId, emId, tag, cm.configText, () => configOk())),
          Option.when(cm.configSchema.nonEmpty)(table(cls := "config-table",
            thead(tr(th("Parameter"), th("Type"), th("Value"), th("Default"), th(""))),
            tbody(
              cm.configSchema.map { field =>
                val isModified = field.current != field.default
                tr(
                  cls := (if isModified then "config-row config-modified" else "config-row"),
                  td(field.name),
                  td(cls := "config-type", field.plcType),
                  td(
                    if field.plcType == "Bool" then
                      input(
                        typ := "checkbox",
                        checked := field.current != 0.0,
                        inContext { el =>
                          onChange.mapToChecked --> { checked =>
                            // SIGMA F_0050 — on a bound module this is the class's configuration;
                            // a declined change puts the box back.
                            if configOk() then
                              commit(ProjectService.setCmConfigParam(
                                SetCmConfigParamRequest(cellName, unitId, emId, tag, field.name,
                                  if checked then 1.0 else 0.0)
                              ))
                            else el.ref.checked = !checked
                          }
                        }
                      )
                    else
                      val shown    = Doubles.render(field.current)
                      val inputVar = Var(shown)
                      input(
                        typ := "number", cls := "config-num-input", stepAttr := "any",
                        defaultValue := shown,
                        onInput.mapToValue --> inputVar.writer,
                        inContext { el =>
                          onBlur --> { _ =>
                            inputVar.now().toDoubleOption.filter(_ != field.current).foreach { v =>
                              if configOk() then
                                commit(ProjectService.setCmConfigParam(
                                  SetCmConfigParamRequest(cellName, unitId, emId, tag, field.name, v)
                                ))
                              else
                                el.ref.value = shown
                                inputVar.set(shown)
                            }
                          }
                        }
                      )
                  ),
                  td(cls := "config-default",
                    if field.plcType == "Bool" then (if field.default != 0.0 then "TRUE" else "FALSE")
                    else Doubles.render(field.default)
                  ),
                  td(
                    if isModified then
                      button(cls := "btn-icon", title := "Reset to default", "↺",
                        onClick --> { _ =>
                          if configOk() then
                            commit(ProjectService.removeCmConfigParam(
                              RemoveCmConfigParamRequest(cellName, unitId, emId, tag, field.name)
                            ))
                        }
                      )
                    else span()
                  )
                )
              }
            )
          ))
        )

  /** A module's text configuration (SIGMA F_0010): each field a choice among the names it may hold,
    * so the panel cannot post a reference validation would refuse. A name no longer among them
    * stays shown, so a dangling reference is visible; an optional field can be cleared. */
  private def textConfig(cellName: String, unitId: String, emId: String, tag: String,
                         fields: Vector[CmTextFieldNode], configOk: () => Boolean): HtmlElement =
    table(cls := "config-table config-text-table",
      thead(tr(th("Reference"), th("Names"), th(""))),
      tbody(
        fields.map { field =>
          val current = field.current.getOrElse("")
          val blank   = Option.when(!field.required || current.isEmpty)("").toVector
          val choices = (blank ++ Option.when(current.nonEmpty && !field.options.contains(current))(current) ++ field.options).distinct
          tr(cls := "config-row",
            td(field.name),
            td(
              select(cls := "config-text-input",
                choices.map(o => option(value := o, selected := o == current, if o.isEmpty then "—" else o)),
                inContext { el => onChange.mapToValue --> { v =>
                  if v != current then
                    if !configOk() then el.ref.value = current
                    else if v.isEmpty then
                      commit(ProjectService.removeCmConfigText(RemoveCmConfigTextRequest(cellName, unitId, emId, tag, field.name)))
                    else
                      commit(ProjectService.setCmConfigText(SetCmConfigTextRequest(cellName, unitId, emId, tag, field.name, v)))
                }}
              )
            ),
            td(cls := "config-type", if field.required then "required" else "")
          )
        }
      )
    )
