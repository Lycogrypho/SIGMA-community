package it.grypho.scala.sigma.persistence

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*

import java.util.UUID

/** SIGMA F_0095 step 4 — `SigmaProject.validate` checks every `CM_AC` where it runs: a class's in each
  * instance, wired to that instance's modules and under the identity flattening derived. */
class AdvancedControllerProjectSpec extends AnyFunSpec with Matchers:

  private val classId = AcId(UUID.fromString("0b5e9d1c-2f4a-4e7b-8c3d-6a1f9e2b7c40"))
  private def skid(output: String) = EmClass("skid", controlModules = Vector(
    CmShape(CmType.AI, "pt", "pressure"), CmShape(CmType.AO, "pump", "speed"),
    CmShape(CmType.AC, "ac", "limit", ac = Some(AcConfig(classId, "mpc", "edge-1",
      inputs = Vector(AcInput("PT1", CmRef(Tag("pt")))), cvs = Vector(AcCv("P", "bar", Map("PT1" -> 1.0))),
      outputs = Vector(AcOutput("P1", CmRef(Tag(output)))))))))
  private def unit(id: String, n: Int) = ProcessUnit(id, "u", ConditionCatalog(Map.empty),
    Vector(EquipmentModule("EM-01", "skid", classRef = Some("Skid"),
      tagBindings = Map("pt" -> s"PT-$n", "pump" -> s"P-$n", "ac" -> s"AC-$n"))),
    Phases(PhaseModelKind.StateMachine, Vector.empty))
  private def project(output: String = "pump", acas: Vector[AcaInstance] = Vector(AcaInstance("edge-1"))) = SigmaProject(
    cells = Vector(ProcessCell("C", "c", Vector(unit("U1", 1), unit("U2", 2)))),
    classes = ClassCatalog(emClasses = Map("Skid" -> skid(output))), acas = acas)
  private def errors(p: SigmaProject) = p.validate.left.getOrElse(Nil).map(_.message)

  it("accepts two instances of a class's controller, each with an identity of its own"):
    errors(project()) shouldBe empty

  it("checks the controller in each instance, wired to that instance's modules"):
    errors(project(output = "pt")) shouldBe Vector(
      "C/U1/EM-01/AC-1: output 'P1' drives 'PT-1', an AI module, where AO is expected",
      "C/U2/EM-01/AC-2: output 'P1' drives 'PT-2', an AI module, where AO is expected")

  it("refuses a controller naming an ACA the project does not declare"):
    errors(project(acas = Vector.empty)) shouldBe Vector(
      "C/U1/EM-01/AC-1: names ACA 'edge-1', which the project does not declare",
      "C/U2/EM-01/AC-2: names ACA 'edge-1', which the project does not declare")
