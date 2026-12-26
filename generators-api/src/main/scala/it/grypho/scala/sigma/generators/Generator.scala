/** SIGMA generator backends.
  *
  * Each backend is a [[Generator]] implementation that walks a
  * [[it.grypho.scala.sigma.persistence.SigmaProject]] and produces a
  * collection of [[GeneratedFile]] values — in-memory representations of the
  * files to be written to disk.  Generators are pure: they never perform I/O.
  */
package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.persistence.SigmaProject

/** Common contract for all SIGMA generator backends.
  *
  * A generator is a pure function from a validated
  * [[it.grypho.scala.sigma.persistence.SigmaProject SigmaProject]] to a
  * collection of [[GeneratedFile]] values.  It must not perform I/O itself;
  * the caller decides where (and whether) to write the returned files.
  *
  * Implement this trait once per output format:
  * {{{
  *   object MarkdownGenerator extends Generator:
  *     def generate(project: SigmaProject): Vector[GeneratedFile] = ...
  * }}}
  */
trait Generator:
  def generate(project: SigmaProject): Vector[GeneratedFile]

  /** `generate` with what a run may carry beside the project (SIGMA F_0011). A backend with one
    * control-module shape ignores the options; its caller has already refused a layout
    * [[cmLayouts]] does not list. */
  def generate(project: SigmaProject, options: GenerateOptions): Vector[GeneratedFile] = generate(project)

  /** The control-module layouts this backend emits (SIGMA F_0011): per instance only, unless it
    * says otherwise — Rockwell's AOIs are the wrong grain for an array (SIGMA DesignNotes §5.6). */
  def cmLayouts: Set[CmLayout] = Set(CmLayout.PerInstance)

  /** Whether the caller should resolve class-bound units before generating.
    *
    * True for every backend that emits *control code*: a PLC has no notion of a
    * unit class, so the structure has to be resolved first, and each backend
    * doing that for itself would be four copies of one rule.
    *
    * False for a backend that describes the project **as authored** — currently
    * only `ScalaDslGenerator`. Flattening its input would emit a project whose
    * class catalog is still present but referred to by nothing, which is not the
    * project the user opened (M35.8). */
  def wantsFlattened: Boolean = true

object Generator:

  /** What `gen` generates from `project`, or why nothing: flattened when it
    * [[Generator.wantsFlattened wants it]], and refused when a class-bound unit does not
    * resolve (SIGMA §1.25c). The one rule the CLI's, the REPL's and the HMI's `generate` share; each
    * wrote its own until SIGMA F_0095.
    *
    * @return the project to generate from, or each reason it cannot be
    */
  def source(gen: Generator, project: SigmaProject): Either[List[String], SigmaProject] =
    if !gen.wantsFlattened then Right(project)
    else project.flattenAll.left.map(_.map(_.message))
