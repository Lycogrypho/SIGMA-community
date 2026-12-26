package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*
// `execute` renamed: ScalaTest's suites have a method of that name, which would shadow it.
import it.grypho.scala.sigma.core.behavior.dsl.{device, emRef, execute as inExecute, phase, stateRef}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0074 — a simulation commands down the hierarchy (SIGMA DesignNotes §5.60): the phase puts the
  * tank in a state, the tank's state puts its heater in one and passes its setpoint, and a
  * child the parent's state does not name keeps its last state. */
class EmHierarchyRunSpec extends AnyFunSpec with Matchers:

  private val coil   = PrimitiveCM(CmType.DO, Tag("HC-01"), "coil")
  private val heater = EquipmentModule("heater", "heater", parameters = Vector(Parameter("Temp", "C", 0.0, 120.0)),
    controlModules = Vector(coil),
    states = Vector(State("off", Vector(Command(CmRef(Tag("HC-01")), "stop"))),
      State("heating", Vector(Command(CmRef(Tag("HC-01")), "start")))))
  private val tank = EquipmentModule("EM-01", "tank",
    parameters = Vector(Parameter("Setpoint", "C", 20.0, 90.0, initial = Some(65.0))),
    states = Vector(
      State("idle", Vector.empty),   // names no child: the heater keeps its state
      State("run", Vector.empty, Vector(DeviceStatus(EmRef("heater"), StateRef("heating"), Map("Setpoint" -> "Temp")))),
      State("stop", Vector.empty, Vector(DeviceStatus(EmRef("heater"), StateRef("off"))))),
    equipmentModules = Vector(heater))

  private def source(state: String) =
    new RuntimeValueSource(phase("cook")(inExecute(device(emRef("EM-01"), stateRef(state)))), equipment = Vector(tank))
  private def running(vs: RuntimeValueSource): RuntimeValueSource =
    Vector("Reset", "Start").foreach { c =>
      vs.write(vs.tag(RuntimeTags.cmd(c)), BoolSignal(true))
      (1 to 3).foreach(_ => vs.stepOnce())
    }
    vs
  private def activation(vs: RuntimeValueSource, path: String) = vs.snapshot.activations.find(_.emId == path)

  it("puts a child in the state its parent's state names, and the child's modules follow"):
    val vs = running(source("run"))
    activation(vs, "EM-01/heater").flatMap(_.activeState) shouldBe Some("heating")
    vs.read(Tag("HC-01")) shouldBe Some(RealSignal(1.0f))
    vs.read(vs.tag(RuntimeTags.emIndex("EM-01/heater"))) shouldBe Some(RealSignal(1.0f))

  it("passes the parent's parameter into the child's"):
    val vs = running(source("run"))
    vs.read(vs.tag(RuntimeTags.paramEm("EM-01/heater", "Temp"))) shouldBe Some(RealSignal(65.0f))

  it("leaves a child its parent's state does not name in its last state"):
    val held = EmHierarchy.expand(Vector(tank), Vector(EmActivation.active("EM-01", "idle")),
      Vector(EmActivation.active("EM-01", "run"), EmActivation.active("EM-01/heater", "heating", Map("Temp" -> 65.0))),
      (_, _) => None)
    held shouldBe Vector(EmActivation.active("EM-01", "idle"), EmActivation("EM-01/heater", Some("heating"), Map.empty))

  it("commands nothing below an EM with no state"):
    EmHierarchy.expand(Vector(tank), Vector.empty, Vector.empty, (_, _) => None) shouldBe empty
