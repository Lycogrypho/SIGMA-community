package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.comm.{OpcClient, OpcSecurity}

/** An OPC UA client for a test that reaches a server in its own JVM (SIGMA F_0199). Discovery is
  * bounded generously, as `claude/testing.md` asks of a wait for something that must happen: the
  * full suite's load once held a discovery past the 10 s a client allows by default. The wait
  * ends as soon as the server answers, so only a loaded run ever uses the bound. */
object OpcTestClient:

  /** The discovery bound of every test client. */
  val DiscoverySeconds: Long = 30L

  def apply(url: String, security: OpcSecurity = OpcSecurity.anonymous): OpcClient =
    OpcClient(url, security, DiscoverySeconds)
