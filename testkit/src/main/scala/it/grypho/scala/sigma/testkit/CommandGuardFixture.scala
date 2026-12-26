package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.*
import org.scalatest.Assertions.fail

/** SIGMA F_0044 — the project `CommandGuardSpec` and the other backends' specs share: one EM whose commands carry
  * guards, a reference among them (SIGMA F_0161 step 7b). */
object CommandGuardFixture:

  val heater = ControlModule(CmType.DO, Tag("HT-01"), "Heater")
  val level  = ControlModule(CmType.DI, Tag("LS-01"), "Level switch")
  val motor  = ControlModule(CmType.AO, Tag("M-01"),  "Motor")
  val valve  = CM_V2S(Tag("V01-cmd"), Tag("V01-fb"), "Feed valve")

  val levelLow  = ConditionRef("levelLow")
  val permitAll = ConditionRef("permitAll")
  val catalog = ConditionCatalog(Map(
    "levelLow"  -> Condition.Negate(Condition.Status(Tag("LS-01"))),
    "permitAll" -> Condition.Ref("levelLow")))     // a reference, inlined like an interlock's

  def cmd(tag: String, action: String, guards: ConditionRef*): Command =
    Command(CmRef(Tag(tag)), action, guards = guards.toVector)

  val em = EquipmentModule("EM-G", "Guarded",
    controlModules = Vector(heater, level, motor, valve),
    states = Vector(
      State("fill", Vector(
        cmd("HT-01", "start", levelLow),
        Command(CmRef(Tag("M-01")), "start", Some(CommandValue.Literal(40.0)), Vector(permitAll)),
        cmd("V01-cmd", "Open", levelLow))),
      State("both",  Vector(cmd("HT-01", "start", levelLow, permitAll))),
      State("free",  Vector(cmd("HT-01", "start", ConditionRef.AlwaysTrue))),
      State("never", Vector(cmd("HT-01", "start", ConditionRef.AlwaysFalse))),
      State("halt",  Vector(cmd("HT-01", "stop", levelLow)))))

  val unit = ProcessUnit("U-G", "Guarded unit", catalog, Vector(em),
    Phases(PhaseModelKind.StateMachine, Vector.empty))
  val project = SigmaProject(cells = Vector(ProcessCell("GCell", "Guard cell", Vector(unit))))

  def file(files: Vector[GeneratedFile], suffix: String): String =
    files.find(_.path.endsWith(suffix)).getOrElse(fail(s"no file ending $suffix")).content
