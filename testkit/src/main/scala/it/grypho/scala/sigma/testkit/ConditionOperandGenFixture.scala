package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import it.grypho.scala.sigma.generators.*

/** SIGMA F_0101 — the guard `ConditionOperandGenSpec` and the other backends' specs put on the interface fixture's
  * pump, and the helper reading one controller's logic (SIGMA F_0161 step 7b). */
object ConditionOperandGenFixture:

  /** PLC-2's pump runs while the tank is full, its own diagnostic fault is clear and the tank's
    * link stands. */
  def guarded(p: SigmaProject): SigmaProject =
    val full = Condition.And(Condition.Status(Tag("LS-01")), Condition.Negate(Condition.Or(
      Condition.CmFault(Tag("P-02"), "Fault_AlmDiag"), Condition.CommLost("Tank"))))
    p.copy(cells = p.cells.map(c => c.copy(units = c.units.map(u =>
      if u.id == "U-02" then u.copy(conditions = ConditionCatalog(Map("full" -> full))) else u))))

  def logic(files: Vector[GeneratedFile], prefix: String): String =
    files.filter(_.path.startsWith(prefix)).map(_.content).mkString("\n")
