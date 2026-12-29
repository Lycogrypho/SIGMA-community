package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.{Files, Path}

/** F_0054 — whether a path stays under a folder. A linked folder is covered where links can be made on
  * every platform: `GuardedOutputSpec` and `ConfinedPathsSpec`. */
class RealPathSpec extends AnyFunSpec with Matchers:

  private val dir = Files.createTempDirectory("sigma-realpath")

  it("is under a folder when it is that folder or below it, existing or not"):
    RealPath.isUnder(dir, dir) shouldBe true
    RealPath.isUnder(dir.resolve("a").resolve("b.json"), dir) shouldBe true
    RealPath.isUnder(dir.resolve("a").resolve("..").resolve("b"), dir) shouldBe true

  it("is not under a folder whose name only starts the same, nor above it"):
    RealPath.isUnder(dir.resolveSibling(dir.getFileName.toString + "2"), dir) shouldBe false
    RealPath.isUnder(dir.resolve("..").resolve("x"), dir) shouldBe false
    RealPath.isUnder(dir.getParent, dir) shouldBe false

  it("keeps the part that does not exist"):
    RealPath.of(dir.resolve("new").resolve("x.json")) shouldBe dir.toRealPath().resolve("new").resolve("x.json")

  it("takes a relative path from the working directory"):
    RealPath.isUnder(Path.of("x"), Path.of("").toAbsolutePath) shouldBe true
