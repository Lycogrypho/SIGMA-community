package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.*

/** A project's SCADA points and servers (SIGMA F_0066, SIGMA F_0160): its controllers' connection data read
  * into [[it.grypho.scala.sigma.core.behavior.ScadaAddresses.Server ScadaAddresses.Server]]s, and
  * its SCADA blocks into [[it.grypho.scala.sigma.core.behavior.ScadaAddresses.Point ScadaAddresses.Point]]s.
  * The brand rules are `ScadaAddresses`' in `core`; this is the half that reads the project, read
  * by the four SCADA exports, the ACA configuration, the HMI and the simulation's server.
  */
object ScadaPoints:

  /** Controller `controller`'s server in `project`. */
  def server(project: SigmaProject, controller: String): ScadaAddresses.Server =
    val conn  = project.controllers.find(_.name == controller).map(_.conn)
    val plc   = project.plcOf(controller)
    val brand = plc.flatMap(p => PlcBrand.parse(p.brand))
    val ident = ScadaBlocks.ident(controller, project.wiring.ids)
    // SIGMA F_0189 — the one reading of the connection data, which the interface blocks read too.
    val data   = conn.getOrElse(Connection())
    val own    = OpcUaServers.namespaceUri(data, brand)
    val device = OpcUaServers.device(data)
    ScadaAddresses.Server(controller, ident, brand, OpcUaServers.endpoint(data, plc),
      own.getOrElse(ScadaAddresses.fallbackNamespace(ident)), device.getOrElse(ScadaAddresses.DefaultCodesysDevice),
      own.isEmpty, deviceAssumed = device.isEmpty)

  /** Every member of every SCADA block of `project`, controller by controller, in block order. */
  def all(project: SigmaProject): Vector[ScadaAddresses.Point] =
    val blocks = ScadaBlocks.all(project.cells, project.wiring.ids, project.interfaces, project.deviceInterfaces)
    val byCtrl = blocks.groupBy(_.controller)   // SIGMA F_0191 — grouped once, each in block order
    blocks.map(_.controller).distinct.flatMap { c =>
      val s = server(project, c)
      byCtrl(c).flatMap(b => b.members.map(ScadaAddresses.Point(s, b, _)))
    }
