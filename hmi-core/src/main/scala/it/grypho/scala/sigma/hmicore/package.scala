package it.grypho.scala.sigma

/** The HMI's wire types: what the server and the browser exchange, compiled for the JVM and
  * Scala.js from the same sources.
  *
  * The nodes (`Nodes.scala`) are the model as the browser sees it, the requests
  * (`Requests.scala`) every edit it can ask for; both are uPickle-serialised. The model itself
  * stays JVM-only: when the browser needs a rule the model applies, the rule travels here as data
  * (an address grammar's regular expression, a list of legal commands), never as a second
  * implementation. [[it.grypho.scala.sigma.hmicore.Doubles Doubles]] is the one way a number
  * becomes text on both platforms. Depends on no other SIGMA module.
  */
package object hmicore
