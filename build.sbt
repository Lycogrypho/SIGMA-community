import scala.sys.process._
import org.scalajs.jsenv.jsdomnodejs.JSDOMNodeJSEnv

ThisBuild / organization := "it.grypho.scala.sigma"
// SIGMA F_0018 — no `version :=` here: sbt-dynver derives it from git. Releases are
// tagged with the bare version, `X.Y.Z` (D_0005, METHODOLOGY §12.1). dynver reads every tag that
// starts with a digit, so a tag that is not a release must not start with one. Between release
// tags the version is `<last>+<commits>-<sha>-SNAPSHOT`, and `0.0.0+…` before the first one. It
// is stamped into every project file SIGMA writes (`BuildInfo.version`).
ThisBuild / dynverVTagPrefix        := false
ThisBuild / dynverSonatypeSnapshots := true

// SIGMA F_0019 — modules that are not libraries have no MiMa baseline by design, and the
// libraries have none before the first release tag. Both are legitimate, so a
// missing baseline is not an error; `librarySettings` below supplies one as soon
// as an `X.Y.Z` tag exists.
ThisBuild / mimaFailOnNoPrevious := false
// 3.9.0 since SIGMA F_0038 (2026-10-04). It was held at 3.8.4 while the version was
// spelled as a `target/scala-3.8.4/` path in twenty-odd places; the fat-JAR now
// builds to `cli/target/sigma.jar` (`assemblyOutputPath` below), so a bump here
// moves nothing a user or a test names.
ThisBuild / scalaVersion := "3.9.0"

ThisBuild / scalacOptions ++= Seq(
  "-encoding", "UTF-8",
  "-feature",
  "-deprecation",
  "-unchecked",
  "-Werror",
  "-Xkind-projector:underscores"
)

ThisBuild / Test / testOptions += Tests.Argument(TestFrameworks.ScalaTest, "-oD")

// ── Transitive dependency pins (SIGMA §2.11) ────────────────────────────────────────
// History: Eclipse Milo 1.0.0 resolved io.netty 4.1.121.Final, which carries
// CVE-2025-58057 (decompression DoS in netty-codec, fixed in 4.1.124.Final), and
// this pin existed to clear it. Milo 1.1.7 (SIGMA F_0023, 2026-10-03) declared
// 4.1.136.Final, past that fix. Milo 1.1.8 (SIGMA F_0172, 2026-12-18) declares
// 4.1.138.Final, and 4.1.139 to 4.1.142 are security releases with advisories in
// netty-codec, -handler and -buffer (ToDo/Done SIGMA F_0172 lists them), so the pin is
// about security again: it holds 4.1.142.Final, AssemblySpec's floor. Milo 1.2.0
// (SIGMA F_0190, 2026-12-20) declares 4.1.141.Final, still below it. That is an
// upgrade from what Milo asks for, on the same 4.1 line, whose patches are binary
// compatible — do not let it move to 4.2.x, which that argument does not cover.
// Note that netty-codec-http is
// NOT on the classpath: the sibling CVE-2025-58056 (HTTP/1.1 request
// smuggling) never applied here, and AssemblySpec fails if it ever appears.
//
// `dependencyOverrides` only re-versions modules already in the graph — it
// cannot introduce one — so this list must name every netty artifact Milo
// actually pulls in.  Verify after a Milo upgrade with:
//   sbt "print cli/Compile/dependencyClasspathAsJars"
// and drop the pin once Milo itself resolves >= nettyVersion.
lazy val nettyVersion = "4.1.142.Final"

ThisBuild / dependencyOverrides ++= Seq(
  "netty-buffer", "netty-codec", "netty-common", "netty-handler",
  "netty-resolver", "netty-transport", "netty-transport-native-unix-common"
).map("io.netty" % _ % nettyVersion)

// F_0059 — Scaladoc 3.9.0 runs with jsoup 1.22.2 and mdoc 2.9.2 with 1.15.4, both with advisories that
// 1.23.2 fixes. Every module has a Scaladoc, so it is here; no published module depends on a jsoup.
// Drop it once both ask for 1.23.2 or later: an override also holds a version back.
ThisBuild / dependencyOverrides += "org.jsoup" % "jsoup" % "1.23.2"

// F_0063 — Scaladoc 3.9.0 runs with Jackson 2.13.4 and 3.1.2, and the Scala REPL with jline 4.0.14, all with
// advisories that these versions fix. They reach no classpath of a module, only the two tools. Each
// Jackson line keeps its artifacts on one version. Drop them when a Scala upgrade asks for these or later.
ThisBuild / dependencyOverrides ++= Seq(
  "com.fasterxml.jackson.core"     % "jackson-core"            % "2.18.11",
  "com.fasterxml.jackson.core"     % "jackson-databind"        % "2.18.11",
  "com.fasterxml.jackson.datatype" % "jackson-datatype-jsr310" % "2.18.11",
  "tools.jackson.core"             % "jackson-core"            % "3.1.7",
  "tools.jackson.core"             % "jackson-databind"        % "3.1.7",
  "tools.jackson.dataformat"       % "jackson-dataformat-yaml" % "3.1.7"
) ++ Seq("jline-native", "jline-reader", "jline-terminal", "jline-terminal-jni").map("org.jline" % _ % "4.3.1")

// ── Scaladoc metadata (applies to every module's `sbt doc`) ───────────────────
// sbt's lintUnused check doesn't follow ThisBuild-scoped doc settings into
// individual module doc tasks; suppress the spurious warning explicitly.
Global / excludeLintKeys += (ThisBuild / Compile / doc / scalacOptions)
// No `-project-logo` and no `-siteroot` here (SIGMA D_0040, METHODOLOGY §13.6): `Compile / doc` is
// what `packageDoc` publishes as each module's javadoc JAR, and must not carry the site. Both
// are set on root's `unidoc`, which renders the site's `/api`.
ThisBuild / Compile / doc / scalacOptions ++= Seq(
  "-project",         "SIGMA",
  "-project-version", (ThisBuild / version).value
)

// ── PlantUML ──────────────────────────────────────────────────────────────────
// Hidden Ivy config — PlantUML JAR is resolved by sbt but never placed on the
// compile or test classpath.  `sbt puml` runs `java -jar plantuml.jar` via
// Process, on the JVM sbt itself runs on. Graphviz is found through
// `GRAPHVIZ_DOT` (METHODOLOGY §13.4); without it PlantUML's built-in smetana
// layout is the fallback, which drops the diagram's clickable links.
// Check https://mvnrepository.com/artifact/net.sourceforge.plantuml/plantuml
// for the latest version and update the string below if needed.
lazy val PlantUML = config("plantuml").hide
lazy val puml     = taskKey[Unit]("Regenerate docs/src/structure.svg from docs/structure.puml")

// ── Scaladoc CSS injection ─────────────────────────────────────────────────────
// Scaladoc 3 copies _assets/ from the siteroot but does NOT inject <link> tags
// for custom CSS files (METHODOLOGY §13.5).  This task runs after `unidoc` and
// patches every HTML file of the combined API: it copies
// docs/src/_assets/styles/custom.css into the output's styles/ directory and
// inserts a <link> element (with the correct relative path) just before </head>.
// Re-running is idempotent because files already containing "custom.css" are
// skipped.
lazy val injectApiStyles = taskKey[Unit]("Inject the site's CSS into every page of the unidoc API")

// ── Frontend bundle pipeline (SIGMA M10 §3.10.7) ─────────────────────────────────────
// `sbt buildUi` links the Scala.js frontend (fullLinkJS, optimised) and embeds
// the resulting main.js into the hmi module's classpath resources under
// sigma-ui/, so the fat-JAR serves the browser UI with no npm/runtime step.
// The embedded bundle is git-ignored (hmi/src/main/resources/sigma-ui/).
lazy val buildUi = taskKey[File]("Link the Scala.js frontend and embed main.js into the hmi resources")

