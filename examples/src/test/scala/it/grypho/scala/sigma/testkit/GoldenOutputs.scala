package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.examples.*
import it.grypho.scala.sigma.core.behavior.{Initiator, Protocol, UnitMode}
import it.grypho.scala.sigma.generators.{CmLayout, GenerateOptions, Generator, Platform, Platforms}
import it.grypho.scala.sigma.persistence.{PlcConfig, SigmaProject}

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import scala.jdk.CollectionConverters.*

/** The split's baseline (SIGMA F_0159): the SHA-256 of every file every installed
  * platform generates, in every control-module layout it offers, for every example project.
  *
  * Recorded once in `split/golden.sha256`; every later phase of the split regenerates and compares,
  * so moving code cannot change an output silently. `sbt goldenCheck` compares, `sbt goldenRecord`
  * records. Recording again is for an output change that is meant, and is reported as one.
  *
  * Each line is `<sha256>  <project>/<platform>/<layout>/<path>`, sorted. A project a platform
  * refuses is one line ending `/REFUSED`, hashing the reasons; one it throws on ends `/THROWS`,
  * hashing the exception; a run that writes nothing ends `/NONE`. Both versions an output can
  * name are pinned to [[Version]]: the one a project carries, which the Markdown specification
  * prints, and the build's own, which the Scala DSL export's header prints ([[pinned]]). A build's
  * version moves with every commit, and with the clock on a tree with changes.
  */
