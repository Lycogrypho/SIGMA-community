package it.grypho.scala.sigma.guards

/** Transitive pins that `dependencyOverrides` failed to reach (SIGMA §2.11).
  *
  * `dependencyOverrides` is silent when it misses: a Milo upgrade that brings in
  * a netty artifact absent from the pin list would ship at Milo's version with no
  * warning. The build writes the resolved `cli` classpath as `org:name:rev`
  * lines; this reports every module of the pinned organization at another
  * revision. Moved out of `build.sbt` by SIGMA F_0020.
  */
object DependencyPins:

  /** Modules of `organization` not at `expected`, as `org:name:rev`, sorted. */
  def drift(modules: Seq[String], organization: String, expected: String): Vector[String] =
    modules.flatMap { line =>
      line.trim.split(':') match
        case Array(org, _, rev) if org == organization && rev != expected => Some(line.trim)
        case _                                                           => None
    }.distinct.sorted.toVector

  /** The guard's answer. `Left` on drift, and also on a module list naming no
    * artifact of `organization`: a check that read nothing has proved nothing
    * (SIGMA F_0156), and an empty or truncated list would otherwise pass. */
  def check(modules: Seq[String], organization: String, expected: String): Either[String, String] =
    val pinned = modules.map(_.trim).filter(_.split(':') match
      case Array(org, _, _) => org == organization
      case _                => false
    ).distinct
    val drifted = drift(modules, organization, expected)
    if pinned.isEmpty then
      Left(s"checkDependencyPins: no $organization artifact in the module list, so nothing was checked")
    else if drifted.nonEmpty then Left(report(drifted, expected))
    else Right(s"checkDependencyPins: all ${pinned.size} $organization artifact(s) resolved to $expected")

  def report(drifted: Seq[String], expected: String): String =
    s"checkDependencyPins: pin drift — expected $expected, found:\n  ${drifted.mkString("\n  ")}\n" +
      "Add the missing artifact to `ThisBuild / dependencyOverrides` in build.sbt."