// ── Repository guards (SIGMA F_0020) ────────────────────────────────────────────────
// The checks below used to be written out here, as build-file Scala: compiled
// against nothing, tested by nothing, their rules asserted only in their own
// prose. Their logic now lives in the `guards` project, with tests; these tasks
// only compute inputs and run it. `sbt checks` runs the guards' own tests and
// then every guard, and is what CI calls.
//
// `dependencyOverrides` is silent when it misses: a Milo upgrade that introduces
// a netty artifact absent from the pin list would ship at Milo's version with no
// warning.  `checkDependencyPins` walks the assembled cli classpath and fails if
// any io.netty JAR is not at nettyVersion (SIGMA §2.11).
lazy val checkDependencyPins = taskKey[Unit]("Fail if any transitively pinned dependency resolved to an unexpected version")
// METHODOLOGY §12.5 as a failing check: no Option.get, no null in main sources
// unless the line says why (SIGMA F_0021), and no Option compared with == (SIGMA F_0088).
lazy val checkSourceRules    = taskKey[Unit]("Fail on Option.get or null not marked get-ok / null-ok, or an Option compared with ==, in main sources")
// METHODOLOGY §12.6 as a failing check: Scaladoc builds warning-free (SIGMA D_0042).
// Scaladoc 3 skips -Werror, so nothing else fails on a broken [[link]].
lazy val checkDocWarnings    = taskKey[Unit]("Run doc on every module, then fail on any Scaladoc warning")
// METHODOLOGY §13.3 as a failing check (SIGMA D_0040): every relative link and asset of the
// documentation resolves, letter case included. mdoc only warns, and Windows and macOS
// forgive a case mismatch the Linux runner that publishes the site does not.
lazy val checkDocLinks       = taskKey[Unit]("Fail on a relative link or asset of the documentation that does not resolve")
// SIGMA D_0081: every action a workflow uses is pinned by commit with its tag in a comment, as
// Dependabot maintains them; a tag pin had let the actions/* drift onto a deprecated runtime.
lazy val checkActionPins     = taskKey[Unit]("Fail on a workflow action not pinned by commit with its tag beside it")
// SIGMA D_0086: pages.yml's trigger lists every module whose sources reach the site (hmi-frontend was missing).
lazy val checkPagesPaths     = taskKey[Unit]("Fail when the Pages workflow's paths miss a module or name a non-module")

/** A path as a `guards/run` argument. Forward slashes, because sbt's argument
  * parser reads `\` inside a quoted argument as an escape; Java accepts them on
  * Windows. Quoted, so a path with spaces stays one argument. */
def guardArg(f: File): String = "\"" + f.getAbsolutePath.replace('\\', '/') + "\""

// ── Frontend literal snapshot (SIGMA §2.13.1) ───────────────────────────────────────
// The Scala.js frontend has no test suite, so a behaviour-preserving refactor of
// App.scala has nothing to catch a view that was dropped or mistyped while being
// moved.  These two tasks compare the *set* of string literals in the linked
// bundle against a committed baseline: CSS class names, button labels and
// /api/... paths all survive linking verbatim, so a missing literal reliably
// means a missing view.  Compared as a set, not a sequence — the linker reorders
// and renames freely, so ordering carries no signal.
//
//   sbt uiLiteralSnapshot   re-baseline (only when the change is intended)
//   sbt checkUiLiterals     verify (run after every step of the SIGMA §2.13 split)
//
// This guards the *move*.  It cannot see wiring: a view that renders the right
// markup but subscribes to the wrong Var passes.  Closing that gap is SIGMA §2.13b.
lazy val uiLiteralSnapshot = taskKey[File]("Re-baseline the frontend bundle's string-literal set")
lazy val checkUiLiterals   = taskKey[Unit]("Fail if the frontend bundle's string-literal set differs from the baseline")

// ── Frontend render tests (SIGMA §2.13b) ────────────────────────────────────────────
// Laminar builds real DOM nodes, so a render test needs a DOM: jsdom, supplied
// by `npm install` at the repo root and driven by scalajs-env-jsdom-nodejs.
//
// That npm dependency must never become a prerequisite for BUILDING SIGMA — the
// fat-JAR pipeline (assembly → obfuscate → dist) runs on the default path, and
// requiring a JS toolchain to produce the shipping artifact would trade a real
// capability for a testing convenience.  So:
//
//   * `jsdomAvailable` is false when node_modules/jsdom is absent, and the
//     frontend's Test sources are then not compiled at all — `sbt test` and the
//     whole dist pipeline behave exactly as they did before SIGMA §2.13b;
//   * `sbt uiTest` is the entry point, and says how to fix a missing jsdom
//     instead of failing with a stack trace;
//   * `sbt testAll` runs the JVM suites and then the frontend ones.
lazy val jsdomAvailable = settingKey[Boolean]("True when node_modules/jsdom is installed (required by uiTest)")
lazy val uiTest         = taskKey[Unit]("Run the hmi-frontend render tests (requires `npm install` at the repo root)")

// ── Browser end-to-end tests (SIGMA §2.15) ──────────────────────────────────────────
// jsdom has no layout engine and its synthetic clicks are untrusted events, so
// CSS geometry and real event dispatch need an actual browser.  Stack chosen for
// provenance as much as capability (SIGMA §5.19): Selenium (Apache 2.0, SFC-governed,
// implements W3C WebDriver) driving the *system* Firefox through geckodriver
// (MPL 2.0) — no vendor-built browser binaries, nothing fetched from a CDN.
//
// Both are pinned by path, never auto-downloaded: Selenium Manager would fetch
// a driver over the network on first use, which is the behaviour the tool choice
// was made to avoid.  Same hard gate as uiTest — `sbt test`, `assembly`,
// `obfuscate` and `dist` must work with no browser installed at all.
lazy val geckodriverPath  = settingKey[Option[File]]("Path to a pinned geckodriver binary, if present")
lazy val firefoxPath      = settingKey[Option[File]]("Path to a system Firefox binary, if present")
lazy val seleniumAvailable = settingKey[Boolean]("True when both geckodriver and Firefox are resolvable")
lazy val e2eTest          = taskKey[Unit]("Run the browser end-to-end tests (requires geckodriver + Firefox)")

/** First existing candidate, or None. Kept a plain function so the same probe is
  * used for both binaries and the search order is visible in one place. */
def firstExisting(candidates: Seq[File]): Option[File] = candidates.find(_.exists)

/** An explicit binary named by the environment, which beats every candidate.
  *
  * The escape hatch for a *managed* browser (SIGMA §1.18): Firefox applies
  * `<install>/distribution/policies.json` to every profile including
  * geckodriver's throwaway one, so a force-installed content blocker silently
  * blocks the HMI bundle and no preference the test harness can set will
  * override it — a policy is by design not overridable from the profile. The
  * only fix on that machine is to run a different browser.
  *
  * A variable pointing at nothing is an **error, not a fallback**: silently
  * reverting to the system browser is how someone spends an afternoon watching
  * the very failure they thought they had just configured their way out of.
  */
def envBinary(name: String): Option[File] =
  sys.env.get(name).map(_.trim).filter(_.nonEmpty).map { path =>
    val f = file(path)
    if (!f.exists) sys.error(s"$name is set to '$path', which does not exist.")
    f
  }

lazy val commonSettings = Seq(
  libraryDependencies ++= Seq(
    "org.scalatest"     %% "scalatest"       % "3.2.20"   % Test,
    "org.scalatestplus" %% "scalacheck-1-17" % "3.2.18.0" % Test
  )
)

