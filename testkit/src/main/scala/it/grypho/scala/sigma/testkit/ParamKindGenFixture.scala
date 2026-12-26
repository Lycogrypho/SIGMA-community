package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.*
import org.scalatest.Assertions.fail

/** SIGMA F_0014 — the project `ParamKindGenSpec` and the other backends' specs share: a `Bool` and a `Str`
  * parameter on an EM and on a phase, a digital output following the `Bool` (SIGMA F_0161 step 7b). */
object ParamKindGenFixture:

  val xv = Tag("XV-01")
  val em = EquipmentModule("EM-01", "tank",
    parameters     = Vector(dsl.boolParameter("flush", true), dsl.textParameter("recipe", "Lager's")),
    controlModules = Vector(PrimitiveCM(CmType.DO, xv, "valve")),
    states         = Vector(
      State("run", Vector(Command(CmRef(xv), "open", Some(CommandValue.Param(ParamRef("flush")))))),
      State("guarded", Vector(Command(CmRef(xv), "open", Some(CommandValue.Param(ParamRef("flush"))),
        Vector(ConditionRef("ok")))))))
  val phase = Phase("fill", Map("execute" -> PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("run"))))),
    Vector.empty, Vector(dsl.boolParameter("rinse"), dsl.textParameter("batch"), Parameter("qty", "kg", 0, 10)))
  val unit = ProcessUnit("U-01", "unit", ConditionCatalog(Map("ok" -> Condition.Status(Tag("LS-01")))),
    Vector(em), Phases(PhaseModelKind.StateMachine, Vector(phase)))
  val project = SigmaProject(cells = Vector(ProcessCell("Cell", "Cell", Vector(unit))))

  def at(files: Vector[GeneratedFile], suffix: String): String =
    files.find(_.path.endsWith(suffix)).getOrElse(fail(s"no file ending with '$suffix'")).content
