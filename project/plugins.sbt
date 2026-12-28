// sbt-scalafmt and sbt-scalafix removed (SIGMA D_0036, 2026-10-03): neither had a
// configuration file, so neither could run, and nothing invoked them — two
// plugins that read as coverage and provided none. The rule scalafix would have
// enforced (no Option.get / null, METHODOLOGY §12.5) is `checkSourceRules`, a
// tested guard in guards/. Reintroduce scalafmt only together with a
// `.scalafmt.conf` and a decision to reformat the tree, which no file has had.
addSbtPlugin("org.scalameta"    % "sbt-mdoc"                  % "2.9.2")
// One Scaladoc over every library module: the site's /api (SIGMA D_0040, METHODOLOGY §13.6).
addSbtPlugin("com.github.sbt"   % "sbt-unidoc"                % "0.6.1")
addSbtPlugin("com.eed3si9n"     % "sbt-buildinfo"             % "0.13.2")
// The version comes from git tags, never from build.sbt (SIGMA F_0018, METHODOLOGY §12.1).
addSbtPlugin("com.github.sbt"   % "sbt-dynver"                % "5.2.0")
// Publishing to Maven Central (D_0005): signs and uploads through sbt's own Central support, and
// reads its whole configuration from release.yml's environment, so no credential is written here.
addSbtPlugin("com.github.sbt"   % "sbt-ci-release"            % "1.12.1")
// sbt-ci-release's sbt-pgp resolves BouncyCastle 1.78.1, which has security advisories; 1.87 has
// none. Build-time only. Drop the override once sbt-pgp depends on 1.84 or later.
dependencyOverrides ++= Seq(
  "org.bouncycastle" % "bcpg-jdk18on"   % "1.87",
  "org.bouncycastle" % "bcprov-jdk18on" % "1.87"
)
// Binary compatibility of the library modules against the previous release (SIGMA F_0019).
addSbtPlugin("com.typesafe"     % "sbt-mima-plugin"           % "1.2.1")
addSbtPlugin("com.eed3si9n"     % "sbt-assembly"              % "2.5.0")
addSbtPlugin("org.scala-js"     % "sbt-scalajs"               % "1.22.0")
// jsdom-backed JS environment for the hmi-frontend render tests (SIGMA §2.13b).
// Resolved from Maven Central; the jsdom package itself comes from npm and is
// NOT required to build SIGMA — see `jsdomAvailable` in build.sbt.
libraryDependencies += "org.scala-js" %% "scalajs-env-jsdom-nodejs" % "1.1.1"
addSbtPlugin("org.portable-scala" % "sbt-scalajs-crossproject" % "1.4.0")
// sbt-wartremover removed: no release for Scala 3.8.x as of 2026-07
