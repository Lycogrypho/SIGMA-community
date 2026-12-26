package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.*

/** Where a controller's OPC UA server is, as its connection data and its PLC say (SIGMA F_0189): its
  * endpoint, the namespace it publishes in, and the device name a CODESYS node id carries. The one
  * reading of them, for the interface blocks (`generators.InterfaceLayout`) and the SCADA exports
  * ([[ScadaPoints]]). Each answers `None` where the data says nothing SIGMA can stand for, and
  * each reader decides what that means: generated code refuses it, a SCADA export assumes a
  * value and says so. Beside the connection data it reads since SIGMA F_0160; the brand rules it
  * applies are [[it.grypho.scala.sigma.core.behavior.ScadaAddresses ScadaAddresses]]'.
  */
object OpcUaServers:

  /** The controller's own endpoint, else `opc.tcp://<address>:4840`; `None` without either. A
    * blank text is none. */
  def endpoint(conn: Connection, plc: Option[PlcConfig]): Option[String] =
    nonBlank(conn.opcUaEndpoint)
      .orElse(plc.map(_.address).filter(_.trim.nonEmpty).map(a => s"opc.tcp://$a:4840"))

  /** The namespace the server publishes its variables in: the controller's own, else its brand's
    * where SIGMA knows one (Siemens). */
  def namespaceUri(conn: Connection, brand: Option[PlcBrand]): Option[String] =
    nonBlank(conn.opcUaNamespaceUri)
      .orElse(Option.when(brand.contains(PlcBrand.Siemens))(ScadaAddresses.SiemensNamespaceUri))

  /** The CODESYS device name the connection data gives; `None` when it gives none. */
  def device(conn: Connection): Option[String] = nonBlank(conn.opcUaDevice)

  private def nonBlank(s: Option[String]): Option[String] = s.filter(_.trim.nonEmpty)
