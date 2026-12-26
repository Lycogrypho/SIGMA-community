package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import it.grypho.scala.sigma.generators.*
import org.scalatest.Assertions.fail
import org.scalatest.matchers.should.Matchers.shouldBe

/** SIGMA F_0110 — the two units of one controller that `UnitScopedNamesSpec` and the other backends' specs
  * generate, and the helpers reading what a backend wrote (SIGMA F_0161 step 7b). */
object UnitScopedNamesFixture:

  def unit(id: String, n: String): ProcessUnit =
    val valve = EquipmentModule("Valve", "Valve",
      controlModules = Vector(ControlModule(CmType.DO, Tag(s"XV-$n"), "valve")),
      states = Vector(State("shut", Vector(Command(CmRef(Tag(s"XV-$n")), "stop"))),
                      State("open", Vector(Command(CmRef(Tag(s"XV-$n")), "start")))))
    val agitator = EquipmentModule("Agitator", "Agitator",
      parameters     = Vector(Parameter("speed", "rpm", 0.0, 100.0)),
      controlModules = Vector(ControlModule(CmType.AO, Tag(s"SC-$n"), "speed")),
      states = Vector(
        State("off", Vector(Command(CmRef(Tag(s"SC-$n")), "stop")),
          Vector(DeviceStatus(EmRef("Valve"), StateRef("shut")))),
        State("run", Vector(Command(CmRef(Tag(s"SC-$n")), "start", Some(CommandValue.Param(ParamRef("speed"))))),
          Vector(DeviceStatus(EmRef("Valve"), StateRef("open"))))),
      equipmentModules = Vector(valve))
    val fill = Phase(
      name       = "Fill",
      execute    = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("Agitator"), StateRef("run"), Map("rate" -> "speed")))),
      aborting   = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("Agitator"), StateRef("off")))),
      parameters = Vector(Parameter("rate", "rpm", 0.0, 100.0)))
    ProcessUnit(id, s"Tank $n", ConditionCatalog(Map.empty), Vector(agitator),
      Phases(PhaseModelKind.StateMachine, Vector(fill)))

  val project = SigmaProject(cells = Vector(ProcessCell("Plant", "Plant", Vector(unit("TK-01", "01"), unit("TK-02", "02")))))

  def files(gen: Generator): Map[String, String] =
    val out = gen.generate(project)
    out.map(_.path).distinct.size shouldBe out.size   // no file written twice
    out.map(f => f.path -> f.content).toMap

  def named(fs: Map[String, String], suffix: String): String =
    fs.collectFirst { case (p, c) if p.endsWith(suffix) => c }.getOrElse(fail(s"no file ending '$suffix' in ${fs.keys.toVector.sorted}"))
