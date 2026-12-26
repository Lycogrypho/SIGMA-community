package it.grypho.scala.sigma.hmi.e2e

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Covers the message a timed-out e2e assertion carries (SIGMA §1.18).
  *
  * The message *is* the deliverable here — the fault it describes cost a day
  * because fifteen "element not found" timeouts say nothing about a browser
  * that refused to fetch the bundle. Browserless by construction, so `sbt test`
  * runs it.
  */
class BootDiagnosisSpec extends AnyFunSpec with Matchers:

  describe("BootDiagnosis.explain"):

    // The rule that keeps it honest: a timeout in a booted app is about
    // whatever the test was waiting for, and appending a boot story to it
    // would send the next reader somewhere there is nothing to find.
    it("says nothing when the app booted"):
      BootDiagnosis.explain(appBooted = true, bundleRequested = true)  shouldBe None
      BootDiagnosis.explain(appBooted = true, bundleRequested = false) shouldBe None

    it("names the blocker when the browser never asked for the bundle"):
      val msg = BootDiagnosis.explain(appBooted = false, bundleRequested = false)
        .getOrElse(fail("a blocked bundle must be explained"))
      msg          should include("/sigma-ui/main.js")
      msg          should include("never requested")
      msg.toLowerCase should include("blocker")
      msg.toLowerCase should include("polic")
      withClue("the message must name the way out, not just the fault: "):
        msg should include("SIGMA_FIREFOX")
        msg should include("tools/firefox")

    // The other half of the fork, and a different fix: the bundle arrived, so
    // nothing is blocking — it is stale, missing or it threw.
    it("points at the build when the bundle was fetched but nothing rendered"):
      val msg = BootDiagnosis.explain(appBooted = false, bundleRequested = true)
        .getOrElse(fail("a fetched-but-dead bundle must be explained"))
      msg should include("buildUi")
      withClue("a fetched bundle is not a blocked one — do not send the reader to the browser: "):
        msg should not include "SIGMA_FIREFOX"

    it("distinguishes the two failures rather than emitting one catch-all"):
      BootDiagnosis.explain(appBooted = false, bundleRequested = false) should not be
        BootDiagnosis.explain(appBooted = false, bundleRequested = true)
