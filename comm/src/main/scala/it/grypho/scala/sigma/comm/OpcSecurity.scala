package it.grypho.scala.sigma.comm

import org.eclipse.milo.opcua.stack.core.security.SecurityPolicy
import org.eclipse.milo.opcua.stack.core.types.enumerated.{MessageSecurityMode, UserTokenType}
import org.eclipse.milo.opcua.stack.core.types.structured.EndpointDescription

import java.security.PrivateKey
import java.security.cert.X509Certificate
import scala.jdk.OptionConverters.*

/** Who an [[OpcClient]] says it is when it opens a session (SIGMA F_0094). The secret is the caller's:
  * `comm` keeps none and writes none down. */
enum OpcIdentity:
  case Anonymous
  case UserName(user: String, password: Array[Char])
  case X509(certificate: X509Certificate, key: PrivateKey)

  /** The token type a server's endpoint must offer for this identity. */
  def tokenType: UserTokenType = this match
    case Anonymous      => UserTokenType.Anonymous
    case UserName(_, _) => UserTokenType.UserName
    case X509(_, _)     => UserTokenType.Certificate

  /** Names the identity, never its secret. */
  override def toString: String = this match
    case Anonymous      => "anonymous"
    case UserName(u, _) => s"user '$u'"
    case X509(c, _)     => s"certificate ${OpcPki.subject(c)}"

/** How an [[OpcClient]] connects (SIGMA F_0094): the channel's security policy and mode, the identity
  * of the session, and the directory its certificate and trust list live in.
  *
  * Required by `OpcClient`, never defaulted: [[OpcSecurity.anonymous]] is spelled where it is
  * meant — toward SIGMA's own loopback server — so an unsecured connection is always a choice in
  * the source.
  *
  * @param policy          `None`, `Basic256Sha256`, `Aes128_Sha256_RsaOaep` or
  *                        `Aes256_Sha256_RsaPss`; the deprecated `Basic128Rsa15` and `Basic256`
  *                        are refused
  * @param mode            `None` with policy `None` and only with it; otherwise `Sign` or
  *                        `SignAndEncrypt`
  * @param identity        the session's identity; a user name or a certificate only over a
  *                        secured channel
  * @param pki             where the client's certificate and trust list are; required by every
  *                        policy but `None`
  * @param applicationUri  the URI the client's certificate names when it is first made
  */
final case class OpcSecurity(
  policy: SecurityPolicy,
  mode: MessageSecurityMode,
  identity: OpcIdentity,
  pki: Option[OpcPki],
  applicationUri: String = OpcSecurity.DefaultApplicationUri
):
  require(OpcSecurity.Policies.contains(policy), s"security policy $policy is not supported; use one of ${OpcSecurity.Policies.mkString(", ")}")
  require(mode != MessageSecurityMode.Invalid, "security mode Invalid is not a mode")
  require((policy == SecurityPolicy.None) == (mode == MessageSecurityMode.None),
    s"security policy None goes with mode None and only with it, not $policy with $mode")
  require(policy == SecurityPolicy.None || pki.isDefined, s"policy $policy needs the PKI directory the client's certificate is kept in")
  require(identity == OpcIdentity.Anonymous || policy != SecurityPolicy.None,
    s"the $identity identity is sent only over a secured channel")

  /** The client's own certificate, made on first call (and first connection) under [[pki]]:
    * its thumbprint is what the engineer trusts on the PLC. `None` without a PKI directory. */
  def ownCertificate: Option[OwnCertificate] =
    pki.map(_.ownCertificate(OpcSecurity.CertificateName, applicationUri, OpcPki.localHosts))

  /** What this asks of a server, as [[OpcSecurity.describe]] writes what it offers. */
  def wanted: String = s"${OpcSecurity.policyName(policy.getUri)}/$mode with ${identity.tokenType}"

  /** The endpoint among `offered` with this policy, mode and identity's token type, the one at
    * `host` first: a server bound to every interface offers each endpoint once per host name. */
  def select(offered: Seq[EndpointDescription], host: String): Option[EndpointDescription] =
    val matching = offered.filter { e =>
      e.getSecurityPolicyUri == policy.getUri && e.getSecurityMode == mode &&
        Option(e.getUserIdentityTokens).exists(_.exists(_.getTokenType == identity.tokenType))
    }
    matching.find(e => OpcSecurity.hostOf(e.getEndpointUrl).contains(host)).orElse(matching.headOption)

object OpcSecurity:

  /** The policies a client may ask for: OPC UA's current ones. Before [[anonymous]], whose
    * construction reads it. */
  val Policies: Vector[SecurityPolicy] =
    // SIGMA F_0109: by the names `sigma-signals` lists, so a controller's connection data, the ACA's
    // configuration and this client offer the same policies.
    it.grypho.scala.sigma.signals.OpcUaSecurityNames.Policies.map(SecurityPolicy.valueOf)

  /** No security, no identity: SIGMA's own loopback server (SIGMA §5.64), or a test bench. */
  val anonymous: OpcSecurity =
    OpcSecurity(SecurityPolicy.None, MessageSecurityMode.None, OpcIdentity.Anonymous, None)

  /** The name of the client's certificate under the PKI directory's `own/`. */
  val CertificateName: String = "client"

  /** The application URI a client certificate names unless the caller gives one. */
  def DefaultApplicationUri: String =
    s"urn:${OpcPki.localHosts.lastOption.getOrElse("localhost")}:sigma:comm"

  /** An endpoint as an error message lists it: policy, mode, token types and URL. */
  def describe(e: EndpointDescription): String =
    val tokens = Option(e.getUserIdentityTokens).map(_.toVector.map(_.getTokenType.toString).distinct).getOrElse(Vector.empty)
    s"${policyName(e.getSecurityPolicyUri)}/${e.getSecurityMode} [${tokens.mkString(", ")}] at ${e.getEndpointUrl}"

  private[comm] def policyName(uri: String): String =
    SecurityPolicy.fromUriSafe(uri).toScala.map(_.toString).getOrElse(uri)

  private[comm] def hostOf(url: String): Option[String] =
    try Option(new java.net.URI(url).getHost)
    catch case _: java.net.URISyntaxException => None

/** An [[OpcClient]] connection the other side refused, or could not offer, for a reason of
  * security (SIGMA F_0094). Never retried: the caller — or the engineer — decides. */
sealed abstract class OpcRefused(message: String) extends RuntimeException(message)

/** The server offers no endpoint with the policy, mode and token type asked for. */
final class EndpointNotOffered(val endpointUrl: String, val wanted: String, val offered: Vector[String])
  extends OpcRefused(
    s"$endpointUrl offers no endpoint for $wanted; it offers: " +
      (if offered.isEmpty then "nothing" else offered.mkString("; "))
  )

/** The server's certificate is not trusted (or failed another check): it is in the PKI
  * directory's `rejected/`, for the engineer to compare with the PLC and trust. */
final class ServerCertificateRefused(val subject: String, val thumbprint: String, val reason: String)
  extends OpcRefused(s"server certificate $subject (SHA-1 $thumbprint) refused: $reason")

/** The server refused the session's identity: a wrong password, an unknown user or certificate. */
final class IdentityRefused(val identity: String, val reason: String)
  extends OpcRefused(s"the server refused $identity: $reason")
