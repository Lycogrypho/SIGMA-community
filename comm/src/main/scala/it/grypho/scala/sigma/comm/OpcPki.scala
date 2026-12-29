package it.grypho.scala.sigma.comm

import org.eclipse.milo.opcua.stack.core.security.{FileBasedCertificateQuarantine, FileBasedTrustListManager}
import org.eclipse.milo.opcua.stack.core.util.{CertificateUtil, SelfSignedCertificateBuilder, SelfSignedCertificateGenerator}

import java.nio.file.{FileAlreadyExistsException, FileSystemException, Files, Path}
import java.security.cert.X509Certificate
import java.security.{KeyPair, KeyStore, PrivateKey}
import java.time.Period
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.Using

/** An OPC UA application's own certificate and the key pair it was made for (SIGMA F_0094). */
final case class OwnCertificate(certificate: X509Certificate, keyPair: KeyPair):

  /** The SHA-1 thumbprint an engineer compares on the other side's trust screen. */
  def thumbprint: String = OpcPki.thumbprint(certificate)

  /** The application URI the certificate names; a session must announce the same one. */
  def applicationUri: String =
    CertificateUtil.getSanUri(certificate).toScala
      .getOrElse(throw IllegalStateException(s"certificate ${OpcPki.subject(certificate)} names no application URI"))

/** The directory an OPC UA application keeps its certificates in (SIGMA F_0094): one definition of the
  * layout for SIGMA's client and its own server.
  *
  *  - `own/<name>.pfx` — the application's certificate and private key, PKCS #12, made on first
  *    use and kept after, for this account alone where the file system has POSIX permissions; `own/<name>.der` beside it, for the engineer to load into the PLC;
  *  - `trusted/certs` and `issuer/certs` (each with a `crl` beside it) — Milo's file-based trust
  *    list: a peer is accepted when its certificate, or its issuer's, is there;
  *  - `rejected/` — every peer certificate refused, for the engineer to inspect and trust.
  *
  * The key store's password is the caller's: the ACA keeps it in its own key store,
  * and nothing here writes it down.
  *
  * @param dir               the directory; created on first use
  * @param keyStorePassword  protects `own/<name>.pfx`
  */
