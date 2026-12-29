package it.grypho.scala.sigma.comm

import org.eclipse.milo.opcua.stack.core.security.SecurityPolicy
import org.eclipse.milo.opcua.stack.core.types.enumerated.MessageSecurityMode
import org.eclipse.milo.opcua.stack.core.util.CertificateUtil
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.{Files, Path}
import java.nio.file.attribute.{PosixFileAttributeView, PosixFilePermissions}
import java.util.Comparator
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*

/** SIGMA F_0094: the PKI directory and the client's security settings, without a server. */
class OpcPkiSpec extends AnyFunSpec with Matchers:

  private val Password = "changeit".toCharArray

  private def withDir(body: Path => Unit): Unit =
    val root = Files.createTempDirectory("sigma-pki")
    try body(root)
    finally
      val walk = Files.walk(root)
      try walk.sorted(Comparator.reverseOrder[Path]()).forEach(p => Files.deleteIfExists(p))
      finally walk.close()

  describe("OpcPki"):

    it("makes a certificate on first use and returns the same one after, from a new instance"):
      withDir { dir =>
        val first = new OpcPki(dir, Password).ownCertificate("client", "urn:test:sigma:comm", Vector("localhost", "127.0.0.1"))
        Files.exists(dir.resolve("own/client.pfx")) shouldBe true
        Files.exists(dir.resolve("own/client.der")) shouldBe true
        val again = new OpcPki(dir, Password).ownCertificate("client", "urn:other", Vector("elsewhere"))
        again.thumbprint shouldBe first.thumbprint
        again.applicationUri shouldBe "urn:test:sigma:comm"
        again.keyPair.getPrivate.getEncoded shouldBe first.keyPair.getPrivate.getEncoded
      }

    // F_0031 — two first runs wrote one temporary file, and each kept the key it had made.
    it("gives every one of several first runs at once the certificate that is kept"):
      withDir { dir =>
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try
          val runs = Vector.fill(4)(pool.submit(() =>
            new OpcPki(dir, Password).ownCertificate("client", "urn:x", Vector("localhost")).thumbprint))
          val got  = runs.map(_.get(60, java.util.concurrent.TimeUnit.SECONDS)).distinct
          got shouldBe Vector(new OpcPki(dir, Password).ownCertificate("client", "urn:x", Vector.empty).thumbprint)
        finally pool.shutdownNow()
        val left = Files.list(dir.resolve("own"))
        try left.iterator.asScala.map(_.getFileName.toString).toSet shouldBe Set("client.pfx", "client.der")
        finally left.close()
      }

    // F_0031 — it was 0644 under the usual umask. Windows has no such permissions to check.
    it("keeps the private key from other accounts"):
      withDir { dir =>
        new OpcPki(dir, Password).ownCertificate("client", "urn:x", Vector("localhost"))
        val store = dir.resolve("own/client.pfx")
        if Files.getFileStore(store).supportsFileAttributeView(classOf[PosixFileAttributeView]) then
          PosixFilePermissions.toString(Files.getPosixFilePermissions(store)) shouldBe "rw-------"
        else Files.exists(store) shouldBe true
      }

    it("names the application URI, DNS names and IP addresses it is given"):
      withDir { dir =>
        val own = new OpcPki(dir, Password).ownCertificate("server", "urn:sigma:x", Vector("localhost", "127.0.0.1", "plc-01"))
        CertificateUtil.getSanUri(own.certificate).toScala shouldBe Some("urn:sigma:x")
        CertificateUtil.getSanDnsNames(own.certificate).asScala should contain allOf ("localhost", "plc-01")
        CertificateUtil.getSanIpAddresses(own.certificate).asScala should contain("127.0.0.1")
        own.thumbprint should fullyMatch regex "[0-9A-F]{40}"
      }

    it("refuses to open its key store with the wrong password"):
      withDir { dir =>
        new OpcPki(dir, Password).ownCertificate("client", "urn:x", Vector("localhost"))
        val e = intercept[IllegalStateException](new OpcPki(dir, "wrong".toCharArray).ownCertificate("client", "urn:x", Vector.empty))
        e.getMessage should include("client.pfx")
      }

    it("trusts a certificate, and says when no rejected one has a thumbprint"):
      withDir { dir =>
        val pki  = new OpcPki(dir.resolve("mine"), Password)
        val peer = new OpcPki(dir.resolve("peer"), Password).ownCertificate("server", "urn:peer", Vector("localhost"))
        pki.trusted shouldBe empty
        pki.trust(peer.certificate)
        pki.trusted.map(OpcPki.thumbprint) shouldBe Vector(peer.thumbprint)
        // The layout OpcPki's Scaladoc tells the engineer: Milo's, under the directory.
        val walk = Files.walk(dir.resolve("mine"))
        val tree = try walk.iterator.asScala.filter(Files.isDirectory(_)).map(p => dir.resolve("mine").relativize(p).toString.replace('\\', '/')).toSet finally walk.close()
        tree should contain allOf ("trusted/certs", "trusted/crl", "issuer/certs", "issuer/crl")
        pki.rejected shouldBe empty
        pki.trustRejected(peer.thumbprint) shouldBe false
      }

    it("normalises a thumbprint as an engineer types it"):
      OpcPki.normalise("ab:cd-ef 01") shouldBe "ABCDEF01"

    it("refuses a certificate name that is not a plain file name"):
      withDir { dir =>
        an[IllegalArgumentException] should be thrownBy new OpcPki(dir, Password).ownCertificate("../x", "urn:x", Vector.empty)
      }

  describe("OpcSecurity"):

    it("is anonymous and unsecured only as OpcSecurity.anonymous says"):
      OpcSecurity.anonymous.policy shouldBe SecurityPolicy.None
      OpcSecurity.anonymous.identity shouldBe OpcIdentity.Anonymous
      OpcSecurity.anonymous.ownCertificate shouldBe None

    it("refuses the deprecated policies"):
      withDir { dir =>
        an[IllegalArgumentException] should be thrownBy
          OpcSecurity(SecurityPolicy.Basic128Rsa15, MessageSecurityMode.Sign, OpcIdentity.Anonymous, Some(new OpcPki(dir, Password)))
      }

    it("pairs policy None with mode None and nothing else"):
      an[IllegalArgumentException] should be thrownBy
        OpcSecurity(SecurityPolicy.None, MessageSecurityMode.Sign, OpcIdentity.Anonymous, None)

    it("needs a PKI directory for a secured channel"):
      an[IllegalArgumentException] should be thrownBy
        OpcSecurity(SecurityPolicy.Basic256Sha256, MessageSecurityMode.Sign, OpcIdentity.Anonymous, None)

    it("sends a password only over a secured channel, and never prints it"):
      val user = OpcIdentity.UserName("op", "secret".toCharArray)
      an[IllegalArgumentException] should be thrownBy OpcSecurity(SecurityPolicy.None, MessageSecurityMode.None, user, None)
      user.toString shouldBe "user 'op'"
      user.toString should not include "secret"
