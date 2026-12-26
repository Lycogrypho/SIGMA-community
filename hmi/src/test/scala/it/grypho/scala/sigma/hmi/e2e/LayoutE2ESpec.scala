package it.grypho.scala.sigma.hmi.e2e

import it.grypho.scala.sigma.hmi.e2e.BrowserFixture.*
import org.openqa.selenium.WebDriver
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** CSS layout assertions (SIGMA §2.15.4) — the gap jsdom cannot reach, because it has
  * no layout engine at all.
  *
  * **Geometry, not screenshots.** `getRect()` assertions say something precise
  * and stable: that the panels do not overlap, that content stays inside the
  * viewport, that a long label does not blow out the tree width. Pixel diffing
  * would catch more in principle but is notoriously noisy across OS, fonts and
  * GPU, and the hosted comparators upload screenshots to a third party — the
  * wrong trade for an industrial tool (SIGMA §5.19).
  */
class LayoutE2ESpec extends AnyFunSpec with Matchers:

  private def withHmi[A](body: (WebDriver, String) => A): A =
    assume(BrowserFixture.available, "geckodriver or Firefox not found — see `sbt e2eTest`")
    BrowserFixture.withBrowser(E2EFixture.project) { (driver, base) =>
      driver.get(s"$base/")
      // The shell renders asynchronously after fetching the hierarchy.
      BrowserFixture.await(driver)(_.findAll(".tree-panel").headOption.orNull)
      body(driver, base)
    }

  describe("HMI layout"):

    it("renders the three chrome regions with non-zero size"):
      withHmi { (driver, _) =>
        for sel <- Seq(".toolbar", ".tree-panel", ".main-area") do
          withClue(s"$sel: "):
            val r = driver.find(sel).getOrElse(fail(s"no $sel")).getRect
            r.getWidth  should be > 0
            r.getHeight should be > 0
      }

    // The two-panel split is the core of the layout: a tree that overlapped the
    // detail panel, or collapsed to nothing, would make the app unusable while
    // still passing every jsdom render test.
    it("places the detail panel entirely to the right of the tree panel"):
      withHmi { (driver, _) =>
        val tree   = driver.find(".tree-panel").getOrElse(fail("no .tree-panel")).getRect
        val detail = driver.find(".detail-panel").getOrElse(fail("no .detail-panel")).getRect
        withClue(s"tree=[x=${tree.getX} w=${tree.getWidth}] detail=[x=${detail.getX}] : "):
          detail.getX should be >= (tree.getX + tree.getWidth)
      }

    // M30.4 — three columns now, left to right and non-overlapping.
    it("places the inspector entirely to the right of the detail panel"):
      withHmi { (driver, _) =>
        val detail = driver.find(".detail-panel").getOrElse(fail("no .detail-panel")).getRect
        val insp   = driver.find(".inspector").getOrElse(fail("no .inspector")).getRect
        insp.getWidth should be > 0
        withClue(s"detail=[x=${detail.getX} w=${detail.getWidth}] inspector=[x=${insp.getX}] : "):
          insp.getX should be >= (detail.getX + detail.getWidth)
      }

    // The whole point of M30.5: opening a CM's configuration must not move the
    // workspace. jsdom cannot check this — it has no layout engine — so this is
    // the only place the claim is actually verified.
    it("opening the inspector does not move or resize the workspace"):
      withHmi { (driver, _) =>
        // Since M31 the CM table lives in the EM workspace, not on the unit page,
        // so this has to navigate there first. It previously found no `.btn-config`
        // and *cancelled* — passing the suite while checking nothing, which is
        // the failure mode a `cancel` on a missing fixture invites. `fail` now.
        BrowserFixture.await(driver) { d =>
          d.findAll(".tree-unit-label").find(_.getText.contains("U-01")).orNull
        }.click()
        BrowserFixture.await(driver) { d =>
          d.findAll(".tree-em-label").find(_.getText.contains("arbiter")).orNull
        }.click()
        val gear = BrowserFixture.await(driver)(_.findAll(".btn-config").headOption.orNull)

        val before = driver.find(".detail-panel").getOrElse(fail("no .detail-panel")).getRect
        gear.click()
        BrowserFixture.await(driver)(_.findAll(".inspector .config-table").headOption.orNull)
        val after = driver.find(".detail-panel").getOrElse(fail("no .detail-panel")).getRect
        withClue(s"before=[x=${before.getX} w=${before.getWidth}] after=[x=${after.getX} w=${after.getWidth}] : "):
          after.getX     shouldBe before.getX
          after.getWidth shouldBe before.getWidth
      }

    // M31.5 — pinning the P&ID must stack it *under* the workspace, keeping both
    // in the same column, and must not narrow the workspace. jsdom cannot check
    // either: it has no layout engine.
    it("pins the P&ID below the workspace without narrowing it"):
      withHmi { (driver, _) =>
        val before = driver.find(".detail-panel").getOrElse(fail("no .detail-panel")).getRect
        driver.findAll(".btn-pid").headOption match
          case None => cancel("no P&ID button")
          case Some(btn) =>
            btn.click()
            val pid = BrowserFixture.await(driver)(_.findAll(".pid-pane").headOption.orNull).getRect
            val after = driver.find(".detail-panel").getOrElse(fail("no .detail-panel")).getRect
            // SIGMA F_0032: a 17 px loss here is a scrollbar, and the numbers alone do not
            // say whose. Report the document's scroll geometry and every shell
            // child's box, so a failure names the element that overflowed.
            val js = driver.asInstanceOf[org.openqa.selenium.JavascriptExecutor]
            val documentScrolls = js.executeScript(
              "var d = document.documentElement; return d.scrollHeight > d.clientHeight;"
            ).asInstanceOf[java.lang.Boolean].booleanValue
            val geometry = js.executeScript(
              """var d = document.documentElement, b = document.body;
                |var kids = Array.prototype.map.call(b.querySelectorAll('body > *, .sigma-app > *'), function(e){
                |  var r = e.getBoundingClientRect();
                |  return (e.className || e.tagName) + '[h=' + Math.round(r.height) + ' bottom=' + Math.round(r.bottom) + ']';
                |});
                |return 'doc client=' + d.clientWidth + 'x' + d.clientHeight + ' scroll=' + d.scrollWidth + 'x' + d.scrollHeight +
                |  ' body scroll=' + b.scrollHeight + ' | ' + kids.join(' ');""".stripMargin)
            withClue(s"workspace before=[x=${before.getX} w=${before.getWidth}] after=[x=${after.getX} w=${after.getWidth}] pid=[y=${pid.getY} w=${pid.getWidth}] | $geometry: "):
              after.getWidth shouldBe before.getWidth          // same column, not a new one
              after.getX     shouldBe before.getX
              pid.getY       should be >= (after.getY + after.getHeight)
              pid.getWidth   shouldBe after.getWidth           // full width, as a P&ID needs
              // The invariant behind the width check: the shell is exactly one
              // viewport and its panes scroll, never the page. Asserted directly so
              // an overflow is caught even where no scrollbar takes width (overlay
              // scrollbars, another OS).
              documentScrolls shouldBe false
      }

    // `documentElement.clientWidth`, not `window.innerWidth`: the latter counts
    // the vertical scrollbar, so a correctly full-width toolbar measures ~17 px
    // narrower and the assertion fails for a reason that has nothing to do with
    // the layout (observed).
    it("keeps the toolbar spanning the full content width"):
      withHmi { (driver, _) =>
        val contentW = driver
          .asInstanceOf[org.openqa.selenium.JavascriptExecutor]
          .executeScript("return document.documentElement.clientWidth;").asInstanceOf[Long].toInt
        val bar = driver.find(".toolbar").getOrElse(fail("no .toolbar")).getRect
        bar.getX shouldBe 0
        withClue(s"toolbar width ${bar.getWidth} vs content width $contentW: "):
          bar.getWidth shouldBe contentW
      }

    it("keeps every chrome region inside the viewport"):
      withHmi { (driver, _) =>
        val js = driver.asInstanceOf[org.openqa.selenium.JavascriptExecutor]
        val w  = js.executeScript("return document.documentElement.clientWidth;").asInstanceOf[Long].toInt
        val h  = js.executeScript("return document.documentElement.clientHeight;").asInstanceOf[Long].toInt
        for sel <- Seq(".toolbar", ".tree-panel") do
          val r = driver.find(sel).getOrElse(fail(s"no $sel")).getRect
          withClue(s"$sel at (${r.getX},${r.getY}) size ${r.getWidth}x${r.getHeight} in ${w}x$h: "):
            r.getX should be >= 0
            r.getY should be >= 0
            (r.getX + r.getWidth) should be <= w
      }

    // The tree has a fixed width in the stylesheet; a long role must scroll or
    // clip, not push the detail panel off screen.
    it("does not let a long unit role widen the tree panel"):
      withHmi { (driver, _) =>
        val before = driver.find(".tree-panel").getOrElse(fail("no .tree-panel")).getRect.getWidth
        driver.asInstanceOf[org.openqa.selenium.JavascriptExecutor].executeScript(
          """var e = document.querySelector('.tree-unit-label');
            |if (e) { e.textContent = 'U-01 — ' + 'very long role name '.repeat(20); }""".stripMargin
        )
        val after = driver.find(".tree-panel").getOrElse(fail("no .tree-panel")).getRect.getWidth
        withClue(s"tree width $before -> $after: "):
          after shouldBe before
      }
