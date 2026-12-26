package it.grypho.scala.sigma.cli

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import java.nio.file.{Files, Paths}

/** Verifies fat-JAR assembly configuration.
  *
  * The subprocess tests are conditional: they are skipped automatically when
  * `sigma.jar` is not present (i.e. when `sbt cli/assembly` has not been run).
  * To exercise them locally: `sbt cli/assembly` then `sbt cli/test`.
  */
class AssemblySpec extends AnyFunSpec with Matchers:

  // JAR is placed under the cli module target directory after `sbt cli/assembly`.
  // The test JVM's working directory is the *build root*, not the cli module, so
  // the module-qualified path is the one that resolves under `sbt cli/test`;
  // the bare path is kept as a fallback for a JVM launched inside cli/.
  // Not under the Scala-versioned crossTarget since SIGMA F_0038 (`assemblyOutputPath`),
  // so no Scala upgrade can quietly turn these tests into cancellations.
  private val jarPath =
    Seq(
      Paths.get("cli", "target", "sigma.jar"),
      Paths.get("target", "sigma.jar")
    ).find(Files.exists(_)).getOrElse(Paths.get("cli", "target", "sigma.jar"))

  // Use the same JVM that runs the tests (avoids the Java-8-on-PATH issue on Windows)
  private val javaExe: String =
    val home = System.getProperty("java.home")
    val sep  = java.io.File.separator
    val exe  = if System.getProperty("os.name", "").toLowerCase.contains("win") then "java.exe" else "java"
    if home != null then s"$home${sep}bin${sep}$exe" else exe

  describe("sigma assembly configuration"):

    it("VERSION constant is non-empty"):
      VERSION should not be empty

    // SIGMA F_0018 — the banner used to print its own hard-coded "0.1.0-SNAPSHOT"
    // while project files were stamped with the build's version.
    it("VERSION is the build's version, not a second definition of it"):
      VERSION shouldBe _root_.it.grypho.scala.sigma.BuildInfo.version

    it("Main object is reachable on the classpath"):
      Main.getClass.getSimpleName should include("Main")

    it("helpText is non-empty"):
      Main.helpText should not be empty

  describe("sigma.jar subprocess smoke tests (skipped unless sbt cli/assembly has been run)"):

    it("sigma.jar exists under cli/target/"):
      assume(Files.exists(jarPath), "sigma.jar not found — run `sbt cli/assembly` first")
      Files.size(jarPath) should be > 0L

    it("java -jar sigma.jar help exits 0"):
      assume(Files.exists(jarPath), "sigma.jar not found — run `sbt cli/assembly` first")
      val rc = new ProcessBuilder(javaExe, "-jar", jarPath.toAbsolutePath.toString, "help")
        .inheritIO().start().waitFor()
      rc shouldBe 0

    it("java -jar sigma.jar generate --help exits 0"):
      assume(Files.exists(jarPath), "sigma.jar not found — run `sbt cli/assembly` first")
      val rc = new ProcessBuilder(javaExe, "-jar", jarPath.toAbsolutePath.toString, "generate", "--help")
        .inheritIO().start().waitFor()
      rc shouldBe 0

    // The contract scripts/smoke.ps1 has always asserted, and the JAR broke
    // unnoticed while that script could not parse (SIGMA F_0023).
    it("java -jar sigma.jar <unknown command> exits 1"):
      assume(Files.exists(jarPath), "sigma.jar not found — run `sbt cli/assembly` first")
      val rc = new ProcessBuilder(javaExe, "-jar", jarPath.toAbsolutePath.toString, "no-such-command")
        .inheritIO().start().waitFor()
      rc shouldBe 1

    it("java -jar sigma.jar smoke-check --help exits 0"):
      assume(Files.exists(jarPath), "sigma.jar not found — run `sbt cli/assembly` first")
      val rc = new ProcessBuilder(javaExe, "-jar", jarPath.toAbsolutePath.toString, "smoke-check", "--help")
        .inheritIO().start().waitFor()
      rc shouldBe 0

  // ── SIGMA §2.11 shipped-dependency invariants ──────────────────────────────────────
  // These assert the *security floor*, not the current pin: they stay green when
  // build.sbt's nettyVersion moves forward and go red only if a Milo upgrade (or
  // a dropped `dependencyOverrides` entry) drags a vulnerable netty back in.
  describe("sigma.jar shipped dependencies"):

    // Netty 4.1.124.Final fixes CVE-2025-58057 (decompression DoS, netty-codec); 4.1.139 to
    // 4.1.142 fix the advisories in netty-codec, -handler and -buffer that SIGMA F_0172 lists.
    val nettyFloor = (4, 1, 142)

    def jarEntries[A](f: java.util.zip.ZipFile => A): A =
      val zf = new java.util.zip.ZipFile(jarPath.toFile)
      try f(zf) finally zf.close()

    it("bundles no netty older than 4.1.142.Final"):
      assume(Files.exists(jarPath), "sigma.jar not found — run `sbt cli/assembly` first")
      val versions = jarEntries: zf =>
        Option(zf.getEntry("META-INF/io.netty.versions.properties")).toList.flatMap: e =>
          val props = new java.util.Properties()
          val in    = zf.getInputStream(e)
          try props.load(in) finally in.close()
          import scala.jdk.CollectionConverters.*
          props.stringPropertyNames.asScala.toList
            .filter(_.endsWith(".version"))
            .map(k => k -> props.getProperty(k))
      versions should not be empty
      versions.foreach: (key, v) =>
        v.split("""[.\-]""").take(3).map(_.toInt) match
          case Array(maj, min, patch) =>
            withClue(s"$key = $v is below the security floor (SIGMA F_0172): "):
              (maj, min, patch) should be >= nettyFloor
          case other => fail(s"unparseable netty version for $key: $v")

    // CVE-2025-58056 (HTTP/1.1 chunk-extension request smuggling) lives in
    // netty-codec-http.  SIGMA speaks only the binary opc.tcp transport, so the
    // HTTP codec must never appear — if it does, that CVE becomes reachable.
    it("bundles no netty HTTP codec"):
      assume(Files.exists(jarPath), "sigma.jar not found — run `sbt cli/assembly` first")
      val httpClasses = jarEntries: zf =>
        import scala.jdk.CollectionConverters.*
        zf.entries.asScala.map(_.getName)
          .filter(_.startsWith("io/netty/handler/codec/http/")).toList
      httpClasses shouldBe empty

    // SIGMA D_0204: the JAR combines the AGPL and GPL modules with Eclipse Milo (EPL-2.0), so it
    // conveys the permission that allows it, with the rest of the open part's licence files.
    it("carries the open part's licence files, the EPL-2.0 linking permission among them"):
      assume(Files.exists(jarPath), "sigma.jar not found — run `sbt cli/assembly` first")
      val texts = jarEntries: zf =>
        Vector("LICENSE", "COPYING", "COPYING.AGPL", "OUTPUT-EXCEPTION", "EPL-EXCEPTION").map: name =>
          name -> Option(zf.getEntry(s"META-INF/sigma/$name"))
            .map(e => new String(zf.getInputStream(e).readAllBytes(), "UTF-8")).getOrElse("")
      texts.filter(_._2.isEmpty).map(_._1) shouldBe empty
      texts.toMap.apply("EPL-EXCEPTION").replaceAll("\\s+", " ") should include(
        "grant you additional permission to convey the resulting work")
