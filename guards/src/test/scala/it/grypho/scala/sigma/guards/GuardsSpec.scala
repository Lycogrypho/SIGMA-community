package it.grypho.scala.sigma.guards

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.Files

/** SIGMA F_0088 — the entry point's dispatch, which only `published-set` exercised before. */
class GuardsSpec extends AnyFunSpec with Matchers:

  it("answers the usage for no arguments, an unknown guard and a wrong arity"):
    for args <- List(Nil, List("no-such-guard"), List("ui-literals", "check"), List("source-rules", "extra")) do
      Guards.run(args) match
        case Left(msg) => msg should startWith("usage: guards")
        case Right(ok) => fail(s"$args answered $ok")

  it("names every subcommand in its usage"):
    val usage = Guards.run(Nil).swap.getOrElse("")
    for g <- List("ui-literals check", "ui-literals snapshot", "dependency-pins", "source-rules",
                  "doc-warnings", "doc-links", "action-pins", "pages-paths", "published-set", "release-notes") do
      usage should include(s"guards $g")

  it("fails dependency-pins on a module list that names no artifact of the organization (SIGMA F_0156)"):
    val modules = Files.createTempFile("modules", ".txt")
    Files.writeString(modules, "org.eclipse.milo:milo-sdk-server:1.0.0\n")
    Guards.run(List("dependency-pins", modules.toString, "io.netty", "4.1.137.Final")).isLeft shouldBe true

  it("refuses a UI-literal check without a baseline, naming the command that makes one"):
    val js = Files.createTempFile("bundle", ".js")
    Files.writeString(js, "var a = \"x\";")
    val missing = js.resolveSibling("no-baseline-here.txt")
    Guards.run(List("ui-literals", "check", js.toString, missing.toString)).swap.getOrElse("") should
      include("uiLiteralSnapshot")
