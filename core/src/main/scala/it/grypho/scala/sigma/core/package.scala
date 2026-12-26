package it.grypho.scala.sigma

/** SIGMA's model: what a project is, independent of any controller, file format or simulation.
  *
  * The model lives in [[it.grypho.scala.sigma.core.behavior behavior]]: the ISA-88 hierarchy of
  * cells, units, equipment modules and control modules; unit, equipment-module and cell classes;
  * phases and the PackML state machine; conditions; the controllers, the interfaces between them
  * and the devices outside the project; and the validation every project passes before anything
  * is derived from it.
  *
  * `core` depends on no other SIGMA module and on no library, and every other module reads it.
  * The generated code and the simulation agree because both read the same rules here, not
  * because one calls the other; new capability is usually a new module around `core`, not a
  * change to it. The published guide to the model is the page *The model*.
  */
package object core
