package it.grypho.scala.sigma.guards

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class DependencyPinsSpec extends AnyFunSpec with Matchers:

  private val modules = Seq(
    "io.netty:netty-codec:4.1.137.Final",
    "io.netty:netty-buffer:4.1.121.Final",     // the miss SIGMA §2.11 is about
    "org.eclipse.milo:milo-sdk-server:1.0.0",
    "io.netty:netty-buffer:4.1.121.Final"      // duplicates collapse
  )

  describe("DependencyPins.drift"):

    it("reports each module of the organization at another revision, once"):
      DependencyPins.drift(modules, "io.netty", "4.1.137.Final") shouldBe
        Vector("io.netty:netty-buffer:4.1.121.Final")

    it("ignores other organizations and malformed lines"):
      DependencyPins.drift(Seq("org.x:y:1", "garbage", ""), "io.netty", "4.1.137.Final") shouldBe empty

    it("is empty when everything is pinned"):
      DependencyPins.drift(modules.filterNot(_.contains("121")), "io.netty", "4.1.137.Final") shouldBe empty

  describe("DependencyPins.check"):

    // SIGMA F_0156: a check that read nothing has proved nothing.
    it("fails a module list with no artifact of the organization"):
      DependencyPins.check(Seq("org.eclipse.milo:milo-sdk-server:1.0.0"), "io.netty", "4.1.137.Final")
        .swap.getOrElse("") should include("nothing was checked")
      DependencyPins.check(Nil, "io.netty", "4.1.137.Final").isLeft shouldBe true

    it("fails on drift and passes when every artifact is pinned, counting them"):
      DependencyPins.check(modules, "io.netty", "4.1.137.Final").swap.getOrElse("") should include("pin drift")
      DependencyPins.check(modules.filterNot(_.contains("121")), "io.netty", "4.1.137.Final") shouldBe
        Right("checkDependencyPins: all 1 io.netty artifact(s) resolved to 4.1.137.Final")