// ── Library modules: versionScheme and MiMa (SIGMA F_0019, METHODOLOGY §12.2) ──────
// `versionScheme` is the promise and MiMa enforces it, on the modules SIGMA D_0007
// would publish as libraries. The baseline is the previous release tag, read from
// git by sbt-dynver — not a value bumped in a release commit, because a release is
// a tag and nothing else (SIGMA F_0018), and a baseline derived from the tags cannot
// drift from them. `projectID` keeps hmi-core's Scala.js cross-version.
// A CI checkout must fetch tags (`fetch-depth: 0`): in a shallow clone there is no
// previous release, and the check passes having compared nothing.
lazy val librarySettings = Seq(
  versionScheme         := Some("early-semver"),
  mimaPreviousArtifacts := previousStableVersion.value
    .map(v => projectID.value.withRevision(v).withExplicitArtifacts(Vector.empty).withExtraAttributes(Map.empty))
    .toSet,
  // Empty, and worth keeping so: an entry needs a comment saying why the break is
  // intended, and retires once the baseline passes the release that shipped it.
  mimaBinaryIssueFilters := Seq.empty
)

// ── Publishing: metadata, licences, destination (SIGMA D_0007; SIGMA DesignNotes §5.41) ────────────
// Prepared, not published: the first tag push is the maintainer's step (release.yml), and a
// released version is a one-way door. `licenses` is per module (GPL, AGPL with or without the
// output exception, commercial), so it is set by the licence settings below, never at ThisBuild.
ThisBuild / homepage             := Some(url("https://github.com/Lycogrypho/SIGMA-community"))
ThisBuild / scmInfo              := Some(ScmInfo(url("https://github.com/Lycogrypho/SIGMA-community"),
                                      "scm:git:https://github.com/Lycogrypho/SIGMA-community.git"))
// No e-mail: a POM is public and permanent (SIGMA D_0007). sbt writes the element regardless,
// so `pomPostProcess` drops it when empty.
ThisBuild / developers           := List(Developer("Lycogrypho", "Cosimo Attanasi", "",
                                      url("https://github.com/Lycogrypho")))
// Confirmed on 2026-12-06 (SIGMA D_0007).
ThisBuild / organizationName     := "Lycogrypho"
ThisBuild / organizationHomepage := Some(url("https://www.grypho.it"))
// SIGMA F_0163: a licence naming the output exception carries its text, read from the one file, in
// `<comments>`, so the published POM states it. SIGMA D_0204: every GPL and AGPL licence carries the
// EPL-2.0 linking permission's text there too; SPDX allows one exception per licence, so the
// name keeps the output exception only.
ThisBuild / pomPostProcess := {
  // A file's text after its title line.
  def body(name: String) = IO.read((ThisBuild / baseDirectory).value / name, IO.utf8)
    .linesIterator.drop(1).mkString("\n").trim
  val exception = body("OUTPUT-EXCEPTION")
  val epl       = body("EPL-EXCEPTION")
  (pom: scala.xml.Node) =>
    new scala.xml.transform.RuleTransformer(new scala.xml.transform.RewriteRule {
      override def transform(n: scala.xml.Node): Seq[scala.xml.Node] = n match {
        case e: scala.xml.Elem if e.label == "email" && e.text.trim.isEmpty => Seq.empty
        case e: scala.xml.Elem if e.label == "license" && (e \ "name").text.matches("A?GPL-3\\.0-only.*") =>
          val name  = (e \ "name").text
          val texts = (if (name.contains(OutputException)) Seq(exception) else Seq.empty) :+ epl
          Seq(e.copy(child = e.child :+ <comments>{texts.mkString("\n\n")}</comments>))
        case other => Seq(other)
      }
    }).transform(pom).head
}

/** The site's CSS linked into every page of an API under `apiDir` (METHODOLOGY §13.5); `task`
  * names the caller in its messages. SIGMA §1.23: a site step that finds nothing fails, rather than
  * reporting success. */
def injectStyles(task: String, apiDir: File, source: File, log: Logger): Unit = {
  if (!source.exists) sys.error(s"$task: $source not found")
  val htmlFiles = (apiDir ** "*.html").get.filter(_.isFile)
  if (htmlFiles.isEmpty) sys.error(s"$task: no API pages under $apiDir — run `unidoc` first")
  IO.copyFile(source, apiDir / "styles" / "custom.css")
  val patched = htmlFiles.count { f =>
    val html = IO.read(f)
    !html.contains("custom.css") && {
      val rel   = IO.relativize(apiDir, f).getOrElse(f.getName)
      val depth = rel.replace('\\', '/').count(_ == '/')
      val link  = s"""<link rel="stylesheet" href="${"../" * depth}styles/custom.css">"""
      IO.write(f, html.replace("</head>", link + "</head>"))
      true
    }
  }
  log.info(s"$task: $patched of ${htmlFiles.size} API pages patched in $apiDir")
}

/** `file` in the repository root, into a JAR's `META-INF/` — the licence travels with it. */
def licenceFiles(root: File, names: String*): Seq[(File, String)] =
  names.map(root / _).filter(_.exists).map(f => f -> s"META-INF/${f.getName}")

// SIGMA F_0163: the open side is AGPL-3.0-only, the libraries `signals` and
// `comm` GPL-3.0-only; the modules whose text reaches generated code carry the output exception.
lazy val gplLicence = Seq(
  licenses := Seq("GPL-3.0-only" -> url("https://www.gnu.org/licenses/gpl-3.0.txt")),
  Compile / packageBin / mappings ++=
    licenceFiles((LocalRootProject / baseDirectory).value, "LICENSE", "COPYING", "EPL-EXCEPTION")
)

lazy val agplLicence = Seq(
  licenses := Seq("AGPL-3.0-only" -> url("https://www.gnu.org/licenses/agpl-3.0.txt")),
  Compile / packageBin / mappings ++=
    licenceFiles((LocalRootProject / baseDirectory).value, "LICENSE", "COPYING.AGPL", "EPL-EXCEPTION")
)

/** The output exception's SPDX name; a POM licence bearing it carries the exception's text. */
lazy val OutputException = "AdditionRef-SIGMA-output-exception"

lazy val agplExceptionLicence = Seq(
  licenses := Seq(s"AGPL-3.0-only WITH $OutputException" -> url("https://www.gnu.org/licenses/agpl-3.0.txt")),
  Compile / packageBin / mappings ++=
    licenceFiles((LocalRootProject / baseDirectory).value, "LICENSE", "COPYING.AGPL", "OUTPUT-EXCEPTION", "EPL-EXCEPTION")
)

/** The open part's licence files, which `sigma.jar` carries under `META-INF/sigma/` (SIGMA D_0204): the
  * assembly reads class directories, not the modules' JARs, so their `META-INF/` copies never
  * reach it. */
lazy val OpenLicenceFiles = Seq("LICENSE", "COPYING", "COPYING.AGPL", "OUTPUT-EXCEPTION", "EPL-EXCEPTION", "NOTICE")


/** Publishes the module's tests too, as its JAR with the `tests` classifier, for a project whose own tests
  * build on their fixtures (D_0055). It carries the main JAR's licence files; it has no sources or
  * Scaladoc JAR, and MiMa, which reads main JARs, does not check it. */
lazy val publishedTests = Seq(
  Test / packageBin / publishArtifact := true,
  Test / packageBin / mappings ++=
    licenceFiles((LocalRootProject / baseDirectory).value, "LICENSE", "COPYING.AGPL", "EPL-EXCEPTION")
)

