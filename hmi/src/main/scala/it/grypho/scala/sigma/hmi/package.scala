package it.grypho.scala.sigma

/** The HMI server: the browser editor's back end, the simulation's controller, and the clients
  * that read a real or soft PLC.
  *
  * [[it.grypho.scala.sigma.hmi.HmiServer HmiServer]] serves the embedded browser bundle and the
  * REST and server-sent-event endpoints: the project ([[it.grypho.scala.sigma.hmi.project]]), the
  * P&ID layout (`LayoutApi`), the simulation (`SimController`) and live values (`HmiApi`). Values
  * reach it through a `ValueSource`: the simulation, an OPC UA server through
  * [[it.grypho.scala.sigma.comm.OpcClient OpcClient]] and
  * [[it.grypho.scala.sigma.comm.OpcValueSource OpcValueSource]], or Modbus TCP through
  * [[it.grypho.scala.sigma.comm.ModbusValueSource ModbusValueSource]] — `sigma-comm`'s clients
  * since SIGMA F_0093. It binds the loopback
  * address unless told otherwise, and refuses a cross-site request. The published guide is the
  * page *OPC UA and the HMI*.
  */
package object hmi
