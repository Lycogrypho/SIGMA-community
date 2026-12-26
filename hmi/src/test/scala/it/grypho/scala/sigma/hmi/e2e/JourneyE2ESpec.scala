package it.grypho.scala.sigma.hmi.e2e

import it.grypho.scala.sigma.hmi.e2e.BrowserFixture.*
import org.openqa.selenium.WebDriver
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Trusted-event journeys (SIGMA §2.15.5).
  *
  * These use **real browser clicks**, which is the whole point: jsdom's
  * `element.click()` is synthetic and untrusted, so it bypasses real focus
  * ordering, pointer sequences and anything gated on `event.isTrusted`. A
  * handler that works under jsdom and not in a browser fails here and nowhere
  * else.
  *
  * Kept deliberately few. These are the slowest and most failure-prone tests in
  * the build, and the 44 jsdom render tests already cover per-view logic — the
  * count is a ceiling, not a starting point (SIGMA §5.19).
  */
class JourneyE2ESpec extends AnyFunSpec with Matchers:

  private def withHmi[A](body: (WebDriver, String) => A): A =
    assume(BrowserFixture.available, "geckodriver or Firefox not found — see `sbt e2eTest`")
    BrowserFixture.withBrowser(E2EFixture.project) { (driver, base) =>
      driver.get(s"$base/")
      BrowserFixture.await(driver)(_.findAll(".tree-panel").headOption.orNull)
      body(driver, base)
    }

  describe("loading the project"):

    // Proves the whole stack in one assertion: the shipped bundle boots, calls
    // /api/project/hierarchy, and renders what the server actually returned.
    it("renders the served project in the tree"):
      withHmi { (driver, _) =>
        val text = BrowserFixture.await(driver) { d =>
          val t = d.findAll(".tree-panel").map(_.getText).mkString(" ")
          if t.contains("cell1") then t else null
        }
        text should include("cell1")
        text should include("U-01")
      }

  describe("selecting a unit"):

    it("opens the unit detail on a real click"):
      withHmi { (driver, _) =>
        val unit = BrowserFixture.await(driver) { d =>
          d.findAll(".tree-unit-label").find(_.getText.contains("U-01")).orNull
        }
        unit.click()

        val detail = BrowserFixture.await(driver)(_.findAll(".unit-detail").headOption.orNull)
        detail.getText should include("U-01")
      }

  describe("creating through the inspector (M30.6)"):

    // The whole M30.6 path on a trusted click: a section's (+) opens its form in
    // the inspector, the form posts, and the new row appears in the table it
    // belongs to. Covers what the jsdom tests cannot — that the button is really
    // clickable where it sits, not merely present in the markup.
    it("adds a condition from the inspector and shows it in the table"):
      withHmi { (driver, _) =>
        BrowserFixture.await(driver) { d =>
          d.findAll(".tree-unit-label").find(_.getText.contains("U-01")).orNull
        }.click()
        BrowserFixture.await(driver)(_.findAll(".unit-detail").headOption.orNull)

        // The (+) on the Conditions header.
        BrowserFixture.await(driver) { d =>
          d.findAll(".section-title .btn-section-add")
            .find(_.getAttribute("title").contains("Conditions")).orNull
        }.click()

        val form = BrowserFixture.await(driver)(_.findAll(".inspector .create-panel").headOption.orNull)
        form should not be null

        val name = BrowserFixture.await(driver)(_.findAll(".inspector .form-input").headOption.orNull)
        name.sendKeys("e2eTick")
        BrowserFixture.await(driver) { d =>
          d.findAll(".inspector .form-actions .btn").find(_.getText == "Add condition").orNull
        }.click()

        // Submitting closes the inspector and the row lands in the unit's table.
        val table = BrowserFixture.await(driver) { d =>
          val t = d.findAll(".cond-table").map(_.getText).mkString(" ")
          if t.contains("e2eTick") then t else null
        }
        table should include("e2eTick")
      }

  // M31. The SIGMA §2.13.1 literal check cannot protect this milestone — it verifies a
  // *move*, and a genuine restructure legitimately changes the literal set, so
  // the net goes quiet exactly where risk is highest. These carry it instead.
  describe("workspace per selection (M31)"):

    it("opens an EM's own workspace from the navigator"):
      withHmi { (driver, _) =>
        BrowserFixture.await(driver) { d =>
          d.findAll(".tree-unit-label").find(_.getText.contains("U-01")).orNull
        }.click()
        BrowserFixture.await(driver)(_.findAll(".unit-detail").headOption.orNull)

        BrowserFixture.await(driver) { d =>
          d.findAll(".tree-em-label").find(_.getText.contains("arbiter")).orNull
        }.click()

        // The EM's own internals, and none of the unit's.
        val ws = BrowserFixture.await(driver)(_.findAll(".detail-panel").headOption.orNull)
        BrowserFixture.await(driver)(_.findAll(".breadcrumb").headOption.orNull)
        ws.getText should include("LT-01")
        driver.findAll(".detail-panel .phase-sel-row") shouldBe empty
      }

    // P20 on a trusted click: the round trip must not cost the phase.
    it("returns to the unit with its phase still selected"):
      withHmi { (driver, _) =>
        BrowserFixture.await(driver) { d =>
          d.findAll(".tree-unit-label").find(_.getText.contains("U-01")).orNull
        }.click()
        BrowserFixture.await(driver)(_.findAll(".phase-sel-row").headOption.orNull)

        BrowserFixture.await(driver) { d =>
          d.findAll(".phase-sel-row .tab").find(_.getText.trim == "Drain").orNull
        }.click()
        BrowserFixture.await(driver) { d =>
          val a = d.findAll(".phase-sel-row .tab.active").map(_.getText.trim)
          if a.contains("Drain") then a else null
        }

        // Into an EM...
        BrowserFixture.await(driver) { d =>
          d.findAll(".tree-em-label").find(_.getText.contains("arbiter")).orNull
        }.click()
        BrowserFixture.await(driver)(_.findAll(".breadcrumb").headOption.orNull)

        // ...and back out through the breadcrumb.
        BrowserFixture.await(driver) { d =>
          d.findAll(".breadcrumb .link-like").find(_.getText.trim == "U-01").orNull
        }.click()

        val active = BrowserFixture.await(driver) { d =>
          val a = d.findAll(".phase-sel-row .tab.active").map(_.getText.trim)
          if a.nonEmpty then a else null
        }
        withClue("the phase must survive the round trip (P20): "):
          active should contain("Drain")
      }

  // SIGMA F_0004 step 6 — the operator's half of the chain on trusted events: a value typed into
  // the simulation panel travels through the parameter's OPC node into the running
  // simulation and comes back in the next status. `SimParamSpec` carries it on from the
  // node to `Status.Parameter`.
  describe("setting a parameter during a simulation"):

    it("writes the value and shows it in the panel"):
      withHmi { (driver, _) =>
        BrowserFixture.await(driver) { d =>
          d.findAll(".tree-unit-label").find(_.getText.contains("U-01")).orNull
        }.click()
        BrowserFixture.await(driver)(_.findAll(".btn-sim").headOption.orNull).click()

        // The live stream must have named the namespace before a write can address a
        // node; the mode readout is the first value it delivers. A minute, not the usual
        // 15 s: the start answers only once the run's OPC server is up and connected,
        // which on a cold JVM was measured at over 20 s.
        BrowserFixture.await(driver, timeoutMs = 60000) { d =>
          d.findAll(".cmd-mode").find(_.getText.nonEmpty).orNull
        }
        def row(d: WebDriver) =
          d.findAll(".sim-params tbody tr").find(_.getText.contains("setpoint")).orNull
        val r = BrowserFixture.await(driver)(row)
        r.findElement(org.openqa.selenium.By.cssSelector(".sim-param-input")).sendKeys("55")
        r.findElement(org.openqa.selenium.By.xpath(".//button[text()='Set']")).click()

        val shown = BrowserFixture.await(driver) { d =>
          Option(row(d)).map(_.getText).filter(_.contains("55 degC")).orNull
        }
        shown should include("55 degC")
      }

  // SIGMA F_0117 — the network set-up the tutorial recommends, `--token`, for the product's own
  // client. The shell opened with `?token=` sets the cookie; the project's fetches and the
  // live stream's EventSource, which can send no header, then carry it. A run's first live
  // value needs both.
  describe("a token-guarded server"):

    it("loads the project and streams a run's values to the browser opened with its token"):
      assume(BrowserFixture.available, "geckodriver or Firefox not found — see `sbt e2eTest`")
      BrowserFixture.withBrowser(E2EFixture.project, token = Some("e2e-t0ken")) { (driver, base) =>
        driver.get(s"$base/?token=e2e-t0ken")
        BrowserFixture.await(driver) { d =>
          d.findAll(".tree-unit-label").find(_.getText.contains("U-01")).orNull
        }.click()
        BrowserFixture.await(driver)(_.findAll(".btn-sim").headOption.orNull).click()
        val mode = BrowserFixture.await(driver, timeoutMs = 60000) { d =>
          d.findAll(".cmd-mode").find(_.getText.nonEmpty).orNull
        }
        mode.getText should not be empty
        withClue("the token must leave the address bar: "):
          driver.getCurrentUrl should not include "token"
      }

  // SIGMA F_0047 — a run is the whole cell: starting it from one unit runs the other too, and
  // each unit's page shows its own run.
  describe("simulating a cell"):

    it("runs every unit of the cell, each shown on its own page"):
      withHmi { (driver, _) =>
        BrowserFixture.await(driver) { d =>
          d.findAll(".tree-unit-label").find(_.getText.contains("U-01")).orNull
        }.click()
        BrowserFixture.await(driver)(_.findAll(".btn-sim").headOption.orNull).click()
        // The start answers once the run's OPC server is up — slow on a cold JVM.
        BrowserFixture.await(driver, timeoutMs = 60000) { d =>
          d.findAll(".sim-readout").headOption.orNull
        }
        BrowserFixture.await(driver) { d =>
          d.findAll(".tree-unit-label").find(_.getText.contains("U-02")).orNull
        }.click()
        // Each text read inside its wait, a stale read counting as not yet: the readout
        // re-renders every tick, and an element found and then read can be gone by then.
        def texts(d: WebDriver, css: String): Seq[String] =
          scala.util.Try(d.findAll(css).map(_.getText)).getOrElse(Seq.empty)
        val note = BrowserFixture.await(driver) { d =>
          texts(d, ".create-note").find(_.contains("runs on one clock")).orNull
        }
        note should include("U-01, U-02")
        val phase = BrowserFixture.await(driver) { d =>
          texts(d, ".sim-readout-item").find(_.contains("Mix")).orNull
        }
        phase should include("Mix")   // U-02's own phase, not U-01's Fill
      }

  describe("selecting a phase"):

    // The tab's `active` class is driven by a Var written in the click handler,
    // so this exercises event → state → re-render through a trusted event.
    it("marks the clicked phase tab active"):
      withHmi { (driver, _) =>
        BrowserFixture.await(driver) { d =>
          d.findAll(".tree-unit-label").find(_.getText.contains("U-01")).orNull
        }.click()
        BrowserFixture.await(driver)(_.findAll(".phase-sel-row").headOption.orNull)

        val drain = BrowserFixture.await(driver) { d =>
          d.findAll(".phase-sel-row .tab").find(_.getText.trim == "Drain").orNull
        }
        drain.click()

        val active = BrowserFixture.await(driver) { d =>
          val a = d.findAll(".phase-sel-row .tab.active").map(_.getText.trim)
          if a.contains("Drain") then a else null
        }
        active should contain("Drain")
        active should not contain "Fill"
      }
