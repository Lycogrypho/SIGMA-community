package it.grypho.scala.sigma.opc

import it.grypho.scala.sigma.comm.*
import org.eclipse.milo.opcua.sdk.server.OpcUaServer
import org.eclipse.milo.opcua.stack.core.security.SecurityPolicy
import org.eclipse.milo.opcua.stack.core.types.enumerated.MessageSecurityMode
import org.scalatest.concurrent.Eventually.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.time.{Millis, Seconds, Span}

import java.nio.file.{Files, Path}
import java.util.Comparator
import java.util.concurrent.{CompletableFuture, ExecutionException}
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*

/** SIGMA F_0094: `comm.OpcClient` against `OpcServer`'s opt-in security. Endpoint selection, the
  * server's certificate refused until trusted, user-name and X.509 identities, and the client's
  * certificate kept across starts. */
class OpcSecuritySpec extends AnyFunSpec with Matchers:

  private val Password = "changeit".toCharArray
  private val OpcUaNs  = "http://opcfoundation.org/UA/"

  /** Two fresh PKI directories, the server's and the client's, removed afterwards. */
  private def withPkis(body: (OpcPki, OpcPki) => Unit): Unit =
    val root = Files.createTempDirectory("sigma-pki")
    try body(new OpcPki(root.resolve("server"), Password), new OpcPki(root.resolve("client"), Password))
    finally
      val walk = Files.walk(root)
      try walk.sorted(Comparator.reverseOrder[Path]()).forEach(p => Files.deleteIfExists(p))
      finally walk.close()

  /** A secured server, started once it and `trusting` (a client's security and PKI) trust each
    * other: the server reads its trust list when it starts. */
  private def withServer(security: ServerSecurity, name: String, trusting: Option[(OpcSecurity, OpcPki)] = None)(
    body: OpcServer => Unit
  ): Unit =
    val server = new OpcServer(OpcServerConfig(port = 0, serverName = name, security = Some(security)))
    trusting.foreach { (client, clientPki) =>
      client.ownCertificate.foreach(c => security.pki.trust(c.certificate))
      server.certificate.foreach(c => clientPki.trust(c.certificate))
    }
    server.start()
    try body(server)
    finally server.stop()

  /** Connects, proves the session works with a read, and disconnects. */
  private def session(url: String, security: OpcSecurity): Unit =
    val client = new OpcClient(url, security, discoverySeconds = 30L)   // SIGMA F_0199: generous under load
    client.connect()
    try client.namespaceIndex(OpcUaNs) shouldBe 0
    finally client.disconnect()

  private def secured(pki: OpcPki, mode: MessageSecurityMode, identity: OpcIdentity = OpcIdentity.Anonymous) =
    OpcSecurity(SecurityPolicy.Basic256Sha256, mode, identity, Some(pki))

  // SIGMA F_0109: the client offers exactly the policies and modes a controller's connection data may name.
  describe("the policies and modes a client may ask for"):
    it("are the names sigma-signals lists, in its order"):
      OpcSecurity.Policies.map(_.name) shouldBe _root_.it.grypho.scala.sigma.signals.OpcUaSecurityNames.Policies
      _root_.it.grypho.scala.sigma.signals.OpcUaSecurityNames.Modes.map(MessageSecurityMode.valueOf) shouldBe
        Vector(MessageSecurityMode.None, MessageSecurityMode.Sign, MessageSecurityMode.SignAndEncrypt)

  describe("An OpcClient against a secured OpcServer"):

    it("is refused an unsecured anonymous session by a Sign-only server, told what it offers"):
      withPkis { (serverPki, _) =>
        val sec = ServerSecurity(serverPki, Vector(SecurityPolicy.Basic256Sha256 -> MessageSecurityMode.Sign), users = Map("op" -> "pw"))
        withServer(sec, "sec-offer") { server =>
          val e = intercept[EndpointNotOffered](session(server.endpointUrl, OpcSecurity.anonymous))
          e.offered should not be empty
          e.getMessage should include("Basic256Sha256/Sign [UserName]")
          e.wanted should include("None/None")
        }
      }

    it("refuses an untrusted server by name and thumbprint, and accepts it once trusted"):
      withPkis { (serverPki, clientPki) =>
        val client = secured(clientPki, MessageSecurityMode.Sign)
        client.ownCertificate.foreach(c => serverPki.trust(c.certificate))
        val sec = ServerSecurity(serverPki, Vector(SecurityPolicy.Basic256Sha256 -> MessageSecurityMode.Sign), allowAnonymous = true)
        withServer(sec, "sec-trust") { server =>
          val serverThumb = server.certificate.map(_.thumbprint).getOrElse(fail("no server certificate"))
          val e = intercept[ServerCertificateRefused](session(server.endpointUrl, client))
          e.thumbprint shouldBe serverThumb
          e.subject should include("CN=server")
          clientPki.rejected.map(OpcPki.thumbprint) should contain(serverThumb)

          clientPki.trustRejected(e.thumbprint.toLowerCase.grouped(2).mkString(":")) shouldBe true
          clientPki.rejected.map(OpcPki.thumbprint) should not contain serverThumb
          noException should be thrownBy session(server.endpointUrl, client)
        }
      }

    it("opens a SignAndEncrypt session with a user name, and refuses a wrong password"):
      withPkis { (serverPki, clientPki) =>
        val sec = ServerSecurity(serverPki, Vector(SecurityPolicy.Basic256Sha256 -> MessageSecurityMode.SignAndEncrypt), users = Map("op" -> "pw"))
        val good = secured(clientPki, MessageSecurityMode.SignAndEncrypt, OpcIdentity.UserName("op", "pw".toCharArray))
        val bad  = secured(clientPki, MessageSecurityMode.SignAndEncrypt, OpcIdentity.UserName("op", "nope".toCharArray))
        withServer(sec, "sec-user", Some(good -> clientPki)) { server =>
          noException should be thrownBy session(server.endpointUrl, good)
          val e = intercept[IdentityRefused](session(server.endpointUrl, bad))
          e.identity shouldBe "user 'op'"
          e.getMessage should not include "nope"
        }
      }

    it("opens a session with an X.509 identity the server accepts"):
      withPkis { (serverPki, clientPki) =>
        val user = clientPki.ownCertificate("operator", "urn:sigma:test:operator", Vector("localhost"))
        val sec  = ServerSecurity(serverPki, Vector(SecurityPolicy.Basic256Sha256 -> MessageSecurityMode.Sign), userCertificates = Vector(user.certificate))
        val client = secured(clientPki, MessageSecurityMode.Sign, OpcIdentity.X509(user.certificate, user.keyPair.getPrivate))
        withServer(sec, "sec-x509", Some(client -> clientPki)) { server =>
          noException should be thrownBy session(server.endpointUrl, client)
        }
      }

    it("is refused when the server does not trust the client, whose certificate the server keeps in rejected/"):
      withPkis { (serverPki, clientPki) =>
        val client = secured(clientPki, MessageSecurityMode.Sign)
        val sec    = ServerSecurity(serverPki, Vector(SecurityPolicy.Basic256Sha256 -> MessageSecurityMode.Sign), allowAnonymous = true)
        withServer(sec, "sec-untrusted-client") { server =>
          server.certificate.foreach(c => clientPki.trust(c.certificate))
          an[Exception] should be thrownBy session(server.endpointUrl, client)
          val clientThumb = client.ownCertificate.map(_.thumbprint).getOrElse(fail("no client certificate"))
          serverPki.rejected.map(OpcPki.thumbprint) should contain(clientThumb)
        }
      }

    it("keeps the client's certificate across two starts, so a server trusts it once"):
      withPkis { (serverPki, clientPki) =>
        val first = secured(clientPki, MessageSecurityMode.Sign)
        val sec   = ServerSecurity(serverPki, Vector(SecurityPolicy.Basic256Sha256 -> MessageSecurityMode.Sign), allowAnonymous = true)
        withServer(sec, "sec-restart", Some(first -> clientPki)) { server =>
          session(server.endpointUrl, first)
          // A second start: a new PKI object over the same directory, as a restarted ACA has.
          val again = secured(new OpcPki(clientPki.dir, Password), MessageSecurityMode.Sign)
          again.ownCertificate.map(_.thumbprint) shouldBe first.ownCertificate.map(_.thumbprint)
          noException should be thrownBy session(server.endpointUrl, again)
        }
      }

  // SIGMA F_0183 — a start that fails releases what it took, whichever step failed: the Milo server it
  // built is shut down, and the trust list it opened is closed.
  describe("A failed OpcServer.start"):

    /** The trust lists' directory watchers alive now, one per open trust list. */
    def watchers(): Set[Thread] =
      Thread.getAllStackTraces.keySet.asScala.filter(t => t.isAlive && t.getName == "milo-trust-list-watcher").toSet

    it("shuts down the server whose startup failed"):
      val shutdowns = new AtomicInteger()
      val server = new OpcServer(OpcServerConfig(port = 0, serverName = "fail-startup"), (c, t) =>
        new OpcUaServer(c, t):
          override def startup(): CompletableFuture[OpcUaServer] =
            CompletableFuture.failedFuture(new IllegalStateException("startup refused"))
          override def shutdown(): CompletableFuture[OpcUaServer] =
            shutdowns.incrementAndGet()
            CompletableFuture.completedFuture(this)
      )
      intercept[ExecutionException](server.start()).getCause.getMessage shouldBe "startup refused"
      shutdowns.get shouldBe 1
      noException should be thrownBy server.stop()

    it("closes the trust list it opened when the server cannot be built"):
      withPkis { (serverPki, _) =>
        val sec    = ServerSecurity(serverPki, Vector(SecurityPolicy.Basic256Sha256 -> MessageSecurityMode.Sign), allowAnonymous = true)
        val before = watchers()
        var opened = Set.empty[Thread]
        val server = new OpcServer(OpcServerConfig(port = 0, serverName = "fail-build", security = Some(sec)), (_, _) =>
          opened = watchers() -- before
          throw new IllegalStateException("cannot build")
        )
        intercept[IllegalStateException](server.start()).getMessage shouldBe "cannot build"
        opened should not be empty
        eventually(timeout(Span(30, Seconds)), interval(Span(50, Millis))) {
          opened.filter(_.isAlive) shouldBe empty
        }
      }
