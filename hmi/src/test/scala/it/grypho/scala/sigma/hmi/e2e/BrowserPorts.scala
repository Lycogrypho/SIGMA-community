package it.grypho.scala.sigma.hmi.e2e

import it.grypho.scala.sigma.hmi.HmiServer
import it.grypho.scala.sigma.persistence.SigmaProject

import scala.collection.mutable.ListBuffer

/** Ports a browser refuses to connect to, and a bind that avoids them (SIGMA §1.17).
  *
  * SIGMA §1.11 moved every test server to `port = 0` so the OS picks a free port,
  * which removed fixed-port collisions. It introduced a rarer failure in its
  * place: Firefox **blocks outbound connections to about eighty well-known
  * ports** (see `netwerk/base/nsIOService.cpp`, `gBadPortList`), so when the OS
  * happens to hand one of those to a test server the browser never reaches it
  * and the test fails with `about:neterror?e=deniedPortAccess` — observed on
  * `LayoutE2ESpec` at port 1720, passing on the next run.
  *
  * The fix is to look at the port after binding and bind again if it is one of
  * the blocked ones; the OS does not hand back the same port while the previous
  * socket is still held, so a handful of attempts makes the probability
  * negligible.  Only browser-driven code needs this — `port = 0` on its own
  * remains right for every other test server, which speaks HTTP directly.
  *
  * The alternative — setting `network.security.ports.banned.override` in the
  * geckodriver profile — was rejected: it relaxes browser security settings to
  * work around a test-harness choice, and SIGMA §5.19 chose this stack specifically to
  * avoid that kind of environment fiddling.
  */
object BrowserPorts:

  /** Ports Firefox refuses to connect to over http/https.
    *
    * Transcribed from `gBadPortList` in Mozilla's `netwerk/base/nsIOService.cpp`.
    * The list is stable and public, and being over-inclusive costs nothing here:
    * a port wrongly listed is merely rebound.
    */
  val Blocked: Set[Int] = Set(
    1,     // tcpmux
    7,     // echo
    9,     // discard
    11,    // systat
    13,    // daytime
    15,    // netstat
    17,    // qotd
    19,    // chargen
    20,    // ftp-data
    21,    // ftp-control
    22,    // ssh
    23,    // telnet
    25,    // smtp
    37,    // time
    42,    // name
    43,    // nicname
    53,    // domain
    69,    // tftp
    77,    // priv-rjs
    79,    // finger
    87,    // ttylink
    95,    // supdup
    101,   // hostriame
    102,   // iso-tsap
    103,   // gppitnp
    104,   // acr-nema
    109,   // pop2
    110,   // pop3
    111,   // sunrpc
    113,   // auth
    115,   // sftp
    117,   // uucp-path
    119,   // nntp
    123,   // ntp
    135,   // loc-srv / epmap
    137,   // netbios
    138,   // netbios
    139,   // netbios
    143,   // imap2
    161,   // snmp
    179,   // bgp
    389,   // ldap
    427,   // afp (alternate)
    465,   // smtp (submissions)
    512,   // print / exec
    513,   // login
    514,   // shell
    515,   // printer
    526,   // tempo
    530,   // courier
    531,   // chat
    532,   // netnews
    540,   // uucp
    548,   // afp
    554,   // rtsp
    556,   // remotefs
    563,   // nntp+ssl
    587,   // smtp (outgoing)
    601,   // syslog-conn
    636,   // ldap+ssl
    989,   // ftps-data
    990,   // ftps
    993,   // imap+ssl
    995,   // pop3+ssl
    1719,  // h323gatestat
    1720,  // h323hostcall  ← the one actually observed
    1723,  // pptp
    2049,  // nfs
    3659,  // apple-sasl
    4045,  // lockd
    4190,  // sieve
    5060,  // sip
    5061,  // sips
    6000,  // x11
    6566,  // sane-port
    6665,  // irc (alternate)
    6666,  // irc (alternate)
    6667,  // irc (default)
    6668,  // irc (alternate)
    6669,  // irc (alternate)
    6679,  // osaut
    6697,  // irc+tls
    10080  // amanda
  )

  /** True when a browser would refuse to connect to `port`. */
  def isBlocked(port: Int): Boolean = Blocked.contains(port)

  /** How many binds to try before giving up. Each attempt holds the port it
    * rejected until the whole search ends, so the OS cannot offer the same
    * blocked port twice — eight attempts is far more than the list warrants. */
  val MaxAttempts: Int = 8

  /** Starts an [[HmiServer]] on an OS-assigned port a browser will actually
    * connect to.
    *
    * The returned server is already started; the caller stops it as usual. Any
    * server bound to a blocked port along the way is stopped before returning,
    * so nothing is leaked whether the search succeeds or fails.
    *
    * @throws IllegalStateException if every attempt landed on a blocked port,
    *         which is a bug worth seeing rather than a flake worth retrying.
    */
  def startOnConnectablePort(project: SigmaProject, token: Option[String] = None): HmiServer =
    startOnConnectablePort(project, isBlocked, MaxAttempts, token)

  /** The endpoint the server's simulation binds its OPC server to: a free port, never
    * the default 4840, so a browser test that starts a run (SIGMA F_0004 step 6) cannot collide
    * with another server. The browser never connects to it, so the blocked list does
    * not apply. */
  private def freeSimEndpoint(): String =
    val s = new java.net.ServerSocket(0)
    try s"opc.tcp://127.0.0.1:${s.getLocalPort}/sigma" finally s.close()

  /** Seam for [[BrowserPortsSpec]]: the same search with the "is this port
    * blocked" question and the attempt budget supplied by the caller, so the
    * retry and give-up paths can be exercised without waiting for the OS to
    * hand out a blocked port by chance. */
  private[e2e] def startOnConnectablePort(
      project: SigmaProject,
      blocked: Int => Boolean,
      maxAttempts: Int,
      token: Option[String]
  ): HmiServer =
    val rejected = ListBuffer.empty[HmiServer]
    try
      var chosen: Option[HmiServer] = None
      var attempt = 0
      while chosen.isEmpty && attempt < maxAttempts do
        attempt += 1
        val hmi = new HmiServer(project, None, port = 0, simOpcEndpoint = freeSimEndpoint(), authToken = token)
        hmi.start()
        if blocked(hmi.boundPort) then rejected += hmi else chosen = Some(hmi)
      chosen.getOrElse(
        throw new IllegalStateException(
          s"after $maxAttempts binds every OS-assigned port was one a browser blocks " +
            s"(${rejected.map(_.boundPort).mkString(", ")}) — that is not chance, so something " +
            "is wrong with the port search rather than with this run"
        )
      )
    finally
      rejected.foreach(s => try s.stop() catch case _: Throwable => ())
