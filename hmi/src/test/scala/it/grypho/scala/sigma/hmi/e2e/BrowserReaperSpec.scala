package it.grypho.scala.sigma.hmi.e2e

import it.grypho.scala.sigma.hmi.e2e.BrowserReaper.Proc
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0028 — the rule that decides which processes the e2e fixture may kill.
  *
  * Not an E2E spec, so it runs in the ordinary `sbt test`: the rule must be right
  * on machines with no browser too, and the costly mistake is the one this suite
  * exists to rule out — killing a browser that is not ours. */
class BrowserReaperSpec extends AnyFunSpec with Matchers:

  private val LiveJvm = 10L  // a running test JVM
  private val DeadPid = 20L  // a process that no longer exists
  private val Shell   = 30L  // explorer.exe, a terminal, a launcher: alive, not ours
  private val alive   = Set(LiveJvm, Shell, 1L)
  private def isAlive(pid: Long) = alive.contains(pid)

  private def driver(pid: Long, parent: Long) =
    Proc(pid, parent, s"\"C:\\Work Dir\\SIGMA\\tools\\geckodriver.exe\" --port=4444")
  // Verbatim shape of a live session's command line (2026-10-03, geckodriver 0.37):
  // note `--marionette`, two dashes.
  private def driven(pid: Long, parent: Long) =
    Proc(pid, parent, "\"C:\\tools\\firefox\\App\\Firefox64\\firefox.exe\" --marionette -headless " +
                      "--width=1280 --height=900 -no-remote -profile C:\\Temp\\rust_mozprofilelYdpzD")
  private def personal(pid: Long, parent: Long) =
    Proc(pid, parent, "\"C:\\Program Files\\Mozilla Firefox\\firefox.exe\" -osint -url https://example.org")
  private def contentProc(pid: Long, parent: Long) =
    Proc(pid, parent, "\"C:\\tools\\firefox\\App\\Firefox64\\firefox.exe\" -contentproc -childID 3 tab")

  private def reaped(table: Proc*) = BrowserReaper.orphans(table, isAlive).map(_.pid).toSet

  describe("BrowserReaper.orphans"):

    // The measured case: forked JVM hard-killed mid-run; geckodriver survives it,
    // with a session root under it and Firefox's re-launched child under that.
    it("takes a live geckodriver whose JVM is dead, and the session under it"):
      reaped(driver(100, DeadPid), driven(1, 100), driven(2, 1)) shouldBe Set(100L, 1L)

    it("never judges a re-launched child alone while its root is alive — a concurrent run's session"):
      reaped(driver(100, LiveJvm), driven(1, 100), driven(2, 1)) shouldBe empty

    it("takes a re-launched child that outlived its root"):
      reaped(driven(2, DeadPid)) shouldBe Set(2L)

    it("takes a geckodriver re-parented to init"):
      reaped(driver(100, 1), driven(1, 100)) shouldBe Set(100L, 1L)

    it("leaves a geckodriver attached to a live JVM, and its browsers — a concurrent run"):
      reaped(driver(100, LiveJvm), driven(1, 100)) shouldBe empty

    it("takes a driven browser whose geckodriver is gone"):
      reaped(driven(1, DeadPid)) shouldBe Set(1L)

    it("takes a driven browser re-parented to something that is not a driver"):
      reaped(driven(1, Shell)) shouldBe Set(1L)

    it("never takes the developer's own browser, whatever its parent"):
      reaped(personal(1, Shell), personal(2, DeadPid), personal(3, 1)) shouldBe empty

    it("does not target content processes directly; they go with their root"):
      reaped(contentProc(2, DeadPid)) shouldBe empty

    it("picks exactly the orphans out of a mixed process table"):
      reaped(
        driver(100, DeadPid), driven(1, 100), contentProc(11, 1),  // killed run: reap
        driver(200, LiveJvm), driven(2, 200),                      // concurrent run: keep
        personal(3, Shell), personal(4, DeadPid),                  // the developer's: keep
        driven(5, DeadPid)                                         // driver long gone: reap
      ) shouldBe Set(100L, 1L, 5L)

  describe("recognising the processes"):

    it("matches --marionette and -marionette as whole arguments, in any case, on a Firefox"):
      BrowserReaper.launchedByDriver("firefox.exe --marionette -headless") shouldBe true
      BrowserReaper.launchedByDriver("firefox.exe -MARIONETTE -headless") shouldBe true

    it("does not take a geckodriver for a browser, whatever its arguments"):
      BrowserReaper.launchedByDriver("geckodriver.exe --marionette-port 2828") shouldBe false

    it("does not match -marionette inside a path or another argument"):
      BrowserReaper.launchedByDriver("\"C:\\marionette notes\\firefox.exe\" -url x") shouldBe false
      BrowserReaper.launchedByDriver("firefox.exe --no-marionette-here") shouldBe false

    it("knows geckodriver by its executable, quoted path with spaces included"):
      BrowserReaper.isGeckodriver("\"C:\\Work Dir\\tools\\geckodriver.exe\" --port=1") shouldBe true
      BrowserReaper.isGeckodriver("/usr/local/bin/geckodriver --port 1") shouldBe true

    it("does not take a Firefox that merely lives under a geckodriver folder for a driver"):
      BrowserReaper.isGeckodriver("C:\\geckodriver\\firefox.exe -marionette") shouldBe false
