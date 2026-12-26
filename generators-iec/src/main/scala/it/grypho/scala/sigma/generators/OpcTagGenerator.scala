package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

/** Generates a vendor-neutral OPC tag list for each [[it.grypho.scala.sigma.core.behavior.ProcessCell ProcessCell]].
  *
  * Output path: `opc/{cellName}/tags.json`
  *
  * Each entry in the JSON array describes one [[it.grypho.scala.sigma.core.behavior.ControlModule ControlModule]]:
  *   - `tag`         — normalised identifier (hyphens/dots/spaces → underscores)
  *   - `address`     — PLC I/O address from the [[it.grypho.scala.sigma.core.behavior.IoMap IoMap]], or `null` if absent
  *   - `type`        — IEC data type: `"BOOL"` for a digital module, `"REAL"` for an analog one
  *     or an accumulator (SIGMA F_0010)
  *   - `access`      — `"read-write"` for an output, `"read-only"` for anything else
  *   - `description` — human-readable label from the model
  */
object OpcTagGenerator extends Generator:

  def generate(project: SigmaProject): Vector[GeneratedFile] =
    val alarms = Alarms.all(project)
    ControllerTargets.all(project).map { cell =>
      val ctrl = ControllerTargets.controllerOf(cell)
      generateCell(cell, ControllerTargets.ioMapOf(project, cell), alarms.filter(_.controller == ctrl))
    }

  /** `alarms` are this controller's interface alarm flags (SIGMA F_0056), listed after its I/O. */
  private def generateCell(cell: ProcessCell, ioMap: Option[IoMap], alarms: Vector[AlarmDef]): GeneratedFile =
    // SIGMA §1.15 — a composite's two channels are real I/O points: declared in
    // generated code, written by the PLC and computed by the runtime. Listing
    // only primitives left them unmonitorable, which is the same narrowing that
    // dropped their commands (SIGMA §1.14) seen from the other direction.
    val points: Vector[(Tag, CmType, String)] =
      for
        unit <- cell.units
        // SIGMA §1.16 — the whole EM tree, not just its top level. `StGenerator` walks
        // it in six places, so an inner EM's control modules reached generated
        // ST and no OPC client. `SigmaProject.flattenAll` does not close this:
        // it resolves class-bound *units*, not nested EMs.
        em   <- flattenEms(unit.equipmentModules)
        cm   <- em.controlModules
        point <- cm match
          case p: PrimitiveCM => Vector((p.tag, p.cmType, p.description))
          case composite      => CompositeCm.channels(composite).map { ch =>
            // Both channels carry the composite's description, so the role is
            // appended — two tags with identical text help nobody reading a list.
            (ch.tag, ch.cmType, s"${composite.description} — ${ch.roleSuffix}")
          }
      yield point

    val entries = points.map { (cmTag, cmType, description) =>
      val tag     = PlcIdentifiers.ident(cmTag.value)
      val address = ioMap.flatMap(_.get(cmTag)).fold("null") { a => s""""${a.value}"""" }
      s"""|  {
          |    "tag": "$tag",
          |    "address": $address,
          |    "type": "${stType(cmType)}",
          |    "access": "${accessLevel(cmType)}",
          |    "description": "$description"
          |  }""".stripMargin
    } ++ alarms.map { a =>
      s"""|  {
          |    "tag": "${a.symbol}",
          |    "address": null,
          |    "type": "BOOL",
          |    "access": "read-only",
          |    "description": "${a.text}"
          |  }""".stripMargin
    }

    val json =
      if entries.isEmpty then "[]\n"
      else "[\n" + entries.mkString(",\n") + "\n]\n"

    GeneratedFile(s"opc/${cell.name}/tags.json", json)

  // ── helpers ───────────────────────────────────────────────────────────────

  /** Every EM in the tree, outer before inner. A tag list is flat — the entries
    * are keyed by instrument tag, which is unique cell-wide — so only the EMs
    * themselves are needed here, not their paths. */
  private def flattenEms(ems: Vector[EquipmentModule]): Vector[EquipmentModule] =
    ems.flatMap(em => em +: flattenEms(em.equipmentModules))

  /** The PLC variable a tag is declared as — the runbooks map these names onto the
    * controller's symbols — so it follows the backends' rule, not a copy of it
    * (SIGMA F_0003). The SCADA exporters name SCADA tags and keep their own. */

  private def stType(cmType: CmType): String = if cmType.analog then "REAL" else "BOOL"

  /** Only an output is written; an input and an internal module's value are read (SIGMA F_0010). */
  private def accessLevel(cmType: CmType): String = if cmType.isOutput then "read-write" else "read-only"