/** The modules with [[publishedTests]]. `checkPublishedSet` requires the JAR of each and of no other. */
lazy val publishedTestsModules = Seq("sigma-hmi_3", "sigma-cli_3", "sigma-examples_3")

/** The library set (SIGMA D_0007): every module a consumer may depend on, each with the licence
  * `checkPublishedSet` pins it to (SIGMA F_0163): `gpl`, `agpl`, `agpl-exception` or
  * `commercial`, the codes of the guard's `PublishedSet.Licences`. The pin restates what the
  * licence settings above write, so either drifting fails the check. */
lazy val publishedModules = Seq(
  "sigma-signals_3"         -> "gpl",
  "sigma-comm_3"            -> "gpl",
  "sigma-core_3"            -> "agpl",
  "sigma-dsl_3"             -> "agpl",
  "sigma-persistence_3"     -> "agpl",
  "sigma-runtime_3"         -> "agpl",
  "sigma-generators-api_3"  -> "agpl-exception",
  "sigma-generators-iec_3"  -> "agpl-exception",
  "sigma-generators-docs_3" -> "agpl-exception",
  "sigma-testkit_3"         -> "agpl",
  "sigma-hmi-core_3"        -> "agpl",
  "sigma-hmi-core_sjs1_3"   -> "agpl",
  "sigma-opc_3"             -> "agpl",
  "sigma-hmi_3"             -> "agpl",
  "sigma-cli_3"             -> "agpl",
  "sigma-examples_3"        -> "agpl")

lazy val checkPublishedSetOnly = taskKey[Unit]("After publishLocal: exactly the library set, each POM complete")

lazy val root = project
  .in(file("."))
  .enablePlugins(ScalaUnidocPlugin)
  .dependsOn(signals, comm, core, dsl, persistence, runtime, generatorsApi, generatorsIec, generatorsDocs, opc, hmi, cli)
  .aggregate(signals, comm, core, dsl, persistence, runtime, generators, opc, hmi, cli, examples,
             hmiCore.jvm, hmiCore.js, hmiFrontend,
             generatorsApi, generatorsIec, generatorsDocs, testkit)
  .settings(
    name           := "sigma-community",
    publish / skip := true,

    // ── PlantUML dependency (resolved, never on project classpath) ────────────
    ivyConfigurations += PlantUML,
    libraryDependencies += "net.sourceforge.plantuml" % "plantuml" % "1.2026.10" % PlantUML,
    // F_0063 — PlantUML 1.2026.10 asks for guava 33.6.0, whose advisory 33.7.2 fixes. Only the root project
    // resolves PlantUML. Drop it once PlantUML asks for that or later.
    dependencyOverrides += "com.google.guava" % "guava" % "33.8.0-jre",

    // METHODOLOGY §13.4: the task fails loudly. PlantUML reports a syntax error as a
    // warning and exits 0, having written an *error image* in place of the diagram —
    // so the exit code proves nothing, and the checks below read what it wrote.
    puml := {
      val log      = streams.value.log
      val pumlFile = baseDirectory.value / "docs" / "structure.puml"
      val svg      = baseDirectory.value / "docs" / "src" / "structure.svg"
      if (!pumlFile.exists) sys.error(s"puml: $pumlFile not found")
      val jar = update.value
        .select(configurationFilter("plantuml"))
        .find(_.getName startsWith "plantuml")
        .getOrElse(sys.error("plantuml JAR not resolved — run `sbt update` first"))
      val layout = sys.env.get("GRAPHVIZ_DOT").map(_.trim).filter(_.nonEmpty) match {
        case Some(dot) => Seq("-graphvizdot", dot)
        case None =>
          log.warn("puml: GRAPHVIZ_DOT is not set — laid out by smetana, which drops the diagram's links")
          Seq("-Playout=smetana")
      }
      // The JVM sbt runs on, not `java` from PATH: on Windows that is often Oracle's
      // java8path stub (SIGMA CLAUDE.md §2). `-charset`, or a non-ASCII title is read in
      // the platform codepage and lands in the SVG as mojibake (it did: "SIGMA â€”").
      val java    = (file(sys.props("java.home")) / "bin" / "java").getAbsolutePath
      val lines   = scala.collection.mutable.ListBuffer.empty[String]
      val started = System.currentTimeMillis
      val rc = (Seq(java, "-jar", jar.getAbsolutePath, "-charset", "UTF-8") ++ layout ++
                Seq(pumlFile.getAbsolutePath, "-tsvg", "-o", svg.getParentFile.getAbsolutePath))
                 .!(ProcessLogger(l => { lines += l; log.info(l) }, l => { lines += l; log.warn(l) }))
      if (rc != 0) sys.error(s"puml: PlantUML exited with code $rc")
      if (!svg.exists || svg.lastModified < started - 2000)
        sys.error(s"puml: $svg was not rewritten — the committed diagram would be stale")
      val text = IO.read(svg, IO.utf8)
      if (lines.exists(l => l.contains("no image in") || l.contains("Error line")) || text.contains("Syntax Error"))
        sys.error("puml: PlantUML reported a syntax error in docs/structure.puml (see above)")
      // Its tracking metadata — the version and the encoded source — so a regenerated
      // diagram diffs only where the model changed.
      IO.write(svg, text.replaceAll("<\\?plantuml(-src)?\\s[^?]*\\?>", ""), IO.utf8)
      log.success("Generated docs/src/structure.svg")
    },

    // ── The combined API (SIGMA D_0040, METHODOLOGY §13.6) ────────────────────────────
    // One Scaladoc over every library module, published under the site's /api.
    // The siteroot is the *mdoc output*, which Jekyll renders too, so the API and
    // the guides share one `_assets/`. Not the Scala.js twin of hmi-core (its
    // sources are the JVM half's), not the frontend, not the reference projects,
    // not the CLI, which is an application; not the tooling either.
    // SIGMA §1.23 still holds: root has no sources, so root's own `doc` renders nothing,
    // which is why the site reads `unidoc` and `injectApiStyles` fails on no pages.
    // SIGMA F_0165: the open modules only; the pro modules' API is `docsPro`'s (`sitePro`).
    ScalaUnidoc / unidoc / unidocProjectFilter :=
      inAnyProject -- inProjects(hmiCore.js, hmiFrontend, examples, cli, guards, docs, testkit, generators),
    // Added to the build's doc options, which unidoc inherits (`-project`, `-project-version`):
    // repeating those here made Scaladoc warn "Option -project was updated".
    ScalaUnidoc / unidoc / scalacOptions ++= Seq(
      "-siteroot",     (docs / mdocOut).value.getAbsolutePath,
      "-project-logo", (baseDirectory.value / "docs" / "src" / "Banner.svg").getAbsolutePath
    ),

    // ── Custom CSS injection ──────────────────────────────────────────────────
    // One output now, read from unidoc's own setting. The per-module trees this
    // used to walk are the javadoc JARs' content, no longer the site's (SIGMA D_0040).
    injectApiStyles := injectStyles("injectApiStyles", (ScalaUnidoc / unidoc / target).value,
      baseDirectory.value / "docs" / "src" / "_assets" / "styles" / "custom.css", streams.value.log),

    // ── Dependency-pin check ──────────────────────────────────────────────────
    // Reads the *classpath* rather than `update`, because the netty artifacts
    // arrive through the opc/hmi inter-project dependencies rather than cli's
    // own libraryDependencies, and only the classpath merges the two.
    // These compute inputs and hand them to the `guards` project; the rules
    // themselves, and their tests, are in guards/ (SIGMA F_0020).
    checkDependencyPins := Def.taskDyn {
      val modules = (cli / Compile / dependencyClasspath).value
        .flatMap(_.get(moduleID.key))
        .map(m => s"${m.organization}:${m.name}:${m.revision}")
      val list = target.value / "guards" / "cli-modules.txt"
      IO.writeLines(list, modules)
      (guards / Compile / run).toTask(s" dependency-pins ${guardArg(list)} io.netty $nettyVersion")
    }.value,

    // ── Frontend literal snapshot / check ─────────────────────────────────────
    uiLiteralSnapshot := Def.taskDyn {
      val js  = (hmiFrontend / Compile / fullLinkJSOutput).value / "main.js"
      val out = (hmiFrontend / baseDirectory).value / "ui-literals.baseline.txt"
      Def.sequential(
        (guards / Compile / run).toTask(s" ui-literals snapshot ${guardArg(js)} ${guardArg(out)}"),
        Def.task(out)
      )
    }.value,

    checkUiLiterals := Def.taskDyn {
      val js       = (hmiFrontend / Compile / fullLinkJSOutput).value / "main.js"
      val baseline = (hmiFrontend / baseDirectory).value / "ui-literals.baseline.txt"
      (guards / Compile / run).toTask(s" ui-literals check ${guardArg(js)} ${guardArg(baseline)}")
    }.value,

    checkSourceRules := (guards / Compile / run).toTask(" source-rules").value,
    checkDocLinks    := (guards / Compile / run).toTask(" doc-links open").value,
    checkActionPins  := (guards / Compile / run).toTask(" action-pins").value,
    checkPagesPaths  := (guards / Compile / run).toTask(" pages-paths").value,
    // SIGMA D_0007 — run after `publishLocal` (the `checkPublishedSet` alias does both).
    checkPublishedSetOnly := Def.taskDyn {
      val args = s" published-set ${(Path.userHome / ".ivy2" / "local").getAbsolutePath} ${organization.value} " +
        s"${version.value} ${publishedModules.map { case (m, l) => s"$m=$l" }.mkString(",")} " +
        publishedTestsModules.mkString(",")
      (guards / Compile / run).toTask(args)
    }.value,

    // The guard reads each module's persisted doc log, so every module's doc
    // runs first — inside the task, not as an alias step, so `checkDocWarnings`
    // alone can never read a stale log and report a clean build it did not see.
    checkDocWarnings := Def.taskDyn {
      val _ = (Compile / doc).all(ScopeFilter(inAggregates(ThisProject, includeRoot = false))).value
      (guards / Compile / run).toTask(" doc-warnings")
    }.value,

    // ── Frontend render tests ─────────────────────────────────────────────────
    // taskDyn, not a plain task: `(hmiFrontend / Test / test).value` would be
    // evaluated unconditionally, so the jsdom check has to choose between two
    // task branches rather than guard one.
    uiTest := Def.taskDyn {
      val log = streams.value.log
      // `testOnly`, not `test`: `test` is filtered to empty for this project so
      // the render tests stay out of the aggregated `sbt test`.
      if ((hmiFrontend / jsdomAvailable).value) Def.task {
        (hmiFrontend / Test / testOnly).toTask(" *").value
      }
      else Def.task {
        // SIGMA F_0156: under CI a missing jsdom is a broken pipeline, not a missing
        // convenience; passing with zero render tests would hide it.
        if (sys.env.get("CI").exists(v => v.nonEmpty && v != "false"))
          throw new MessageOnlyException(
            "uiTest: jsdom is not installed under CI, so no render test ran. Run `npm ci` before `sbt uiTest`.")
        log.warn("uiTest: jsdom is not installed, so there is nothing to run.")
        log.warn("  Fix: run `npm install` in the repo root, then `sbt uiTest` again.")
        log.warn("  (SIGMA itself does not need it — `sbt test` and `sbt dist` are unaffected.)")
      }
    }.value,

    // ── Browser end-to-end tests ──────────────────────────────────────────────
    // Depends on buildUi: these drive the *shipped* bundle through a real
    // browser, so a stale main.js would silently test the previous frontend.
    e2eTest := Def.taskDyn {
      val log = streams.value.log
      // `Def.sequential`, NOT two `.value` calls in one task body. Inside a
      // single `Def.task` both would be *dependencies*, which sbt is free to
      // resolve in parallel — so the browser could start before `buildUi` had
      // embedded main.js, and before `copyResources` picked it up.
      //
      // That is not theoretical: it passed locally, where sigma-ui/main.js was
      // left over from an earlier build, and failed on a fresh CI checkout
      // where the file is git-ignored and absent. The page then served its
      // shell with a 404 <script>, the Scala.js app never booted, and all eight
      // content assertions timed out while the two static ones passed.
      if ((hmi / seleniumAvailable).value) Def.sequential(
        buildUi,
        (hmi / Test / testOnly).toTask(" *E2E*")
      )
      else Def.task {
        val gecko = (hmi / geckodriverPath).value.isDefined
        val ff    = (hmi / firefoxPath).value.isDefined
        log.warn("e2eTest: the browser toolchain is incomplete, so there is nothing to run.")
        if (!ff)    log.warn("  Missing: Firefox. Install it from your distribution or mozilla.org.")
        if (!gecko) log.warn("  Missing: geckodriver. Download it from " +
                             "https://github.com/mozilla/geckodriver/releases and put it in tools/.")
        log.warn("  (SIGMA itself needs neither — `sbt test` and `sbt dist` are unaffected.)")
      }
    }.value,

    // ── Frontend bundle: link Scala.js → embed into hmi resources ─────────────
    buildUi := {
      val log     = streams.value.log
      val linkDir = (hmiFrontend / Compile / fullLinkJSOutput).value
      val srcJs   = linkDir / "main.js"
      val destJs  = (hmi / Compile / resourceDirectory).value / "sigma-ui" / "main.js"
      IO.copyFile(srcJs, destJs)
      log.success(s"buildUi: embedded ${srcJs.getName} → ${destJs.getPath}")
      destJs
    }
  )