object GoldenOutputs:

  /** The baseline, from the repository root, where sbt runs `examples`' tests and mains. */
  val file: Path = Path.of("split", "golden.sha256")

  /** What every project's `sigmaVersion` is pinned to before generating. */
  val Version = "0.0.0-golden"

  /** The tracked example project files, read as the CLI reads them. */
  val exampleFiles: Vector[String] = Vector(
    "ExampleProjects/CoolingSystem/CoolingSystem.json",
    "ExampleProjects/SimpleTank/SimpleTank.json",
    "ExampleProjects/SimpleTank/SimpleTank2.json")

  /** Every project the baseline covers, by a name that says where it comes from. */
  def projects: Vector[(String, SigmaProject)] =
    exampleFiles.map { f =>
      val text = Files.readString(Path.of(f), UTF_8)
      f -> SigmaProject.readAnyVersion(text, xml = false)
        .fold(e => throw IllegalStateException(s"cannot read $f: $e"), identity)
    } ++ Vector(
      "examples/ReferenceProjectExtended.tank" -> SigmaProject(cells = Vector(ReferenceProjectExtended.tank)),
      "examples/ReferenceProjectExtended.compositeCmCell" ->
        SigmaProject(cells = Vector(ReferenceProjectExtended.compositeCmCell)),
      "examples/M35Fixture.project" -> M35Fixture.project) ++ brandVariants

  /** [[m35On]] for each PLC family, so every PLC backend emits interfaces, a device and an
    * advanced controller: the fixture itself throws in all three (see [[m35On]]). */
  def brandVariants: Vector[(String, SigmaProject)] = Vector(
    "examples/M35Fixture.project@siemens" ->
      m35On("Siemens TIA", Protocol.PutGet, Protocol.PutGet, Initiator.Consumer, keepIoMap = true),
    "examples/M35Fixture.project@codesys" ->
      m35On("CODESYS", Protocol.ModbusTcp, Protocol.ModbusTcp, Initiator.Producer, keepIoMap = true),
    "examples/M35Fixture.project@rockwell" ->
      m35On("Rockwell", Protocol.ProducedConsumed, Protocol.Msg, Initiator.Consumer, keepIoMap = false))

  /** [[M35Fixture.project]] made valid for generation on one brand. The fixture is built to
    * round-trip every field, not to generate: its second controller has no brand and no first
    * interface DB, its device no connection id, its custom mode a guard on another unit's
    * condition. Here both controllers are `brand`'s, each with a first interface DB; the declared
    * interface `Tank` takes `tank`; the class interface `Level`
    * takes `level`, initiated by `levelBy`; the device has a connection id; the modes are the
    * standard ones; and the I/O map is kept only when `keepIoMap` (its addresses are IEC ones). */
  def m35On(brand: String, tank: Protocol, level: Protocol, levelBy: Initiator, keepIoMap: Boolean): SigmaProject =
    val p = M35Fixture.project
    p.copy(
      controllers      = p.controllers.map(c =>
        c.copy(plc = Some(PlcConfig(brand, c.plc.map(_.address).getOrElse("10.0.0.2"))),
          conn = c.conn.copy(interfaceDbBase = c.conn.interfaceDbBase.orElse(Some(910))))),
      interfaces       = p.interfaces.map(_.copy(protocol = tank)),
      deviceInterfaces = p.deviceInterfaces.map(d => d.copy(device = d.device.copy(connectionId = Some(5)))),
      modes            = UnitMode.standard,
      cells            = p.cells.map(c => c.copy(units = c.units.map(u =>
        u.copy(interfaceBindings = u.interfaceBindings.map(_.copy(protocol = level, initiator = levelBy)))))),
      ioMap            = if keepIoMap then p.ioMap else None)

  /** `content` with the build's own version, which the Scala DSL export's header names, pinned to
    * [[Version]]: on a tree with changes, dynver stamps that version with the time. */
  def pinned(content: String): String = content.replace(SigmaProject.BuildVersion, Version)

  def sha256(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.getBytes(UTF_8)).map(b => f"${b & 0xff}%02x").mkString

  /** The baseline's lines for `projects` and `platforms`, sorted. */
  def lines(projects: Vector[(String, SigmaProject)], platforms: Vector[Platform] = Platforms.installed.all): Vector[String] =
    (for
      (name, project) <- projects
      pinned           = project.copy(sigmaVersion = Version)
      platform        <- platforms
      layout          <- CmLayout.values.toVector.filter(platform.generator.cmLayouts)
      line            <- entries(s"$name/${platform.name}/${CmLayout.name(layout)}", pinned, platform.generator, layout)
    yield line).sorted

  private def entries(prefix: String, project: SigmaProject, gen: Generator, layout: CmLayout): Vector[String] =
    try
      Generator.source(gen, project) match
        case Left(reasons) => Vector(s"${sha256(reasons.mkString("\n"))}  $prefix/REFUSED")
        case Right(source) =>
          gen.generate(source, GenerateOptions(layout)) match
            case files if files.isEmpty => Vector(s"${sha256("")}  $prefix/NONE")
            case files                  => files.map(f => s"${sha256(pinned(f.content))}  $prefix/${f.path}")
    catch
      // A backend that refuses by throwing (an interface its brand cannot carry) is an outcome
      // too, and the baseline keeps it: its exception's class and message.
      case e: (IllegalArgumentException | IllegalStateException) =>
        Vector(s"${sha256(s"${e.getClass.getName}: ${e.getMessage}")}  $prefix/THROWS")

  /** What differs between the `recorded` baseline and the lines generated `now`, one line each:
    * empty when they agree. */
  def differences(recorded: Vector[String], now: Vector[String]): Vector[String] =
    def byName(ls: Vector[String]) = ls.filter(_.nonEmpty).map { l =>
      val i = l.indexOf("  ")
      if i < 0 then throw IllegalArgumentException(s"not a baseline line: '$l'")
      l.substring(i + 2) -> l.substring(0, i)
    }.toMap
    val (was, is) = (byName(recorded), byName(now))
    (was.keySet ++ is.keySet).toVector.sorted.flatMap { n =>
      (was.get(n), is.get(n)) match
        case (Some(a), Some(b)) if a != b => Some(s"changed: $n")
        case (Some(_), None)              => Some(s"no longer generated: $n")
        case (None, Some(_))              => Some(s"newly generated: $n")
        case _                            => None
    }

  /** `record` writes the baseline, or the file named after it; `check` compares and fails, naming
    * every difference. A baseline recorded on `examples`' class path, which holds the open modules
    * only, is what an installation without the pro modules and AIACE's contract generates (SIGMA F_0166:
    * the export's own baseline must equal it). */
  def main(args: Array[String]): Unit =
    val now = lines(projects)
    args.headOption match
      case Some("record") =>
        val to = args.lift(1).fold(file)(Path.of(_))
        Option(to.toAbsolutePath.getParent).foreach(Files.createDirectories(_))
        Files.writeString(to, now.mkString("", "\n", "\n"), UTF_8)
        println(s"[golden] recorded ${now.size} outputs in $to")
      case Some("check") =>
        if !Files.exists(file) then throw IllegalStateException(s"no baseline at $file: record it first")
        val diffs = differences(Files.readAllLines(file, UTF_8).asScala.toVector, now)
        if diffs.isEmpty then println(s"[golden] ${now.size} outputs match $file")
        else throw IllegalStateException(
          s"${diffs.size} output(s) differ from $file:\n${diffs.mkString("  ", "\n  ", "")}")
      case _ => throw IllegalArgumentException("usage: GoldenOutputs record | check")
