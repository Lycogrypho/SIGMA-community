package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*

/** The CM_AI vertical slice's shared tags and its second analog input. Shared by `CmAiSliceSpec`
  * and the other backends' specs (SIGMA F_0161 step 7b). */
object CmAiSliceFixture:

  // ── Shared tags ───────────────────────────────────────────────────────────

  val pt1 = Tag("PT-01-01-01")
  val pt2 = Tag("PT-01-01-02")

  val aiCm2 = PrimitiveCM(CmType.AI, pt2, "Discharge Pressure")