// `sbt dist` links the Scala.js UI bundle, then assembles the fat JAR, cli/target/sigma.jar.
addCommandAlias("dist",      "; buildUi; cli/assembly")
// `test` stays the JVM suites only (no Node, no browser); `testAll` adds the
// jsdom-backed frontend render tests and the browser end-to-end tests.
addCommandAlias("testAll",   "; test; uiTest; e2eTest")
// Exactly what CI's `build` job runs, in its order (METHODOLOGY §12.1, SIGMA D_0091). The workflow
// keeps one step per command so its summary shows which layer failed; `ci` is the same sequence.
addCommandAlias("ci",        "; test; uiTest; checks; mimaReportBinaryIssues")
// SIGMA D_0007 — what a release would publish, checked locally: never pushes anything. `buildUi`
// first, because sigma-hmi is published with the browser bundle and git ignores it (D_0005).
addCommandAlias("checkPublishedSet", "; buildUi; publishLocal; checkPublishedSetOnly")
// Every repository guard, after the guards' own tests: what CI runs, in one
// command a contributor can run too (SIGMA F_0020). Each guard is a forked run, so a
// failing one fails the alias and the rest still get their turn on the next try.
addCommandAlias("checks",    "; guards/test; checkDependencyPins; checkUiLiterals; checkSourceRules; checkDocWarnings; checkDocLinks; checkActionPins; checkPagesPaths")

// SIGMA F_0093 — the port and the wire facts, depending on nothing: `core` and `comm` both name them.
lazy val signals = project
  .in(file("signals"))
  .settings(
    commonSettings,
    librarySettings,
    gplLicence,
    name        := "sigma-signals",
    description := "The value-source port and the wire types SIGMA and its clients share"
  )

