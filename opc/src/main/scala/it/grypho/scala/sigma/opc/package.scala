package it.grypho.scala.sigma

/** SIGMA's OPC UA server, on Eclipse Milo: a simulation reached as a controller is.
  *
  * [[it.grypho.scala.sigma.opc.OpcServer OpcServer]] serves two namespaces:
  * [[it.grypho.scala.sigma.opc.SigmaNamespace SigmaNamespace]], the model's runtime tags and
  * PackTags under the node paths `NodePaths` assigns, and
  * [[it.grypho.scala.sigma.opc.ScadaNamespace ScadaNamespace]], each controller's SCADA blocks at
  * the addresses `ScadaAddresses` gives the SCADA exports — so one SCADA configuration works
  * against the simulation and the plant. Values come from a `ValueSource`; `MapValueSource` is the
  * in-memory one. The server is anonymous. The published guide is the page *OPC UA and the HMI*.
  */
package object opc
