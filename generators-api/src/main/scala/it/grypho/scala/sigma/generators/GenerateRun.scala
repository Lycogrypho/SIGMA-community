package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.AcContractPort
import it.grypho.scala.sigma.persistence.SigmaProject

import java.nio.file.Path

/** Why a generate run wrote nothing (SIGMA F_0125), each kind a caller answers differently: the HMI
  * with 400, 422 or 409, the CLI with its own line. */
enum GenerateRefused:
  /** The control-module layout asked for is unknown, or the platform has no such layout: the
    * request is wrong. */
  case Layout(message: String)
  /** The project cannot be generated as it is (a class-bound unit that does not resolve, a
    * control module with no code): one reason a line. */
  case Unresolved(reasons: List[String])
  /** [[GuardedOutput]] refused the files: outside the output folder, two on one path, or edited
    * since SIGMA wrote them. */
  case Output(refused: WriteRefused)

/** What a generate run produced and wrote: no paths when it produced nothing. `notes` are what the
  * caller shows beside the files, a line each: today only that no AIACE contract is installed for
  * a project that runs a `CM_AC` (SIGMA F_0202). */
final case class GenerateResult(files: Vector[GeneratedFile], written: Vector[Path], notes: Vector[String] = Vector.empty)

/** The one body of a generate run (SIGMA F_0125), which the CLI's `generate`, the REPL's and the HMI's
  * route each wrote for themselves: the layout checked, the project resolved by
  * [[Generator.source]], the batched layout's indices read from the last run, and every file
  * written through [[GuardedOutput]], recorded in the project folder's manifest. */
object GenerateRun:

  /** Generate `project` for `platform` under `outRoot`.
    *
    * @param folder   the project folder, whose manifest records the files; `None` for an import
    * @param force    overwrite files edited since SIGMA wrote them
    * @param cmLayout the control-module layout asked for, per instance when none
    */
  def run(platform: Platform, project: SigmaProject, outRoot: Path, folder: Option[Path],
          force: Boolean, cmLayout: Option[String]): Either[GenerateRefused, GenerateResult] =
    val gen = platform.generator
    for
      layout  <- CmLayout.select(gen, platform.name, cmLayout).left.map(GenerateRefused.Layout(_))
      source  <- Generator.source(gen, project).left.map(GenerateRefused.Unresolved(_))
      files    = gen.generate(source, GenerateOptions(layout, GuardedOutput.previous(outRoot)))
      written <- if files.isEmpty then Right(Vector.empty)
                 else GuardedOutput.write(outRoot, files, folder, force).left.map(GenerateRefused.Output(_))
    yield GenerateResult(files, written, AcContractPort.absence(project.flattenAll.getOrElse(project).cells).toVector)
