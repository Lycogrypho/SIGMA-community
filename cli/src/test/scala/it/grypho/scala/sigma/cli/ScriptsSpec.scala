package it.grypho.scala.sigma.cli

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}
import java.util.{Base64, Comparator}
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** SIGMA D_0030 / SIGMA F_0031 — the PowerShell scripts under `scripts/` parse, and the JDK
  * resolver they share picks what its header says it picks.
  *
  * Why this exists: `scripts/smoke.ps1` used PowerShell 7's ternary and so did not
  * parse on Windows PowerShell 5.1 — not one statement ever ran, and nothing
  * noticed. A script is code nothing compiles, so the only way to keep one honest
  * is to run something against it.
  *
  * Prefers `powershell.exe` (5.1, the floor the scripts target) over `pwsh`, and is
  * skipped where neither exists. On CI's Ubuntu runner only `pwsh` 7 is present, so
  * the parse check there cannot catch 7-only syntax; the Windows run is the one
  * that can.
  *
  * The precedence tests build fake JDK homes — a directory holding nothing but a
  * `release` file — so they are deterministic on any machine, whatever is
  * installed under `~/.jdks`. Scripts are passed with `-EncodedCommand` because
  * Windows argument quoting mangles embedded double quotes.
  */
class ScriptsSpec extends AnyFunSpec with Matchers:

  // The test JVM's working directory is the build root (see AssemblySpec); the
  // `..` form is kept for a JVM launched inside cli/.
  private val scriptsDir: Path =
    Seq(Paths.get("scripts"), Paths.get("..", "scripts"))
      .find(Files.isDirectory(_)).getOrElse(Paths.get("scripts"))
      .toAbsolutePath.normalize

  private val jdkPs1 = scriptsDir.resolve("Jdk.ps1")

  private lazy val shell: Option[String] =
    Seq("powershell.exe", "pwsh").find { exe =>
      Try(new ProcessBuilder(exe, "-NoProfile", "-NonInteractive", "-Command", "exit 0")
        .redirectErrorStream(true).start().waitFor() == 0).getOrElse(false)
    }

  private final case class Run(exit: Int, out: String)

  /** Runs `script` with SIGMA_JAVA_HOME and JAVA_HOME cleared, then `env` applied —
    * so the developer's own environment can never decide a test.
    *
    * Only stdout is read. With its output redirected, Windows PowerShell writes its
    * progress and error streams to stderr as CLIXML — a "Preparing modules for first
    * use" record lands in front of every answer (observed). So progress is silenced,
    * a thrown error is caught and written to stdout with exit 1, and stderr is
    * discarded. */
  private def ps(script: String, env: Map[String, String] = Map.empty): Run =
    val wrapped = "$ProgressPreference = 'SilentlyContinue'; " +
                  s"try { $script } catch { Write-Output $$_.Exception.Message; exit 1 }"
    val encoded = Base64.getEncoder.encodeToString(wrapped.getBytes(StandardCharsets.UTF_16LE))
    val pb = new ProcessBuilder(shell.get, "-NoProfile", "-NonInteractive",
      "-ExecutionPolicy", "Bypass", "-EncodedCommand", encoded)
      .redirectError(ProcessBuilder.Redirect.DISCARD)
    val e = pb.environment()
    e.remove("SIGMA_JAVA_HOME")
    e.remove("JAVA_HOME")
    env.foreach((k, v) => e.put(k, v))
    val p   = pb.start()
    val out = new String(p.getInputStream.readAllBytes(), StandardCharsets.UTF_8)
    Run(p.waitFor(), out.trim)

  /** A PowerShell single-quoted literal. */
  private def q(p: Path): String = "'" + p.toString.replace("'", "''") + "'"

  private def fakeJdk(root: Path, name: String, version: String): Path =
    val home = Files.createDirectories(root.resolve(name))
    Files.writeString(home.resolve("release"), s"JAVA_VERSION=\"$version\"\n")
    home

  private def withTempDir[A](body: Path => A): A =
    val dir = Files.createTempDirectory("sigma-jdk-")
    try body(dir)
    finally Try(Files.walk(dir).sorted(Comparator.reverseOrder()).forEach(Files.delete(_)))

  /** `Source|Major|Home` of the resolved JDK, or a non-zero exit with the message. */
  private def resolve(jdksRoot: Path, env: Map[String, String] = Map.empty): Run =
    ps(s". ${q(jdkPs1)}; $$r = Find-SigmaJdk -JdksRoot ${q(jdksRoot)}; " +
       "Write-Output ('{0}|{1}|{2}' -f $r.Source, $r.Major, $r.Home)", env)

  private def scripts: Vector[Path] =
    Files.list(scriptsDir).iterator.asScala.filter(_.toString.endsWith(".ps1")).toVector.sortBy(_.toString)

  describe("scripts/*.ps1"):

    it("every script parses"):
      assume(shell.isDefined, "no PowerShell on this machine")
      scripts should not be empty
      val check = scripts.map { f =>
        s"$$e = $$null; [void][System.Management.Automation.Language.Parser]::ParseFile(${q(f)}, [ref]$$null, [ref]$$e); " +
        s"foreach ($$x in $$e) { Write-Output ('${f.getFileName}:{0}: {1}' -f $$x.Extent.StartLineNumber, $$x.Message) }"
      }.mkString("; ")
      val r = ps(check)
      withClue(s"parse errors under ${shell.get}:\n${r.out}\n"):
        r.out shouldBe empty

    // SIGMA CLAUDE.md §5: two definitions of one fact disagree. A script that starts a
    // JVM or sbt and does its own JDK search is the second definition.
    it("every script that starts sbt or a JVM takes its JDK from Jdk.ps1"):
      val launchers = scripts.filterNot(_.getFileName.toString == "Jdk.ps1")
        .filter { f => val s = Files.readString(f); s.contains("& sbt") || s.contains("java.exe") }
      launchers should not be empty
      launchers.filterNot(f => Files.readString(f).contains("Jdk.ps1")).map(_.getFileName.toString) shouldBe empty

    // smoke.ps1 declared `param([string[]]$Args)`; PowerShell's automatic $args
    // shadows such a parameter, so every check ran the JAR with no arguments and
    // the first one hung in the REPL. Parsing does not reject it, so the check
    // asks the parser for every *declared* parameter — a regex also matched casts
    // such as `[int]$Matches[1]`, which are uses, not declarations.
    it("no script names a parameter after an automatic variable"):
      assume(shell.isDefined, "no PowerShell on this machine")
      val automatic = Set("args", "input", "_", "psitem", "matches", "error", "host", "home", "pid", "this")
      val listing = scripts.map { f =>
        s"$$a = [System.Management.Automation.Language.Parser]::ParseFile(${q(f)}, [ref]$$null, [ref]$$null); " +
        "$a.FindAll({ param($n) $n -is [System.Management.Automation.Language.ParameterAst] }, $true) | " +
        s"ForEach-Object { Write-Output ('${f.getFileName}:{0}:{1}' -f $$_.Extent.StartLineNumber, $$_.Name.VariablePath.UserPath) }"
      }.mkString("; ")
      val offenders = ps(listing).out.linesIterator.map(_.trim).filter(_.nonEmpty)
        .filter(l => automatic.contains(l.split(':').last.toLowerCase)).toVector
      offenders shouldBe empty

  describe("Get-JdkMajor"):

    it("reads a release file's version, including JDK 8's legacy 1.x form"):
      assume(shell.isDefined, "no PowerShell on this machine")
      withTempDir { root =>
        val j8  = fakeJdk(root, "j8", "1.8.0_501")
        val j19 = fakeJdk(root, "j19", "19.0.2")
        val r = ps(s". ${q(jdkPs1)}; (Get-JdkMajor ${q(j8)}), (Get-JdkMajor ${q(j19)}), " +
                   s"(Get-JdkMajor ${q(root.resolve("absent"))}) -join ','")
        withClue(r.out)(r.out shouldBe "8,19,0")
      }

    it("agrees with the JVM running this test"):
      assume(shell.isDefined, "no PowerShell on this machine")
      val home = Paths.get(System.getProperty("java.home"))
      assume(Files.exists(home.resolve("release")), "this JVM has no release file")
      val r = ps(s". ${q(jdkPs1)}; Get-JdkMajor ${q(home)}")
      withClue(r.out)(r.out shouldBe Runtime.version.feature.toString)

  describe("Find-SigmaJdk precedence"):

    it("SIGMA_JAVA_HOME wins over a qualifying JAVA_HOME"):
      assume(shell.isDefined, "no PowerShell on this machine")
      withTempDir { root =>
        val pinned = fakeJdk(root, "pinned", "21.0.1")
        val jh     = fakeJdk(root, "jh", "25.0.3")
        val r = resolve(root.resolve("none"), Map("SIGMA_JAVA_HOME" -> pinned.toString, "JAVA_HOME" -> jh.toString))
        withClue(r.out)(r.out shouldBe s"SIGMA_JAVA_HOME|21|$pinned")
      }

    it("refuses a SIGMA_JAVA_HOME below the floor instead of falling through"):
      assume(shell.isDefined, "no PowerShell on this machine")
      withTempDir { root =>
        val old = fakeJdk(root, "old", "11.0.25")
        val jh  = fakeJdk(root, "jh", "25.0.3")
        val r = resolve(root.resolve("none"), Map("SIGMA_JAVA_HOME" -> old.toString, "JAVA_HOME" -> jh.toString))
        r.exit should not be 0
        r.out should include("SIGMA_JAVA_HOME")
      }

    it("takes a qualifying JAVA_HOME before scanning, so a bare sbt and the wrapper agree"):
      assume(shell.isDefined, "no PowerShell on this machine")
      withTempDir { root =>
        val jdks = Files.createDirectories(root.resolve("jdks"))
        fakeJdk(jdks, "temurin-17", "17.0.12")
        val jh = fakeJdk(root, "jh", "25.0.3")
        val r = resolve(jdks, Map("JAVA_HOME" -> jh.toString))
        withClue(r.out)(r.out shouldBe s"JAVA_HOME|25|$jh")
      }

    it("skips a JAVA_HOME below the floor and takes the lowest qualifying JDK"):
      assume(shell.isDefined, "no PowerShell on this machine")
      withTempDir { root =>
        val jdks = Files.createDirectories(root.resolve("jdks"))
        fakeJdk(jdks, "temurin-25", "25.0.4")
        val j19 = fakeJdk(jdks, "temurin-19", "19.0.2")
        fakeJdk(jdks, "temurin-11", "11.0.25")
        val jh = fakeJdk(root, "jh", "1.8.0_501")
        val r = resolve(jdks, Map("JAVA_HOME" -> jh.toString))
        withClue(r.out)(r.out shouldBe s"$jdks|19|$j19")
      }

    it("fails naming what it rejected when nothing qualifies"):
      assume(shell.isDefined, "no PowerShell on this machine")
      withTempDir { root =>
        val jdks = Files.createDirectories(root.resolve("jdks"))
        fakeJdk(jdks, "temurin-11", "11.0.25")
        val jh = fakeJdk(root, "jh", "1.8.0_501")
        val r = resolve(jdks, Map("JAVA_HOME" -> jh.toString))
        r.exit should not be 0
        r.out should include("No JDK 17 or newer")
        r.out should include("temurin-11")
      }
