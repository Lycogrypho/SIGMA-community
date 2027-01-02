---
title: Developer guide
nav_order: 16
---

<img src="logo_bw.svg" alt="" style="float:right;height:48px;width:auto" />
# SIGMA — Developer Guide

Onboarding and day-to-day reference. Read §1–§4 before your first change; the
rest is reference material you can come back to.

For the *user-facing* side see [tutorial.md](tutorial.md) (build a project
end to end) and [cheatsheet.md](cheatsheet.md) (DSL and CLI quick reference).
Domain vocabulary is in [thesaurus.md](thesaurus.md) — read it early, the
codebase uses ISA-88 terms precisely and assumes you do too.

---

## 1 What SIGMA is

SIGMA turns a **model of an industrial plant** into the artifacts an automation
engineer would otherwise write by hand: PLC code (IEC 61131-3 Structured Text),
the blocks a SCADA reads over OPC UA, and design documentation. The commercial
backends (SIGMA Pro) add vendor PLC dialects and SCADA tag exports on the same
generator registry; their design is documented with them.

The model follows two standards, and the class names are the standards' names:

```
ProcessCell          ISA-95  — a plant area                      "cell1"
└── ProcessUnit      ISA-95  — a vessel or machine               "U-01"  (a tank)
    ├── Phase        ISA-88  — a step of the recipe              "Fill"
    └── EquipmentModule  ISA-88 — a functional group             "arbiter"
        ├── EquipmentModule  — nested, max depth 2 (M26)         "pump01"
        └── ControlModule    ISA-88 — one I/O point              "LT-01"
```

A **Phase** does not command I/O directly. It assigns *states* to equipment
modules (`DeviceStatus`), and each EM state issues commands to its control
modules. That indirection is the heart of the model: it is what lets the same
phase logic drive different equipment.

The one-sentence version: **everything is derived from `SigmaProject`.** If a
generator, the HMI and the simulator disagree, the model is the arbiter.

---

## 2 Setting up

### Required

| Tool | Version | Notes |
|------|---------|-------|
| JDK | 17+ | CI builds on Temurin 17. `test`, `uiTest` and `checkUiLiterals` verified on Temurin 19 and 25, `e2eTest` on 19 (2026-10). 17 is the floor because Eclipse Milo requires it since 1.0 (the build resolves 1.2). On Windows, `scripts/sbt.ps1` selects a qualifying JDK when `JAVA_HOME` is older — see below. |
| sbt | 1.12.14 | Pinned in `project/build.properties`; the launcher downloads it. |
| Scala | 3.8.4 | Pinned in `build.sbt`; sbt fetches it. |
| **Node.js** | any recent | **Required by `sbt test`**, even though no Scala.js test runs there — see below. |

The Node requirement is genuinely surprising, so state it plainly: `sbt test`
aggregates the `hmi-frontend` module, and sbt's Scala.js support starts a
JavaScript environment to *detect test frameworks* before it looks at whether
any test exists. With no Node on the `PATH` the whole build fails with

```
[error] failed to start node; did you install it?
[error] (hmiFrontend / Test / loadedTestFrameworks) ...
```

This has nothing to do with the frontend test suite — it happens with the
frontend's test sources removed entirely. Install Node; you do not need npm
packages unless you want the render tests.

**Which JDK sbt runs on.** sbt uses the JDK `JAVA_HOME` names, not the `java` on
`PATH` — and on Windows those often differ: Oracle's `java8path` stub tends to sit
first on `PATH`, so `java -version` can report 8 while sbt runs happily on 25.
Check what sbt itself reports (`welcome to sbt … (… Java N)`). If `JAVA_HOME` is
below 17 the build fails on the compiler bridge with
`UnsupportedClassVersionError … class file version 61.0`.

On Windows, `scripts/sbt.ps1` removes the question. It takes `sbt`'s arguments
unchanged and resolves a JDK through `scripts/Jdk.ps1`: `SIGMA_JAVA_HOME` if set
(an error, not a fallthrough, if that is below 17), else `JAVA_HOME` if it
qualifies — so on a correctly configured machine it changes nothing — else the
*lowest* 17+ under `~/.jdks`. Lowest rather than newest because "newest installed"
is how this project met a C2-compiler crash on JDK 26 during `publishLocal`; the
lowest qualifying JDK is the nearest match to CI's Temurin 17.

**Why a script and not `.sbtopts`:** the coursier-installed `sbt.bat` forwards
`.sbtopts` lines to the JVM, which rejects `-java-home` as an unrecognised option.
The flag only works on the command line, so no committed file can make a bare
`sbt` pick the JDK. Before this, the JDK lived as a path in prose, which went stale
the first time the repository moved machines (SIGMA D_0030).

Any new script that starts sbt or a JVM must dot-source `scripts/Jdk.ps1` rather
than search on its own, and must parse on Windows PowerShell 5.1 (no `?:`, no
`??`). `ScriptsSpec` in `cli` enforces both.

```sh
git clone <repo> && cd SIGMA
sbt test                      # ~3,200 tests, a few minutes on a cold cache
.\scripts\sbt.ps1 test        # the same, on Windows, whatever JAVA_HOME is
```

If that passes, you have a working environment. Nothing beyond the table above
is needed to build or ship SIGMA.

### Optional toolchains

Two test layers need extra tooling. **Neither is a prerequisite for building**,
and both fail soft — the task tells you what is missing and exits cleanly.

