package it.grypho.scala.sigma.generators

import java.util.ServiceLoader
import scala.jdk.CollectionConverters.*

/** One target `generate` offers (SIGMA F_0125): what it is called, how a person reads it, the
  * [[Generator]] that emits it and, for a backend whose phase files can be read back, the
  * [[PhaseDialect]] that reads them.
  *
  * The service-provider interface of the generation registry. A provider is a class with a no-arg
  * constructor, listed in `META-INF/services/it.grypho.scala.sigma.generators.Platform` of the jar
  * that ships it; [[Platforms.installed]] finds every one on the class path. The CLI's `generate`,
  * the REPL's, the HMI's route and selector, and `reverse` all read the registry, so a backend is
  * added by adding a provider, and removed by leaving its jar out.
  *
  * @param name         the `--platform` and `?platform=` spelling, and the `exports/` folder name
  * @param label        a short name for a selector
  * @param description  one line for a help text
  * @param order        where it sits in every list; lower first
  * @param phaseDialect how its phase files are read back, for `reverse`
  */
abstract class Platform(
    val name:         String,
    val label:        String,
    val description:  String,
    val order:        Int,
    val generator:    Generator,
    val phaseDialect: Option[PhaseDialect] = None
):
  override def toString: String = s"Platform($name, ${getClass.getName})"

/** The installed [[Platform]]s, in their order, no two of one name (SIGMA F_0125). */
final class Platforms private (val all: Vector[Platform]):

  /** Every platform's name, in order. */
  def names: Vector[String] = all.map(_.name)

  /** The platform `name` names, or a refusal listing the ones there are. */
  def named(name: String): Either[String, Platform] =
    all.find(_.name == name).toRight(s"unknown platform '$name' (expected one of ${names.mkString(", ")})")

  /** Every phase dialect a platform reads back. */
  def dialects: Vector[PhaseDialect] = all.flatMap(_.phaseDialect).distinct

  /** The names of the platforms whose generator offers `layout`, in order: what a help text
    * names for `--cm-layout` (SIGMA F_0165). */
  def offering(layout: CmLayout): Vector[String] =
    all.filter(_.generator.cmLayouts.contains(layout)).map(_.name)

  /** The extensions of the phase files `reverse` reads, for a message: `.st`, or a list
    * ending `… or .x` when several platforms read phase files back. */
  def phaseExtensions: String =
    dialects.map(_.extension) match
      case Vector()     => "none installed"
      case Vector(one)  => one
      case more         => s"${more.init.mkString(", ")} or ${more.last}"

  /** The dialect that reads `fileName`, by its extension, or a refusal naming what is read. */
  def dialectFor(fileName: String): Either[String, PhaseDialect] =
    val lower = fileName.toLowerCase(java.util.Locale.ROOT)
    dialects.find(d => lower.endsWith(d.extension))
      .toRight(s"'$fileName' is not a generated phase file (expected $phaseExtensions)")

  /** Whether `fileName`, found in a folder `reverse` was given, is a phase file to read. */
  def isPhaseFile(fileName: String): Boolean = dialects.exists(_.isPhaseFile(fileName))

  /** These platforms but `name`: what an installation without that provider sees. */
  def without(name: String): Platforms = new Platforms(all.filterNot(_.name == name))

object Platforms:

  /** `platforms` in their order, or a refusal when two share a name: a packaging error, since
    * one of them would be unreachable. */
  def of(platforms: Seq[Platform]): Either[String, Platforms] =
    val clashes = platforms.groupBy(_.name).toVector.filter(_._2.size > 1).sortBy(_._1)
    if clashes.nonEmpty then
      Left(clashes.map((n, ps) => s"platform '$n' is provided by ${ps.map(_.getClass.getName).mkString(" and ")}").mkString("; "))
    else Right(new Platforms(platforms.toVector.sortBy(p => (p.order, p.name))))

  /** The providers `loader` can see, through [[java.util.ServiceLoader]]. */
  def load(loader: ClassLoader): Either[String, Platforms] =
    val found = ServiceLoader.load(classOf[Platform], loader).iterator.asScala.toVector
    if found.isEmpty then Left("no generator platform is installed (META-INF/services lists none)")
    else of(found)

  /** Every platform on SIGMA's class path, loaded once. Two providers of one name stop it: a
    * packaging error is not something a run can recover from. */
  lazy val installed: Platforms =
    load(classOf[Platform].getClassLoader).fold(err => throw IllegalStateException(err), identity)

// The providers SIGMA ships are listed in META-INF/services; each sits beside its backend, so it goes
// where the backend goes when generators splits (SIGMA F_0161).
