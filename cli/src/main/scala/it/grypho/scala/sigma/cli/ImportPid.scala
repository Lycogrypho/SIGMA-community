package it.grypho.scala.sigma.cli

import it.grypho.scala.sigma.generators.PidImporter
import it.grypho.scala.sigma.persistence.{AtomicFile, SigmaProject}
import java.io.File
import java.nio.file.{Files, Paths}
import scala.io.Source

/** Implements the `sigma import-pid` command.
  *
  * Reads an ASCII DXF P&ID drawing, converts every INSERT entity to an
  * [[it.grypho.scala.sigma.core.behavior.EquipmentModule]], and writes the
  * resulting [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]] as a JSON file.
  */
object ImportPid:

  /** Returns the process exit code: 0 on success or `--help`, 1 on any error (SIGMA F_0037). */
  def run(args: Array[String]): Int =
    if args.contains("--help") || args.contains("-h") then
      println(importPidHelpText)
      return 0
    val p = parseArgs(args)
    p.inputFile match
      case None =>
        println("[import-pid] ERROR: DXF file argument is required.")
        println()
        println(importPidHelpText)
        1
      case Some(path) =>
        val f = File(path)
        val cellName = p.cellName.getOrElse(
          f.getName.replaceAll("\\.[^.]+$", "").replaceAll("[^A-Za-z0-9]", "_")
        )
        val outPath = p.outFile.getOrElse(s"$cellName.json")
        val target  = Paths.get(outPath).toAbsolutePath
        if !f.exists() then
          println(s"[import-pid] ERROR: file not found: $path")
          1
        // SIGMA F_0151 — the output may be a project: replaced only when asked, and never a folder.
        else if Files.isDirectory(target) then
          println(s"[import-pid] ERROR: $outPath is a folder; give --out <file.json>")
          1
        else if Files.exists(target) && !p.force then
          println(s"[import-pid] ERROR: $outPath already exists; give --out <another file>, or --force to replace it")
          1
        else
          val src     = Source.fromFile(f, "UTF-8")
          val content = try src.mkString finally src.close()
          val project  = PidImporter.importDxf(content, cellName)
          AtomicFile.writeString(target, SigmaProject.encode(project, indent = 2))
          val nEms = project.cells.flatMap(_.units).flatMap(_.equipmentModules).size
          println(s"[import-pid] Imported $nEms EM(s) into '$cellName' → $outPath")
          0

  private case class Params(
      inputFile: Option[String] = None,
      cellName:  Option[String] = None,
      outFile:   Option[String] = None,
      force:     Boolean        = false
  )

  private def parseArgs(raw: Array[String]): Params =
    var p = Params()
    var i = 0
    while i < raw.length do
      raw(i) match
        case "--cell" if i + 1 < raw.length => p = p.copy(cellName = Some(raw(i + 1))); i += 2
        case "--out"  if i + 1 < raw.length => p = p.copy(outFile  = Some(raw(i + 1))); i += 2
        case "--force"                       => p = p.copy(force = true); i += 1
        case "--help" | "-h"                 => i += 1
        case arg if !arg.startsWith("-")     => p = p.copy(inputFile = Some(arg)); i += 1
        case _                               => i += 1
    p

  val importPidHelpText: String =
    """|Usage: sigma import-pid <file.dxf> [options]
       |
       |Imports a P&ID drawing (ASCII DXF) and bootstraps a SIGMA project file.
       |Every INSERT entity becomes an Equipment Module; the CM type is inferred
       |from the block name (valve → CM_V2S/CM_CV, pump → CM_M2S, sensor → AI, …).
       |All EMs are placed in a single unit "U-01" for manual re-grouping after import.
       |Phases are not imported — define them via the Scala DSL or the REPL.
       |
       |Arguments:
       |  <file.dxf>           Path to the DXF file (ASCII format)
       |
       |Options:
       |  --cell <name>        Process-cell name (default: DXF base name, sanitised)
       |  --out  <file.json>   Output JSON path (default: <cell-name>.json); an
       |                       existing file is refused
       |  --force              Replace an existing output file
       |  -h, --help           Show this help message
       |
       |DWG files:
       |  DWG is a proprietary binary format. Convert to DXF first:
       |    AutoCAD       — File → Save As → AutoCAD DXF
       |    FreeCAD       — File → Export → AutoCAD DXF
       |    ODA Converter — free tool at https://www.opendesign.com/guestfiles
       |
       |Examples:
       |  sigma import-pid plant.dxf
       |  sigma import-pid plant.dxf --cell fermenter --out fermenter.json
       |""".stripMargin
