package it.grypho.scala.sigma.hmi

import it.grypho.scala.sigma.core.behavior.ConditionRef
import it.grypho.scala.sigma.hmicore.Sentinels
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** The two condition sentinels are named in two places, and nothing else checks
  * they agree (M32.3).
  *
  * `core.behavior.ConditionRef` owns them; `hmicore.Sentinels` mirrors them,
  * because `hmi-core` cross-compiles to Scala.js and cannot depend on `core`, and
  * the browser has to be able to *author* a guard whose value is the sentinel.
  * They travel as plain strings inside `TransitionNode.condition`, so a
  * divergence would not fail to compile anywhere: the HMI would write
  * `__always_true__` against a core that had renamed it, the guard would resolve
  * to no catalog entry, and the arc would be silently dead — the SIGMA §1.9 defect
  * returning by a different route.
  *
  * The same hazard as the two `LayoutSidecar` types (SIGMA §5.24), and worth the same
  * kind of pin.
  */
class SentinelNamesSpec extends AnyFunSpec with Matchers:

  describe("the wire mirror of ConditionRef's sentinels"):

    it("agrees with core on AlwaysTrue"):
      Sentinels.AlwaysTrue shouldBe ConditionRef.AlwaysTrue.name

    it("agrees with core on AlwaysFalse"):
      Sentinels.AlwaysFalse shouldBe ConditionRef.AlwaysFalse.name

    it("covers every sentinel core defines"):
      // A third sentinel added to core without a mirror here would leave the HMI
      // unable to author it — exactly the gap M32.3 closed for AlwaysTrue.
      val mirrored = Set(Sentinels.AlwaysTrue, Sentinels.AlwaysFalse)
      ConditionRef.sentinels.map(_.name) shouldBe mirrored

    it("gives each sentinel a display label, and ordinary names none"):
      Sentinels.label(Sentinels.AlwaysTrue)  shouldBe Some("always")
      Sentinels.label(Sentinels.AlwaysFalse) shouldBe Some("never")
      Sentinels.label("levelHigh")           shouldBe None