// SIGMA F_0093 — the OPC UA and Modbus TCP clients, usable without the model: AIACE's controller
// application depends on it, from Maven Central since 1.0.0. `signals` only: it must not bring the model.
lazy val comm = project
  .in(file("comm"))
  .dependsOn(signals)
  .settings(
    commonSettings,
    librarySettings,
    gplLicence,
    name        := "sigma-comm",
    description := "OPC UA and Modbus TCP clients behind the value-source port",
    libraryDependencies ++= Seq(
      "org.eclipse.milo" % "milo-sdk-client" % "1.2.0",
      // SIGMA F_0103 — j2mod declares `slf4j-reload4j` a compile dependency, which would make reload4j
      // the logging backend of every application of `sigma-comm`. A library names the API only;
      // the backend is the application's (AIACE's ACA has its own; `cli` its own below).
      ("com.ghgande"     % "j2mod"           % "3.4.0").exclude("org.slf4j", "slf4j-reload4j")
    )
  )

lazy val core = project
  .in(file("core"))
  // SIGMA F_0093 — `core` depends on no library, and on `signals` only, whose types it re-exports.
  .dependsOn(signals)
  .settings(
    commonSettings,
    librarySettings,
    agplLicence,
    name        := "sigma-core",
    description := "Core ISA-88 domain model and validation"
  )

lazy val dsl = project
  .in(file("dsl"))
  // persistence since M35.6: `SigmaProject` and `PlatformConfig` live there, and
  // the DSL claims to be the single-import authoring surface for the whole model
  // — which it was not while the project envelope needed a second import.
  .dependsOn(core, persistence)
  .settings(
    commonSettings,
    librarySettings,
    agplLicence,
    name        := "sigma-dsl",
    description := "Scala DSL for defining automation projects"
  )

lazy val persistence = project
  .in(file("persistence"))
  .enablePlugins(BuildInfoPlugin)
  .dependsOn(core)
  .settings(
    commonSettings,
    librarySettings,
    agplLicence,
    name        := "sigma-persistence",
    description := "JSON/XML serialization and versioning",
    libraryDependencies ++= Seq(
      "com.lihaoyi"                %% "upickle"   % "4.4.3",
      "org.scala-lang.modules"     %% "scala-xml" % "2.5.0"
    ),
    buildInfoPackage := "it.grypho.scala.sigma",
    buildInfoObject  := "BuildInfo",
    buildInfoKeys    := Seq[BuildInfoKey](version)
  )

lazy val runtime = project
  .in(file("runtime"))
  .dependsOn(core, persistence)
  .settings(
    commonSettings,
    librarySettings,
    agplLicence,
    name        := "sigma-runtime",
    description := "In-process execution engine for phases and state machines"
  )

// ── The generators (SIGMA F_0162) ────────────────────────────
// One module per side of the split, as split/allocation.txt places their files; the package stays
// `it.grypho.scala.sigma.generators` in every one. Each lists its own Platform providers.
def generatorModule(base: Project, artifact: String, about: String, licence: Seq[Setting[_]]): Project =
  base.settings(commonSettings, librarySettings, licence, name := artifact, description := about)

lazy val generatorsApi = generatorModule(project.in(file("generators-api")), "sigma-generators-api",
  "What every generation backend shares: the Generator API, the platform registry and the IEC helpers",
  agplExceptionLicence)
  // SIGMA F_0098 — `comm` for `OpcAddress`, the one spelling of an address in the ACA's file.
  .dependsOn(core, persistence, comm)
lazy val generatorsIec      = generatorModule(project.in(file("generators-iec")), "sigma-generators-iec",
  "IEC 61131-3 Structured Text and its OPC tag list", agplExceptionLicence).dependsOn(generatorsApi)
lazy val generatorsDocs     = generatorModule(project.in(file("generators-docs")), "sigma-generators-docs",
  "Markdown documentation and the Scala DSL round trip", agplExceptionLicence).dependsOn(generatorsApi)

// The shared test fixtures (SIGMA F_0162), package `it.grypho.scala.sigma.testkit`: open,
// on the open generator modules only, so a pro module's tests can use them with no project cycle.
// ScalaTest is a compile dependency here, since fixtures assert.
lazy val testkit = project
  .in(file("testkit"))
  .dependsOn(generatorsApi, generatorsIec, generatorsDocs)
  .settings(
    commonSettings,
    librarySettings,
    agplLicence,
    name        := "sigma-testkit",
    description := "Shared test fixtures: sample projects and helpers the generator modules' tests reuse",
    libraryDependencies += "org.scalatest" %% "scalatest" % "3.2.20"
  )

// The generators' own tests, on the open generator modules: no main source, never published.
lazy val generators = project
  .in(file("generators"))
  .dependsOn(generatorsApi, generatorsIec, generatorsDocs, testkit % Test)
  .settings(
    commonSettings,
    publish / skip := true,
    name           := "sigma-generators",
    description    := "The tests of the generator modules"
  )

// ── Cross-compiled shared DTOs (JVM + Scala.js) ──────────────────────────────
// Depends only on cross-compiled uPickle — no SIGMA core dependency here.
// SigmaProject→DTO mapping lives in the JVM `hmi` module (which has core on classpath).
lazy val hmiCore = crossProject(JVMPlatform, JSPlatform)
  .crossType(CrossType.Pure)
  .in(file("hmi-core"))
  .settings(
    librarySettings,
    agplLicence,
    name        := "sigma-hmi-core",
    description := "Shared wire types and DTOs for the Graphical HMI (JVM + Scala.js)",
    libraryDependencies += "com.lihaoyi" %%% "upickle" % "4.4.3"
  )
  .jvmSettings(
    libraryDependencies ++= Seq(
      "org.scalatest"     %% "scalatest"       % "3.2.20"   % Test,
      "org.scalatestplus" %% "scalacheck-1-17" % "3.2.18.0" % Test
    )
  )

// ── Scala.js frontend bundle ──────────────────────────────────────────────────
// Compiled to sigma-ui/main.js and embedded in the hmi JAR as a classpath resource.
lazy val hmiFrontend = project
  .in(file("hmi-frontend"))
  .enablePlugins(ScalaJSPlugin)
  .dependsOn(hmiCore.js)
  .settings(
    // Linked into the hmi JAR, never published on its own (SIGMA F_0023).
    publish / skip                 := true,
    name                           := "sigma-hmi-frontend",
    description                    := "Scala.js + Laminar browser frontend for the Graphical HMI",
    scalaJSUseMainModuleInitializer := true,
    // ── render-test wiring (SIGMA §2.13b) ───────────────────────────────────────────
    jsdomAvailable := ((LocalRootProject / baseDirectory).value /
                        "node_modules" / "jsdom" / "package.json").exists,

    // Conditional, and this is the fix that actually mattered. `sbt test`
    // aggregates this project, and `test` demands `loadedTestFrameworks`, which
    // *starts the JS environment* to detect frameworks — whether or not any
    // test framework or source exists. Setting JSDOMNodeJSEnv unconditionally
    // therefore broke `sbt test` outright on a machine without jsdom, with
    // `ExternalJSRun$NonZeroExitException: exited with code 1` (observed, twice,
    // before the cause was found). Falling back to the stock NodeJSEnv keeps
    // that probe working exactly as it did before SIGMA §2.13b.
    jsEnv := (
      if (jsdomAvailable.value) new JSDOMNodeJSEnv()
      else new org.scalajs.jsenv.nodejs.NodeJSEnv()
    ),

    // Both the test framework and the test sources are gated on jsdom, and both
    // gates are needed for different reasons.
    //
    // The dependency gate is the load-bearing one. `sbt test` aggregates this
    // project, and `test` demands `loadedTestFrameworks`, which *starts the JS
    // environment* to detect frameworks — before test sources are ever
    // consulted. With ScalaTest unconditionally on the Test classpath that boot
    // happens on every `sbt test`, and on a machine without jsdom it dies with
    // `ExternalJSRun$NonZeroExitException: exited with code 1`, taking the whole
    // build with it (observed, not hypothesised). Leaving the classpath empty
    // when jsdom is absent restores exactly the pre-SIGMA §2.13b behaviour: no
    // framework, nothing to detect, no JS process, no Node prerequisite.
    //
    // The source gate then keeps `hmiFrontend/compile` honest — Test sources
    // that reference ScalaTest must not be compiled when it is not on the path.
    // Defined from `sourceDirectory`, never from itself, so it is not recursive.
    libraryDependencies ++= Seq(
      "com.raquo"    %%% "laminar"    % "17.2.1",
      "org.scala-js" %%% "scalajs-dom" % "2.8.1"
    ) ++ (
      if (jsdomAvailable.value) Seq("org.scalatest" %%% "scalatest" % "3.2.20" % Test)
      else Seq.empty
    ),

    Test / unmanagedSourceDirectories := {
      if (jsdomAvailable.value) Seq((Test / sourceDirectory).value / "scala")
      else Seq.empty
    },

    // Keep the render tests out of the aggregated `sbt test` even when jsdom
    // *is* installed. The dependency/source gates above only make them vanish
    // when it is absent, which is "run them if the toolchain happens to be
    // there" — not the opt-in behaviour intended, and it also ran all 60 twice
    // during `testAll`. Scoped to the `test` task so `uiTest` can still reach
    // them through `testOnly`; see the same pattern on `hmi` for the browser
    // tests, and SIGMA §2.13b.2 for why configuration scope is the wrong level.
    Test / test / testOptions += Tests.Filter(_ => false)
  )