| For | Install | Run |
|-----|---------|-----|
| Frontend render tests | `npm install` (fetches jsdom into `node_modules/`) | `sbt uiTest` |
| Browser end-to-end tests | Firefox, plus [geckodriver](https://github.com/mozilla/geckodriver/releases) placed in `tools/` | `sbt e2eTest` |

`sbt testAll` runs all three layers. See §6 for what each layer is *for* — they
are not redundant.

### IDE

IntelliJ with the Scala plugin, or VS Code / Metals. Import as an sbt project;
there is no other configuration. Note that `.idea/`, `.metals/` and `.bloop/`
are git-ignored.

---

## 3 The build

### Commands you will actually use

```sh
sbt compile               # all modules
sbt test                  # all JVM tests (no browser, no npm)
sbt core/test             # one module
sbt "core/testOnly *ValidateSpec"          # one suite
sbt "core/testOnly *ValidateSpec -- -z fragment"   # one test by name fragment

sbt buildUi               # link the Scala.js frontend into hmi's resources
sbt hmi/run               # dev server: http://localhost:8080
sbt cli/assembly          # the fat JAR → cli/target/sigma.jar
sbt dist                  # buildUi, then the shipping artifacts
```

`sigma.jar` holds the open modules and offers the platforms `st`, `markdown` and `scala`.


`scripts/smoke.ps1` builds the JAR and runs a manual smoke test of the CLI on the JDK
`scripts/sbt.ps1` selects; `-SkipBuild` runs it against a JAR already built.

### Guard tasks

These exist because something went wrong once and should not go wrong silently
again. **`sbt checks` runs all of them** — the guards' own tests first, then each
guard — and is what CI runs.

| Task | Guards against |
|------|----------------|
| `sbt checkDependencyPins` | A transitively pinned dependency (currently Netty) drifting off its pinned version. |
| `sbt checkUiLiterals` | A frontend refactor dropping a view — compares the set of string literals in the linked bundle against a committed baseline. |
| `sbt checkSourceRules` | `Option.get` or `null` in main sources (METHODOLOGY §12.5). A line that genuinely needs one says why: `// get-ok: <why>` or `// null-ok: <why>`. Also an `Option` compared with `==` or `!=` against `Some(...)` or `None`: write `.contains(x)`, `.isEmpty` or `.isDefined`, which the compiler checks for the element type (SIGMA F_0088). |
| `sbt checkDocWarnings` | A Scaladoc warning (METHODOLOGY §12.6) — usually a `[[Name]]` link the documented module cannot resolve. Runs `doc` on every module first, then reads their persisted logs; Scaladoc 3 skips `-Werror`, so nothing else would fail. A link to another module's type is written fully qualified, `[[it.grypho.scala.sigma.core.behavior.EmClass EmClass]]`; a type the module cannot see at all (hmi-core → core) is a code span. |
| `sbt checkDocLinks` | A documentation link or asset that does not resolve — every relative link and image of `docs/src`, `_config.yml`'s logo and image, the class diagram's page links and the README's, with letter case compared, because the Linux runner that publishes the site does not forgive what Windows and macOS do. mdoc only warns on an unknown link. |
| `sbt checkActionPins` | A workflow action pinned by tag, or by commit without its tag — every `uses:` under `.github/workflows` must read `owner/repo@<40-hex SHA>  # vX.Y.Z` (SIGMA D_0081, see *CI* below). Local actions and `docker://` images are exempt; finding no workflow at all fails. |
| `sbt checkPagesPaths` | A module missing from the Pages workflow's `paths:` (`.github/workflows/pages.yml`), whose changes would then never rebuild the site — or an entry naming no module. Every top-level directory with `src/main` (or a cross-built half) must be listed, except `guards`, `examples`, `testkit` and any module the site does not read, which the list must not name (SIGMA D_0086, SIGMA F_0165). |
| `sbt uiLiteralSnapshot` | *Re-baselines* `checkUiLiterals`. Only run when a label genuinely changed. |


**Why the pins need a guard.** Some dependencies arrive only transitively and lag behind
their upstream security fixes; they are pinned under `ThisBuild / dependencyOverrides`,
with the reason beside each pin. An override re-versions a module that is *already* in
the resolution graph and cannot introduce one, so a pin silently stops covering an
artifact that an upgrade newly pulls in. `checkDependencyPins` walks the assembled `cli`
classpath for exactly that; re-check the pin list whenever a direct dependency moves.

**The guards are code, in `guards/`, with tests** (SIGMA F_0020). `build.sbt` only
computes their inputs and runs them; it holds no rule logic. To add a guard: a
subcommand in `Guards.run`, its logic in its own object, a spec beside it, a task
in `build.sbt` that calls `(guards / Compile / run).toTask(...)`, and the task added
to the `checks` alias. The project is outside the root aggregate (so `sbt test`
still means the library), runs **forked** (a guard answers with `sys.exit`, which
in sbt's own JVM would end the session) and runs **from the repository root**.
One trap seen while building it: a regex with an alternation under `*` recurses
per character in `java.util.regex`, and on the 4 MB UI bundle it overflowed the
forked JVM's stack — it had only ever worked inside sbt, which runs with `-Xss4M`.

### CI

`.github/workflows/scala.yml` runs on pushes and PRs to `main`, on JDK 17:

| Job | Runs | Toolchain it installs |
|-----|------|----------------------|
| `build` | `sbt test`, then `sbt uiTest`, then `sbt checks`, then `sbt mimaReportBinaryIssues` — the sequence `sbt ci` runs locally | JDK 17, **sbt**, Node 22 + `npm ci` (jsdom) |
| `browser` | `sbt e2eTest` | JDK 17, **sbt**, Node 22, Firefox (latest, from Mozilla) + geckodriver (pinned) |
| `dependency-graph` | Dependency submission for Dependabot CVE alerts | JDK 17, **sbt** |

Every job installs sbt explicitly via `sbt/setup-sbt`. The runner image does not
ship it, and `actions/setup-java`'s `cache: 'sbt'` only caches `~/.sbt` and
`~/.ivy2` — it does not install the launcher. Without that step every job fails
with `sbt: command not found`, which is exactly how CI stood before it was
noticed.

**Every action is pinned by commit, with its tag in a comment** —
`actions/checkout@<40-hex SHA>  # v7.0.1`. A tag can be moved to other code; a commit cannot.
Dependabot (`.github/dependabot.yml`, weekly) rewrites the SHA and the comment together, and
`sbt checks` fails on a pin of any other shape (`checkActionPins`, SIGMA D_0081): while only
`sbt/setup-sbt` followed the convention, GitHub's own actions sat on a tag until their Node 20
runtime was deprecated under them. The same file has Dependabot watch the npm tree, jsdom and
what it brings in (SIGMA F_0157): it is test-only, but CI's `npm ci` installs it, and `npm audit`
is the quick local check.

**All three test layers run in CI.** The browser tests are a separate job on
purpose: they are the slowest and most timing-fragile, so isolating them means a
browser flake cannot mask the authoritative `sbt test` signal, and the jobs run
in parallel so wall-clock barely moves.

The browser job installs Firefox and geckodriver straight from Mozilla into the
same locations `build.sbt` already probes (`/usr/local/bin/firefox` and
`tools/`), so the browser gate has no CI-specific branch. It then asserts
`hmi/seleniumAvailable` is `true` *before* running the tests — otherwise the
soft gate would report "nothing to run" and the job would pass green having
tested nothing.

The render tests had the same hole: `sbt uiTest` without jsdom warns and passes, so
losing jsdom from `package.json` would have left CI green with no render test run. Under
CI (the `CI` variable GitHub sets) it fails instead (SIGMA F_0156). Two guards follow the same
rule, because a check that read nothing has proved nothing: `checkDependencyPins` fails on a
module list that names no netty artifact, and `checkSourceRules` on a tree with no
`src/main/scala`.

`.github/workflows/release.yml` publishes a release when a version tag is pushed: see
*Versions and releases* below.

`.github/workflows/pages.yml` builds this site and publishes it to GitHub Pages. It runs
only when started by hand, and does nothing until the repository's Pages source is set to
*GitHub Actions*. How the site is built and deployed is maintainer material, kept out of
the site: `docs/README.md` in the repository (SIGMA D_0040).

### Versions and releases

**The version is never written down** (SIGMA F_0018, METHODOLOGY §12.1). sbt-dynver derives it
from git, and `sbt print version` shows it. A release is a tag that is the bare version,
`1.0.0`; between releases the version reads `<last release>+<commits>-<sha>-SNAPSHOT`, and
`0.0.0+…-SNAPSHOT` before the first one. dynver reads every tag that starts with a digit, so a
tag that is not a release must not start with one.

To release, write the version's section in `CHANGELOG.md` under `## 1.0.0`, commit it, then run
`git tag 1.0.0 && git push origin 1.0.0`. The tag starts `.github/workflows/release.yml`:

1. It stops if the changelog has no section for the version.
2. It runs `sbt dist ci checkPublishedSet`: the suite, the guards and the set to publish.
3. It signs the libraries and publishes them to Maven Central, where a version can never be
   replaced.
4. A second job creates the GitHub Release, with the changelog section as its text and the
   command line attached as `sigma-1.0.0.jar`.

The signing key and the Central token are repository secrets, which only step 3 sees. The
workflow *Check release secrets*, started by hand, tells whether they are valid and publishes
nothing.

The version is stamped into every project file SIGMA writes (`BuildInfo.version`) and printed by
the CLI banner; both read the one derived value. A CI job that needs the version must check out
with `fetch-depth: 0`, or it sees no tags.

**Binary compatibility** (SIGMA F_0019). The library modules (listed under *Using SIGMA as a
library*) declare `versionScheme := early-semver`, and `sbt mimaReportBinaryIssues` — a CI
step — checks them against the previous `X.Y.Z` release, which sbt-dynver reads from the tags; nobody edits a baseline. Two consequences: **a release
tag must be published** (SIGMA D_0007), because MiMa downloads the previous release and fails
when it cannot, so a tag whose release run failed is deleted before the next push; and a reported break decides the next number — a minor bump under
early-semver — rather than a filter. `mimaBinaryIssueFilters` is empty; an entry needs a
comment saying why the break is intended. The Scala 3 traps (METHODOLOGY §12.2) apply:
adding a defaulted parameter or moving a top-level definition to another file is a break.

### Using SIGMA as a library

**What is published** (SIGMA D_0007, SIGMA F_0163; SIGMA DesignNotes I.5): `sigma-signals` and `sigma-comm` under
the GPL-3.0; `sigma-core`, `sigma-dsl`, `sigma-persistence`, `sigma-hmi-core` (both halves),
`sigma-runtime`, `sigma-opc`, `sigma-hmi`, `sigma-cli`, `sigma-examples` and `sigma-testkit` under the AGPL-3.0;
`sigma-generators-api`, `-iec` and `-docs` under the AGPL-3.0 with the output exception, which
their POM's licence names and quotes. Every GPL and AGPL module also carries the EPL-2.0
linking permission (`EPL-EXCEPTION`, SIGMA D_0204), which its POM quotes, so it may be conveyed with
Eclipse Milo. Each JAR carries its part's licence files under `META-INF/`, and `sigma.jar` the
open part's under `META-INF/sigma/`; `LICENSE` at the root says which module is which.
The command line you run is the fat JAR attached to a release; `sigma-cli` is its classes, for a
command line that adds platforms to it.

**For a platform kept in another repository**, `sigma-examples` holds the reference projects, and
`sigma-hmi`, `sigma-cli` and `sigma-examples` also publish their tests, as the JAR with the `tests`
classifier (`"it.grypho.scala.sigma" %% "sigma-hmi" % "<version>" % Test classifier "tests"`). What a
module needs only in its tests is not resolved with it, so name that yourself. The tests JARs carry
no promise of binary compatibility: pin one version.

**Talking to a controller without the model** (SIGMA F_0093): `sigma-comm` holds the OPC UA and
Modbus TCP clients (`OpcClient`, `OpcValueSource`, `ModbusValueSource`) and depends on
`sigma-signals` alone — the `ValueSource` port and the Modbus wire types, which `core.behavior`
re-exports. `sbt signals/publishLocal comm/publishLocal` builds the two by themselves. `OpcClient` takes
an `OpcSecurity` with no default (SIGMA F_0094): the certificate handling, trust list and identities
are `comm`'s, the secrets the caller's; `sigma-opc` depends on `sigma-comm` for the one PKI
directory layout its server's optional security shares. The libraries log through the SLF4J API
and bring no backend (SIGMA F_0103: j2mod's `slf4j-reload4j` is excluded): an application adds the one
it wants, and `sigma-cli` adds `slf4j-nop`.

**From Maven Central**, the latest release is `@RELEASE@`:
`"it.grypho.scala.sigma" %% "sigma-hmi" % "@RELEASE@"`.

**From a checkout**, `sbt publishLocal` puts every library in `~/.ivy2/local`, at the
version `sbt print version` shows; depend on it with
`"it.grypho.scala.sigma" %% "sigma-hmi" % "<that version>"`. Coursier, which scala-cli and
sbt 1.x resolve with, reads `ivy2Local` only when told to: add `resolvers += Resolver.ivyLocal`
(or `--repository ivy2Local` to scala-cli), or a local publish looks like a missing artifact
(SIGMA §5.20). **`sbt checkPublishedSet`** runs `publishLocal` and then a guard that the local
repository holds exactly the library set at that version, `sigma-hmi` with its browser bundle, the tests JARs `publishedTestsModules` lists and no other, and each POM with its SCM, its URL and
the licence `build.sbt`'s `publishedModules` pins it to (`gpl`, `agpl`, `agpl-exception`,
`commercial`), an exception module's POM quoting the output exception, every GPL and AGPL POM
the EPL-2.0 linking permission — pushing nothing.

---

## 4 Repository map

```
signals/       The ValueSource port, Tag, signal values, the Modbus wire types. Depends on nothing.
comm/          OPC UA and Modbus clients, on signals.
core/          Domain model + validation, on signals.
dsl/           User-facing builder API over core.
persistence/   JSON (uPickle) and XML codecs, format versioning, SigmaProject.
runtime/       In-process execution: phase state machines, simulation.
generators-api/  What every backend shares: the Generator API, the platform registry, the IEC helpers.
generators-iec/  Structured Text and its OPC tag list.
generators-docs/ Markdown and the Scala DSL export.
generators/    The generator modules' shared tests.
testkit/       The generators' shared test fixtures, on the open modules.
opc/           OPC UA server (Eclipse Milo) exposing the model as an address space.
hmi-core/      DTOs shared by server and browser. Cross-compiled JVM + Scala.js.
hmi/           HTTP server, REST API, SSE bridge, project mutation layer.
hmi-frontend/  Scala.js + Laminar browser UI.
cli/           Command-line entry point, on the open generators.
examples/      Reference projects and milestone exit-criterion tests.
guards/        The repository guards (`sbt checks`): a tested project outside the aggregate.
docs/          The site's sources (docs/src), the class diagram, the scala-cli examples.
scripts/       sbt.ps1 and Jdk.ps1: start sbt on a qualifying JDK on Windows.
```


The dependency direction is the important part:

- **`core` depends on nothing.** Not on uPickle, not on Milo, not on sbt
  plugins. If you find yourself adding a dependency to `core`, that is a design
  discussion, not a routine change.
- **Nothing depends on `hmi` except `cli` and tests.** The UI is a consumer of the model,
  never a source of truth.
- **`generators` depend on `core` + `persistence` only.** A generator that
  needed the runtime would mean the model was under-specified.

Rendered graph: `sbt puml` regenerates `docs/src/structure.svg` from
`docs/structure.puml`.

### Files worth reading first

| File | Why |
|------|-----|
| `core/…/behavior/model.scala` (~915 lines) | The entire domain model and `Validate`. Read this before anything else. |
| `persistence/…/Codecs.scala` | How the model is serialised; every model change lands here. |
| `generators/…/StGenerator.scala` | The reference generator — the other backends follow its shape. |
| `runtime/…/PhaseRunner.scala` | How a phase actually executes. |
| `hmi/…/project/ProjectMutations.scala` | Every mutation of a project, in one place. |
| `hmi-frontend/…/App.scala` (77 lines) | The frontend composition root; views live in `views/`. |

---

## 5 Code style and conventions

There is **no `.scalafmt.conf`**, so formatting is by convention and review, not
by a tool. Match the file you are editing. (`sbt-scalafmt` and `sbt-scalafix` were
removed in SIGMA D_0036: with no configuration neither could run. The one rule worth
enforcing mechanically — no `Option.get`, no `null` — is `checkSourceRules`.)

### Scala

- **Scala 3 significant indentation**, not braces. Two spaces. `end` markers
  only where a block is long enough to genuinely need one.
- Soft line limit ~100 characters.
- `final case class` for domain types; `enum` for closed sets; `opaque type`
  with a smart constructor where a `String` would otherwise be ambiguous
  (`Tag`, `IOAddress`).
- `Vector`, not `List`, in the model.
- Validation returns `Either[List[ValidationError], A]` — collect *all* errors,
  do not fail on the first.
- **`-Werror` is on.** A warning fails the build. This bites most often with
  unused imports and Scala 3's "alphanumeric method not declared infix"
  warning in tests.

### Comments and Scaladoc

The house style is that comments explain **why**, not what. A comment restating
the code will be asked about in review; a comment recording a decision, a
constraint or a measured fact is what the codebase is full of and depends on.
Real examples from the tree:

```scala
// port = 0: every `new OpcServer(config)` below gets its own OS-assigned port.
// `withServerAndClient` runs once per test, so a fixed port meant ~10 rapid
// rebinds of the same socket and an intermittent "No endpoints bound" (SIGMA §1.11).
```

Cross-reference the design notes (`§5.x`) and issue numbers (`SIGMA §1.11`, `M26`)
freely — that is how the codebase and its records stay connected.

Section dividers use box-drawing characters:

```scala
// ── validation gate ────────────────────────────────────────────────────────
```

### Tests

ScalaTest `AnyFunSpec`, `describe` / `it`, significant indentation:

```scala
class ValidateSpec extends AnyFunSpec with Matchers:

  describe("Validate.processCell"):

    it("rejects a phase referencing an unknown equipment module"):
      ...
```

Test names are sentences describing behaviour, not method names.

**Two traps that will cost you an hour each if nobody warns you:**

1. **No `private val` / `private def` inside a `describe` block.** Scala 3
   rejects it with "this kind of statement is not allowed here". Drop the
   `private` — fixtures inside `describe` are plain `val`/`def`.
2. **Put all imports at the top of the file.** Inside a `FunSpec` body, `it` is
   ScalaTest's `ItWord`, so `import it.grypho...` resolves against *that* and
   fails with "value grypho is not a member of ItWord".

---

## 6 The three test layers

They cover different things and are not substitutes.

| Layer | Command | Covers | Blind to |
|-------|---------|--------|----------|
| **JVM** (3,061 tests) | `sbt test` | Model, validation, generators, runtime, REST, OPC. | Anything in the browser. |
| **jsdom render** (143) | `sbt uiTest` | Frontend views: markup, `Var` wiring, event handlers, request bodies. | CSS layout; trusted events. |
| **Browser E2E** (10) | `sbt e2eTest` | Real Firefox: CSS geometry, trusted clicks, the shipped bundle. | Everything not in its handful of journeys. |

Two rules that follow from this, both learned the hard way:

- **Browser tests are the ceiling, not the growth area.** They are the slowest
  and most fragile. Cover per-view logic in the jsdom layer; add an E2E test
  only for something the other layers structurally cannot see.
- **Check whether a gap really needs a browser.** The SSE live-value path looked
  like it did; it turned out to need none — the browser half was testable with a
  stubbed `EventSource` in jsdom, the server half over a plain socket. Writing
  that second test immediately found a defect where the endpoint emitted nothing
  at all.

Fuller rationale: `SIGMA DesignNotes.md` §5.18 (frontend testing) and SIGMA §5.19 (browser tools).

---

## 7 Main design choices

Each has a full note in `SIGMA DesignNotes.md` §5; this is the orientation.

**Layered / hexagonal (SIGMA §5.1, §5.2).** The model is the centre; persistence,
generators, OPC and HMI are adapters around it. New capability usually means a
new adapter, not a change to `core`.

**Two validation gates, with different coverage (SIGMA F_0025).**
`ProjectMutations.validate` — what every HMI mutation passes through — runs
`Validate.processCell` and `Validate.classCatalog`. `SigmaProject.validate` runs
those *and* `Validate.scenarios`, `Validate.ioMap` and `Validate.unitModes`. The
difference is not cosmetic: a mutation that renames something a **scenario**
names passes the mutation gate and strands the reference, which surfaces later at
a reload or a `sigma validate`. Use `validateWithScenarios` for such a mutation,
and when adding one, check which gate covers the reference you are about to move.

**Validation is centralised, and so is its wording (SIGMA §2.12).** `Validate` returns
every finding rather than the first. Render a finding with
`ValidationError.message` — the single canonical formatter. **Never write a new
`match` over `ValidationError` at a call site**; add the wording to `message`.
There used to be two divergent copies of that match, and they drifted.

**Class / instance model (SIGMA §5.8, §5.13).** A `UnitClass` / `EmClass` /
`CellClass` is a blueprint; an instance binds tags and overrides parameters.
`Flatten` resolves a bound instance to a concrete one. Structure lives on the
class, per-instance data on the binding — if you find yourself putting structure
on the instance, that is the smell.

**A structural edit addressed to an instance is routed to its class, never
refused (SIGMA §1.24b2).** M40.6 refused them, which left a promoted EM's structure
reachable from neither end: the instance would not take the edit and the class
had no mutation that could. `ProjectMutations.updateEm` now applies the edit to
the module *as `Flatten` resolves it* — the same thing the screen shows — and
`foldIntoClass` folds the result back into the `EmClass`, so one edit reaches
every instance. Three consequences worth knowing before touching this code:
  - **Control modules are addressed by physical tag, not slot tag**, because the
    DTO shows the resolved module. The fold maps back through *that instance's*
    `tagBindings`, pairing on the physical tag — pair on anything else and
    `setCmDescription` defeats its own match.
  - **The instance's wiring is rewritten in the same step.** The binding map is
    re-derived from the surviving shapes, so a removed CM drops its orphan
    binding for free.
  - **A removal reaches every instance, an addition does not.** `pruneInstances`
    sweeps each sibling's `tagBindings` and `paramOverrides` down to what the
    edited class still has a member for (SIGMA §1.24b3). Without it, removing a class
    parameter leaves siblings holding an override of something that no longer
    exists, which `Flatten` rejects as `UnknownOverrideParameter` on the next
    load. The asymmetry with additions is deliberate and is the next bullet.
  - **A CM added through one instance leaves its siblings unbound**, and so
    unflattenable until the user supplies a tag. That is deliberate: a physical
    tag has no safe default, and seeding the identity map would give two units
    the same PLC address with nothing to flag it. It matches what `addEmSlot`
    and `buildSkeletonBindings` already do.

**At unit granularity the same rule is served by translation, not by folding
back (SIGMA §1.24b4a).** `UnitClass` differs from `EmClass` in having had class-level
mutations since M22.9, so a structural edit on a bound *unit* does not need a
resolved view at all: it translates its own arguments from instance names to slot
names and delegates to the class mutation that already exists. Two maps do it,
both inverses of maps `Flatten` builds — `instanceId → slotName` from
`emBindings` (inverting the `EmRef` rewrite) and `physicalTag → slotTag` from the
merged `tagBindings` (inverting the condition-tag resolution). Reach for a
delegation before reaching for a second copy: `addPhase` on a bound unit is
`addClassPhase`, and writing it out again would be one more table to keep in step.

A condition routed this way **must** name a slot: `slotTagFor` refuses a physical
tag no binding maps to rather than storing it literally, because a literal tag in
a class condition is read unchanged by every instance — the sharing the slot
indirection exists to prevent. `promoteToClass` writes slot tags too, since
SIGMA §1.25a; before that it copied the unit's conditions verbatim, so a second instance
of a promoted class evaluated its interlocks against the *first* instance's field
signals while driving its own control modules.

**Rewrite a condition's tags with `Condition.mapTags`, never with a fresh match
(SIGMA §1.25a).** It is the one traversal of the tag-bearing arms, and both directions
of the class/instance indirection go through it — `Flatten.resolveTags` resolving
`$slotTag` outward, promotion writing physical tags back inward. There were four
separate matches over `Condition`'s arms before this; a fifth was what the fix
would naturally have added.

**A unit's conditions may name an *inner* EM's tag.** `Validate.flattenCmTags`
recurses, so that is a valid project, but the slot tags for inner modules live in
`EmBinding.innerBindings`. `Flatten` read only the top level until SIGMA §1.25a, which
is why such a tag could not be expressed as a slot reference at all and had to
stay physical. If you build a map from bindings, recurse — `allTagBindings` is
the definition.

The split M40.6 established still holds and is the rule to apply: *structure*
(`states`, `controlModules`, `parameters`) belongs to the class; *identity and
wiring* (`id`, `role`, `tagBindings`, `paramOverrides`) belongs to the instance
and stays editable there.

**A blueprint must be able to hold everything its instances can (SIGMA §1.24b1).**
`CmShape` is the class-side mirror of `PrimitiveCM` and gained `configParams` for
that reason: without it, extracting a configured control module into a class
dropped the settings, and `promoteEmToClass` — which proves its own round trip by
re-flattening and comparing — refused the promotion outright. So an EM with any
configured CM field simply could not become a class. When adding a field to an
instance type, check its blueprint counterpart in the same change; the round-trip
proof is what turns the omission into a refusal instead of silent data loss, and
it only covers the paths that run it.

**A class mutation is validated like any other, and a class name has more than
one reference site (SIGMA §1.24a).** Every function in `ProjectMutations` returns a
project that passes `validate`; the class-catalog family was the one exception
and returned `Right` unchecked. They now go through the shared `gated` helper —
use it for any new catalog mutation rather than repeating `.flatMap(validate)`,
so that omitting the gate is visible. The gate matters because a class name is
referenced from **four** places, not one: a unit's `classRef`, a
`UnitClass.emSlots` entry, an `EmClass.innerEmSlots` entry and a
`CellClass.unitSlots` entry. `remove*` must refuse while *any* of them still
names the class and `rename*` must rewrite *all* of them — checking only the
instances is what left dangling references behind, which surfaced much later as
a flatten or generation error rather than as a validation finding. The nested
`innerEmSlots` case is not exotic: `promoteEmToClass` mints one class per nesting
level and wires them together that way.

**Phases have inner state machines (SIGMA §5.7).** A `PhaseSlot` is either `Flat` (a
list of device statuses) or `Machine` (sub-statuses plus guarded transitions).
Both must be handled everywhere a slot is consumed.

**Simulation time is simulated, not wall-clock (SIGMA §5.15).** Each tick advances the
clock by exactly its period, so runs are reproducible. Timers advance only on
tick-driven steps — an operator command must not inflate a timer.

**A test's wait for something that must happen is generous, and ends as soon as it happens (F_0061).**
Its bound catches a hang; it does not measure speed. A bound of a few seconds fails when the machine
is short of processor time, which says nothing about the code. A limit on work done is a limit on
the thread's own processor time, as `ConditionExpansionSpec` sets (F_0060).

**Never hard-code a TCP port in a test (SIGMA §5.17).** Bind `port = 0` and read the
port back (`OpcServer.boundPort`, `HmiServer.boundPort`). A server that must know its port before
it binds takes `OpcServer.freePort()`, never a closed `ServerSocket(0)`, whose port the system
soon gives to another test. The dynamic port range
on Windows covers the entire space, so any literal you pick can already be in
use by an outbound socket — this produced a flaky suite that failed on a
different test each run.

**…except for a browser-driven test, which binds through `BrowserPorts`
(SIGMA §1.17).** Firefox refuses to connect to about eighty well-known ports, so an
OS-assigned one can be unreachable from the browser even though it is free — the
test then fails with `about:neterror?e=deniedPortAccess` rather than an
assertion. `BrowserPorts.startOnConnectablePort` binds, checks the result against
that list and rebinds if it matches. This applies **only** where a browser is the
client; everything else speaks HTTP directly and plain `port = 0` is right.

**The browser the e2e suite drives must be one nothing else manages (SIGMA §1.18).**
Firefox applies `<install>/distribution/policies.json` to *every* profile,
including the throwaway one geckodriver creates per test, so an add-on
force-installed there runs inside the tests. A content blocker among them blocks
`/sigma-ui/main.js`, the app never boots, and every content assertion times out
while the static ones pass — which reads as flakiness, not as a blocked
resource. **No preference fixes this**: a policy is by design not overridable
from the profile, and `MOZ_POLICIES_DISABLED`, `extensions.enabledScopes`,
`extensions.autoDisableScopes` and `extensions.installDistroAddons` were all
measured to have no effect. Point the suite at a different browser instead —
`SIGMA_FIREFOX`, or `tools/firefox/`, both ahead of the system install; the same
applies to `SIGMA_GECKODRIVER`. A PortableApps folder can go into `tools/firefox/`
whole — the build looks for `tools/firefox/firefox.exe` and
`tools/firefox/App/Firefox64|Firefox/firefox.exe` — but it must be the **binary**:
geckodriver starts it with `-marionette -profile <dir>`, and a `FirefoxPortable.exe`
launcher discards both, so the driver waits for a Marionette port that never opens.
When it does happen, `BrowserFixture.await` appends `BootDiagnosis` to the first
timeout, so the failure says so itself.

**An HTTP handler owes the client a status code (SIGMA §1.19).** `HmiApi.handle` wraps
**every** mounted context — including handlers supplied from outside, which were
previously mounted raw — and catches `Throwable`, not `Exception`. An `Error`
that escapes leaves the socket closed with no response, which is
indistinguishable from the browser never having sent the request (SIGMA §1.18), and it
is reachable in ordinary use: `staticHandler` allocates a fresh ~3.75 MB array
per bundle request. Fatal errors are answered *and* rethrown, so a JVM-level
condition still propagates. Everything is logged — a silent 500 looks like a
server that dislikes the endpoint. A new context goes through `handle`; a
handler's own `catch` is a refinement on top, never the only guard.

**When the browser needs a decision the model already makes, ship the decision's
*data*, not the code (SIGMA §5.26).** `core` is JVM-only — only `hmi-core` cross-builds
to Scala.js — so a frontend that needs a model rule has three options, and moving
the code is usually the worst of them. Prefer projecting the rule into the DTO
(M36b sends `AddressGrammar.pattern`, a regex the browser applies with
`js.RegExp`); fall back to a server round trip when the rule is not expressible as
data; cross-build `core` only if the frontend needs real model *logic*, since that
restructures the build for every module. Whatever is projected must be **derived
from the same definition the server uses**, never retyped beside it — two copies
of a rule diverge, and the divergence shows up in generated PLC code rather than
on screen.

**One frontend view per file (SIGMA §5.16).** Views live in
`hmi-frontend/…/views/`, shared reactive state in `AppState`, and `App.scala` is
only the composition root. A new view gets its own file from the start; the
2,500-line monolith this replaced was accretion, not design.

**A phase parameter is wired to an EM parameter on the `DeviceStatus` (M37).**
`Phase.parameters` are the values an operator sets for a run;
`DeviceStatus.params` maps a phase parameter name to an EM parameter name, per
EM per phase state. It lives on the assignment rather than in a parallel
collection because that is the granularity of the relationship — and two
collections kept in step is the shape of SIGMA §1.14's four hand-written lookups. One
entry can reach several EMs, and a different state may bind a different
parameter to the same EM parameter; without that, the same effect costs one EM
state per variant.

**The EM function block declares an input only for a parameter that is commanded
or wired**, not for every declared `em.parameters`. That keeps M37 from moving
generated code for projects that do not use it, and it is why the generators
thread a "wired parameters" set into the EM emitter rather than reading the EM
alone. A wiring the run has no value for is **omitted, not defaulted** — in both
the runtime and the PLC an unwritten input keeps its last value, and inventing a
zero would make simulation disagree with the plant.

**A project is a folder named after itself (M34).** The folder name *is* the
project name, so **do not add a `name` field to `SigmaProject`**: one source of
truth, nothing to keep in sync. **Renaming a project is not planned** — the
maintainer's decision, not a deferral. `Save As` into a new folder covers it, and
renaming in place means renaming the open folder, which on Windows may be locked
outright.

**Bump the format version *and* add the migration step (M35, M36).** One change,
not two. V1→V2 was the first bump and the step was nearly left out, caught only
because `MigrationSpec` existed — a version nothing can migrate from is worse
than no version at all. Compose long jumps from the single-version steps (V1→V3
is V1→V2 then V2→V3) rather than giving each pair its own case; spelling every
pair out separately is how a migration chain grows a hole.

**Resolution is a consumption-time requirement, not a structural one (SIGMA §1.25c).**
`SigmaProject.validate` deliberately does *not* require the project to flatten:
`buildSkeletonBindings` mints bindings with no tags on purpose, so demanding it
would make `instantiateUnitClass` impossible. The check belongs where the
resolved form is *used* — generation refuses and names what is unresolved, rather
than the old `flattenAll.getOrElse(project)`, which fell back to the unresolved
project and emitted controller code from it.

**…and remember that the step now actually runs (SIGMA §1.26).** `ProjectFolder.open`
migrates a file's text to the current version before decoding it. Until SIGMA §1.26 it
did not: `Migration` was reached from nothing but `MigrationSpec`, so every step
written since M35 had never executed outside a test. It went unnoticed because
the codecs are deliberately tolerant of superseded shapes — a v6 file opened and
read correctly, it just came back still claiming version 6 — which meant the
tolerance, not the migration, was doing the work. **Having a migration and having
it run are two different things**, and `MigrationSpec` passing says only the
first. The migration is in memory: opening a folder never rewrites it, and the
next save writes the current shape.

**`IoMap` is tag → I/O address; `EmBinding` is class instance → slot wiring
(M36.1).** They were `Binding` and `EmBinding` — one character apart, unrelated,
and routinely confused. If you are touching either, check which one you mean.
The JSON key is `ioMap` from format version 3; the decoder still reads the old
`binding` key, so an unmigrated file opens, and `Migration` V2→V3 renames it on
open (in memory — see SIGMA §1.26 above; this said "on-disk" while nothing invoked
`Migration` at all). The DSL builder is `ioMap(address(tag, "%IW0"))`.

**The I/O map is one `IoMap` per controller (SIGMA F_0143).** A tag names one point per
controller: `TT-01` on `PLC1` and on `PLC2` are two transmitters with two addresses, so
`SigmaProject.ioMap` is an `IoMaps`, keyed by the controller's name as `ControllerLayout`
gives it, and each generator reads only its own controller's map (`_.of(ctrl)`). A tag a
control module declares is addressed on each controller declaring it; a condition reading
it on another controller reads it through an interface and needs no address there. Which
controller a signal belongs to is `IoInventory.signals`, the one definition the validator,
the addressing screen and the CSV share. Format 25 writes `{controller: {tag: address}}`;
the V24→V25 step and the decoder place an older project-wide map with
`IoMaps.distribute`, the one placement rule. The DSL builder is
`ioMaps("PLC1" -> ioMap(…))`.

**A mutation that moves a controller's name moves its map (SIGMA F_0174).** Being keyed by name,
the maps were left behind by `renameCell` (a cell that is its own controller),
`renameController` and `assignController`, and neither mutation gate runs `Validate.ioMap` to
notice. Each now passes its result through `IoMaps.follow(before, after)`: an entry, with its
exemption, whose controller held the tag's signal and no longer does moves to the one
controller that newly holds it; anything ambiguous stays, for validation to report. A new
mutation that changes `ControllerLayout`'s answer goes through the same call.

**An I/O address is graded against the *plant's* PLC brand, not the backend being
generated (M36.2, SIGMA ToDo §5.25)** — its own controller's brand, else the project's
(`SigmaProject.addressGrammarOf`, SIGMA F_0143). `PlcConfig.brand` is normalised by
`PlcBrand.parse` and drives an `AddressGrammar`; an unrecognised brand yields
`None`, which means "no opinion" rather than an error — `brand` has always been
free-form and turning it into a constraint retroactively would invalidate legal
projects. A malformed address is a **hard error**, because generators interpolate
addresses straight into their output and a wrong one is a commissioning failure of
the SIGMA §1.14 kind. `IoMap.unchecked` is the escape hatch for vendor notations the
grammar does not know: it exempts an entry from *shape* checking only, never from
completeness.

**An outer state's name, label and PLC number come from `OuterStateRegistry`
(M42.1).** `core.behavior.OuterStateRegistry` is the one table: key, operator
label, PLC number, stable-or-transitional, whether a `Phase` can carry logic for
it, and where a transitional one advances. The validator's key set, the mutation
layer's `OuterStates`, the runtime's state mappings and all three backends'
`CASE` emission derive from it.

**The PackTags surface, and what SIGMA actually fills, come from
`PackTagRegistry` (M42.13).** Every `Status` and `Admin` member is optional in
PackML, which makes emitting nothing both conformant and useless. So each member
carries a `PackTagSource`: `Derived(from)` naming what supplies it, or
`Stub(reason)` saying what is missing. `PackTagRegistry.stubs` is therefore the
integrator-facing answer to "which members can I rely on", and the emitted stub
comments and the documentation render from it rather than restating it.

The generalisation, which outlives PackTags: **make "not implemented" a value in
the model rather than an absence.** An absent field says nothing about whether it
was considered; `Stub("no counter concept exists in the model")` says it was, and
what would have to change. `CmFieldRegistry` is the counter-example — it records
the fields it covers and is silent about the ones it deliberately excludes, so
that knowledge lives in a comment instead.

**Provenance is per-structure and unequal.** `Status` and `Admin` are verified
against OPC 30050, which is free. `Command` is not: the OPC UA rendering models
commands as *methods*, so there is no normative source for a Command tag
structure or for the `CntrlCmd` encoding. Both are corroborated across
independent vendor libraries and marked as such where relied on. **A conformance
claim that does not distinguish verified from corroborated is overstated** — an
external client can agree with SIGMA about the state on the specification alone,
but agreeing about the command encoding rests on shared convention.

**The simulation publishes the same PackTags over OPC UA (M42.17), and the tag path
is defined once.** `RuntimeValueSource` answers `packml/<Group>/<Member>` tags —
elements as `…/<i>` or `…/<i>/<j>`, 1-based by position — and `SigmaNamespace` binds
one typed node to each; both read the path from `PackTagRegistry.runtimeTag`, because
`runtime` and `opc` cannot see each other and a path spelled twice is a path that
drifts. The value-source seam carries Bool and Real only, so the namespace converts on
the node's declared type in both directions and reads every bound node from the source
at build time. The Admin times are counted by the tick under the rules the generated
code follows, with the reset state in `OuterStateRegistry.resetKey` — also in `core`,
for the same reason — and with one correction the PLC does not need: the sequencer
drains transitional states *between* ticks, so the tick never observes `Resetting`,
and `AccTimeSinceReset` is zeroed when an accepted command's arc leads there. When
you add a member, add it to the registry; the namespace, the generated types and the
simulation's answers follow from it, and the one thing to write by hand is the
runtime's value for a *derived* member.

**The SSE bridge subscribes to what it may read, through one subscription (M42.18).**
A monitored item on a WRITE_ONLY node is refused by the server, and Milo fails the whole
synchronisation for one refused item. The SIGMA namespace has ten such nodes per phased
unit — the `runtime/phase_cmd/<Name>` triggers — so a bridge that subscribed to "every
variable" sent its headers and closed, and from the browser a dead stream looks exactly
like an idle simulation. `OpcClient.readable` asks the `AccessLevel` attribute in one
batched read, and `subscribeAll` carries the survivors as items of one subscription:
163 of them, every initial value within a second. When you add a node class to the
namespace, ask what the bridge will do with it; nothing fails loudly on that path.

**Which command moves a machine where comes from `CommandRegistry` (M42.12).**
The companion table to `OuterStateRegistry`, and there for the same reason. This
one existed *five* times over before M42.12: as a pattern match in the runtime's
`PhaseStateMachine`, as a run of hand-written `IF Abort THEN State := 8; END_IF`
lines in each of the three PLC backends, and as `SigmaNamespace.PhaseCommandNames`
in the OPC server. The copies had already drifted — the OPC list still published
`Restart`, which M42 removed, and offered no `Unhold`, `Suspend` or `Unsuspend`,
so the address space advertised one command the runtime would ignore and withheld
three it would accept. Two gaps in the backends closed with it: `Complete`
accepted no command at all, so a completed phase could not be reset from the PLC,
and no transitional state could be aborted out of.

A [[UnitMode]] *filters* this table rather than replacing it, which is why a mode
that has no `Suspended` simply has no arc leading there. Command lines are emitted
**after** any auto-advance assignment, so a command wins over it — an abort raised
during `Starting` must not be overwritten by the advance into `Execute`.

**When a phase timer counts comes from `OuterStateRegistry.runningKeySet`, and
what it is called from `PhaseTimers` (SIGMA §1.20).** Two distinct questions that four
consumers each answered for themselves. `StGenerator` listed six state keys by
hand; `PhaseRunner` reused `slotKeySet`; the commercial dialects had no answer at
all and emitted no timers, while every backend compiled `Condition.TimerOver`
to `timer_<name> >= N` — so a project with a named timer exported dialect code
referencing an undeclared symbol.

Two traps worth keeping in mind, both of which had already sprung:

- **`slotKeySet` is not "the states a phase is running in".** It means "the states
  a `Phase` can carry logic for", and the two coincided until M42.2 gave every
  state a slot. After that a phase duration accrued while the machine sat in
  `Stopped`. When a set acquires a second meaning, give the second one its own
  name rather than letting the first drift.
- **Declaration and read must share a normaliser.** ST once declared through
  its own normaliser and the other two read through theirs, which left `/`
  alone — so a timer name containing one would have been declared under a
  different spelling than it was read under. `PhaseTimers.varName` is now the one
  answer, through `PlcIdentifiers.ident`, which every backend calls directly
  (SIGMA F_0126, SIGMA F_0160); the `#` sigil stays per-dialect, the name does not.

A tick is counted for the state it **lands in**, not the one it left: a
transitional state auto-advances within the same step, so stepping from
`Aborting` counts against `Aborted`. The obvious reading is the other one.

**A sub-status timer is zeroed at the write, not by remembering the previous
value (SIGMA §1.21).** `SubstateDuration` means *time in the current sub-status*, so it
restarts whenever the sub-status changes. Generated code gets that by appending
`timer_x := 0;` to every site that assigns the sub-status variable — moving to
another sub-status, leaving to another outer state, handing off to another phase —
which needs no second variable per slot and no edge detection. The runtime does
the same by comparing the sub-status before and after the step.

Entering the first sub-status is **not** a change: it starts the timer, so the
tick that enters a machine slot counts as one tick in it.

**A state starts from its first sub-status each time it is entered; Execute alone
resumes, and Resetting clears it (F_0074).** Entered means by a command, by the
automatic advance or by an inner transition. So after a Hold or a Suspend, Execute
goes on where it was, and after an Abort, a Stop or a Complete it starts again. The
resuming state is `OuterStateRegistry.resumeKey`, read by the runtime and the
generators. Generated code gets it by writing `SubState_X := 0;` after every write
of `State` that enters X, and `SubState_Execute := 0;` in Resetting. Until F_0074
only a machine's own transitions cleared its sub-status, so a phase aborted at its
third step started again there.

All the machines of a phase count in the same `SubstateDuration` timers, so these
are zeroed when such a state is entered **and when it is left**: otherwise Execute
would resume with the time spent in Held, and a dwell of ten seconds end at once.
Execute keeps its count across a Hold only when no state between has sub-statuses.

Three definitions of one feature is what this cost. The kind was accepted by the
model, counted by the runtime under a *fourth* rule — any sub-status active, never
resetting, which is what `StateDuration` already measures — documented as a
fifth, and emitted by no backend at all. **When a feature is plumbed end to end
but implemented nowhere, the plumbing is what makes it look finished**: `dsl`,
codecs, HMI mutations, REST and `ScalaDslGenerator` all carried it, which is
precisely why nobody noticed the generators did not.

**A build task that produces nothing must fail (SIGMA §1.23).** `sbt site` set
`-siteroot` on the `root` project, which has no sources, so its `doc` emitted no
`api/` directory: the mdoc output was built, verified, and rendered by nothing.
The task exited green for as long as it existed. The site is now one combined
Scaladoc (`unidoc`) plus the guides rendered by Jekyll (SIGMA D_0040), and each step
checks its own output: `injectApiStyles` fails on an API with no pages, and `puml`
fails when PlantUML wrote an error image, or nothing, while exiting 0.

This is the third instance of one shape, and the pattern is worth naming:
M36's `Validate.binding`, M42.14's inert generated output, and this.
**A step nothing consumes is indistinguishable from a step that does not exist,
and it will report success forever.** The cheap guard is for the producing task
to assert its own output is non-empty — which costs one line and is the only part
of a fix like this that prevents recurrence.

The same rule for the outputs: **read a directory from the setting that
produces it, never list or spell it.** A hand-kept list of module API trees once
fell three modules behind, shipping 247 of 559 Scaladoc pages unstyled;
`injectApiStyles` now reads `unidoc`'s own `target`.

**An emitted program is not a running program (M42.14c).** IEC 61131-3 executes
a `PROGRAM` only once a `CONFIGURATION` binds it to a `TASK`, and each vendor
dialect has its own equivalent. SIGMA emitted none of these for years, so every
export imported as a library that read like a controller. Every PLC backend now
emits an invocation root — in Structured Text, `configuration.st`.

**The chain is closed end to end (SIGMA §1.22).** Each scan: the CM programs resolve
inputs and apply last scan's outputs, the unit logic sets each EM's state, and a
per-unit EM scan (`{unit}_EmScan` in ST; each commercial dialect has its own
form) executes the EMs so they command their control modules. The EM scan is *not* the
sequencer's job: a unit with no phases has no sequencer, yet its EMs must still
run to hold their default state.

The caution stands even though the gap is fixed: this milestone found the output
inert one layer at a time — no invocation root, then no instances, then no EM
calls — and each fix exposed the next. **Check the whole chain end to end before
claiming any link in it works.**

Two conventions the configuration establishes, worth following in every backend:

- **Scan order comes from the generator's own contract.** The CM scan programs
  already carried the comment *"Call once per scan from the platform task, before
  the EM/phase scan"*, so the configuration binds the CM scans first and the unit
  sequencers after. When emitted code already documents an expectation, honour it
  rather than deciding afresh — the alternative silently contradicts a comment
  the same generator wrote.
- **The operator-facing surface is per unit**: its PackTags instances
  (`U_<unit>_Command`, `_Status`, `_Admin`), plus the project-wide `Tick_1s`. That
  is what a SCADA writes to drive the machine, and it is per *unit* because a unit
  is what runs a state machine. The command and mode handshakes run in the unit
  host before the dispatch and are written once, in `PackTagsEmit` (SIGMA F_0003 16c);
  the `<unit>_CntrlCmd` / `<unit>_UnitMode` globals M42.14c introduced are gone.

**A unit dispatches its phases, and each backend spells that differently
(M28.4, M42.14a).** ST emits a `PROGRAM` holding phase FB instances; a dialect
with no `PROGRAM` construct holds them as **multi-instance statics** of a
`FUNCTION_BLOCK` — the same shape `FB_CM_DO_Scan` already uses for its callees —
and one whose programs cannot call each other turns its phases into routines
(the commercial dialects' pages describe theirs).

The protocol is identical across every backend and is worth knowing before
touching any of them: the phase raises `RequestedPhase` (1-based index, `0` = no
hand-off) and settles to `Complete`; the unit switches `ActivePhase` and arms
`ResetPending`; the incoming phase clears its state, timers and sub-statuses for
exactly one scan. **The backends differ in what a unit of execution *is*, not
merely in how it is spelled** — which is why a dialect mapping could not have
covered this and separate emitters were needed.

**When a pattern becomes ambiguous, narrow what it is applied to before making
the pattern cleverer.** A reverse-import pattern such as `CASE \w+_State OF`
matches an **EM** program's `CASE EM_DO_State OF` just as readily as a phase's;
in a file holding every program of a cell, a document-wide scan began in
whichever appeared first. The fix was to scope `linesOf` to the phase's own
routine.

**`FB_` names a function-block type; an instance takes the plain id
(M42.14c1).** A phase writes `U_01_EM_01_03.State := 0;` into a global instance
declared as `U_01_EM_01_03 : FB_U_01_EM_01_03;` — ST in `globals.st`'s `VAR_GLOBAL`; each
commercial dialect in its own storage, or, where the dialect has no instance concept, as a
state tag `U_01_EM_DO_State`. **Each name carries its
unit (SIGMA F_0110)**, here `U-01`: until then two units of one controller with the same EM id — two
instances of one unit class, the common case — shared one block and one instance, the last
written file winning. `UnitNames` is the one definition of an EM's and a phase's name; the
backends, their parameter variables (`ParamVars.emIdent`) and the reverse importer
(`PhaseDialect.phaseKey` / `emKey`) all read it.

This was not a style choice. Until M42.14c1 the phase referenced `FB_EM_01_03`
and **nothing anywhere declared it** — SIGMA §1.20's shape a second time, generated
code naming a symbol the same generator never emits, so the export did not
compile. It could not be fixed by adding a declaration either, because
`FB_EM_01_03 : FB_EM_01_03;` is illegal: the instance name collided with the type
name. Inner EMs had always used the plain id (`EM_X : FB_EM_X` inside the
parent's FB), so the fix made top-level EMs consistent with them rather than
inventing a convention.

**The reverse importer accepts both spellings.** `StPhaseDialect`, and each dialect
with instances, takes an optional `FB_` on the instance, so a file generated before this still
reads back — the same tolerance `Codecs` gives the pre-v7 phase shape. Note the
split in the specs that resulted: `StPhaseParserSpec` hand-writes ST as parser
*input* and keeps the old spelling, pinning that tolerance, while
`StReverseGeneratorSpec` string-replaces against *generated* output and had to
follow the emitter. **Identical-looking literals, opposite correct answers** —
worth checking which of the two a fixture is before bulk-editing it.

**The unit owns the mode; the phase reads it.** A phase FB takes `UnitMode` as an
*input* and never selects its own, so the unit sequencer declares it once and
passes it to whichever phase it dispatches. A sequencer that takes the commands
but not the mode leaves every phase FB pinned to mode 1 — which is what M42.12
shipped for one release of this file, found only by reading the emitted
sequencer rather than by any test. If you add an input to the phase FB, check the
sequencer's call site in the same change.

**A mode's state set must be closed under auto-advance.** `Validate.unitModes`
rejects a mode that keeps `Suspending` but not `Suspended`: a machine reaching a
transitional state whose successor the mode lacks would stall there with no
command that moves it. That rule is what lets `PhaseStateMachine.autoNext(state,
mode)` simply return `None` for a missing successor instead of skipping ahead to
some further state — which would run logic the author had deliberately removed,
a worse failure than the stall it avoids.

**No state number may be written as a literal, anywhere.** Renumbering to PackML
found four stale tables that had drifted out of the one place anyone was
looking — the ST `STATE_*` constants, a dialect's phase-state constants and two
`ToOuterState` index maps — plus a hard-coded `State := 6` for the
phase hand-off, which meant `Complete` before the renumber and `Execute` after
it. Each compiled, and each would have shipped a controller that jumped to the
wrong state. Ask the registry.

**The states are PackML's, and so are their numbers (M42).** All seventeen, on
PackML's 1-based numbering, verified against the OPC Foundation's published
companion specification (OPC 30050) — `1 Clearing`, `2 Stopped`, … `17 Complete`.
`0` deliberately means *no state*, so a zeroed data block is distinguishable from
a stopped machine. Two consequences for anyone reading the runtime: a held phase
**resumes** into `Execute` through `Unholding` rather than restarting through
`Starting`, and `Stop` and `Clear` are two-step, through `Stopping` and
`Clearing`.

**A `Phase` keys its slots by state name (M42.2).** `Phase.slotsByState` is a map
from registry key to `PhaseSlot`; `slot(key)` reads one, `withSlot(key, s)`
replaces one, and the named accessors (`execute`, `aborting`, `aborted`, …) are
conveniences over `slot`. Every one of the seventeen states can now carry logic,
which is what closes the defect the milestone exists for: a phase resting in
`Aborted` commands what its `aborted` slot says instead of latching whatever
`aborting` left.

**Absent and empty are the same slot, and absent is canonical.** `withSlot` with
an empty `Flat` *removes* the key, and `Phase.apply` drops empty slots. Without
that rule two phases commanding exactly the same things would compare unequal, and
XML — which omits an empty slot on encode — would not round-trip. A `Machine` is
never empty, however few sub-statuses it has: an inner state machine is authored
intent, not an absence.

**One copy of the state table survives, and it is tested.**
`hmicore.PhaseOuterState` restates the seventeen states because `hmi-core` is
cross-built for Scala.js while `core` is JVM-only, so the frontend cannot read
`OuterStateRegistry` at all. `hmi`'s `PhaseOuterStateSpec` is the only place both
are visible, and it asserts they agree on names and order. Add a state to the
registry and that spec fails — which is the difference between a structural copy
and the five accidental ones M42.1 collapsed.

**The JSON reader accepts the pre-v7 shape.** `Codecs`' `Phase` codec is
hand-written for one reason: `slotsByState` has no default, so an unmigrated
project would otherwise open with **every phase silently empty**. It reads
`slotsByState` when present and the seven legacy top-level keys otherwise, the
same tolerance `ioMap` has for `binding`. It always *writes* the current shape —
this is a migration aid, not a second format.

**One walk over a phase's slots, and one rewrite of an `EmRef` (M41.1).**
`ProjectMutations.mapAssignments` is the only place the seven ISA-88 slots are
enumerated, and `mapSlot` the only place `PhaseSlot.Machine`'s sub-statuses are
remembered; `mapEachAssignment` is the element-wise convenience over them. It had
grown three copies by M41 — the EM rename, the state rename and the
phase-parameter unwiring — and one of them was already wrong. Likewise
`rewriteEmRefs` is the only definition of "repoint a reference", and it works on
**paths**: anything matching `X` or `X/…` moves together. Matching ids exactly is
what left `SKID-01/P-01` dangling after a rename from M26 until M41.

**A move reports what it could not carry; it does not refuse (M41).** `moveCm`,
`moveEm` and `moveUnit` return a `MoveResult` — the project plus `MoveNote`s
worded once, through `MoveNote.message`, the way `ValidationError.message` is.
Commands travel only into a destination state of the same name; assignments never
travel; an interlock crossing a unit boundary is reset to `AlwaysTrue`. Any new
move owes its notes, not a new `Left`. Two rules that are easy to get wrong:
control-module tags are unique **per cell**, not per unit, because one globals
block is emitted per cell — so a cross-cell move must check the destination; and
a condition left reading a departed module's tag passes validation silently, so
it must be reported at move time. Rationale: SIGMA DesignNotes.md §5.33.

**An equipment module is either standalone or class-bound, and only `Flatten`
knows the difference (M40).** Since M40 an `EquipmentModule` carries `classRef`
plus its wiring (`tagBindings`, `paramOverrides`, `innerBindings`) exactly as a
`ProcessUnit` does, and a bound one holds **no** inline structure — `Validate`
rejects an EM that is both, because `Flatten.em` would rebuild it from its class
and discard whatever was held inline. Three rules follow:

- **Never read `equipmentModules` without flattening first.** `Flatten.unit` now
  resolves bound EMs inside a *standalone* unit too, so it no longer returns such
  a unit untouched. Anything walking the EM tree — generators, `CmExecutor`,
  `SigmaNamespace`, `IoInventory` — must consume the flattened model.
  `Flatten.needsResolution` is the single definition of "has a class reference",
  at either granularity; a fast path that tests only `unit.classRef` silently
  skips the other half.
- **One resolver.** Both binding paths go through `Flatten.buildEm`; the EM-level
  entry point adapts an EM's own fields into an `EmBinding` at the call site
  rather than storing a second copy. Likewise `ProjectMutations.extractEmClass`
  is the only definition of what promotion puts *into* a class, shared by
  `promoteToClass` and `promoteEmToClass`.
- **A class is harvested, never minted empty.** `addEmClass` has no route: M40.7
  removed `POST /api/project/class/em` and the navigator's `+`, because an empty
  EM class could not be filled by anything (M30.2). Use `promoteEmToClass`, and
  `unbindEm` to go back. Structural EM mutations go through
  `ProjectMutations.updateEm`, which refuses a bound EM; instance-level fields
  (`id`, `role`) stay editable, since they belong to the instance.

`EmClass.innerEmSlots` is resolved as of M40.2. It had been authored, validated,
persisted and displayed since M26 while `Flatten` ignored it, so promoting a unit
with nested EMs dropped them in silence. Rationale: SIGMA DesignNotes.md §5.32.

**A generated phase file is read back through a `PhaseDialect`, not a parser per
backend (M39.5).** ST and the commercial dialects emit the same structure — header,
`CASE … OF`, `N: (* OuterState *)` sections, assignment lines — and differ only in
spelling and, for one, in being wrapped in XML. `PhaseFileParser` owns the single scan
loop; a dialect supplies the four things that vary (header pattern, `CASE`
pattern, assignment pattern, id normalisation) plus an optional `linesOf` for
unwrapping. Three copies of that loop would have been the shape that produced
SIGMA §1.14, §1.15 and §1.16. A new backend owes a dialect, not a parser, named by its
platform's provider (below). `Platforms.dialectFor` picks one by the dialect's `extension`,
among the installed platforms only; an unrecognised extension is refused rather than
guessed at, so the error names the file's type instead of blaming its contents.

**What `generate` offers is a registry, not a list (SIGMA F_0125).** A platform is a provider of
`generators.Platform`: its name, label, description, order, `Generator` and, when its phase
files can be read back, its `PhaseDialect`. Each provider is listed in
`META-INF/services/it.grypho.scala.sigma.generators.Platform`, and `Platforms.installed`
loads them once through `ServiceLoader`; two providers of one name are a packaging error,
refused naming both. The CLI's and the REPL's `generate` and their help texts, `reverse`,
the HMI's `generate` route, its `GET /api/project/platforms` and the toolbar's selector all
read it. Until then the CLI, the HMI and the toolbar each kept a list, and the toolbar's
lacked `scala`; an unknown `--platform` fell back to `st`, and now exits 1. A run's body is
`GenerateRun.run`, which both write paths share; its `GenerateRefused` says whether the
request, the project or the destination refused. ProGuard keeps the providers
(`project/sigma.pro`), since the services file names them.

**AIACE's contract is read through two ports in `core` (SIGMA F_0160 step 5a).** Everything SIGMA
checks or shows of the `CM_AC` contract reads `AcContractPort.current`: its version and major,
the alias grammar, the roles, the code lists and the kinds. `AcContract` and `AcKinds` are its
facades, so a reader names them as before. The entry checksum, which the generated and the
simulated records carry, is `AcEntryChecksum.current`, because its computation sits above
`core`. Each port loads its one provider through `ServiceLoader`, from
`META-INF/services/it.grypho.scala.sigma.core.behavior.AcContractPort` and
`…AcEntryChecksum`; the commercial advanced-control module provides both, with the contract
files. Two providers are a packaging error. With none, the defaults have no contract:
a `CM_AC` validates without its kind or parameters being checked, its aliases need only be
identifiers, a code is any whole number, the record's contract major and checksum are 0, a SCADA export writes no code list,
and the editor takes the kind as free text. Validation does not say so;
`AcContractPort.absence` does, for a project that runs a `CM_AC`: a line in each generate run's
notes (`GenerateResult.notes`, printed by the CLI, returned by the HMI's route) and the HMI's
banner (`acContract.notice`) (SIGMA F_0202). The same notes carry what `ModelNotes.of` finds in the
model: something allowed that probably does not do what was meant, such as a transition out of a
state that advances by itself, or an equipment module whose first state turns an output on. `sigma validate` prints it too, and it refuses nothing; what cannot be
right is a `ValidationError` (F_0091). `AcContractPort.using` and
`AcEntryChecksum.using` run a block under another port; `AcOpenContractSpec` uses them to show
an installation without the contract. A test in an open module has no contract: the
contract's specs live with its provider, and an open spec that checks a
record's checksum installs a stand-in with `AcEntryChecksum.using`.
A file may hold several phases: `PhaseDialect.phases` splits it, and
`PhaseFileParser.parseAll` reads each. An ST file is one phase; a dialect whose file
holds a whole cell gives every phase routine of every unit program, each read back into
the unit whose program holds it, so two units sharing a phase name stay apart (SIGMA F_0130). The
preview then names each row's `<unit>/<phase>`.

**Generated files are written through `GuardedOutput`, never by hand (M39.2).**
Both write paths — the CLI's `generate` and the HMI's
`POST /api/project/generate` — go through it, and neither loops
`Files.writeString` itself. That is deliberate: two independent write loops is
SIGMA §1.14's shape, and a guard added to one and forgotten in the other is exactly
the silent overwrite the guard exists to prevent. The rule it enforces is
narrow — **refuse only when an edit would actually be lost**: the file is in the
manifest, differs from the recorded hash, *and* differs from what is about to be
written. Writing byte-identical content destroys nothing, which is what lets a
reverse-import round trip finish without `--force`. A file the manifest does not
know is overwritten, because every project generated before M39 has an empty
manifest and refusing would teach people to pass `--force` by reflex. A second,
unconditional rule comes first (SIGMA F_0111): every path must resolve strictly inside
the output folder. A generated path is built from model names (cell, controller,
ACA), so a name like `../x` would otherwise write outside it; the run is refused
as `OutsideOutput` before anything is written, `force` notwithstanding, and the
HMI answers 422. The manifest is read through the same check, so a tampered
manifest cannot make `previous` read outside the folder either.

**A parameter has a kind, and a text travels beside the numbers (SIGMA F_0014).** `Parameter.kind`
is `Real`, `Bool` or `Str`. `Real` and `Bool` share every numeric path — a `Bool` is 0/1 with
the range 0..1 — while a `Str`'s start is `initialText` and its runtime value lives in
`ParamValues.texts`, so no `Map[String, Double]` changed type (SIGMA DesignNotes §5.61). Each backend
spells a kind through its own `paramType` / `paramInit`; `ParamVars.emInputs` takes the
parameters a DO or AO command reads (composites' command channels included); `CommandGuards.follows`
is the one shape of a DO following a `Bool`. `PackTagLayout` gives a `Str` no slot, so every
PackTags consumer drops it; `ScadaBlocks` and the OPC parameter nodes list every parameter and
type it by kind. Validation of kinds is `Validate.initialError` (declaration and override),
`wiringProblem` (both wirings), `commandValueErrors` (a command's value against its target, at
any depth) and the threshold check in `conditionParamNamespaceErrors`.

**Every control-module record is spelled through one definition per backend (SIGMA F_0011).** The
ST backend, and a commercial dialect that offers it, lay out primitive modules per instance (a named record and an FB call
each, the default) or batched (`generate --cm-layout batched`, the HMI's `cmLayout=batched`):
one `CM_<T>_Recs` array per type, scanned by one FB instance in a `FOR` loop. Each backend's
`Records` is the only place a record reference is written — the scans, the EM commands (in a
dialect that passes records, the EM call arguments), the condition reads and the SCADA copy all call it; a site that
spells `<id>.` itself is wrong in batched mode, and `CmBatchedLayoutSpec` scans the whole
output for one. Indices live in `cm_layout.txt` beside the code: `CmSlots` keeps a module's
slot, appends a new one and leaves a removed one spare, because a record carries retained
tuning that an index shift would hand to another device (SIGMA DesignNotes §5.62). The batched
loop relies on a CM FB keeping all its state in `rec`; a template that grows a persistent
`VAR` breaks it. A backend lists the layouts it offers in `Generator.cmLayouts`, and
`CmLayout.select` refuses the rest for the CLI and the HMI alike.

**A control-module type says what its channel is; nothing else decides it (SIGMA F_0010).**
`CmType` carries `io` (`Input`, `Output`, `Internal`) and `analog`, and `CmType.scanOrder` is
the one scan order of the three backends and the simulation — inputs, then the internal modules
that read them, then outputs. Glue variables, I/O lists, addresses (`IoInventory.signals`), SCADA
and OPC typing, the HMI's commandable test and whether a scan passes `Tick_1s` (read from the
template's `VAR_INPUT`) all ask these; a `match` over the four original types was how a fifth
type would have been forgotten in forty places. An internal module's input is wired before its FB
call by `CmWiring`, from what its text configuration names (`CmFieldRegistry.textFields`), each
backend spelling only an EM's state and a module's value. Adding a type is
`docs/ControlModules/_HOWTO.md`.

**A hand-written codec drops a new field until someone lists it there (M38.6).**
`SigmaProject`'s JSON `ReadWriter` is hand-written, not `macroRW`, so every field
is enumerated on both sides on purpose — the comment above it explains why
(`sigmaFormatVersion` must always be present; optional fields must serialise as
explicit `null`). The cost is that adding a field to the case class and
forgetting to add it to the codec compiles cleanly and **silently drops the
field on every encode**. `scenarios` was lost this way on its first pass and
caught only by a round-trip assertion in `M38ExitCriterionSpec`. When adding a
field to `SigmaProject`, grep `Codecs.scala` for the `SigmaProject` codec and add
it in both the encode `ujson.Obj` and the decode `json.obj.get(...)` — the
compiler will not do this for you.

**A scenario travels with the project, and reload is offered, never applied
(M38).** `Scenario` is persisted data (format version 5, SIGMA §5.28's rule about
checking a target exists before wiring into it does not apply here — nothing is
generated from a scenario, it only drives the runtime). `SimController.reload`
rebuilds the run from the current project but is never called automatically: a
project mid-keystroke often passes `Validate` while being momentarily
nonsensical, and silently restarting a debugging session on it would destroy the
context P20 exists to protect. The HMI shows a banner and a button instead.

**Which controller a unit runs on, and where its nodes are, is decided once (SIGMA F_0048, SIGMA F_0058).**
`ControllerLayout` (core) assigns every unit — its own controller, its cell's, or the cell
itself — and lays each controller out as the cell its code is generated for;
`generators.ControllerTargets` is how a backend learns which controllers are its own. Every
node path of SIGMA's own address space is `NodePaths` (core): the namespace builds from it and
the HMI reads each unit's root from the hierarchy (`UnitNode.nodePath`) rather than rebuilding
it. The SCADA exports address the SCADA blocks instead since SIGMA F_0066 (below). Runtime names
(`RuntimeTags.unitScope`) stay `<cell>/<unit>/` — internal, and already unique.

**A simulation run is a whole cell (SIGMA F_0047).** `CellRun` (runtime) holds one
`RuntimeValueSource` per phased unit, each under its `<cell>/<unit>/` scope, and is the
`ValueSource` the OPC server and `SimController` see: a scoped name goes to its unit's
source, any other tag is a field signal written to every unit. It owns the only ticker —
never start a unit source's own ticker inside a run, or that unit drifts off the shared
clock. `ScenarioRunner` replays through the same `CellRun`, so a scenario and the
interactive simulation cannot run different engines.

**A condition reads a control module's effective value, in every backend (SIGMA F_0070).** A tag a
primitive module declares is read as that module's `Val_Eff` — inverted, simulated or forced
as the module has made it — or, for an analog input, as its `Val_Act`, the value in engineering
units that the model's thresholds are in; a composite's channel and a tag no module declares as plain
variables, which each backend declares (the latter typed REAL when a threshold compares it,
with its address). `generators.TagReads` is the one classification; each condition compiler
only spells it, through `CondScope.io`. The three compilers once chose their own renderings,
and the specs pinned what each emitted rather than what compiles: ST read a whole record,
Rockwell `.Val_Eff` of a plain BOOL. `ConditionReadsSpec` checks every backend against the
rule.

**What crosses controllers goes through an interface, named by one rule (SIGMA F_0056).** An
`Interface` (core) has one producer, any number of consumers, a protocol, an update period, a
heartbeat and member selections — a unit, a module and everything beneath it, or one signal —
expanded by `Interfaces.members` whenever used, so a module added under a selected one joins.
A consumer reads a received signal as `<SRC>_<tag>`, `<SRC>` being the producer's three-to-five
character ID: `Interfaces.consumerView` rewrites every consumer's conditions to that name, and
both the generators and `CellRun.of` call it, so the PLC and the simulation read the same
variable. `Validate.controllers` accepts a cross-controller read only when an interface brings
it, and `Interfaces.validate` checks the interfaces themselves; both gates run them.

**Mechanisms (SIGMA F_0061).** An interface names its mechanism — PUT/GET, Modbus TCP or OPC UA —
and who initiates it: each consumer reading, or the producer writing. The initiator is the
client or Modbus master, the other end serves. `Mechanisms` (core) is the one capability
table — brand, mechanism, role — and validation refuses every combination it does not
generate: today Logix as Modbus slave or OPC UA client, and PUT/GET off Siemens. Each
backend's emitter (`StInterfaces`, and each commercial dialect's) has the same two
halves around its transport. Modbus moves a backend-neutral **register image**
(`InterfaceLayout`: heartbeat, version, REALs as two words in the interface's word order, then
bools sixteen to a word), each backend packing it explicitly since their byte orders differ;
slices follow the client's limit (Logix 120). OPC UA resolves the namespace **by URI at
runtime** and reads or writes the block as the variable list, node ids spelled by the serving
brand. ST uses CODESYS `ModbusFB` and the PLCopen OPC UA client blocks; a controller that
serves listens once, one `ServerTCP` in its own program over the whole register image, run
before the input programs (SIGMA F_0177) — a Siemens controller instead runs one `MB_SERVER` per
connection on the same port, which Siemens allows, each with its own connection ID (SIGMA F_0175);
Logix's Modbus AOI transactions are stated, not generated. **Each brand's native mechanisms
(SIGMA F_0064)** run between its own controllers: Siemens' `TSEND_C`/`TRCV_C` move the whole block over a connection the
initiator establishes, the passive end accepting on `InterfaceLayout.tcpPort` — one numbering
rule for both ends. A `TCON` connection's ID is local to its CPU and unique on it (SIGMA F_0175): each
`TSEND_C`/`TRCV_C` or Modbus TCP block takes the controller's connection id to the partner, then
the next for each further such block with that partner, by block name; PUT/GET keeps the
partner's id, one S7 connection carrying every `GET` and `PUT`. Generation refuses a controller
whose IDs would collide, naming both uses; Logix makes the block a produced and a consumed tag (no transport code;
the producer's I/O module is stated) or executes the initiator's `MSG` each period (the
MESSAGE tag's configuration stated). A device interface keeps to Modbus TCP, OPC UA and
PUT/GET (`Devices.DeviceProtocols`): the native mechanisms need SIGMA at both ends. Generation fails, naming the controller, on missing
connection data — an IPv4 address, a connection id, a CODESYS device name, a namespace URI.

`InterfaceLayout` (backend-neutral) lays every block out — heartbeat and version DInts, then
reals, then bools bit by bit, a layout checksum as the version — and each emitter writes, per
producer–consumer pair, the block on both ends, an output copy the task runs last and an input
step it runs first: the requests per slice of the payload limit, a watchdog raising
`CommLost`, `VersionMismatch`, and a copy of each member that happens only when the value
changed, so a local write survives. What the generator cannot know is stated as `SIGMA:TODO`;
missing connection data stops generation with the controller named.

**A controller may exchange signals with a device outside the project (SIGMA F_0063).** A
`DeviceInterface` (core) names the controller, the device's end — its ID, address and what
reaching it takes — a direction, a mechanism and the controller's role, and points, each with
its address on the device where the controller is the client. `Devices.resolved` is the one
place a point's kind and address are settled, its default being SIGMA's image without the
header; validation, the backends and the HMI all read it. Generation lays a device interface
out as one more `InterfaceLayout`, its far end a synthetic controller nothing generates, in
**device mode**: no heartbeat or version, members at the points' addresses, Modbus requests
over contiguous runs only, and a PUT/GET mirror reproducing the device's byte offsets with
padding. Each emitter's two halves then gain only the device watchdog — the request's done
bit (or, on Logix, nothing it can read) and an optional heartbeat point — while received
names (`<device ID>_<point>`), condition-only declarations, alarms (`Alarms`), status nodes
(`Devices.statusPoints`) and the simulation's forced names (`Interfaces.cellExchange`) go
through the chokepoints they already had. A received name is declared once per controller, so
`Devices.validate` refuses two things a controller receives that share one under
`collisionKey`, naming both: two points, in two interfaces of one device or as `DRV`'s `A_B` and
`DRV_A`'s `b` (SIGMA F_0180); or a point and a signal from another controller, or two such signals,
as `PL2`'s `X_Y` and device or controller `PL2_X`'s `Y` (SIGMA F_0198). One signal received through
two interfaces is the interfaces' own refusal.

**An interface may be declared on a unit class (SIGMA F_0062).** `UnitClass.interfaces` holds its name
and members in class terms (`ClassMember`: the whole unit, a slot path, a slot tag); each bound
instance's `ProcessUnit.interfaceBindings` holds the wiring — consumers, mechanism, initiator,
word order, timing. `SigmaProject.flattenAll` is the one place they become ordinary interfaces,
`Interfaces.fromClasses` naming each `<iface>_<unit>` and resolving its members through the
instance's `EmBinding`s, so the generators, `CellRun` and the OPC server never see a class.
The two gates read `SigmaProject.allInterfaces`, the same list; `Interfaces.classProblems` and
`bindingProblems`, run by `Validate.classCatalog`, check the declarations themselves, which is
what refuses removing a slot a member names. `Flatten` clears the bindings it consumes, so
flattening twice cannot materialise twice.

**The SCADA reaches each controller at its SCADA blocks (SIGMA F_0066; SIGMA DesignNotes §5.59).** Per unit,
a block the SCADA reads, `<CTRL>_SCADA_<unit>` — module values, enable and auto status, faults,
EM states, the unit's state and mode, parameters — and one it writes, `SCADA_<CTRL>_<unit>` —
parameters, the PackTags requests, each output module's manual commands; per controller,
`<CTRL>_SCADA` with its interface statuses. `ScadaBlocks` (core) is the one definition of them;
`ScadaEmit` (generators) the copies every dialect emits, the written block applied first and a
member only when it changed, the read ones filled last; `ScadaAddresses` (core) where the
SCADA reaches each member — the controller's own server, its namespace by URI, the node id by
brand. The server's endpoint, namespace URI and CODESYS device name are read from the
connection data by `OpcUaServers` (persistence) alone, and `ScadaPoints` (persistence) reads a project into points with both, for these exports and for the interface
blocks (SIGMA F_0189). Generated code refuses what that data leaves out; an export assumes a value and
writes a `SIGMA:TODO`. The SCADA tag exports (commercial) write one tag file and a `connection.txt` per controller from it, every
alarm on a block member; the simulation's server serves the same node ids in the same
namespaces (`opc.ScadaNamespace`), so a SCADA configuration works against both.
Adding a member is an edit to `ScadaBlocks` and to each backend's spelling of its source — never
a second list. The kind prefixes do not keep names apart on their own — module `P1_Auto`'s value and
module `P1`'s `Auto` are both `CM_P1_Auto` — so `Validate.controllers`, in both gates, refuses
two members of one block that share a name under `collisionKey`, naming what each mirrors
(SIGMA F_0179).

**A control module's faults are alarms too (SIGMA F_0068).** `CmFaults` (core) lists, per CM type,
the fault members its template latches and what switches each off; `Alarms` raises one alarm
per fault a module can raise, at `NodePaths.cmFault` — a component of the module's node —
which the simulation's server serves FALSE. Exports write them under `alarms/`, interface
alarms staying under `interfaces/` (`Alarms.byGroup`).

The two statuses are alarms in the SCADA exports: `generators.Alarms` is the one collector,
each SCADA export writes an `interfaces` file in its own form, and every address is
`NodePaths.interfaceStatus`, which the simulation's server also serves (always FALSE). In a
run, `CellRun` copies a same-cell interface at the tick boundary — the producer's value at the
end of tick N is read at N+1 — and a signal from another cell is set by the user under its
received name, as an injection.

**An export is a project artefact, so it goes in `exports/` (M34, M36b.5).**
Generated code, the XML export and the I/O address CSV all write into the
project folder and answer with the path; none of them streams a download. Who
the file is *for* does not change where it belongs — an address list is emailed
to the electrical designer, and it still lives in the project, because a sheet
that cannot be found beside the model cannot be diffed against the next revision
of itself. The shape is uniform: `POST`, optional `{path}` body, default under
`exports/`, `{"path": …}` back, and "save the project first" when there is no
folder yet.

**An I/O address is shape-checked when written and completeness-checked before
generating (M36b.3).** The two halves of `Validate.ioMap` belong at different
moments. A malformed address is always wrong, so `ProjectMutations.setIoAddress`
rejects it at the keystroke that saves it. An *incomplete* map is the normal
state of a project being addressed — tags are bound one at a time — so demanding
completeness on write would make it impossible to save the first address.
Completeness stays where `SigmaProject.validate` and `sigma validate` apply it.
`ProjectMutations.validate` deliberately does **not** run `Validate.ioMap`; that
is the split, not an omission to be tidied away.

**Validate the project, not the cells (M36.6).** `SigmaProject.validate` composes
cell checks, the class catalog and the I/O map. Prefer it to hand-rolling the
pieces: `Validate.ioMap` previously existed, was tested, was documented — and was
called from nowhere, so no project had ever been checked for unbound tags or
orphan addresses. It was also cell-scoped while an `IoMap` is project-scoped, so
had anything called it, every other cell's address would have read as an orphan.
A check nothing calls is indistinguishable from a check that does not exist. Since
SIGMA F_0143 it checks each controller's signals against that controller's map.

**A composite CM is a bare I/O point, and `collect { case PrimitiveCM }` is a
trap (SIGMA §1.14).** Every consumer independently narrowed control modules to
`PrimitiveCM` and so silently dropped the four composite types: a `Command` on a
composite's command tag *validated*, was *declared* as I/O, and was written by
nothing — no error at author time, none at generate time, and a valve that is
declared and never opened. Use `CompositeCm.commandChannel` / `.feedbackChannel`
whenever you walk `controlModules`; each composite is exactly one command channel
plus one feedback channel, each behaving as a primitive of a known type. Unlike a
primitive, a composite has **no UDT instance, no AOI/FB, no interlock and no
config parameters**, so a command on one is a *direct write to the declared
variable* rather than a write into a CM instance — `XV_01_cmd := TRUE;`, never
`XV_01_cmd.Commands_AutoIn := TRUE;`. That is the seam that would change if
composites ever gain their own UDT (SIGMA ToDo §4.4 / §5.21).

The same narrowing had bitten in **six** places, and it is worth knowing the
shape rather than the list: any `collect { case cm: PrimitiveCM => … }` over
`controlModules` is a silent omission unless composites are genuinely irrelevant
there. Three PLC backends and the runtime dropped composite *commands* (SIGMA §1.14);
`SigmaNamespace` and `OpcTagGenerator` omitted composite *channels* from the OPC
address space and tag list (SIGMA §1.15), so a composite was written by the PLC and
invisible to every client. `CompositeCm.channels` returns both channels of a
composite (command first) with the primitive type each behaves as, and is the
single definition — `commandChannel` and `feedbackChannel` are derived from it,
so a new composite type is described in exactly one place.

**Command flows down the EM hierarchy, one level at a time (SIGMA F_0074; SIGMA DesignNotes §5.60).** A
phase commands a unit's top-level EMs; an EM's state commands its own control modules and its
direct children's states (`State.children`, a `DeviceStatus` per child with this EM's parameters
wired into the child's). A child its parent does not name keeps its last state. Validation
refuses a phase naming an inner EM, naming the parent to edit; the simulation expands the phase's
activations down the tree in `runtime.EmHierarchy` and nowhere else; every backend writes the
children in the parent's `CASE` branch — ST a child as a multi-instance its parent calls, a
dialect without instances a program per EM whose state tag the parent's routine writes (SIGMA F_0073). A mutation that moves an EM across levels drops what the rule no
longer allows and reports it, as moves always report. Anything that walks assignments must walk
`State.children` too — a phase's slots are no longer the only place an EM's state is set.

**Walk the EM tree, not `unit.equipmentModules` (SIGMA §1.16).** Equipment modules
nest (M26), and iterating a unit's top level silently skips every inner EM.
`StGenerator` gets this right in six places via its `flattenEmTree`; the OPC
namespace and tag generator did not, so an inner EM's control modules reached
generated ST and no OPC client. **`SigmaProject.flattenAll` does not close this**
— it resolves class-bound *units*, not nested EMs, and the name invites the
opposite assumption. An inner EM is addressed by **slash path** (`arbiter/pump01`,
per `EmRef.id`), and that path is the shared convention: `RuntimeValueSource`
publishes `em/arbiter/pump01/state`, `StGenerator` names files from it, and the
OPC address space nests folders so its browse path spells the same thing. When
you add a consumer that walks equipment modules, walk the tree and keep the
slash path. The PLC backends share one walk, `ParamVars.emTree`, and name a
module's block, program or tag from `PlcIdentifiers.ident` of its path;
`ParamVars.checkEmIdents` refuses two paths that normalise alike (SIGMA F_0073), and
`ParamVars.forCell` two parameters — both under `Validate.collisionKey`, so names that differ
only in case are refused too, since IEC 61131-3 and Logix ignore it (SIGMA F_0178) — and
`PlcIdentifiers.checkIdents` a name that does not normalise to an identifier at all
(SIGMA F_0115). Structured Text's reserved words are its backend's own check,
`StReservedWords`, over the names it writes without a prefix or a suffix (F_0016): when a
change writes another name bare, add it there. A model's name that a block declares for itself too,
such as a parameter called `State`, is refused by `StDeclarations`, which reads the declarations
from the generated text and so needs no list (F_0073). It also refuses a block that uses a global
one of its own variables hides, such as the tag `LT1` in a phase with a parameter `LT1`: when a
change writes a global inside a block, pass its spelling through `StDeclarations.global`, which
marks it for that check (F_0093).

**The model's text reaches generated output through `GeneratedText`, never raw (SIGMA F_0115).**
A description, a role, a state's or a condition's name is the user's text: raw in a
comment it can close the comment and become code, in a CDATA section close it, in a
literal or a CSV, TSV or JSON field break it. `GeneratedText` is the one definition of
each escape (`comment`, `iecString`, `cdata`, `xmlAttr`, `json`, `csv`, `tsv`, `mdCell`).
A new interpolation of model text into a comment, a literal or an export goes through
it; `HostileTextSpec` runs a project whose every free-text field is hostile through
every backend and fails when one leaks.

**A REAL reaches generated code through `GeneratedText.real`, never a format string (SIGMA F_0176).**
It writes `1.0`, `0.25`, `0.0001` in every JVM locale — never a decimal comma, an exponent or
a rounded digit — and refuses a NaN or an infinity, which no dialect can write. Every
dialect reads the same form, so a configuration value, a parameter's starting value, a threshold,
a commanded literal and a `CM_AC` value all go through it.

**A condition references another by name, not by copy (M35).**
`Condition.Ref(name)` points at a catalog entry; the referenced condition is
resolved by the consumer (`Validate`, `ConditionEvaluator`, each backend), never
inlined at authoring time. Before this the HMI stored a structural *copy*, so
editing a condition left every user of it stale and the name — the thing the
operator actually chose — was not stored anywhere. Two consequences to keep in
mind when touching conditions:

- **Resolution needs the catalog.** `ConditionEvaluator.evaluate` takes one, and
  a generator that compiles conditions must thread it through. The parameter is
  defaulted to empty for the many call sites evaluating a self-contained
  condition; a `Ref` reaching one of those throws rather than reading false.
  The default is also the trap: inner-machine guards, the simulation's condition
  view and CM interlocks all took it, so a guard written with a reference never
  fired, until SIGMA F_0043. Anything evaluating a *unit's* condition passes the unit's
  catalog. The generators take a `CondScope` instead — the catalog *and* how a
  parameter name reads at that call site (SIGMA F_0004) — required, never defaulted, so
  no compiler call can carry one and forget the other.
- **Cycles are the one new failure mode.** `Validate` rejects them (they are
  reachable from the HMI in two clicks), and the evaluator carries a visiting set
  so a cycle that slipped through is a diagnosable throw rather than a
  `StackOverflowError`. The generators compile one to `FALSE` with a `SIGMA:TODO`
  comment, as an unresolved reference: a permit that cannot be computed denies.
  `PermitExpr.compile` is the one condition compiler of every backend and its
  I/O list (SIGMA F_0126); a backend supplies only its spellings.
- **A temporal condition reads its unit's clock (SIGMA F_0132).** `Clock`, `SquareWave`
  and `PeriodicPulse` are compiled against `CondScope.clock`: the unit's
  milliseconds since the run started or its last hand-off, and the previous scan's
  value, as `ConditionEvaluator` reads `_elapsedMs`. `PermitExpr.Temporal` is the
  one place of the names, the formulas (`MOD`, never `/`, which Logix rounds) and
  their Scala twin `holds`, which `TemporalRuntimeAgreementSpec` checks against the
  simulation tick by tick. Only a unit whose catalog uses one gets a clock; a scope
  without one denies, with a `SIGMA:TODO` comment.

**The DSL must be able to express the whole model (M35.6, `DslReachSpec`).** The
DSL is the advertised authoring surface, and it had silently fallen eighteen
milestones behind: `machineSlot` built a `PhaseSlot.Machine` that no builder
accepted, and there was no way to write phase timers, inner EMs, any class-model
type, or the `SigmaProject` envelope. Nothing asserted the DSL's *reach*, so
nothing noticed. `DslReachSpec` now builds every construct; add to it when you
add to the model.

**The Scala export is a scaffold, not a source of truth.** `generate --platform
scala` emits DSL source meant to be read, edited and grown — but SIGMA never
reads it back, and regenerating overwrites it. Nothing should be hand-edited in
an export and expected to survive. Two properties are enforced rather than
assumed: the emitted file is **checked in** under `examples/src/test/scala/sigma/
generated/`, so `sbt test` compiles it (a generator emitting plausible but
uncompilable source is the failure a golden-file comparison cannot see), and
`M35ExitCriterionSpec` regenerates and compares, so a stale file is a test
failure rather than rot. After changing `ScalaDslGenerator`, run
`sbt regenScalaExport`. The export is also the one backend that must **not**
receive a flattened project — see `Generator.wantsFlattened`.

**The round trip is only as good as `M35Fixture` (SIGMA F_0071).** The export once wrote the
cells, classes, platform and I/O map and nothing else, and the round trip passed because the
fixture had nothing else either: controllers, interfaces, a class's interfaces and wiring,
scenarios and modes were all lost. It happened again one level down (SIGMA F_0077): the envelope was
covered, but a phase's parameters, a class-bound EM in a standalone unit, an `EmBinding`'s
inner bindings, `IoMap.unchecked` and the device interfaces were not, and each was dropped.
**"Every field" means every field of every model type**, not of `SigmaProject` alone: when a
field is added anywhere in the model, add it to the DSL (a builder, or at least an export of
its type), to the export and to the fixture together, or the spec proves nothing about it.

---

## 8 Workflow

### Records

The code cites its design decisions and work items by their identifiers in SIGMA, the
project this repository is derived from: `SIGMA F_####`, `SIGMA D_####`, `SIGMA DesignNotes §x`.
Those records are SIGMA's; this repository keeps its own.

### Commit messages

```
<type> - <ID> - <title>

<one-paragraph summary>

<file path>

 - <what changed in that file, and why>
```

`<type>` is `Bug Fix`, `Minor Enhancement`, `Major Enhancement`, `New Feature`,
`Optimization`. `<ID>` is the entry's identifier when the work came from the list
(`SIGMA F_0042`), blank otherwise — never the position, which changes when the list is
re-ordered. `<title>` states what is now true. The message is left in the chat: the
IDE's tools cannot fill the commit window without committing.

Test files are listed **without** a details block; pure documentation files and
IDE boilerplate are omitted entirely. The per-file details are where the
*reasoning* goes — the decision, the alternative rejected, the constraint that
shaped it. A commit message that only restates the diff is a worse version of the
diff.

### Before you push

```sh
sbt checks testAll          # or, on Windows: .\scripts\sbt.ps1 checks testAll
```

If you touched only JVM code, `sbt test` is enough. CI runs all three layers
(§3), so this is about getting the answer before review rather than about
covering a gap.

---

## 9 Gotchas specific to this repository

**Windows / PowerShell encoding.** The sources and the `.md` files are full of
UTF-8 (em-dashes, `§`, box-drawing). PowerShell's `Get-Content` / `Set-Content`
round-trip **will corrupt them** — `Set-Content -Encoding utf8` also adds a BOM,
which breaks a Scala file's `package` clause in a way the error message does not
explain. Edit files with your editor or IDE. If you must script an edit, use
`[System.IO.File]::ReadAllText` / `WriteAllText` with
`UTF8Encoding($false)`, and check afterwards.

**`build.sbt` is Scala 2.12, not 3.** sbt 1.x builds are compiled with Scala
2.12, so significant indentation, `enum`, and other Scala 3 syntax are parse
errors there. Use braces.

**The frontend has no formatter.** Style there is review-only, so match the
surrounding file closely.

**`sbt test` needs Node on the PATH** (§2) — not jsdom, just Node. Easy to
misdiagnose because the failing task, `loadedTestFrameworks`, is never something
you asked for.

**Stale sbt server on Windows.** Occasionally sbt fails at startup with
`Could not create lock for \\.\pipe\sbt-load…`. It is transient; re-run.

---

## 10 Where to look when you are stuck

| Question | Look at |
|----------|---------|
| What does this ISA-88 term mean? | `docs/thesaurus.md` |
| How do I build a project with the DSL? | [Tutorial](tutorial.md) |
| What is the API / CLI syntax? | [Cheat sheet](cheatsheet.md) |
| How is the documentation site built? | `docs/README.md` in the repository |
| Why is it built this way? | `SIGMA DesignNotes.md` §5 |
| How do I deploy generated code? | [OpenPLC](runbooks/openplc-runbook.md), [CODESYS](runbooks/codesys-runbook.md) runbooks |

When the answer is not written down, that is a gap — write it down once you find out.
