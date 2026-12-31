package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.{AcContractPort, ModelNotes, ValidationError}
import it.grypho.scala.sigma.persistence.SigmaProject

import java.nio.file.Path

/** Why a generate run wrote nothing (SIGMA F_0125), each kind a caller answers differently: the HMI
  * with 400, 422 or 409, the CLI with its own line. */
enum GenerateRefused:
  /** The control-module layout asked for is unknown, or the platform has no such layout: the
    * request is wrong. */
  case Layout(message: String)
  /** The project cannot be generated as it is (validation refuses it, a class-bound unit does not
    * resolve, a name is no PLC identifier): one reason a line. */
  case Unresolved(reasons: List[String])
  /** [[GuardedOutput]] refused the files: outside the output folder, two on one path, or edited
    * since SIGMA wrote them. */
  case Output(refused: WriteRefused)

/** What a generate run produced and wrote: no paths when it produced nothing. `notes` are what the
  * caller shows beside the files, a line each: that no AIACE contract is installed for a project
  * that runs a `CM_AC` (SIGMA F_0202), and what [[it.grypho.scala.sigma.core.behavior.ModelNotes ModelNotes]] says
  * of the project (F_0091). */
final case class GenerateResult(files: Vector[GeneratedFile], written: Vector[Path], notes: Vector[String] = Vector.empty)

/** The one body of a generate run (SIGMA F_0125), which the CLI's `generate`, the REPL's and the HMI's
  * route each wrote for themselves: the layout checked, the project validated (F_0015) and resolved by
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
      _       <- sound(gen, project)
      source  <- Generator.source(gen, project).left.map(GenerateRefused.Unresolved(_))
      files   <- generated(gen, source, GenerateOptions(layout, GuardedOutput.previous(outRoot)))
      written <- if files.isEmpty then Right(Vector.empty)
                 else GuardedOutput.write(outRoot, files, folder, force).left.map(GenerateRefused.Output(_))
    yield
      val cells = project.flattenAll.getOrElse(project).cells
      GenerateResult(files, written, AcContractPort.absence(cells).toVector ++ ModelNotes.of(cells))

  /** Refuses a project the generated code would be wrong for (F_0015): a CLI run, or a project
    * opened from a folder, reaches here past no gate. A backend that describes the project as
    * authored takes it as it is. */
  private def sound(gen: Generator, project: SigmaProject): Either[GenerateRefused, Unit] =
    val errors = if !gen.wantsFlattened then Nil else project.validate.left.getOrElse(Nil).filter(reachesCode)
    Either.cond(errors.isEmpty, (), GenerateRefused.Unresolved(errors.map(_.message)))

  /** Whether `e` can make the generated code wrong. An I/O map still being filled does not: the code
    * says `(unbound)`. Nor does a scenario, which only a simulation reads. */
  private def reachesCode(e: ValidationError): Boolean = e match
    case _: ValidationError.UnboundTag | _: ValidationError.OrphanAddress | _: ValidationError.InvalidScenario => false
    case _ => true

  /** What `gen` generates; the refusals the generators throw, for what no validation knows (a name
    * that is no PLC identifier, a connection lacking what its protocol needs), are the answer. */
  private def generated(
      gen: Generator, source: SigmaProject, options: GenerateOptions
  ): Either[GenerateRefused, Vector[GeneratedFile]] =
    try Right(gen.generate(source, options))
    catch case e: IllegalArgumentException => Left(GenerateRefused.Unresolved(List(e.getMessage)))
