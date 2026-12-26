package it.grypho.scala.sigma.hmi.e2e

import org.openqa.selenium.{SessionNotCreatedException, WebDriverException}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import scala.collection.mutable.ListBuffer

/** Covers the one retry of a refused browser session start (SIGMA F_0200).
  * Browserless by construction, so `sbt test` runs it. */
class SessionStartSpec extends AnyFunSpec with Matchers:

  private def refused(n: Int) = new SessionNotCreatedException(s"refused $n")

  /** A start that fails with the given exceptions in turn, then returns its attempt number. */
  private def startFailing(failures: Throwable*): (() => Int, () => Int) =
    var attempts = 0
    val start = () =>
      attempts += 1
      if attempts <= failures.size then throw failures(attempts - 1) else attempts
    (start, () => attempts)

  describe("SessionStart.withOneRetry"):

    it("starts once and says nothing when the first start succeeds"):
      val said            = ListBuffer.empty[String]
      val (start, tries)  = startFailing()
      SessionStart.withOneRetry(start, said += _) shouldBe 1
      tries() shouldBe 1
      said shouldBe empty

    it("retries a refused start once and says so"):
      val said            = ListBuffer.empty[String]
      val (start, tries)  = startFailing(refused(1))
      SessionStart.withOneRetry(start, said += _) shouldBe 2
      tries() shouldBe 2
      said should have size 1
      said.head should include("refused 1")
      said.head should include("retrying once")

    it("fails on a second refusal, keeping the first as suppressed"):
      val (start, tries) = startFailing(refused(1), refused(2))
      val e = intercept[SessionNotCreatedException](SessionStart.withOneRetry(start, _ => ()))
      tries() shouldBe 2
      e.getMessage should include("refused 2")
      e.getSuppressed.map(_.getMessage).exists(_.contains("refused 1")) shouldBe true

    it("does not retry a failure that is not a refused session"):
      val (start, tries) = startFailing(new WebDriverException("other"))
      intercept[WebDriverException](SessionStart.withOneRetry(start, _ => ()))
      tries() shouldBe 1
