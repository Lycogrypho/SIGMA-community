package it.grypho.scala.sigma.hmi.e2e

import org.openqa.selenium.SessionNotCreatedException

/** Starts a browser session, retrying a refused start once (SIGMA F_0200).
  *
  * Under a full suite's load the machine occasionally refuses a session start
  * the test has nothing to do with. Two shapes were seen. The common one: a
  * connect to geckodriver's own loopback port, which the driver service had
  * just reported as listening, is refused, and the JDK client's single Windows
  * retry of that connect fails on the channel it already closed
  * (`ConnectException` caused by `ClosedChannelException`). The rarer one:
  * Firefox exits with status 0 during start-up. Selenium stops the geckodriver
  * it started for a failed session, so a second attempt leaks nothing.
  *
  * One retry, never more: a second refusal in a row is a machine that cannot
  * start a browser, and the test should fail with that. The retry is reported
  * through `say`, so a run that needed one shows it.
  */
object SessionStart:

  def withOneRetry[A](start: () => A, say: String => Unit): A =
    try start()
    catch
      case first: SessionNotCreatedException =>
        say(s"[e2e] the browser session was refused (${firstLine(first)}); retrying once (SIGMA F_0200)")
        try start()
        catch
          case second: SessionNotCreatedException =>
            second.addSuppressed(first)
            throw second

  /** The first line of Selenium's message, without its host and build dump. */
  private def firstLine(e: Throwable): String =
    Option(e.getMessage).map(_.linesIterator.nextOption().getOrElse("").trim).filter(_.nonEmpty)
      .getOrElse(e.getClass.getSimpleName)
