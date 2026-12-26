package it.grypho.scala.sigma.guards

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.Files

/** SIGMA D_0081: every action a workflow uses is pinned by commit, its tag beside it. */
class ActionPinsSpec extends AnyFunSpec with Matchers:

  private val sha = "3d3c42e5aac5ba805825da76410c181273ba90b1"

  private def check(lines: String*) = ActionPins.violations("ci.yml", lines.mkString("\n"))

  describe("ActionPins.violations"):

    it("accepts an action pinned by commit with its tag in a comment"):
      check(s"    - uses: actions/checkout@$sha  # v7.0.1") shouldBe empty
      check(s"      uses: sbt/setup-sbt@$sha  # v1.5.7") shouldBe empty

    it("accepts an action in a sub-directory of its repository"):
      check(s"      uses: github/codeql-action/init@$sha  # v3.28.0") shouldBe empty

    it("reports an action pinned by tag, with the file and line"):
      check("steps:", "    - uses: actions/checkout@v4") shouldBe
        Vector("ci.yml:2: actions/checkout@v4")

    it("reports a commit pin without its tag"):
      check(s"      uses: scalacenter/sbt-dependency-submission@$sha") should have size 1

    it("reports a short or upper-case SHA"):
      check("      uses: actions/checkout@3d3c42e  # v7.0.1") should have size 1
      check(s"      uses: actions/checkout@${sha.toUpperCase}  # v7.0.1") should have size 1

    it("ignores local actions, docker images and commented-out lines"):
      check(
        "      uses: ./.github/actions/setup",
        "      uses: docker://alpine:3.20",
        "#      uses: actions/checkout@v4"
      ) shouldBe empty

  describe("ActionPins.check"):

    it("reads every .yml and .yaml workflow, and names each violation"):
      val root = Files.createTempDirectory("action-pins")
      val wf   = Files.createDirectories(root.resolve(".github/workflows"))
      Files.writeString(wf.resolve("a.yml"), s"    - uses: actions/checkout@$sha  # v7.0.1\n")
      Files.writeString(wf.resolve("b.yaml"), "    - uses: actions/setup-java@v4\n")
      ActionPins.check(root) match
        case Left(report) =>
          report should include("b.yaml:1: actions/setup-java@v4")
          report should not include "a.yml"
        case Right(ok) => fail(s"expected a violation, got: $ok")

    it("passes when every action is pinned, saying how many workflows it read"):
      val root = Files.createTempDirectory("action-pins")
      val wf   = Files.createDirectories(root.resolve(".github/workflows"))
      Files.writeString(wf.resolve("a.yml"), s"    - uses: actions/checkout@$sha  # v7.0.1\n")
      ActionPins.check(root) shouldBe Right("checkActionPins: every action of 1 workflow(s) is pinned by commit, its tag beside it")

    // A guard that finds nothing to check must not report success (SIGMA CLAUDE.md §5).
    it("fails when there is no workflow to read"):
      ActionPins.check(Files.createTempDirectory("action-pins")) shouldBe a[Left[?, ?]]
