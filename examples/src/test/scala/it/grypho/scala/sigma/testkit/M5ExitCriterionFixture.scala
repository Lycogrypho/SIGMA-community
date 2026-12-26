package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.examples.*
import it.grypho.scala.sigma.persistence.SigmaProject

/** M5 exit criterion — the reference tank project every backend's half generates from. Shared by
  * `M5ExitCriterionSpec` and the other backends' specs (SIGMA F_0161 step 7c). */
object M5ExitCriterionFixture:

  val project = SigmaProject(cells = Vector(ReferenceProjectExtended.tank))
