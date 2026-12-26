package it.grypho.scala.sigma.hmifrontend.views

import it.grypho.scala.sigma.hmifrontend.{AppState, TestFixture}
import it.grypho.scala.sigma.hmifrontend.TestFixture.*
import org.scalatest.BeforeAndAfterEach
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0202 — the banner says what the server says of the installation, and nothing otherwise. */
class ContractBannerSpec extends AnyFunSpec with Matchers with BeforeAndAfterEach:

  override def beforeEach(): Unit = TestFixture.resetState()

  describe("the contract banner"):

    it("is absent while the server sends no notice"):
      withMounted(ContractBanner.render): root =>
        root.has(".contract-banner") shouldBe false

    it("shows the server's line while it sends one, and goes when it stops"):
      val line = "No AIACE contract is installed: each CM_AC's kind and parameters go unchecked."
      AppState.hierVar.set(Some(hierarchy.copy(acContract = hierarchy.acContract.copy(notice = Some(line)))))
      withMounted(ContractBanner.render): root =>
        root.textOf(".contract-banner") shouldBe line
        AppState.hierVar.set(Some(hierarchy))
        root.has(".contract-banner") shouldBe false
