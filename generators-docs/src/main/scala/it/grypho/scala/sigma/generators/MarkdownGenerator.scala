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
  */
object MarkdownGenerator extends Generator:

  def generate(project: SigmaProject): Vector[GeneratedFile] =
    project.cells.map(cell => generateCell(cell, project))

  // ── Cell ─────────────────────────────────────────────────────────────────

  private def generateCell(cell: ProcessCell, project: SigmaProject): GeneratedFile =
    val sb = StringBuilder()
    sb ++= s"# ${cell.name} — ${cell.role}\n\n"
    sb ++= s"**Format version**: ${project.sigmaFormatVersion}  \n"
    sb ++= s"**SIGMA version**: ${project.sigmaVersion}\n\n"
    project.platform.foreach(p => sb ++= platformSection(p))
    cell.units.foreach(u => sb ++= unitSection(u))
    GeneratedFile(s"docs/${cell.name}.md", sb.toString)

  // ── Platform ──────────────────────────────────────────────────────────────

  private def platformSection(p: PlatformConfig): String =
    val sb = StringBuilder()
    sb ++= "## Platform\n\n"
    sb ++= "| Target | Brand | Address |\n"
    sb ++= "|--------|-------|--------|\n"
    sb ++= p.plc.fold("| PLC | — | — |\n") { c =>
      s"| PLC | ${c.brand} | ${c.address} |\n"
    }
    sb ++= p.scada.fold("| SCADA | — | — |\n") { c =>
      s"| SCADA | ${c.brand} | — |\n"
    }
    sb ++= p.opc.fold("| OPC | — | — |\n") { c =>
      s"| OPC | ${c.brand} | — |\n"
    }
    sb ++= "\n"
    sb.toString

  // ── Unit ─────────────────────────────────────────────────────────────────

  private def unitSection(u: ProcessUnit): String =
    val sb = StringBuilder()
    sb ++= s"## Unit: ${u.id} — ${u.role}\n\n"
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

  private def conditionRow(name: String, cond: Condition): String =
    cond match
      case Condition.Clock(period) =>
        s"| $name | Clock | — | ${period.millis} ms |\n"
      case Condition.Status(tag) =>
        s"| $name | Status | ${tag.value} | — |\n"
      case Condition.OverThreshold(tag, threshold) =>
        s"| $name | OverThreshold | ${tag.value} | ${renderThreshold(threshold)} |\n"
      case Condition.BelowThreshold(tag, threshold) =>
        s"| $name | BelowThreshold | ${tag.value} | ${renderThreshold(threshold)} |\n"
      case Condition.SquareWave(period, dc) =>
        s"| $name | SquareWave | — | ${period.millis} ms / $dc duty |\n"
      case Condition.PeriodicPulse(period) =>
        s"| $name | PeriodicPulse | — | ${period.millis} ms |\n"
      case Condition.Negate(inner) =>
        s"| $name | Negate | — | !(${conditionSummary(inner)}) |\n"
      case Condition.And(l, r) =>
        s"| $name | And | — | ${conditionSummary(l)} && ${conditionSummary(r)} |\n"
      case Condition.Or(l, r) =>
        s"| $name | Or | — | ${conditionSummary(l)} \\|\\| ${conditionSummary(r)} |\n"
      case Condition.Xor(l, r) =>
        s"| $name | Xor | — | ${conditionSummary(l)} ^ ${conditionSummary(r)} |\n"
      case Condition.TimerOver(ref, threshold) =>
        s"| $name | TimerOver | timer:$ref | ${renderThreshold(threshold)} s |\n"
      // M35.4 — documentation shows the *name*, not the expansion. Inlining
      // here would hide the reuse the catalog exists to express, and repeat the
      // referenced condition's own row a few lines further down.
      case Condition.Ref(target) =>
        s"| $name | Ref | $target | see '$target' |\n"
      case Condition.CmFault(tag, member) =>
        s"| $name | CmFault | ${tag.value} | $member |\n"
      case Condition.CommLost(iface) =>
        s"| $name | CommLost | interface:$iface | — |\n"

  private def conditionSummary(cond: Condition): String = cond match
    case Condition.Clock(p)              => s"Clock(${p.millis}ms)"
    case Condition.Status(t)             => s"Status(${t.value})"
    case Condition.OverThreshold(t, th)  => s"${t.value}>${renderThreshold(th)}"
    case Condition.BelowThreshold(t, th) => s"${t.value}<${renderThreshold(th)}"
    case Condition.SquareWave(p, dc)     => s"SquareWave(${p.millis}ms,$dc)"
    case Condition.PeriodicPulse(p)      => s"PeriodicPulse(${p.millis}ms)"
    case Condition.Negate(inner)         => s"!(${conditionSummary(inner)})"
    case Condition.And(l, r)             => s"${conditionSummary(l)}&&${conditionSummary(r)}"
    case Condition.Or(l, r)              => s"${conditionSummary(l)}||${conditionSummary(r)}"
    case Condition.Xor(l, r)             => s"${conditionSummary(l)}^${conditionSummary(r)}"
    case Condition.TimerOver(ref, th)    => s"timer:$ref>=${renderThreshold(th)}s"
    case Condition.Ref(target)           => target
    case Condition.CmFault(t, m)         => s"${t.value}.$m"
    case Condition.CommLost(i)           => s"CommLost($i)"

  private def renderThreshold(t: Threshold): String = t match
    case Threshold.Literal(v) => v.toString
    case Threshold.Param(ref) => s"param: ${ref.name}"

  // ── Equipment module ──────────────────────────────────────────────────────

  private def emSection(em: EquipmentModule): String =
    val sb = StringBuilder()
    sb ++= s"### EM: ${em.id} — ${em.role}\n\n"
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
      case ParameterKind.Real => sb ++= s"| ${p.name} | ${p.unit} | ${p.min} | ${p.max} |\n"
      case ParameterKind.Bool => sb ++= s"| ${p.name} (Bool) | ${p.unit} | false | true |\n"
      case ParameterKind.Str  => sb ++= s"| ${p.name} (Str) | ${p.unit} | — | — |\n")
    sb ++= "\n"
    sb.toString

  private def controlModulesSection(cms: Vector[ControlModule]): String =
    val sb = StringBuilder()
    sb ++= "#### Control Modules\n\n"
    sb ++= "| Description | Type | Tag | Interlock |\n"
    sb ++= "|-------------|------|-----|-----------|\n"
    cms.foreach {
      case cm: PrimitiveCM =>
        val interlock =
          if cm.interlock == ConditionRef.AlwaysTrue then "—"
          else if cm.interlock == ConditionRef.AlwaysFalse then "never (always blocked)"
          else cm.interlock.name
        sb ++= s"| ${GeneratedText.mdCell(cm.description)} | ${cm.cmType} | ${cm.tag.value} | $interlock |\n"
      case cm: CM_V2S  => sb ++= s"| ${GeneratedText.mdCell(cm.description)} | CM_V2S | ${cm.openCmd.value} / ${cm.closedFb.value} | — |\n"
      case cm: CM_CV   => sb ++= s"| ${GeneratedText.mdCell(cm.description)} | CM_CV  | ${cm.positionCmd.value} / ${cm.positionFb.value} | — |\n"
      case cm: CM_M2S  => sb ++= s"| ${GeneratedText.mdCell(cm.description)} | CM_M2S | ${cm.runCmd.value} / ${cm.runFb.value} | — |\n"
      case cm: CM_MFD  => sb ++= s"| ${GeneratedText.mdCell(cm.description)} | CM_MFD | ${cm.speedCmd.value} / ${cm.speedFb.value} | — |\n"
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
      sb ++= s"| ${GeneratedText.mdCell(st.name)} | ${GeneratedText.mdCell(cmds)} |\n"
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
    sb ++= s"#### Phase: ${ph.name}\n\n"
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
        sb ++= s"| $stateName | $assignments |\n"
    }
    sb ++= "\n"
    sb.toString

/** The `markdown` platform's provider (SIGMA F_0125), listed in `META-INF/services`; beside its backend so it goes
  * where the backend goes (SIGMA F_0161). */
final class MarkdownPlatform extends Platform("markdown", "Markdown Docs",
  "Human-readable Markdown specification", 80, MarkdownGenerator)
