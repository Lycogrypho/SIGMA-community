package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0123 — a logarithmic scale gives its low end for a value of 0 or less, which has no logarithm: an output
  * that nothing commands is at 0.0, and an input's raw value can be. So it does when the range starts at 0 or
  * less, as the default does. */
class LogScalingSpec extends AnyFunSpec with Matchers:

  for (module, min, low) <- Seq(("AO", "Config_Min", "Config_MinOut"), ("AI", "Config_MinRaw", "Config_MinAct")) do
    it(s"CM_$module takes no logarithm of 0 or less"):
      val template = CmTemplates.load(module)
      val guard    = (raw"ELSIF \(rec\.Val_Eff <= 0\.0\) OR \(rec\.$min <= 0\.0\) THEN\s+\(\*[^*]*\*\)\s+rec\.Val_Act := rec\.$low;\s+" +
        raw"ELSE\s+rec\.Val_Act := rec\.$low \+\s+\(\(LN\(rec\.Val_Eff\) - LN\(rec\.$min\)\)").r
      guard.findAllIn(template).size shouldBe 1
      raw"LN\(rec\.Val_Eff\)".r.findAllIn(template).size shouldBe 1
