package it.grypho.scala.sigma

/** The vocabulary a reader and a writer of live process values share, and nothing else (SIGMA F_0093).
  *
  * The port — [[it.grypho.scala.sigma.signals.ValueSource ValueSource]] with its
  * [[it.grypho.scala.sigma.signals.Tag Tag]], [[it.grypho.scala.sigma.signals.SignalValue SignalValue]],
  * [[it.grypho.scala.sigma.signals.Subscription Subscription]] and
  * [[it.grypho.scala.sigma.signals.WriteResult WriteResult]] — and the wire facts both ends of a
  * Modbus link spell: [[it.grypho.scala.sigma.signals.ModbusRegister ModbusRegister]] and
  * [[it.grypho.scala.sigma.signals.WordOrder WordOrder]].
  *
  * It depends on nothing. `core` re-exports every type here from `core.behavior`, so the model
  * and the clients of `sigma-comm` name one definition; AIACE's controller application uses the
  * clients without SIGMA's model.
  */
package object signals
