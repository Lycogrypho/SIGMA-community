package it.grypho.scala.sigma.runtime

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*

import java.util.UUID

/** SIGMA F_0096 step 5 (DECISION B): what an EM's active state writes into its controller's record in a
  * run, as the generated EM block writes it. */
class AcCommandsSpec extends AnyFunSpec with Matchers:

  private val ac = AcConfig(AcId(UUID.fromString("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57")), "mpc", "edge-1",
    cvs = Vector(AcCv("dP", "bar", Map("PT1" -> 1.0), AcCvRole.Within)))
  private def to(action: String, v: Option[CommandValue.Fixed] = None, guarded: Boolean = false) =
    Command(CmRef(Tag("AC-01")), action, v, if guarded then Vector(ConditionRef("ok")) else Vector.empty)
  private val auto = State("auto", Vector(to("mode", Some(CommandValue.Literal(2))),
    to("excitation.allowed", Some(CommandValue.Param(ParamRef("allow"))), guarded = true), to("autotune.request"),
    to("cv.dP.upper", Some(CommandValue.Literal(4.5)), guarded = true)))
  private val restore = State("restore", Vector(to("restore.request", Some(CommandValue.Literal(3)))))
  private val idle    = State("idle", Vector.empty)
  private val em = EquipmentModule("EM-01", "skid", controlModules = Vector(
    PrimitiveCM(CmType.AC, Tag("AC-01"), "ctl", ac = Some(ac))), states = Vector(auto, restore, idle))

  private def writes(active: State, guards: Boolean = true) =
    AcCommands.writes(em, Some(active), c => guards || c.guards.isEmpty, {
      case CommandValue.Literal(x) => x
      case CommandValue.Param(_)   => 1.0
    }).getOrElse(Tag("AC-01"), Map.empty)

  it("writes the active state's members, and clears the requests it does not make"):
    writes(auto) shouldBe Map("Mode" -> 2.0, "Excitation_Allowed" -> 1.0, "Commands_Autotune" -> 1.0,
      "Cv1_Upper" -> 4.5, "Commands_Restore" -> 0.0)
    writes(restore) shouldBe Map("Commands_Autotune" -> 0.0, "Commands_Restore" -> 1.0, "Restore_Version" -> 3.0)
    writes(idle) shouldBe Map("Commands_Autotune" -> 0.0, "Commands_Restore" -> 0.0)

  it("withdraws a permission while its guard fails, and keeps a value"):
    writes(auto, guards = false) shouldBe Map("Mode" -> 2.0, "Excitation_Allowed" -> 0.0, "Commands_Autotune" -> 1.0,
      "Commands_Restore" -> 0.0)
