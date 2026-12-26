package it.grypho.scala.sigma.opc

import it.grypho.scala.sigma.comm.{OpcPki, OpcSecurity}
import org.eclipse.milo.opcua.stack.core.security.SecurityPolicy
import org.eclipse.milo.opcua.stack.core.types.enumerated.MessageSecurityMode

import java.security.cert.X509Certificate

/** Opt-in security for [[OpcServer]] (SIGMA F_0094): secured endpoints, the server's certificate and
  * trust list under one PKI directory, and the identities it accepts. Without it the server stays
  * what SIGMA §5.64 decided — one anonymous endpoint with no security, bound to loopback.
  *
  * A client is accepted only when its certificate is in the PKI directory's trust list
  * ([[it.grypho.scala.sigma.comm.OpcPki.trust OpcPki.trust]]); a refused one lands in
  * `rejected/`.
  *
  * @param pki               the server's certificate (`own/server.pfx`), trust list and
  *                          `rejected/`
  * @param endpoints         a policy and mode per endpoint, each one offered at every advertised
  *                          host; the policies are the client's
  *                          ([[it.grypho.scala.sigma.comm.OpcSecurity.Policies OpcSecurity.Policies]])
  * @param users             user names and their passwords: the simulation's bench, not a user
  *                          store
  * @param userCertificates  the certificates accepted as an X.509 identity
  * @param allowAnonymous    whether the endpoints also accept an anonymous session
  */
final case class ServerSecurity(
  pki: OpcPki,
  endpoints: Vector[(SecurityPolicy, MessageSecurityMode)],
  users: Map[String, String] = Map.empty,
  userCertificates: Vector[X509Certificate] = Vector.empty,
  allowAnonymous: Boolean = false
):
  require(endpoints.nonEmpty, "a secured server needs at least one endpoint")
  endpoints.foreach { (policy, mode) =>
    require(OpcSecurity.Policies.contains(policy) && policy != SecurityPolicy.None,
      s"endpoint policy $policy: a secured server offers ${OpcSecurity.Policies.filterNot(_ == SecurityPolicy.None).mkString(", ")}")
    require(mode == MessageSecurityMode.Sign || mode == MessageSecurityMode.SignAndEncrypt,
      s"endpoint mode $mode: a secured endpoint is Sign or SignAndEncrypt")
  }
  require(allowAnonymous || users.nonEmpty || userCertificates.nonEmpty,
    "a secured server must accept some identity: users, user certificates or anonymous")
