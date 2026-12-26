package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.testkit.PlatformsFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.net.URLClassLoader

/** A second provider of `st`: what a packaging error looks like. */
final class DuplicateStPlatform extends Platform("st", "ST again", "a second st", 5, StGenerator)

/** SIGMA F_0125: the generation registry. The providers META-INF/services lists, in their order, no two
  * of one name, and the phase dialects they read back. */
class PlatformsSpec extends AnyFunSpec with Matchers:

  describe("the installed platforms"):

    it("give each its label, description and backend"):
      installed.named("scala").map(p => (p.label, p.generator)) shouldBe Right(("Scala DSL", ScalaDslGenerator))
      installed.all.foreach(p => withClue(p.name) { p.description should not be empty })

    it("refuse an unknown name, listing the ones there are"):
      installed.named("mqtt") shouldBe Left(s"unknown platform 'mqtt' (expected one of ${installed.names.mkString(", ")})")

    it("tell a folder's phase files from the rest"):
      installed.isPhaseFile("phase_fill.st")  shouldBe true
      installed.isPhaseFile("globals.st")     shouldBe false
      installed.isPhaseFile("notes.txt")      shouldBe false

  describe("Platforms.of"):

    it("refuses two providers of one name, naming both"):
      val refused = Platforms.of(Vector(StPlatform(), DuplicateStPlatform()))
      refused.isLeft shouldBe true
      refused.left.foreach { err =>
        err should include("platform 'st'")
        err should include(classOf[StPlatform].getName)
        err should include(classOf[DuplicateStPlatform].getName)
      }

  describe("Platforms.load"):

    it("refuses a second provider of a name, a packaging error"):
      withServices(classOf[DuplicateStPlatform].getName) { loader =>
        Platforms.load(loader).left.map(_.contains(classOf[DuplicateStPlatform].getName)) shouldBe Left(true)
      }

    it("refuses a class path with no provider at all"):
      val bare = URLClassLoader(Array.empty[java.net.URL], ClassLoader.getPlatformClassLoader)
      try Platforms.load(bare).isLeft shouldBe true
      finally bare.close()
