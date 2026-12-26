package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import it.grypho.scala.sigma.generators.*
import org.scalatest.Assertions.fail

/** SIGMA F_0011 — the project `CmBatchedLayoutSpec` and the other backends' specs lay out, with its helpers
  * (SIGMA F_0161 step 7b). */
object CmBatchedLayoutFixture:

  val lt  = Tag("LT-01")
  val lsh = Tag("LSH-01")
  val xv  = Tag("XV-01")
  val sp  = Tag("SP-01")
  val xv2 = Tag("XV-02")

  val catalog = ConditionCatalog(Map("lt over min" -> Condition.OverThreshold(lt, Threshold.Literal(10.0))))

  val inner = EquipmentModule("inner", "Inner",
    controlModules = Vector(PrimitiveCM(CmType.DO, xv2, "Inner valve")),
    states = Vector(State("open", Vector(Command(CmRef(xv2), "open")))))
  val em = EquipmentModule("EM-01", "Tank",
    parameters = Vector(Parameter("speed", "rpm", 0.0, 100.0)),
    controlModules = Vector(
      PrimitiveCM(CmType.AI, lt, "Level"),
      PrimitiveCM(CmType.DI, lsh, "High level"),
      PrimitiveCM(CmType.DO, xv, "Inlet", ConditionRef("lt over min")),
      PrimitiveCM(CmType.AO, sp, "Speed")),
    states = Vector(State("run", Vector(
      Command(CmRef(xv), "open"),
      Command(CmRef(sp), "set", Some(CommandValue.Param(ParamRef("speed"))))))),
    equipmentModules = Vector(inner))
  val unit    = ProcessUnit("U-01", "Unit", catalog, Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))
  val project = SigmaProject(cells = Vector(ProcessCell("Cell", "Cell", Vector(unit))))

  def batched(previous: String => Option[String] = _ => None) = GenerateOptions(CmLayout.Batched, previous)
  def at(files: Vector[GeneratedFile], suffix: String): String =
    files.find(_.path.endsWith(suffix)).getOrElse(fail(s"no file ending with '$suffix'")).content
