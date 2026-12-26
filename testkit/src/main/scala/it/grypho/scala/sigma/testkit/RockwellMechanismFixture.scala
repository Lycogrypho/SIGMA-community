package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

/** SIGMA F_0061 — the Logix platform of the Rockwell mechanism's specs and the producer their Siemens half reads
  * (SIGMA F_0161 step 7b). */
object RockwellMechanismFixture:

  import InterfaceFixture.project

  val logix = "Rockwell Studio 5000"

  /** A Logix producer, the OPC UA server a Siemens consumer reads. */
  object LogixProducer:
    val conn = Connection(opcUaNamespaceUri = Some("urn:logix:plc1"))
    val p    = project(protocol = Protocol.OpcUa, producer = logix, producerConn = conn)