final class OpcPki(val dir: Path, keyStorePassword: Array[Char]):

  private val ownDir      = dir.resolve("own")
  private val rejectedDir = dir.resolve("rejected")

  /** The certificate `name`, loaded when it exists, made otherwise: a self-signed RSA 2048 /
    * SHA-256 certificate naming `applicationUri` and `hosts` (IP literals as addresses, the rest
    * as DNS names), valid [[OpcPki.ValidityYears]] years. Once made, its application URI and host
    * names are fixed: a later call returns it unchanged whatever it is passed. */
  def ownCertificate(name: String, applicationUri: String, hosts: Seq[String]): OwnCertificate =
    require(OpcPki.Name.matches(name), s"certificate name '$name' must match ${OpcPki.Name.regex}")
    val store = ownDir.resolve(s"$name.pfx")
    if Files.exists(store) then load(store, name) else create(store, name, applicationUri, hosts)

  /** Trust `certificate` as a peer from now on. */
  def trust(certificate: X509Certificate): Unit =
    Using.resource(openTrustList())(_.addTrustedCertificate(certificate))

  /** The peer certificates trusted. */
  def trusted: Vector[X509Certificate] =
    Using.resource(openTrustList())(_.getTrustedCertificates.asScala.toVector)

  /** The peer certificates refused so far, newest last as the files sort. */
  def rejected: Vector[X509Certificate] =
    openQuarantine().getRejectedCertificates.asScala.toVector

  /** Move the rejected certificate with `thumbprint` (any case, `:`, `-` or spaces allowed) to
    * the trusted ones; false when none has it. */
  def trustRejected(thumbprint: String): Boolean =
    val wanted     = OpcPki.normalise(thumbprint)
    val quarantine = openQuarantine()
    quarantine.getRejectedCertificates.asScala.find(c => OpcPki.thumbprint(c) == wanted) match
      case Some(cert) =>
        trust(cert)
        quarantine.removeRejectedCertificate(cert)
        true
      case None => false

  /** Milo's trust list over this directory. The caller closes it. */
  def openTrustList(): FileBasedTrustListManager =
    FileBasedTrustListManager.createAndInitialize(dir)

  /** Milo's quarantine over `rejected/`. */
  def openQuarantine(): FileBasedCertificateQuarantine =
    FileBasedCertificateQuarantine.create(rejectedDir)

  private def load(store: Path, name: String): OwnCertificate =
    val ks = KeyStore.getInstance("PKCS12")
    try Using.resource(Files.newInputStream(store))(ks.load(_, keyStorePassword))
    catch case e: java.io.IOException => throw IllegalStateException(s"cannot open $store: ${e.getMessage}", e)
    val key = ks.getKey(name, keyStorePassword) match
      case k: PrivateKey => k
      case _             => throw IllegalStateException(s"$store holds no private key '$name'")
    val cert = ks.getCertificate(name) match
      case c: X509Certificate => c
      case _                  => throw IllegalStateException(s"$store holds no certificate '$name'")
    OwnCertificate(cert, new KeyPair(cert.getPublicKey, key))

  private def create(store: Path, name: String, applicationUri: String, hosts: Seq[String]): OwnCertificate =
    val keyPair = SelfSignedCertificateGenerator.generateRsaKeyPair(OpcPki.KeyBits)
    val builder = new SelfSignedCertificateBuilder(keyPair)
      .setCommonName(name)
      .setOrganization("SIGMA")
      .setApplicationUri(applicationUri)
      .setValidityPeriod(Period.ofYears(OpcPki.ValidityYears))
    hosts.distinct.foreach { h =>
      if OpcPki.isIpLiteral(h) then builder.addIpAddress(h.stripPrefix("[").stripSuffix("]"))
      else builder.addDnsName(h)
    }
    val cert = builder.build()
    Files.createDirectories(ownDir)
    val ks = KeyStore.getInstance("PKCS12")
    ks.load(null, keyStorePassword) // null-ok: KeyStore.load(null, _) makes an empty store
    ks.setKeyEntry(name, keyPair.getPrivate, keyStorePassword, Array(cert))
    // Written beside and moved, so a crash never leaves half a key store to be "loaded". F_0031 —
    // `createTempFile` makes its file 0600 on POSIX, which the move keeps, and under a name of its
    // own: a private key was readable by every account, and two first runs wrote one file.
    val tmp = Files.createTempFile(ownDir, s".$name.", ".tmp")
    try
      Using.resource(Files.newOutputStream(tmp))(ks.store(_, keyStorePassword))
      // Never replaced: when another first run was faster, its certificate is the one kept. A link,
      // since a move on POSIX looks for the target and then renames over whatever is there by now;
      // a file system without links gets the move.
      try Files.createLink(store, tmp)
      catch
        case e: FileAlreadyExistsException                              => throw e
        case _: UnsupportedOperationException | _: FileSystemException => Files.move(tmp, store)
      Files.write(ownDir.resolve(s"$name.der"), cert.getEncoded)
      OwnCertificate(cert, keyPair)
    catch case _: FileAlreadyExistsException => load(store, name)
    finally Files.deleteIfExists(tmp)

object OpcPki:

  /** Years a certificate made here is valid. */
  val ValidityYears: Int = 5

  /** RSA modulus length: what Basic256Sha256 and both Aes policies accept. */
  val KeyBits: Int = 2048

  private val Name = "^[A-Za-z0-9_-]+$".r

  /** A certificate's SHA-1 thumbprint: upper-case hexadecimal, no separators. */
  def thumbprint(certificate: X509Certificate): String =
    CertificateUtil.thumbprint(certificate).bytesOrEmpty.map(b => f"${b & 0xff}%02X").mkString

  /** A thumbprint as an engineer may type it, in the form [[thumbprint]] writes. */
  def normalise(thumbprint: String): String =
    thumbprint.filterNot(c => c == ':' || c == '-' || c.isWhitespace).toUpperCase

  /** A certificate's subject, as RFC 2253 writes it. */
  def subject(certificate: X509Certificate): String =
    certificate.getSubjectX500Principal.getName

  /** This machine's names, for a certificate's host list: loopback and, when the system can say,
    * its host name. */
  def localHosts: Vector[String] =
    val name =
      try Some(java.net.InetAddress.getLocalHost.getHostName).filter(_.nonEmpty)
      catch case _: java.io.IOException => None
    (Vector("localhost", "127.0.0.1") ++ name).distinct

  private val Ipv4 = "^\\d{1,3}(\\.\\d{1,3}){3}$".r

  private def isIpLiteral(host: String): Boolean =
    Ipv4.matches(host) || host.contains(':')
