package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.testkit.ClassEquivalenceFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M18.6.3 — a class-based project produces generator output identical to its
  * manually-flattened standalone equivalent after [[SigmaProject.flattenAll]].
  */
class ClassEquivalenceSpec extends AnyFunSpec with Matchers:

  // ── Tests ─────────────────────────────────────────────────────────────────

  describe("Generator equivalence: class-based vs standalone (M18.6.3)"):

    it("flattenAll succeeds on the class-based project"):
      classProject.flattenAll shouldBe a [Right[?, ?]]

    it("ST generator: class-based (flattened) output equals standalone output"):
      StGenerator.generate(flattened) shouldBe StGenerator.generate(standaloneProject)

    it("OPC tag generator: class-based (flattened) output equals standalone output"):
      OpcTagGenerator.generate(flattened) shouldBe OpcTagGenerator.generate(standaloneProject)
