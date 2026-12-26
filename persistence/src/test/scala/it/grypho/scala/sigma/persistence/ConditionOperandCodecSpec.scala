package it.grypho.scala.sigma.persistence

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0101 — a fault and a lost link as conditions survive both formats, nested as well as
  * at the top of an entry, and a version-20 file migrates by its stamp alone. */
class ConditionOperandCodecSpec extends AnyFunSpec with Matchers:

  private val conds = ConditionCatalog(Map(
    "hot"  -> Condition.CmFault(Tag("TT-01"), "Fault_AlmHH"),
    "lost" -> Condition.CommLost("Feed"),
    "trip" -> Condition.Or(Condition.CmFault(Tag("TT-01"), "Fault_AlmH"), Condition.Negate(Condition.CommLost("Feed")))
  ), Vector("hot", "lost", "trip"))
  private val project = SigmaProject(cells = Vector(ProcessCell("A", "a", Vector(
    ProcessUnit("U-01", "u", conds, Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty))))))

  private def catalogOf(p: SigmaProject) = p.cells.head.units.head.conditions.byName

  it("round-trips through JSON"):
    SigmaProject.decode(SigmaProject.encode(project)).map(catalogOf) shouldBe Right(conds.byName)

  it("round-trips through XML"):
    XmlCodecs.decodeXml(XmlCodecs.encodeXml(project)).map(catalogOf) shouldBe Right(conds.byName)

  it("migrates a version-20 file by its stamp"):
    val stamp = "\"sigmaFormatVersion\"\\s*:\\s*"
    val v20   = SigmaProject.encode(project).replaceFirst(stamp + "\\d+", "\"sigmaFormatVersion\": 20")
    v20 should include("\"sigmaFormatVersion\": 20")
    Migration.migrateJson(v20).map(s => (stamp + SigmaProject.CurrentFormatVersion).r.findFirstIn(s).isDefined) shouldBe Right(true)
    Migration.migrateJson(v20).flatMap(SigmaProject.decode).map(catalogOf) shouldBe Right(conds.byName)
