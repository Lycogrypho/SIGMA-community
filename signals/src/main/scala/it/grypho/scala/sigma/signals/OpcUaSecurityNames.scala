package it.grypho.scala.sigma.signals

/** The OPC UA security policies and message security modes SIGMA connects with, by the names
  * OPC UA, Eclipse Milo and AIACE's ACA configuration all spell them (SIGMA F_0109): the one list.
  * `sigma-comm`'s client maps them to Milo's types; a controller's connection data and the ACA
  * configuration file are checked against them.
  */
object OpcUaSecurityNames:

  /** No security: the policy and the mode that go together, and only together. */
  val NoSecurity: String = "None"

  /** The policies, `None` first. OPC UA's deprecated `Basic128Rsa15` and `Basic256` are not
    * offered. */
  val Policies: Vector[String] = Vector(NoSecurity, "Basic256Sha256", "Aes128_Sha256_RsaOaep", "Aes256_Sha256_RsaPss")

  /** The message security modes, `None` first. */
  val Modes: Vector[String] = Vector(NoSecurity, "Sign", "SignAndEncrypt")
