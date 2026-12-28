package it.grypho.scala.sigma.core.behavior

import java.util.ServiceLoader
import scala.jdk.CollectionConverters.*
import scala.util.DynamicVariable
import scala.util.matching.Regex

/** What SIGMA reads of AIACE's `CM_AC` contract, behind a port (SIGMA F_0160 step 5a; SIGMA DesignNotes
  * A.10): the version, the alias grammar, the roles, the code lists and the kinds. Every reader,
  * [[AcContract]], [[AcKinds]] and through them validation, the PLC record, the SCADA exports and
  * the HMI, goes through [[AcContractPort.current]].
  *
  * The service-provider interface: a provider is a class with a no-arg constructor, listed in
  * `META-INF/services/it.grypho.scala.sigma.core.behavior.AcContractPort` of the jar that ships it.
  * With none installed the port is [[AcContractPort.Open]], which has no contract: a `CM_AC` is
  * still modelled, validated, generated and simulated, but its kind and parameters are not
  * checked, its codes are any whole numbers, and the record's contract major is 0, which an ACA
  * refuses by name. A contract-backed provider, outside the open modules, replaces it (SIGMA F_0164).
  */
trait AcContractPort:

  /** The contract's version, `MAJOR.MINOR`, or none when no contract stands behind the port. */
  def version: Option[String]

  /** The pattern a member's alias matches; with none, an alias is a plain identifier
    * ([[AcContract.isAlias]]). */
  def aliasPattern: Option[Regex]

  /** The names an alias may not be. */
  def reserved: Set[String]

  /** The roles an input and a CV may have, as the contract spells them. */
  def inputRoles: Vector[String]
  def cvRoles: Vector[String]

  /** A code list, `mode`, `station`, `phase`, `refusal`, `event`, `result` or `exit`, as code and
    * name in the contract's order; empty for a list it does not hold. */
  def codes(list: String): Vector[(Int, String)]

  /** The controller kinds, in the contract's order. */
  def kinds: Vector[AcKind]

  /** Whether a contract stands behind the port. */
  final def present: Boolean = version.isDefined

  /** The contract major: `2` of `2.4`; 0 with no contract. */
  final def major: Int = version.fold(0)(_.takeWhile(_ != '.').toIntOption.getOrElse(0))

object AcContractPort:

  /** The port with no contract: no alias grammar, no reserved word, no code, no kind; the
    * roles are the model's own ([[AcInputRole]], [[AcCvRole]]). */
  object Open extends AcContractPort:
    def version: Option[String]                    = None
    def aliasPattern: Option[Regex]                = None
    def reserved: Set[String]                      = Set.empty
    def inputRoles: Vector[String]                 = AcInputRole.values.toVector.map(_.wire)
    def cvRoles: Vector[String]                    = AcCvRole.values.toVector.map(_.wire)
    def codes(list: String): Vector[(Int, String)] = Vector.empty
    def kinds: Vector[AcKind]                      = Vector.empty

  /** The provider on SIGMA's class path, loaded once: [[Open]] when there is none. Two stop it:
    * a packaging error, since one of them would be unreachable. */
  lazy val installed: AcContractPort = Ports.load(classOf[AcContractPort], Open)

  private val chosen = DynamicVariable[Option[AcContractPort]](None)

  /** The port every reader reads: [[installed]], unless [[using]] chose another. */
  def current: AcContractPort = chosen.value.getOrElse(installed)

  /** `body` read with `port` in place of the installed one: what an installation with `port`
    * sees, for a spec. Values a reader caches at its first use (the PLC record's layout,
    * [[AcRecord]]) follow the installed port. */
  def using[A](port: AcContractPort)(body: => A): A = chosen.withValue(Some(port))(body)

  /** What an installation with no contract says of `cells` when one of them runs a `CM_AC`
    * (SIGMA F_0202): one line in each generate run's notes and the HMI's banner. Validation says nothing,
    * since the condition is the installation's, not any one controller's. None when a contract is
    * installed, or when no `CM_AC` is in `cells` and so nothing went unchecked. */
  def absence(cells: Iterable[ProcessCell]): Option[String] =
    val runsAc = cells.exists(_.units.exists(u => AcValidation.modules(u).exists(_._2.cmType == CmType.AC)))
    Option.when(runsAc && !current.present)(Absent)

  /** The line [[absence]] gives. */
  val Absent: String =
    "No AIACE contract is installed: each CM_AC's kind and parameters go unchecked, and its PLC record " +
      "carries contract major 0, which an ACA refuses."

/** The checksum of a `CM_AC`'s entry in its ACA's configuration, behind a port (SIGMA F_0160 step 5a):
  * what the PLC record's `Config_Checksum` and the simulated record carry. The computation is
  * the contract's, outside the open modules, which `core` cannot see; its provider is listed in
  * that module's `META-INF/services` (SIGMA F_0164).
  * With none installed the checksum is 0.
  */
trait AcEntryChecksum:

  /** The checksum of controller `cm`, configured `a`, as `unit` of `cell` runs it. */
  def checksum(cell: ProcessCell, unit: ProcessUnit, cm: PrimitiveCM, a: AcConfig): Int

object AcEntryChecksum:

  /** No checksum: 0 for every controller. */
  object Zero extends AcEntryChecksum:
    def checksum(cell: ProcessCell, unit: ProcessUnit, cm: PrimitiveCM, a: AcConfig): Int = 0

  /** The provider on SIGMA's class path, loaded once: [[Zero]] when there is none. */
  lazy val installed: AcEntryChecksum = Ports.load(classOf[AcEntryChecksum], Zero)

  private val chosen = DynamicVariable[Option[AcEntryChecksum]](None)

  /** The checksum every reader takes: [[installed]], unless [[using]] chose another. */
  def current: AcEntryChecksum = chosen.value.getOrElse(installed)

  /** `body` read with `c` in place of the installed provider, for a spec. */
  def using[A](c: AcEntryChecksum)(body: => A): A = chosen.withValue(Some(c))(body)

/** The one lookup of a port's provider through [[java.util.ServiceLoader]]. */
private[behavior] object Ports:

  /** The one provider of `port` on its class loader, `default` with none; two are a packaging
    * error. */
  def load[P](port: Class[P], default: P): P =
    ServiceLoader.load(port, port.getClassLoader).iterator.asScala.toVector match
      case Vector()    => default
      case Vector(one) => one
      case more        =>
        throw IllegalStateException(
          s"${port.getSimpleName} is provided by ${more.map(_.getClass.getName).mkString(" and ")}: one is expected")
