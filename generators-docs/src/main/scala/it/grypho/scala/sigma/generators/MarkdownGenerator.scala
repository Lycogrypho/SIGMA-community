package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

/** Generates one Markdown file per [[it.grypho.scala.sigma.core.behavior.ProcessCell ProcessCell]].
  *
  * Output path: `docs/{cellName}.md`
  *
  * Each file covers, in order:
  *   - cell overview (name / role / version metadata)
  *   - `PlatformConfig` table when present in the project
  *   - per-unit: condition catalog, per-EM detail, phases
  *
  * Every text of the model goes through `cell`, in a heading as in a table (F_0019).
  */
object MarkdownGenerator extends Generator:

  import GeneratedText.mdCell as cell

  def generate(project: SigmaProject): Vector[GeneratedFile] =
    project.cells.map(c => generateCell(c, project))

  // ── Cell ─────────────────────────────────────────────────────────────────

  private def generateCell(c: ProcessCell, project: SigmaProject): GeneratedFile =
    val sb = StringBuilder()
    sb ++= s"# ${cell(c.name)} — ${cell(c.role)}\n\n"
    sb ++= s"**Format version**: ${project.sigmaFormatVersion}  \n"
    sb ++= s"**SIGMA version**: ${cell(project.sigmaVersion)}\n\n"
    project.platform.foreach(p => sb ++= platformSection(p))
    c.units.foreach(u => sb ++= unitSection(u))
    GeneratedFile(s"docs/${c.name}.md", sb.toString)

  // ── Platform ──────────────────────────────────────────────────────────────

  private def platformSection(p: PlatformConfig): String =
    val sb = StringBuilder()
    sb ++= "## Platform\n\n"
    sb ++= "| Target | Brand | Address |\n"
    sb ++= "|--------|-------|--------|\n"
    sb ++= p.plc.fold("| PLC | — | — |\n") { c =>
      s"| PLC | ${cell(c.brand)} | ${cell(c.address)} |\n"
    }
    sb ++= p.scada.fold("| SCADA | — | — |\n") { c =>
      s"| SCADA | ${cell(c.brand)} | — |\n"
    }
    sb ++= p.opc.fold("| OPC | — | — |\n") { c =>
      s"| OPC | ${cell(c.brand)} | — |\n"
    }
    sb ++= "\n"
    sb.toString

  // ── Unit ─────────────────────────────────────────────────────────────────

  private def unitSection(u: ProcessUnit): String =
    val sb = StringBuilder()
    sb ++= s"## Unit: ${cell(u.id)} — ${cell(u.role)}\n\n"
    sb ++= conditionCatalogSection(u.conditions)
    u.equipmentModules.foreach(em => sb ++= emSection(em))
    sb ++= phasesSection(u.phases)
    sb.toString

  // ── Condition catalog ─────────────────────────────────────────────────────

  private def conditionCatalogSection(catalog: ConditionCatalog): String =
    val sb = StringBuilder()
    sb ++= "### Condition Catalog\n\n"
    if catalog.byName.isEmpty then
      sb ++= "_No conditions defined._\n\n"
    else
      sb ++= "| Name | Kind | Tag | Threshold |\n"
      sb ++= "|------|------|-----|-----------|\n"
      catalog.byName.toList.sortBy(_._1).foreach { (name, cond) =>
        sb ++= conditionRow(name, cond)
      }
      sb ++= "\n"
    sb.toString

  /** A leaf's row says its tag and its threshold; a compound condition's holds the expression the
    * editor shows (F_0019), brackets included: its own summary dropped them, and
    * `(a || b) && c` read as another interlock. */
  private def conditionRow(name: String, cond: Condition): String =
    val (kind, tag, threshold) = cond match
      case Condition.Clock(period)          => ("Clock", "—", s"${period.millis} ms")
      case Condition.Status(t)              => ("Status", t.value, "—")
      case Condition.OverThreshold(t, th)   => ("OverThreshold", t.value, renderThreshold(th))
      case Condition.BelowThreshold(t, th)  => ("BelowThreshold", t.value, renderThreshold(th))
      case Condition.SquareWave(period, dc) => ("SquareWave", "—", s"${period.millis} ms / $dc duty")
      case Condition.PeriodicPulse(period)  => ("PeriodicPulse", "—", s"${period.millis} ms")
      case Condition.TimerOver(ref, th)     => ("TimerOver", s"timer:$ref", s"${renderThreshold(th)} s")
      // M35.4 — documentation shows the *name*, not the expansion. Inlining
      // here would hide the reuse the catalog exists to express, and repeat the
      // referenced condition's own row a few lines further down.
      case Condition.Ref(target)            => ("Ref", target, s"see '$target'")
      case Condition.CmFault(t, member)     => ("CmFault", t.value, member)
      case Condition.CommLost(iface)        => ("CommLost", s"interface:$iface", "—")
      case Condition.Negate(_)              => ("Negate", "—", ConditionExpr.render(cond))
      case Condition.And(_, _)              => ("And", "—", ConditionExpr.render(cond))
      case Condition.Or(_, _)               => ("Or", "—", ConditionExpr.render(cond))
      case Condition.Xor(_, _)              => ("Xor", "—", ConditionExpr.render(cond))
    s"| ${cell(name)} | $kind | ${cell(tag)} | ${cell(threshold)} |\n"

  private def renderThreshold(t: Threshold): String = t match
    case Threshold.Literal(v) => v.toString
    case Threshold.Param(ref) => s"param: ${ref.name}"

  // ── Equipment module ──────────────────────────────────────────────────────

  private def emSection(em: EquipmentModule): String =
    val sb = StringBuilder()
    sb ++= s"### EM: ${cell(em.id)} — ${cell(em.role)}\n\n"
    if em.parameters.nonEmpty then sb ++= parametersSection(em.parameters)
    if em.controlModules.nonEmpty then sb ++= controlModulesSection(em.controlModules)
    if em.states.nonEmpty then sb ++= statesSection(em.states)
    sb.toString

  private def parametersSection(params: Vector[Parameter]): String =
    val sb = StringBuilder()
    sb ++= "#### Parameters\n\n"
    sb ++= "| Name | Unit | Min | Max |\n"
    sb ++= "|------|------|-----|-----|\n"
    // SIGMA F_0014 — a Bool or Str is named with its kind; a range is a Real's only.
    params.foreach(p => p.kind match
      case ParameterKind.Real => sb ++= s"| ${cell(p.name)} | ${cell(p.unit)} | ${p.min} | ${p.max} |\n"
      case ParameterKind.Bool => sb ++= s"| ${cell(p.name)} (Bool) | ${cell(p.unit)} | false | true |\n"
      case ParameterKind.Str  => sb ++= s"| ${cell(p.name)} (Str) | ${cell(p.unit)} | — | — |\n")
    sb ++= "\n"
    sb.toString

  private def controlModulesSection(cms: Vector[ControlModule]): String =
    val sb = StringBuilder()
    sb ++= "#### Control Modules\n\n"
    sb ++= "| Description | Type | Tag | Interlock |\n"
    sb ++= "|-------------|------|-----|-----------|\n"
    def row(description: String, kind: String, tag: String, interlock: String = "—") =
      sb ++= s"| ${cell(description)} | $kind | ${cell(tag)} | ${cell(interlock)} |\n"
    cms.foreach {
      case cm: PrimitiveCM =>
        val interlock =
          if cm.interlock == ConditionRef.AlwaysTrue then "—"
          else if cm.interlock == ConditionRef.AlwaysFalse then "never (always blocked)"
          else cm.interlock.name
        row(cm.description, cm.cmType.toString, cm.tag.value, interlock)
      case cm: CM_V2S  => row(cm.description, "CM_V2S", s"${cm.openCmd.value} / ${cm.closedFb.value}")
      case cm: CM_CV   => row(cm.description, "CM_CV ", s"${cm.positionCmd.value} / ${cm.positionFb.value}")
      case cm: CM_M2S  => row(cm.description, "CM_M2S", s"${cm.runCmd.value} / ${cm.runFb.value}")
      case cm: CM_MFD  => row(cm.description, "CM_MFD", s"${cm.speedCmd.value} / ${cm.speedFb.value}")
    }
    sb ++= "\n"
    sb.toString

  private def statesSection(states: Vector[State]): String =
    val sb = StringBuilder()
    sb ++= "#### States\n\n"
    sb ++= "| State | Commands |\n"
    sb ++= "|-------|----------|\n"
    states.foreach { st =>
      val cmds = if st.commands.isEmpty then "—"
                 else st.commands.map(renderCommand).mkString("; ")
      sb ++= s"| ${cell(st.name)} | ${cell(cmds)} |\n"
    }
    sb ++= "\n"
    sb.toString

  private def renderCommand(cmd: Command): String =
    val base   = s"${cmd.target.tag.value}: ${cmd.action}"
    def fixed(v: CommandValue.Fixed) = v match
      case CommandValue.Param(p)   => s"param: ${p.name}"
      case CommandValue.Literal(v) => s"literal: $v"
    val value  = cmd.value.fold("") {
      case v: CommandValue.Fixed            => s" (${fixed(v)})"
      case CommandValue.Ac(ac, out, w)      => s" (controller: ${ac.value} output $out, otherwise ${fixed(w)})"
    }
    val guards = if cmd.guards.isEmpty then ""
                 else s" [guard: ${cmd.guards.map(_.name).mkString(", ")}]"
    s"$base$value$guards"

  // ── Phases ────────────────────────────────────────────────────────────────

  private def phasesSection(phases: Phases): String =
    val sb = StringBuilder()
    sb ++= s"### Phases (${phases.kind})\n\n"
    if phases.phases.isEmpty then
      sb ++= "_No phases defined._\n\n"
    else
      phases.phases.foreach(ph => sb ++= phaseSection(ph))
    sb.toString

  private def phaseSection(ph: Phase): String =
    val sb = StringBuilder()
    sb ++= s"#### Phase: ${cell(ph.name)}\n\n"
    sb ++= "| ISA-88 State | Assignments |\n"
    sb ++= "|-------------|-------------|\n"
    // Every state the registry knows, in the order a controller runs them; only
    // the ones with assignments are printed, so a phase's table is as short as
    // its logic (M42.9).
    val activeStates = OuterStateRegistry.all.map(s => s.label -> ph.slot(s.key).assignments)
    activeStates.foreach { (stateName, devices) =>
      if devices.nonEmpty then
        val assignments =
          devices.map(ds => s"${ds.device.id} → ${ds.status.name}").mkString("; ")
        sb ++= s"| $stateName | ${cell(assignments)} |\n"
    }
    sb ++= "\n"
    sb.toString

/** The `markdown` platform's provider (SIGMA F_0125), listed in `META-INF/services`; beside its backend so it goes
  * where the backend goes (SIGMA F_0161). */
final class MarkdownPlatform extends Platform("markdown", "Markdown Docs",
  "Human-readable Markdown specification", 80, MarkdownGenerator)
