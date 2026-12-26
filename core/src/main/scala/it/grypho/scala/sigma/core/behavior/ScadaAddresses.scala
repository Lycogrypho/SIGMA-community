package it.grypho.scala.sigma.core.behavior

/** Where the SCADA reaches every member of the SCADA blocks (SIGMA F_0066; SIGMA DesignNotes §5.59): each
  * controller's own OPC UA server, in the namespace it publishes, under the node id its brand
  * spells. One definition, read by the four SCADA exports, by the interface blocks and by the
  * simulation's server, which serves the same node ids in the same namespaces — so one SCADA
  * configuration works against the simulation and the real controllers, an address naming its
  * namespace by URI (`nsu=`), never by an index that differs from server to server.
  *
  * The brand rules live here, beside [[ScadaBlocks]], which holds the members (SIGMA F_0160). A
  * project's controllers are read into a [[ScadaAddresses.Server]] each, and its blocks into
  * [[ScadaAddresses.Point]]s, by `persistence.ScadaPoints`, through `persistence.OpcUaServers`.
  */
object ScadaAddresses:

  /** Where a Siemens OPC UA server publishes PLC variables — third-party sourced (SIGMA DesignNotes
    * §5.54); a controller's connection data overrides it. */
  val SiemensNamespaceUri = "http://www.siemens.com/simatic-s7-opcua"

  /** The global variable list the ST backend declares the SCADA blocks in, which a CODESYS
    * node id names. */
  val IecScadaGvl = "GVL_Scada"

  /** CODESYS's default device name, for a controller whose connection data names none. */
  val DefaultCodesysDevice = "Device"

  /** The namespace SIGMA assumes for a controller that names none and whose brand publishes
    * none SIGMA knows — stated as such in the export, to be replaced by the real one. */
  def fallbackNamespace(ident: String): String = s"urn:sigma:scada:$ident"

  /** The node id a `brand` server gives variable `variable` of block `block`: Siemens quotes
    * each name, CODESYS prefixes its device, the application and the global variable list
    * `gvl`; Logix, and a controller of no known brand, join the two with a dot. The one
    * spelling: the interface blocks read it too (SIGMA F_0201). */
  def nodeId(brand: Option[PlcBrand], device: String, gvl: String, block: String, variable: String): String =
    brand match
      case Some(PlcBrand.Siemens)  => s""""$block"."$variable""""
      case Some(PlcBrand.Iec61131) => s"|var|$device.Application.$gvl.$block.$variable"
      case _                       => s"$block.$variable"

  /** One controller's OPC UA server, as the SCADA connects to it.
    *
    * @param endpoint  its own, else `opc.tcp://<address>:4840`; `None` without either
    * @param assumed       the namespace is [[fallbackNamespace]], not the controller's own
    * @param deviceAssumed the device is [[DefaultCodesysDevice]], the connection data naming none
    *                      (SIGMA F_0189: generated interface code refuses that, an export states it) */
  final case class Server(
      controller:    String,
      ident:         String,
      brand:         Option[PlcBrand],
      endpoint:      Option[String],
      namespaceUri:  String,
      device:        String,
      assumed:       Boolean,
      deviceAssumed: Boolean = false
  )

  /** One member of one block, where the SCADA reaches it. */
  final case class Point(server: Server, block: ScadaBlock, member: ScadaMember):
    def nodeId: String  = ScadaAddresses.nodeId(server.brand, server.device, IecScadaGvl, block.name, member.name)
    def address: String = s"nsu=${server.namespaceUri};s=$nodeId"
    /** The SCADA tag's name, unique in the project: block names carry their controller. */
    def name: String = s"${block.name}_${member.name}"
    /** The PLC variable, as the controller's own logic names it. */
    def symbol: String = s"${block.name}.${member.name}"
    def writable: Boolean = block.direction == ScadaDirection.FromScada

  /** What an integrator needs to point a SCADA connection at `s`, and what SIGMA could not
    * know: one text per controller, beside its tag file. */
  def connectionNote(s: Server): String =
    val lines = Vector(
      s"Controller: ${s.controller} (${s.ident})",
      s"Endpoint: ${s.endpoint.getOrElse("SIGMA:TODO no endpoint and no address in its connection data")}",
      s"Namespace URI: ${s.namespaceUri}") ++
      Option.when(s.assumed)("SIGMA:TODO SIGMA assumed this namespace URI: set the one the controller's OPC UA " +
        "server publishes in its connection data, and generate again.") ++
      Option.when(s.brand.contains(PlcBrand.Iec61131))(s"CODESYS device: ${s.device}") ++
      Option.when(s.brand.contains(PlcBrand.Iec61131) && s.deviceAssumed)("SIGMA:TODO SIGMA assumed CODESYS's " +
        "default device name: set the controller's own in its connection data, and generate again.") ++
      Vector("Addresses name the namespace by URI (nsu=). Written from vendor documentation, not yet " +
        "imported: where the SCADA rejects nsu=, replace it with ns=<index> of that URI on the server.",
        "Against SIGMA's simulation, point the connection at the simulation's endpoint: it serves the " +
          "same node ids in the same namespace.")
    lines.mkString("", "\n", "\n")
