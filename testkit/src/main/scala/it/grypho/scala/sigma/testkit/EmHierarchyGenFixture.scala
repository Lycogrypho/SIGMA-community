package it.grypho.scala.sigma.testkit

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.*
import org.scalatest.Assertions.fail

/** SIGMA F_0074 — the project `EmHierarchyGenSpec` and the other backends' specs share: the phase writes the tank's
  * state, the tank's branch writes its heater's state and setpoint (SIGMA F_0161 step 7b). */
object EmHierarchyGenFixture:

  val heater = EquipmentModule("heater", "heater", parameters = Vector(Parameter("Temp", "C", 0.0, 120.0)),
    controlModules = Vector(PrimitiveCM(CmType.DO, Tag("HC-01"), "coil")),
    states = Vector(State("off", Vector(Command(CmRef(Tag("HC-01")), "stop"))),
      State("heating", Vector(Command(CmRef(Tag("HC-01")), "start")))))
  val tank = EquipmentModule("EM-01", "tank", parameters = Vector(Parameter("Setpoint", "C", 20.0, 90.0)),
    states = Vector(State("idle", Vector.empty),
      State("run", Vector.empty, Vector(DeviceStatus(EmRef("heater"), StateRef("heating"), Map("Setpoint" -> "Temp"))))),
    equipmentModules = Vector(heater))
  val project = SigmaProject(cells = Vector(ProcessCell("A", "a", Vector(ProcessUnit("U-01", "u",
    ConditionCatalog(Map.empty), Vector(tank), Phases(PhaseModelKind.StateMachine, Vector(
      Phase("cook", execute = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-01"), StateRef("run")))),
        aborting = PhaseSlot.Flat(), parameters = Vector.empty))))))))

  def file(files: Vector[GeneratedFile], path: String): String =
    files.find(_.path == path).fold(fail(s"no $path among ${files.map(_.path)}"))(_.content)
