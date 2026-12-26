package it.grypho.scala.sigma.core.behavior

/** Where everything lives in SIGMA's OPC UA address space — the one definition of it
  * (SIGMA F_0048, SIGMA F_0058; SIGMA DesignNotes §5.51).
  *
  * Every unit sits under its controller: `<controller>/<cell>/<unit>/`, with its control
  * modules as `<emPath>/<tag>` beneath, its runtime under `runtime/` and its PackTags under
  * `packml/`. The simulation's namespace builds these nodes, and the SCADA exports and the
  * HMI address them; built in five places, the exports' copy had lost the unit segment and
  * pointed at nodes the server never had.
  */
object NodePaths:

  /** A unit's root node: `<controller>/<cell>/<unit>`. */
  def unit(controller: String, cell: String, unit: String): String = s"$controller/$cell/$unit"

  /** `unit` of `cell`, under the controller [[ControllerLayout]] assigns it. */
  def unit(cell: ProcessCell, unit: ProcessUnit): String =
    this.unit(ControllerLayout.of(cell, unit), cell.name, unit.id)

  /** A status of an interface's input on `controller`, the consumer (SIGMA F_0056): `CommLost` or
    * `VersionMismatch`, under `<controller>/interfaces/<block>/`. The SCADA exports address
    * it here, and the simulation's server serves it here. */
  def interfaceStatus(controller: String, block: String, status: String): String =
    s"$controller/interfaces/$block/$status"

  /** A control module's node: its EM's slash path, then the tag as a node name. */
  def cm(unitPath: String, emPath: String, tag: String): String = s"$unitPath/$emPath/${tagSegment(tag)}"

  /** A control module's fault, a component of the module's node (SIGMA F_0068): `<cm>/<member>`. */
  def cmFault(cmPath: String, member: String): String = s"$cmPath/$member"

  /** A tag as a node name: the one identifier fold, [[Validate.normalizedName]] (SIGMA F_0142). A tag
    * holds no `/` ([[ValidationError.InvalidCmTag]]), so its node never reads as an inner EM's. */
  def tagSegment(tag: String): String = Validate.normalizedName(tag)

  /** A phase parameter's value node (SIGMA F_0004 step 6). */
  def phaseParam(unitPath: String, phase: String, name: String): String =
    s"$unitPath/runtime/param/phase/$phase/$name"

  /** An EM parameter's value node; an inner EM's path nests its folders. */
  def emParam(unitPath: String, emPath: String, name: String): String =
    s"$unitPath/runtime/param/em/$emPath/$name"
