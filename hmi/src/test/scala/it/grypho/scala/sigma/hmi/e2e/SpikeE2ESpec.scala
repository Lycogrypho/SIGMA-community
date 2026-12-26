package it.grypho.scala.sigma.hmi.e2e

import it.grypho.scala.sigma.hmi.e2e.BrowserFixture.*
import org.openqa.selenium.JavascriptExecutor
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Proves the browser toolchain works at all (SIGMA §2.15.1).
  *
  * Deliberately trivial and deliberately kept, for the same reason as
  * `JsdomSpikeSpec`: when the end-to-end suite fails wholesale, this answers
  * "toolchain or application?" without reading a single view.
  */
class SpikeE2ESpec extends AnyFunSpec with Matchers:

  describe("browser toolchain"):

    it("has both binaries pinned by the build"):
      assume(BrowserFixture.available, "geckodriver or Firefox not found — see `sbt e2eTest`")
      BrowserFixture.geckodriver.get should include("geckodriver")
      BrowserFixture.firefox.get.toLowerCase should include("firefox")

    it("launches Firefox headless and loads the HMI shell"):
      assume(BrowserFixture.available, "geckodriver or Firefox not found — see `sbt e2eTest`")
      BrowserFixture.withBrowser(E2EFixture.project) { (driver, base) =>
        driver.get(s"$base/")
        driver.getTitle should include("SIGMA")
      }

    // Checked separately from the shell, and before any journey runs, because
    // the failure modes look nothing alike: the shell is static HTML that loads
    // fine even when the bundle is missing, and the app then simply never
    // boots. Without this, an absent main.js surfaces as eight unrelated
    // 15-second timeouts in the other specs rather than one plain message —
    // which is exactly how it presented the first time CI ran on a fresh
    // checkout, where `sigma-ui/` is git-ignored and had never been built.
    it("serves the linked Scala.js bundle"):
      assume(BrowserFixture.available, "geckodriver or Firefox not found — see `sbt e2eTest`")
      BrowserFixture.withBrowser(E2EFixture.project) { (_, base) =>
        val req = java.net.http.HttpRequest
          .newBuilder(java.net.URI.create(s"$base/sigma-ui/main.js")).GET().build()
        val resp = java.net.http.HttpClient.newHttpClient()
          .send(req, java.net.http.HttpResponse.BodyHandlers.ofString())
        withClue("GET /sigma-ui/main.js — did `sbt buildUi` run before the tests? "):
          resp.statusCode() shouldBe 200
          resp.body().length should be > 100000   // fullOpt bundle, ~MBs
      }

    // SIGMA §1.13. Laminar's renderOnDomContentLoaded *appends*, so the placeholder
    // index.html seeds into #sigma-app survives unless the container is cleared
    // first. Only a real browser can catch this: the jsdom tests mount views
    // directly and never load index.html at all.
    it("removes the loading placeholder once the app has booted"):
      assume(BrowserFixture.available, "geckodriver or Firefox not found — see `sbt e2eTest`")
      BrowserFixture.withBrowser(E2EFixture.project) { (driver, base) =>
        driver.get(s"$base/")
        // Waiting for the *project*, not just the toolbar. The toolbar renders
        // before `/api/project/hierarchy` returns, and the navigator shows a
        // `.loading` of its own until it does — a legitimate one. Checking at
        // toolbar-time therefore raced the fetch: it happened to win until M31
        // made the first render do more work, and then reported a SIGMA §1.13
        // regression that was not one.
        BrowserFixture.await(driver)(_.findAll(".tree-cell-name").headOption.orNull)
        driver.findAll(".loading") shouldBe empty
      }

    // The `/` context is a catch-all, so a missing route serves index.html with
    // a 200 and the image silently breaks. `naturalWidth` is the only assertion
    // that distinguishes "decoded an image" from "got 200 bytes of something".
    it("shows the logo in the toolbar"):
      assume(BrowserFixture.available, "geckodriver or Firefox not found — see `sbt e2eTest`")
      BrowserFixture.withBrowser(E2EFixture.project) { (driver, base) =>
        driver.get(s"$base/")
        BrowserFixture.await(driver)(_.findAll("img.app-logo").headOption.orNull)
        val logo = driver.find("img.app-logo").getOrElse(fail("no img.app-logo in the toolbar"))
        val natural = driver.asInstanceOf[JavascriptExecutor]
          .executeScript("return arguments[0].naturalWidth;", logo)
          .asInstanceOf[Long]
        withClue("naturalWidth 0 means the browser could not decode /logo.svg: "):
          natural should be > 0L
        val r = logo.getRect
        r.getHeight should (be > 0 and be <= 32)   // present, and not shouting
      }