lazy val opc = project
  .in(file("opc"))
  // `comm` for the PKI directory its opt-in security shares with the client (SIGMA F_0094).
  .dependsOn(core, persistence, comm)
  .settings(
    commonSettings,
    // SIGMA D_0007 — a library: the runbooks have readers write Scala against `OpcServer`.
    librarySettings,
    agplLicence,
    name        := "sigma-opc",
    description := "OPC UA server wrapper (Eclipse Milo)",
    libraryDependencies ++= Seq(
      "org.eclipse.milo" % "milo-sdk-server" % "1.2.0"
    )
  )

lazy val hmi = project
  .in(file("hmi"))
  .dependsOn(comm, opc, runtime, generatorsIec, generatorsDocs, hmiCore.jvm, testkit % Test)
  .settings(
    commonSettings,
    // SIGMA D_0007 — a library: the browser editor's back end; its clients are `comm`'s (SIGMA F_0093).
    librarySettings,
    agplLicence,
    publishedTests,
    name        := "sigma-hmi",
    description := "Embedded-web HMI panel (OPC UA client + HTTP/SSE bridge)",
    Compile / mainClass := Some("it.grypho.scala.sigma.hmi.HmiMain"),
    libraryDependencies ++= Seq(
      // SIGMA §2.15 — Test scope only; never ships in the fat-JAR.
      "org.seleniumhq.selenium" % "selenium-java" % "4.55.0" % Test
    ),

    // ── browser end-to-end wiring (SIGMA §2.15) ─────────────────────────────────────
    // Repo-local `tools/` first so a checkout can pin its own driver without
    // touching the machine; then the usual system locations.
    // Search order for both: SIGMA_* environment override, then a copy under
    // tools/, then the system install. The first two exist so a developer whose
    // system browser is centrally managed can run the suite against one that is
    // not (SIGMA §1.18) — tools/ is already how geckodriver is pinned, and a browser
    // dropped beside it is git-ignored the same way.
    geckodriverPath := envBinary("SIGMA_GECKODRIVER").orElse(firstExisting(Seq(
      (LocalRootProject / baseDirectory).value / "tools" / "geckodriver.exe",
      (LocalRootProject / baseDirectory).value / "tools" / "geckodriver",
      file("C:/Program Files/geckodriver/geckodriver.exe"),
      file("/usr/local/bin/geckodriver"),
      file("/usr/bin/geckodriver")
    ))),
    firefoxPath := envBinary("SIGMA_FIREFOX").orElse(firstExisting(Seq(
      // Every candidate here must be the **binary**. geckodriver launches it with
      // `-marionette -profile <dir>`; a PortableApps *launcher*
      // (FirefoxPortable.exe) discards both and starts its own profile, so the
      // driver would wait for a Marionette port that never opens. The App/…
      // entries are where a PortableApps folder keeps the binary, so the whole
      // folder can be dropped in as-is — which is the natural thing to do, and
      // what makes it worth listing two extra paths.
      (LocalRootProject / baseDirectory).value / "tools" / "firefox" / "firefox.exe",
      (LocalRootProject / baseDirectory).value / "tools" / "firefox" / "App" / "Firefox64" / "firefox.exe",
      (LocalRootProject / baseDirectory).value / "tools" / "firefox" / "App" / "Firefox" / "firefox.exe",
      (LocalRootProject / baseDirectory).value / "tools" / "firefox" / "firefox",
      file("C:/Program Files/Mozilla Firefox/firefox.exe"),
      file("C:/Program Files (x86)/Mozilla Firefox/firefox.exe"),
      file("/usr/bin/firefox"),
      file("/usr/local/bin/firefox"),
      file("/Applications/Firefox.app/Contents/MacOS/firefox")
    ))),
    seleniumAvailable := geckodriverPath.value.isDefined && firefoxPath.value.isDefined,

    // Keep browser tests out of `sbt test`, which must run with no browser
    // installed. Scoped to the `test` task specifically, not to the whole Test
    // configuration: at `Test / testOptions` the filter also applies to
    // `testOnly`, which would make the browser tests unreachable by any means
    // (observed — `e2eTest` ran zero tests).
    Test / test / testOptions += Tests.Filter(n => !n.endsWith("E2ESpec")),

    // The paths reach the tests as system properties rather than being probed
    // again there: the build already knows them, and duplicating the search in
    // test code is how the two drift apart.
    Test / javaOptions ++= Seq(
      geckodriverPath.value.map(f => s"-Dsigma.geckodriver=${f.getAbsolutePath}"),
      firefoxPath.value.map(f => s"-Dsigma.firefox=${f.getAbsolutePath}")
    ).flatten,
    Test / fork := true
  )

