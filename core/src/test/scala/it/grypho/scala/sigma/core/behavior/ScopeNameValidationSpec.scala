package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0030 - `<cell>/<unit>/` is the prefix a unit's nodes and runtime names are routed by, so neither
  * name may hold a `/`: unit `B` answered for unit `B/C`, and its Start went to `B`. */
class ScopeNameValidationSpec extends AnyFunSpec with Matchers:

  private def messages(cell: String, units: String*): List[String] =
    val built = units.toVector.map(id =>
      ProcessUnit(id, id, ConditionCatalog(Map.empty), Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty)))
    Validate.processCell(ProcessCell(cell, "c", built)).left.getOrElse(Nil).map(_.message)

  it("refuses a unit id with a '/', naming it and its cell"):
    messages("Plant", "B", "B/C") shouldBe List("cell 'Plant' / unit id 'B/C' must not contain '/'")

  it("refuses a cell name with a '/'"):
    messages("Plant/A", "B") shouldBe List("cell name 'Plant/A' must not contain '/'")

  it("keeps every scope of an accepted cell from starting another's"):
    messages("Plant", "B", "B-C", "B1") shouldBe empty
    val scopes = Vector("B", "B-C", "B1").map(RuntimeTags.unitScope("Plant", _))
    for a <- scopes; b <- scopes if a != b do a.startsWith(b) shouldBe false
