package it.grypho.scala.sigma.hmi.e2e

import it.grypho.scala.sigma.hmi.HmiServer
import it.grypho.scala.sigma.persistence.SigmaProject
import org.openqa.selenium.firefox.{FirefoxDriver, FirefoxOptions}
import org.openqa.selenium.{By, JavascriptExecutor, TimeoutException, WebDriver, WebElement}
import org.openqa.selenium.support.ui.{ExpectedCondition, WebDriverWait}

import java.time.Duration
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** Shared browser fixture for the end-to-end tests (SIGMA §2.15.3).
  *
  * Drives the **system** Firefox through geckodriver, both pinned by absolute
  * path via system properties the build supplies — see SIGMA §5.19 for why the stack
  * was chosen that way, and note in particular that nothing here may fall back
  * to Selenium Manager, which would fetch a driver over the network.
  *
  * Boots the real [[HmiServer]] on an OS-assigned port the browser will accept
  * ([[BrowserPorts]], SIGMA §1.17) and points Firefox at it, so what is exercised is
  * the actual `sbt buildUi` bundle rather than a separately linked test build.
  */
object BrowserFixture:

  /** Set by the build from `geckodriverPath` / `firefoxPath`. */
  private def prop(name: String): Option[String] =
    Option(System.getProperty(name)).filter(_.nonEmpty)

  def geckodriver: Option[String] = prop("sigma.geckodriver")
  def firefox: Option[String]     = prop("sigma.firefox")

  /** True when the build found both binaries. Specs `assume` on this so a
    * machine without a browser reports skipped rather than failed. */
  def available: Boolean = geckodriver.isDefined && firefox.isDefined

  /** Drivers currently open, so the shutdown hook can quit them (SIGMA F_0028). */
  private val live = java.util.concurrent.ConcurrentHashMap.newKeySet[WebDriver]()

  /** Once per test JVM, before the first browser: reap what an earlier, aborted
    * run left behind, and register a hook that quits whatever this run still has
    * open when the JVM goes down.
    *
    * Two mechanisms because there are two kinds of exit. A JVM that is told to
    * stop — the end of the run, Ctrl-C, sbt cancelling the fork — runs shutdown
    * hooks, so it can quit its own drivers. A JVM that is killed outright runs
    * nothing; its browsers can only be removed by the *next* run, which is what
    * the reaper is for. */
  private val prepared = new java.util.concurrent.atomic.AtomicBoolean(false)

  private def prepareOnce(): Unit =
    if prepared.compareAndSet(false, true) then
      val reaped = BrowserReaper.reap()
      if reaped > 0 then
        println(s"[e2e] reaped $reaped orphaned browser tree(s) left by an earlier run (SIGMA F_0028)")
      Runtime.getRuntime.addShutdownHook(new Thread(() =>
        live.asScala.foreach(d => Try(d.quit()))
      , "e2e-browser-reaper"))

  private def newDriver(): WebDriver =
    prepareOnce()
    // Explicit driver path — never Selenium Manager's auto-download.
    System.setProperty("webdriver.gecko.driver", geckodriver.get)
    val opts = new FirefoxOptions()
    opts.setBinary(firefox.get)
    opts.addArguments("-headless")
    // A fixed window size makes the geometry assertions in SIGMA §2.15.4 meaningful;
    // without it the viewport depends on the host's display.
    opts.addArguments("--width=1280", "--height=900")
    // A start the machine refuses under load is retried once, and says so (SIGMA F_0200).
    val driver = SessionStart.withOneRetry(() => new FirefoxDriver(opts), println)
    live.add(driver)
    driver.manage().timeouts().implicitlyWait(Duration.ofMillis(500))
    driver

  /** Runs `body` against a started HMI and a live browser, tearing both down.
    *
    * One browser per test rather than one per suite: Firefox startup is ~1–2 s,
    * which is worth paying for isolation given these are the slowest and most
    * order-sensitive tests in the build.
    */
  def withBrowser[A](project: SigmaProject, token: Option[String] = None)(body: (WebDriver, String) => A): A =
    withServer(project, token) { hmi =>
      val base   = s"http://127.0.0.1:${hmi.boundPort}"
      val driver = newDriver()
      try body(driver, base)
      finally
        try driver.quit() catch case _: Throwable => ()
        live.remove(driver)
    }

  /** Runs `body` against a started HMI, without a browser.
    *
    * Split out of [[withBrowser]] so the port choice is reachable from a suite
    * that needs no browser — it is the half that has a bug history (SIGMA §1.17) and
    * the half `sbt test` can actually run.
    *
    * Not `new HmiServer(port = 0).start()`: the OS may assign a port Firefox
    * refuses to connect to, which fails a test with a browser error page rather
    * than an assertion. See [[BrowserPorts]].
    */
  def withServer[A](project: SigmaProject, token: Option[String] = None)(body: HmiServer => A): A =
    val hmi = BrowserPorts.startOnConnectablePort(project, token)
    try body(hmi)
    finally hmi.stop()

  /** Waits until `p` holds, or fails the wait. The frontend renders
    * asynchronously after fetching `/api/project/hierarchy`, so every assertion
    * about content has to wait rather than read immediately — classic WebDriver
    * has no auto-waiting (SIGMA §5.19).
    *
    * A timeout is re-thrown with [[BootDiagnosis]] appended when the app never
    * booted. Every content assertion in the suite goes through here, so when the
    * bundle is blocked the *first* failure already names the cause instead of
    * fifteen identical "waited 15 s for an element" messages naming none of it
    * (SIGMA §1.18). Nothing is added when the app is up: the timeout is then about
    * whatever was being waited for. */
  def await[A](driver: WebDriver, timeoutMs: Long = 15000)(p: WebDriver => A): A =
    try
      new WebDriverWait(driver, Duration.ofMillis(timeoutMs))
        .until(new ExpectedCondition[A] {
          def apply(d: WebDriver): A =
            val v = p(d)
            v match
              case null              => null.asInstanceOf[A]
              case false             => null.asInstanceOf[A]
              case s: String if s.isEmpty => null.asInstanceOf[A]
              case xs: java.util.List[?] if xs.isEmpty => null.asInstanceOf[A]
              case other             => other
        })
    catch
      case e: TimeoutException =>
        diagnose(driver) match
          case None      => throw e
          case Some(why) => throw new TimeoutException(s"${e.getMessage}\n\n$why", e)

  /** Asks the live page the two questions [[BootDiagnosis]] needs.
    *
    * Best-effort: a driver that cannot answer adds nothing rather than replacing
    * the real timeout with a scripting error. */
  private def diagnose(driver: WebDriver): Option[String] =
    Try {
      val js = driver.asInstanceOf[JavascriptExecutor]
      def bool(script: String): Boolean = js.executeScript(script) match
        case b: java.lang.Boolean => b.booleanValue
        case _                    => false
      BootDiagnosis.explain(
        // The app root replaces index.html's placeholder inside #sigma-app, so
        // its presence is exactly "the bundle ran and Laminar mounted".
        appBooted = bool("return !!document.querySelector('#sigma-app > .sigma-app');"),
        bundleRequested = bool(
          "return performance.getEntriesByType('resource')" +
            ".some(function(e){ return e.name.indexOf('/sigma-ui/main.js') >= 0; });")
      )
    }.toOption.flatten

  extension (d: WebDriver)
    def findAll(css: String): Seq[WebElement] = d.findElements(By.cssSelector(css)).asScala.toSeq
    def find(css: String): Option[WebElement] = d.findAll(css).headOption
    def exists(css: String): Boolean          = d.findAll(css).nonEmpty
