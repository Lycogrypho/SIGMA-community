package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.hmicore.{CommandNode, DesignTimeState}
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0096 step 4 (DECISION A): the HMI hands an AO to a `CM_AC`'s output through `setCommand`,
  * the gate refusing what validation refuses, a class-bound EM's command landing in its class in
  * slot tags, and the screen shown the controller, its output and the fallback. */
class AcCommandMutationsSpec extends AnyFunSpec with Matchers:

  import AdvancedControllerMutationsSpec.{bound, project}

  private def withRun(p: SigmaProject) =
    ProjectMutations.addState(p, "C", "U-01", "EM-01", "run").fold(e => fail(e), identity)

  private def set(p: SigmaProject, kind: Option[String] = Some("literal"), controller: String = "AC-01", output: String = "P1") =
    ProjectMutations.setCommand(withRun(p), "C", "U-01", "EM-01", "run", "P-01", "set", kind, None, Some(5.0),
      controller = Some(controller), controllerOutput = Some(output))

  private val handed = Command(CmRef(Tag("P-01")), "set", Some(CommandValue.Ac(Tag("AC-01"), "P1", CommandValue.Literal(5.0))))

  it("hands the AO to the controller's output, the value being its fallback"):
    set(project()).map(_.cells.head.units.head.equipmentModules.head.states.head.commands) shouldBe Right(Vector(handed))

  it("needs the fallback and the output"):
    set(project(), kind = None) shouldBe Left("a command handed to a controller needs the value its AO takes otherwise")
    set(project(), output = "") shouldBe Left("a command handed to a controller names its output")

  it("goes through the gate"):
    set(project(), controller = "PT-01").left.getOrElse("") should include("'PT-01' is no CM_AC of this EM")
    set(project(), output = "Q9").left.getOrElse("") should include("'AC-01' has no output 'Q9'")

  it("lands in a bound EM's class, naming the controller by its slot"):
    set(bound).map(_.classes.emClasses("Skid").states.flatMap(_.commands)) shouldBe
      Right(Vector(Command(CmRef(Tag("p")), "set", Some(CommandValue.Ac(Tag("ac"), "P1", CommandValue.Literal(5.0))))))

  it("shows the controller, its output and the fallback"):
    val node = set(project()).map(ProjectDto.toHierarchy).map(_.cells.head.units.head.ems.head.states.head.commands.head)
    node shouldBe Right(CommandNode("P-01", "set", Some("literal"), None, Some(5.0), controller = Some("AC-01"),
      controllerOutput = Some("P1")))
    node.map(DesignTimeState.commandLabel) shouldBe Right("P-01 set=AC-01.P1 else 5")
