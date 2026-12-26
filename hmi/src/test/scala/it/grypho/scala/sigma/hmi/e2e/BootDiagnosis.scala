package it.grypho.scala.sigma.hmi.e2e

/** Why the HMI did not render, in words, for a timed-out e2e assertion (SIGMA §1.18).
  *
  * A blocked bundle presents as N × "waited 15 s for an element" — one sentence
  * per spec, none of them about the actual fault. This turns that into a
  * statement of what the browser did, because the two causes have completely
  * different fixes and the timeout distinguishes neither.
  *
  * Kept a pure function of two booleans so it is testable without a browser;
  * [[BrowserFixture.await]] supplies them by asking the live page.
  */
object BootDiagnosis:

  /** An explanation to append to a timeout, or `None` when there is nothing to
    * explain.
    *
    * @param appBooted       the Scala.js app replaced the `index.html`
    *                        placeholder — i.e. `#sigma-app > .sigma-app` exists
    * @param bundleRequested the browser issued a request for the bundle at all,
    *                        as reported by the Resource Timing API
    */
  def explain(appBooted: Boolean, bundleRequested: Boolean): Option[String] =
    if appBooted then None
    else if bundleRequested then Some(FetchedButDead)
    else Some(NeverRequested)

  /** The SIGMA §1.18 fault. The distinguishing fact is that **no request was made** —
    * the server never saw one and neither did the wire — which rules out the
    * server and points squarely at something in the browser refusing the load. */
  // Deliberately ASCII: this is console output at failure time, and an em dash
  // arrives as a replacement character on a Windows terminal that is not UTF-8 —
  // a message about a confusing failure should not itself look corrupted.
  private val NeverRequested: String =
    """The HMI never booted: the browser never requested /sigma-ui/main.js.
      |
      |No request reached the server and none appears in the page's Resource
      |Timing, so nothing on the SIGMA side declined it: a content blocker or an
      |enterprise policy in the browser did. Firefox applies
      |<install>/distribution/policies.json to *every* profile, including the
      |throwaway one geckodriver creates per test, and a policy-installed add-on
      |cannot be switched off from the profile (that is what makes it a policy).
      |
      |Fixes, in order of preference:
      |  - point the tests at a policy-free browser: set SIGMA_FIREFOX to its
      |    binary, or drop one in tools/firefox/ (both take precedence over the
      |    system install);
      |  - or stop force-installing the add-on, and install it in your own
      |    profile instead.
      |
      |Note that exempting 127.0.0.1 inside the blocker does NOT work: that
      |setting lives in the profile, and every test gets a fresh one.""".stripMargin

  /** The other reason a load can end with the placeholder still on screen, and
    * a different fix — nothing is blocking, so the bundle itself is at fault. */
  private val FetchedButDead: String =
    """The HMI never booted, but the browser did fetch /sigma-ui/main.js, so
      |nothing is blocking it and the bundle itself did not start the app.
      |
      |Usually a stale or absent bundle: `sbt e2eTest` runs buildUi first, a bare
      |`testOnly` does not. Run `sbt buildUi` and try again. If it persists, the
      |bundle threw during startup — check the browser console.""".stripMargin
