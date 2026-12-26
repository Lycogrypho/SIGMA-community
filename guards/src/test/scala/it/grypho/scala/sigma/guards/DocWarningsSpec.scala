package it.grypho.scala.sigma.guards

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.{Files, Path}

class DocWarningsSpec extends AnyFunSpec with Matchers:

  // The shape sbt persists: a header with path:line:col, a gutter of source,
  // then the message behind a `|`. Taken from a real hmi-core log.
  private val sample =
    """[warn] Option -classpath was updated
      |[warn] -- Warning: hmi-core\src\main\scala\Requests.scala:43:11
      |[warn] 43 |case class AddEmRequest(cell: String, unit: String,
      |[warn]    |           ^
      |[warn]    |           Couldn't resolve a member for the given link query: EmClass
      |[warn] -- Warning: core\src\main\scala\ConditionExpr.scala:54:7
      |[warn]    |Variable $MinLevel undefined in comment for object ConditionExpr.
      |[warn] two warnings found
      |""".stripMargin

  describe("DocWarnings.warnings"):

    it("pairs each site with Scaladoc's message, in forward slashes"):
      DocWarnings.warnings(sample) shouldBe Vector(
        DocWarnings.Warning("hmi-core/src/main/scala/Requests.scala:43",
          "Couldn't resolve a member for the given link query: EmClass"),
        DocWarnings.Warning("core/src/main/scala/ConditionExpr.scala:54",
          "Variable $MinLevel undefined in comment for object ConditionExpr."))

    it("does not count the summary or sbt's own [warn] lines"):
      DocWarnings.warnings("[warn] Option -classpath was updated\n[warn] one warning found\n") shouldBe empty

    // A cross-built module's two halves log the same shared source twice.
    it("reports a warning logged twice once"):
      DocWarnings.warnings(sample + sample) should have size 2

  describe("DocWarnings.check"):

    def withRoot[A](body: Path => A): A =
      val root = Files.createTempDirectory("sigma-docwarn-")
      try body(root)
      finally Files.walk(root).sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete(_))

    def log(root: Path, module: String, text: String): Unit =
      val p = root.resolve(module).resolve("target/streams/compile/doc/_global/streams/out")
      Files.createDirectories(p.getParent)
      Files.writeString(p, text)

    it("fails when there is no log at all, rather than passing on nothing"):
      withRoot(root => DocWarnings.check(root).isLeft shouldBe true)

    it("passes on clean logs, cross-built halves included"):
      withRoot { root =>
        log(root, "core", "[info] Main Scala API documentation successful.\n")
        log(root, "hmi-core/.js", "[info] Main Scala API documentation successful.\n")
        DocWarnings.check(root) shouldBe Right("checkDocWarnings: Scaladoc is warning-free across 2 module log(s)")
      }

    it("fails and names every warning"):
      withRoot { root =>
        log(root, "hmi-core/.jvm", sample)
        DocWarnings.check(root) match
          case Left(report) =>
            report should include("2 Scaladoc warning(s)")
            report should include("Requests.scala:43")
          case Right(ok) => fail(s"expected a failure, got: $ok")
      }
