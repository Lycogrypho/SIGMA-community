package it.grypho.scala.sigma.runtime

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*

import java.util.UUID

/** SIGMA F_0096 step 4 (DECISION A): in a run, an AO handed to a `CM_AC`'s output takes the output's
  * applied value while the controller's record says it is active, and its command's `otherwise`
  * while not, as the generated EM block does. */
class AcCommandRunSpec extends AnyFunSpec with Matchers:

  private val ac = AcConfig(AcId(UUID.fromString("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57")), "mpc", "edge-1",
    outputs = Vector(AcOutput("P0", CmRef(Tag("P-00"))), AcOutput("P1", CmRef(Tag("P-01")))))

  private def unit(otherwise: CommandValue.Fixed): ProcessUnit =
    val em = EquipmentModule("EM-01", "skid", Vector(Parameter("fallback", "%", 0, 100)), Vector(
      PrimitiveCM(CmType.AO, Tag("P-01"), "pump"), PrimitiveCM(CmType.AC, Tag("AC-01"), "ctl", ac = Some(ac))),
      Vector(State("run", Vector(Command(CmRef(Tag("P-01")), "set", Some(CommandValue.Ac(Tag("AC-01"), "P1", otherwise)))))))
    ProcessUnit("U1", "u", ConditionCatalog(Map.empty), Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))

  private def ao(otherwise: CommandValue.Fixed, controllers: Map[String, AcRecordState],
                 params: Map[String, Double] = Map.empty): Double =
    CmExecutor.compute(unit(otherwise), Vector(EmActivation.active("EM-01", "run")), SignalMap.empty, 0L,
      params, controllers = controllers)("P-01") match
      case o: AoOutput => o.valAutoIn
      case o           => fail(s"not an AO: $o")

  private val record = AcRecordState().set("Output1_Applied", 11.0).set("Output2_Applied", 42.0)

  it("takes the applied value of its output's slot while the controller is active"):
    ao(CommandValue.Literal(5), Map("AC-01" -> record.set(AcRecord.Active, true))) shouldBe 42.0

  it("takes the fallback while the controller is inactive, a literal or the EM's parameter"):
    ao(CommandValue.Literal(5), Map("AC-01" -> record.set(AcRecord.Active, false))) shouldBe 5.0
    ao(CommandValue.Param(ParamRef("fallback")), Map("AC-01" -> record),
      Map(ParamNamespace.emKey("EM-01", "fallback") -> 30.0)) shouldBe 30.0

  it("takes the fallback while no record is given, as a download leaves the controller inactive"):
    ao(CommandValue.Literal(5), Map.empty) shouldBe 5.0
