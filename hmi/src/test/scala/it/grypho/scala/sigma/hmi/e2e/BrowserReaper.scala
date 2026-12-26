package it.grypho.scala.sigma.hmi.e2e

import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.Try

/** SIGMA F_0028 — removes the browsers an earlier e2e run left behind.
  *
  * The forked test JVM owns geckodriver, which owns each Firefox. Kill the JVM —
  * an aborted run, a timeout, a closed terminal — and nothing quits them; 132
  * survivors once made every later session time out at ~3m10s (SIGMA D_0027).
  * [[BrowserFixture]] quits on every exit it is given the chance to see; this is
  * for the exits it is not.
  *
  * **What a killed run actually leaves** (measured: the forked JVM hard-killed
  * mid-run): the browsers *and a still-running geckodriver*. So the orphan to
  * find first is the driver — one whose parent, the JVM, is dead — and its
  * browsers go with it. A rule keyed only on "the browser's parent is not a live
  * driver" would spare exactly those browsers, because their parent is alive.
  *
  * **An orphan is recognised by evidence, never by absence of it.** geckodriver
  * always starts Firefox with `-marionette`; a person never does. So no browser
  * without that mark is ever touched — the developer's own Firefox is safe
  * whatever its parent — and a browser whose driver is alive and attached to a
  * live JVM (a concurrent run) is left alone.
  *
  * Command lines come from `Win32_Process` on Windows, because `ProcessHandle`
  * cannot read another process's arguments there, and from `ProcessHandle`
  * elsewhere. The decision itself, [[orphans]], is pure and is tested by
  * `BrowserReaperSpec` in the ordinary `sbt test`.
  */
object BrowserReaper:

  final case class Proc(pid: Long, parentPid: Long, commandLine: String)

  /** The executable's file name, lower-cased: the first token, quotes removed. */
  private def exeName(commandLine: String): String =
    val t     = commandLine.trim
    val first =
      if t.startsWith("\"") then t.drop(1).takeWhile(_ != '"')
      else t.takeWhile(!_.isWhitespace)
    first.replace('\\', '/').split('/').lastOption.getOrElse("").toLowerCase

  def isGeckodriver(commandLine: String): Boolean =
    Set("geckodriver", "geckodriver.exe").contains(exeName(commandLine))

  /** geckodriver's mark on every browser it launches.
    *
    * Both dash forms: geckodriver 0.37 passes `--marionette` (read from a live
    * session's command line), and Firefox accepts either. The first version of
    * this matched only `-marionette`, recognised no browser at all, and reaped
    * them only because they happened to be descendants of a reaped driver. */
  def launchedByDriver(commandLine: String): Boolean =
    Set("firefox", "firefox.exe").contains(exeName(commandLine)) &&
      commandLine.split("\\s+").exists(a => a.equalsIgnoreCase("-marionette") || a.equalsIgnoreCase("--marionette"))

  /** The process trees to remove: orphaned drivers, then orphaned browsers.
    *
    * @param procs   every running geckodriver and Firefox
    * @param isAlive whether a pid is a running process — injected so the rule is
    *                testable without real processes */
  def orphans(procs: Seq[Proc], isAlive: Long => Boolean): Seq[Proc] =
    val drivers       = procs.filter(p => isGeckodriver(p.commandLine))
    // pid 1: on Unix an orphan is re-parented to init, which is alive.
    val orphanDrivers = drivers.filter(d => d.parentPid == 1 || !isAlive(d.parentPid))
    val liveDrivers   = drivers.map(_.pid).toSet -- orphanDrivers.map(_.pid)
    // Firefox re-launches itself: each session is a root (parent: geckodriver)
    // plus a child with *identical* arguments (parent: the root). Judged alone,
    // that child's parent is "not a live driver", so a concurrent run's session
    // would lose it. A driven browser under another driven browser is therefore
    // never judged itself: it goes with its root's tree, and if the root has
    // died its parent pid is dead too, so it is judged then, as a root.
    val drivenPids    = procs.filter(p => launchedByDriver(p.commandLine)).map(_.pid).toSet
    val orphanBrowsers = procs.filter { p =>
      launchedByDriver(p.commandLine) &&
        !drivenPids.contains(p.parentPid) &&
        !liveDrivers.contains(p.parentPid)
    }
    orphanDrivers ++ orphanBrowsers

  /** Kills every orphaned tree; returns how many it removed. */
  def reap(): Int =
    val found = orphans(listProcesses(), pid => ProcessHandle.of(pid).toScala.exists(_.isAlive))
    found.foreach(p => ProcessHandle.of(p.pid).toScala.foreach(destroyTree))
    found.size

  private def destroyTree(h: ProcessHandle): Unit =
    h.descendants.iterator.asScala.foreach(_.destroyForcibly())
    h.destroyForcibly()

  private val windows = System.getProperty("os.name", "").toLowerCase.contains("win")

  /** Every running geckodriver and Firefox with its parent and full command
    * line. Best-effort: a listing that fails yields nothing, which reaps nothing
    * — the safe side. */
  private def listProcesses(): Seq[Proc] =
    if windows then listViaCim() else listViaProcessHandle()

  private def listViaProcessHandle(): Seq[Proc] =
    ProcessHandle.allProcesses.iterator.asScala.flatMap { h =>
      for
        cmd    <- h.info.commandLine.toScala
        if isGeckodriver(cmd) || launchedByDriver(cmd)
        parent <- h.parent.toScala
      yield Proc(h.pid, parent.pid, cmd)
    }.toVector

  private def listViaCim(): Seq[Proc] =
    val script =
      "$ProgressPreference='SilentlyContinue'; " +
      "Get-CimInstance Win32_Process -Filter \"Name='firefox.exe' OR Name='geckodriver.exe'\" | " +
      "ForEach-Object { '{0}|{1}|{2}' -f $_.ProcessId, $_.ParentProcessId, $_.CommandLine }"
    // -EncodedCommand: Windows argument quoting mangles the embedded double quotes.
    val encoded = java.util.Base64.getEncoder.encodeToString(script.getBytes(StandardCharsets.UTF_16LE))
    Try {
      val p = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded)
        .redirectError(ProcessBuilder.Redirect.DISCARD).start()
      val out = new String(p.getInputStream.readAllBytes(), StandardCharsets.UTF_8)
      if !p.waitFor(60, TimeUnit.SECONDS) then p.destroyForcibly()
      out.linesIterator.flatMap { line =>
        line.split("\\|", 3) match
          case Array(pid, ppid, cmd) => Try(Proc(pid.trim.toLong, ppid.trim.toLong, cmd)).toOption
          case _                     => None
      }.toVector
    }.getOrElse(Vector.empty)
