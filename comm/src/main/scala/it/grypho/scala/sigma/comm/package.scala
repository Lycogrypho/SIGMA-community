package it.grypho.scala.sigma

/** SIGMA's communication clients, usable without SIGMA's model (SIGMA F_0093).
  *
  * [[it.grypho.scala.sigma.comm.OpcClient OpcClient]] reaches an OPC UA server (Eclipse Milo):
  * browse, read, write and subscribe, single or batched.
  * [[it.grypho.scala.sigma.comm.OpcValueSource OpcValueSource]] and
  * [[it.grypho.scala.sigma.comm.ModbusValueSource ModbusValueSource]] (j2mod) put a controller
  * behind the `signals` port, each reading and writing a set of tags in one request where its
  * protocol allows.
  *
  * It depends on `sigma-signals` only. SIGMA's HMI uses it, and so does AIACE's controller
  * application, which writes a PLC's tags from an edge host.
  */
package object comm