lazy val cli = project
  .in(file("cli"))
  .dependsOn(core, dsl, persistence, runtime, generatorsIec, generatorsDocs, hmi)
  .settings(
    commonSettings,
    // It ships as the fat JAR attached to a release, and as a library for a command line that adds
    // platforms to this one (D_0055).
    librarySettings,
    agplLicence,
    publishedTests,
    name             := "sigma-cli",
    description      := "Command-line interface for SIGMA",
    Compile / mainClass := Some("it.grypho.scala.sigma.cli.Main"),
    // SIGMA F_0103 — the application chooses the SLF4J backend its libraries log through: none, as
    // before (reload4j, which j2mod brought, ran unconfigured), now without SLF4J's warning.
    libraryDependencies += "org.slf4j" % "slf4j-nop" % "2.0.18",
    // SIGMA D_0204: the open part's licence files, so `sigma.jar` carries them (`OpenLicenceFiles`).
    Compile / resourceGenerators += Def.task {
      val root = (LocalRootProject / baseDirectory).value
      OpenLicenceFiles.map(root / _).filter(_.exists).map { f =>
        val out = (Compile / resourceManaged).value / "META-INF" / "sigma" / f.getName
        IO.copyFile(f, out)
        out
      }
    }.taskValue,

    // ── Fat-JAR packaging (sbt-assembly) ──────────────────────────────────────
    // Embed the freshly-linked Scala.js UI bundle before assembling; `sbt dist`
    // (buildUi ;then cli/assembly) is the guaranteed-ordered convenience path.
    assembly := assembly.dependsOn(LocalRootProject / buildUi).value,
    assembly / mainClass      := Some("it.grypho.scala.sigma.cli.Main"),
    assembly / assemblyJarName := "sigma.jar",
    // SIGMA F_0038 — out of the Scala-versioned crossTarget, into a path no version bump
    // can move: README, the tutorial, scripts/smoke.ps1 and the JAR-gated tests all
    // name `cli/target/sigma.jar`. It used to be `cli/target/scala-3.8.4/`, spelled
    // out in more than twenty places, which is what held the Scala 3.9 upgrade back.
    assembly / assemblyOutputPath := target.value / (assembly / assemblyJarName).value,
    assembly / assemblyMergeStrategy := {
      // Signing metadata from Bouncycastle, Netty, and other signed JARs
      case PathList("META-INF", xs @ _*) if xs.lastOption.exists(f =>
              f.endsWith(".SF") || f.endsWith(".DSA") ||
              f.endsWith(".RSA") || f.endsWith(".EC") || f == "INDEX.LIST") =>
        MergeStrategy.discard
      // Netty version manifest — multiple versions on the classpath, last wins
      case PathList("META-INF", "io.netty.versions.properties") => MergeStrategy.last
      // GraalVM native-image config — not needed in a JVM fat-JAR
      case PathList("META-INF", "native-image", _*)             => MergeStrategy.discard
      // Multi-Release JAR version overlays (Bouncycastle, slf4j, …) — discard;
      // the base class files are already present without the version prefix
      case PathList("META-INF", "versions", _*)                 => MergeStrategy.discard
      // Service-provider registrations — must be merged, not overwritten
      case PathList("META-INF", "services", _*)                 => MergeStrategy.concat
      // SIGMA's own licence files (SIGMA D_0204), one copy each, under their own names
      case PathList("META-INF", "sigma", _*)                    => MergeStrategy.first
      // Java 9+ module descriptors at the JAR root — incompatible with shadowed classpath
      case "module-info.class"                                   => MergeStrategy.discard
      case x =>
        val old = (assembly / assemblyMergeStrategy).value
        old(x)
    }
    // SIGMA F_0164 step 11b: the open assembly is not obfuscated; ProGuard runs
    // on the pro one, `sigmaPro`'s.
  )

// Canonical reference/benchmark projects, authored in the SIGMA DSL.
// Kept in src/main so downstream modules can consume it as a shared test
// fixture, e.g. `dependsOn(examples % Test)`, without shipping it in their
// own production artifacts.
lazy val examples = project
  .in(file("examples"))
  .dependsOn(dsl, persistence, runtime % Test, generatorsIec % Test, generatorsDocs % Test, opc % Test, hmi % Test,
    cli % Test, testkit % Test)
  .settings(
    commonSettings,
    // Published with its tests, the milestone exit criteria, so that a platform kept in another
    // repository is checked on the same reference projects (D_0055).
    librarySettings,
    agplLicence,
    publishedTests,
    name        := "sigma-examples",
    description := "Reference SIGMA projects for DSL refinement and benchmarking"
  )


// ── Repository guards (SIGMA F_0020) ────────────────────────────────────────────────
// Tooling, not product: kept out of the root aggregate so `sbt test` still means
// "the library and its front ends", and never published. METHODOLOGY §12.3's
// constraints, each cheap now and expensive later:
//   - run forked: a guard answers with its exit code, and `sys.exit` inside sbt's
//     own JVM would end the session — the first guard of `checks` would stop the
//     rest, reported as success;
//   - run from the repository root, since the guards take repository paths;
//   - one `main` with subcommands, not a `@main` per guard (class files that
//     differ only in case collide on a case-insensitive filesystem).
lazy val guards = project
  .in(file("guards"))
  .settings(
    commonSettings,
    name                          := "sigma-guards",
    description                   := "Repository guards: compiled, tested checks run by `sbt checks`",
    publish / skip                := true,
    Compile / run / fork          := true,
    Compile / run / baseDirectory := (LocalRootProject / baseDirectory).value,
    Compile / mainClass           := Some("it.grypho.scala.sigma.guards.Guards")
  )

// ── The documentation site (SIGMA D_0040, METHODOLOGY §13.6) ──────────────────────────────
// mdoc compiles every `scala mdoc` block in docs/src against the real API, so a
// wrong example fails the build instead of reaching a reader; Jekyll then
// renders its output, never docs/src (kramdown rejects `scala mdoc:silent` as a
// fence language). The output is the *root* target/mdoc, because unidoc's
// `-siteroot` and Jekyll's `--source` both read that exact path.
// Its source roots are redirected to docs/helper rather than left at sbt's
// defaults, which sit inside mdocIn — and mdoc copies every non-markdown file
// there into the site. Out of the root aggregate: `sbt test` and `doc` mean
// the product. How the site is built and deployed: docs/README.md.
lazy val docs = project
  .in(file("docs"))
  .enablePlugins(MdocPlugin)
  // SIGMA F_0165: the open modules only, so an open page cannot compile a pro type (the pro pages are
  // `docsPro`'s).
  .dependsOn(core, dsl, persistence, runtime, generatorsIec, generatorsDocs, opc, hmi, cli)
  .settings(
    commonSettings,
    name           := "sigma-docs",
    publish / skip := true,
    // F_0059 — mdoc's preview server. mdoc 2.10.0, the latest on 2026-12-30, still asks for
    // 2.2.30.Final, whose advisories 2.2.41.Final fixes. Drop it once mdoc asks for that or later.
    dependencyOverrides += "io.undertow" % "undertow-core" % "2.2.41.Final",
    Compile / unmanagedSourceDirectories   := Seq(baseDirectory.value / "helper"),
    Compile / unmanagedResourceDirectories := Seq.empty,
    Test / unmanagedSourceDirectories      := Seq.empty,
    Test / unmanagedResourceDirectories    := Seq.empty,
    mdocIn  := baseDirectory.value / "src",
    mdocOut := (LocalRootProject / target).value / "mdoc",
    // mdoc only adds to its output; a page moved or deleted in docs/src would
    // otherwise stay on the site, stale, for as long as target/ survives.
    mdocExtraArguments := Seq("--clean-target"),
    mdocVariables := Map(
      "VERSION"       -> version.value,
      // The version a reader can depend on: between releases `version` is a snapshot, on no repository.
      "RELEASE"       -> (if (isVersionStable.value) version.value else previousStableVersion.value.getOrElse(version.value)),
      "SCALA_VERSION" -> scalaVersion.value
    )
  )


// M35.9 — regenerate the checked-in Scala export after changing the generator.
// `M35ExitCriterionSpec` fails when the file is stale, so this is the fix it asks for.
addCommandAlias("regenScalaExport", "examples/Test/runMain it.grypho.scala.sigma.examples.M35Snapshot")

// SIGMA F_0159 — the split's golden outputs: `goldenCheck` regenerates every
// example's output and compares it with split/golden.sha256, failing on any difference;
// `goldenRecord` writes the baseline, only for an output change that is meant.
addCommandAlias("goldenCheck",  "examples/Test/runMain it.grypho.scala.sigma.testkit.GoldenOutputs check")
addCommandAlias("goldenRecord", "examples/Test/runMain it.grypho.scala.sigma.testkit.GoldenOutputs record")

// The whole site but Jekyll, which needs Ruby: diagram → executed guides → combined
// API → its styles. Contributors and the Pages workflow run this same sequence.
addCommandAlias("site", "; puml; docs/mdoc; unidoc; injectApiStyles")
