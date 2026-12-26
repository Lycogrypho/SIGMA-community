package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.testkit.AcaConfigFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0109 - a controller's OPC UA security, written back by the Scala DSL export. */
class ControllerSecurityDslSpec extends AnyFunSpec with Matchers:

  describe("each controller's identity (SIGMA F_0109)"):

    it("is written back by the Scala DSL export"):
      val dsl = _root_.it.grypho.scala.sigma.generators.ScalaDslGenerator.generate(secured(user, anonymous)).map(_.content).mkString
      dsl should include("""opcUaSecurityPolicy = Some("Aes128_Sha256_RsaOaep")""")
      dsl should include("""opcUaSecurityMode = Some("Sign")""")
      dsl should include("opcUaIdentity = Some(OpcUaIdentity.User)")
      dsl should include("""opcUaUser = Some("aca-edge")""")
      dsl should include("""opcUaSecurityPolicy = Some("None")""")
