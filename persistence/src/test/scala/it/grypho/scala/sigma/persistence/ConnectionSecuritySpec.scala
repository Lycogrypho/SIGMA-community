package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0109: a controller's OPC UA security in its connection data. The defaults, what is
  * refused, both codecs, the format 26 stamp and the project gate. */
class ConnectionSecuritySpec extends AnyFunSpec with Matchers:

  private val user = Connection(opcUaSecurityPolicy = Some("Aes256_Sha256_RsaPss"), opcUaSecurityMode = Some("Sign"),
    opcUaIdentity = Some(OpcUaIdentity.User), opcUaUser = Some("aca"))
  private val open = Connection(opcUaSecurityPolicy = Some("None"))
  private def project(cs: Controller*) = SigmaProject(cells = Vector.empty, controllers = cs.toVector)

  describe("the defaults"):

    it("are what SIGMA wrote before: Basic256Sha256, SignAndEncrypt, a certificate"):
      val c = Connection()
      (c.securityPolicy, c.securityMode, c.identity) shouldBe ("Basic256Sha256", "SignAndEncrypt", OpcUaIdentity.Certificate)
      c.securityProblems shouldBe empty

    it("follow policy None: mode None and anonymous"):
      (open.securityMode, open.identity) shouldBe ("None", OpcUaIdentity.Anonymous)
      open.securityProblems shouldBe empty
      user.securityProblems shouldBe empty

  describe("what is refused"):

    def only(c: Connection) = c.securityProblems match
      case Vector(p) => p
      case ps        => fail(s"expected one problem, got $ps")

    it("a policy or a mode that is none of the names signals lists"):
      only(Connection(opcUaSecurityPolicy = Some("Basic128Rsa15"))) shouldBe
        "OPC UA security policy 'Basic128Rsa15' is none of None, Basic256Sha256, Aes128_Sha256_RsaOaep, Aes256_Sha256_RsaPss"
      only(Connection(opcUaSecurityMode = Some("Encrypt"))) shouldBe
        "OPC UA security mode 'Encrypt' is none of None, Sign, SignAndEncrypt"

    it("mode None without policy None, and the other way round"):
      only(Connection(opcUaSecurityMode = Some("None"))) should include("goes with policy None and only with it")
      only(open.copy(opcUaSecurityMode = Some("Sign"))) should include("goes with policy None and only with it")

    it("a user or a certificate over policy None"):
      only(open.copy(opcUaIdentity = Some(OpcUaIdentity.Certificate))) shouldBe
        "an OPC UA certificate identity is sent only over a secured policy, not None"
      open.copy(opcUaIdentity = Some(OpcUaIdentity.User), opcUaUser = Some("u")).securityProblems should contain(
        "an OPC UA user identity is sent only over a secured policy, not None")

    it("a user identity without a user, and a user without the user identity"):
      only(user.copy(opcUaUser = Some("  "))) shouldBe "OPC UA identity user names no user"
      only(user.copy(opcUaIdentity = Some(OpcUaIdentity.Certificate))) shouldBe
        "OPC UA user 'aca' is set, but the identity is certificate"

  describe("the codecs"):

    val p = project(Controller("PLC-1", conn = user), Controller("PLC-2", conn = open), Controller("PLC-3"))

    it("round-trip every field through JSON and XML"):
      SigmaProject.decode(SigmaProject.encode(p)).map(_.controllers) shouldBe Right(p.controllers)
      SigmaProject.decodeXml(SigmaProject.encodeXml(p)).map(_.controllers) shouldBe Right(p.controllers)

    it("write nothing new for a controller that sets none of them"):
      val xml = SigmaProject.encodeXml(project(Controller("PLC-3", conn = Connection(rack = Some(0)))))
      xml should not include "opcUaSecurity"
      xml should not include "opcUaIdentity"

    it("refuse an identity that is none of anonymous, user, certificate"):
      val xml = SigmaProject.encodeXml(p).replace("opcUaIdentity=\"user\"", "opcUaIdentity=\"root\"")
      SigmaProject.decodeXml(xml).isLeft shouldBe true

    it("refuse it in JSON and XML alike, naming it (SIGMA F_0191)"):
      val json = SigmaProject.encode(p).replaceAll("\"opcUaIdentity\"(\\s*):(\\s*)\"user\"", "\"opcUaIdentity\"$1:$2\"root\"")
      val xml  = SigmaProject.encodeXml(p).replace("opcUaIdentity=\"user\"", "opcUaIdentity=\"root\"")
      json should include("\"root\"")
      Vector(SigmaProject.decode(json), SigmaProject.decodeXml(xml)).foreach(
        _.left.toOption.fold("")(_.toString) should include("unknown OPC UA identity 'root'"))

    it("stamp a v25 document as v26, its controllers as they were"):
      val doc = ujson.read(SigmaProject.encode(project(Controller("PLC-3"))))
      doc("sigmaFormatVersion") = 25
      val v25 = ujson.write(doc)
      val migrated = Migration.migrateJson(v25, toVersion = 26).getOrElse(fail("migration failed"))
      ujson.read(migrated)("sigmaFormatVersion").num shouldBe 26.0
      SigmaProject.decode(migrated).map(_.controllers) shouldBe Right(Vector(Controller("PLC-3")))

  describe("the project gate"):

    it("names the controller whose security its clients would refuse"):
      val bad = project(Controller("PLC-9", conn = Connection(opcUaSecurityPolicy = Some("Basic256"))))
      bad.connectionErrors.map(_.message) shouldBe List(
        "controller 'PLC-9': OPC UA security policy 'Basic256' is none of None, Basic256Sha256, Aes128_Sha256_RsaOaep, Aes256_Sha256_RsaPss")
      bad.validate.left.getOrElse(Nil).map(_.message) should contain(bad.connectionErrors.head.message)
      project(Controller("PLC-1", conn = user)).connectionErrors shouldBe empty

  describe("OpcUaIdentity.parse (SIGMA F_0191)"):

    it("reads every identity by its wire name"):
      OpcUaIdentity.values.toVector.map(i => OpcUaIdentity.parse(i.wire)) shouldBe
        OpcUaIdentity.values.toVector.map(Right(_))

    it("refuses any other, naming the three"):
      OpcUaIdentity.parse("root") shouldBe Left("unknown OPC UA identity 'root': one of anonymous, user, certificate")
