package it.grypho.scala.sigma.hmi.project

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.util.UUID

/** SIGMA F_0095 — the mutation gate and `CM_AC`: the gate refuses what `AcValidation` refuses. */
class AdvancedControllerMutationsSpec extends AnyFunSpec with Matchers:

  import AdvancedControllerMutationsSpec.*

  describe("the gate"):

    it("accepts a controller wired to its unit's modules and a declared ACA"):
      ProjectMutations.validate(project()) shouldBe Right(project())

    it("refuses one naming an ACA the project does not declare"):
      ProjectMutations.validate(project(acas = Vector.empty)).left.getOrElse("") should
        include("C/U-01/EM-01/AC-01: names ACA 'edge-1', which the project does not declare")

  describe("addAdvancedController"):

    val bare = project(withAc = false)

    it("adds the controller with an identity of its own, never the one it was handed"):
      val added = ProjectMutations.addAdvancedController(bare, "C", "U-01", "EM-01", "AC-01", "limit", config)
      val ac    = added.toOption.flatMap(acOf(_, "AC-01"))
      ac.map(_.copy(identity = config.identity)) shouldBe Some(config)
      ac.map(_.identity) should not be Some(config.identity)

    it("refuses a tag its unit already uses"):
      ProjectMutations.addAdvancedController(project(), "C", "U-01", "EM-01", "PT-01", "x", config) shouldBe
        Left("tag 'PT-01' already exists in unit 'U-01'")

    it("goes through the gate"):
      ProjectMutations.addAdvancedController(bare, "C", "U-01", "EM-01", "AC-01", "x", config.copy(aca = "edge-9"))
        .left.getOrElse("") should include("names ACA 'edge-9', which the project does not declare")

  describe("setAdvancedController"):

    it("replaces the configuration and keeps the identity"):
      val edited = config.copy(identity = AcId.random(), kind = "pid", ts = 3.0)
      ProjectMutations.setAdvancedController(project(), "C", "U-01", "EM-01", "AC-01", edited)
        .toOption.flatMap(acOf(_, "AC-01")) shouldBe Some(edited.copy(identity = config.identity))

    it("edits a class-bound module's class, in slot tags, keeping the class's identity"):
      val edited = ProjectMutations.setAdvancedController(bound, "C", "U-01", "EM-01", "AC-01", config.copy(ts = 2.0))
      val shape  = edited.toOption.flatMap(_.classes.emClasses("Skid").controlModules.find(_.slotTag == "ac")).flatMap(_.ac)
      shape.map(_.ts) shouldBe Some(2.0)
      shape.map(_.identity) shouldBe Some(classId)
      shape.map(_.modules) shouldBe Some(Vector(Tag("pt"), Tag("p")))
      edited.toOption.flatMap(_.flattenAll.toOption).flatMap(acOf(_, "AC-01")).map(_.identity) shouldBe
        Some(AcId.derived(classId, "C/U-01/AC-01"))

    it("refuses a module that is no CM_AC"):
      ProjectMutations.setAdvancedController(project(), "C", "U-01", "EM-01", "PT-01", config) shouldBe
        Left("'PT-01' is no CM_AC")

    it("goes through the gate"):
      val miswired = config.copy(outputs = Vector(AcOutput("P1", CmRef(Tag("PT-01")))))
      ProjectMutations.setAdvancedController(project(), "C", "U-01", "EM-01", "AC-01", miswired)
        .left.getOrElse("") should include("output 'P1' drives 'PT-01', an AI module, where AO is expected")

  describe("the ACAs"):

    it("adds one, and refuses a blank name or one already declared"):
      ProjectMutations.addAca(project(), "edge-2", "line 2").map(_.acas) shouldBe
        Right(Vector(AcaInstance("edge-1"), AcaInstance("edge-2", "line 2")))
      ProjectMutations.addAca(project(), " ", "") shouldBe Left("ACA name must not be blank")
      ProjectMutations.addAca(project(), "edge-1", "") shouldBe Left("ACA 'edge-1' already exists")

    it("sets a description"):
      ProjectMutations.setAcaDescription(project(), "edge-1", "skid PC").map(_.acas) shouldBe
        Right(Vector(AcaInstance("edge-1", "skid PC")))

    it("renames one, and every controller and class shape naming it"):
      val renamed = ProjectMutations.renameAca(withClass(project()), "edge-1", "edge-A")
      renamed.map(_.acas) shouldBe Right(Vector(AcaInstance("edge-A")))
      renamed.toOption.flatMap(acOf(_, "AC-01")).map(_.aca) shouldBe Some("edge-A")
      renamed.toOption.flatMap(_.classes.emClasses("Skid").controlModules.find(_.slotTag == "ac").flatMap(_.ac)).map(_.aca) shouldBe Some("edge-A")

    it("refuses a rename onto another ACA's name"):
      val two = project(acas = Vector(AcaInstance("edge-1"), AcaInstance("edge-2")))
      ProjectMutations.renameAca(two, "edge-1", "edge-2") shouldBe Left("ACA 'edge-2' already exists")

    it("refuses to remove one while a controller or a class names it, naming each"):
      ProjectMutations.removeAca(withClass(project()), "edge-1") shouldBe
        Left("ACA 'edge-1' runs 'C/U-01/EM-01/AC-01', 'class Skid/ac'; move them to another first")

    it("removes one nothing names"):
      val two = project(acas = Vector(AcaInstance("edge-1"), AcaInstance("edge-2")))
      ProjectMutations.removeAca(two, "edge-2").map(_.acas) shouldBe Right(Vector(AcaInstance("edge-1")))

object AdvancedControllerMutationsSpec:

  /** CM_AC `tag`'s configuration, wherever it is in `p`'s cells. */
  def acOf(p: SigmaProject, tag: String): Option[AcConfig] =
    p.cells.flatMap(_.units).flatMap(AcValidation.modules).collectFirst { case (_, cm) if cm.tag.value == tag => cm.ac }.flatten

  /** The class's identity, from which each instance's is derived. */
  val classId: AcId = AcId(UUID.fromString("0b5e9d1c-2f4a-4e7b-8c3d-6a1f9e2b7c40"))

  /** An EM class whose CM_AC, on slots `pt` and `p`, names ACA `edge-1`. */
  lazy val skid: ClassCatalog =
    val shape = config.copy(identity = classId,
      inputs = Vector(AcInput("PT1", CmRef(Tag("pt")), "bar")), outputs = Vector(AcOutput("P1", CmRef(Tag("p")), "%")))
    ClassCatalog(emClasses = Map("Skid" -> EmClass("skid", controlModules = Vector(
      CmShape(CmType.AI, "pt"), CmShape(CmType.AO, "p"), CmShape(CmType.AC, "ac", ac = Some(shape))))))

  /** `p` with [[skid]], used by nothing. */
  def withClass(p: SigmaProject): SigmaProject = p.copy(classes = skid)

  /** A project whose one EM is an instance of [[skid]]. */
  lazy val bound: SigmaProject =
    val em = EquipmentModule("EM-01", "skid", classRef = Some("Skid"),
      tagBindings = Map("pt" -> "PT-01", "p" -> "P-01", "ac" -> "AC-01"))
    SigmaProject(cells = Vector(ProcessCell("C", "c", Vector(ProcessUnit("U-01", "u", ConditionCatalog(Map.empty),
      Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))))), classes = skid, acas = Vector(AcaInstance("edge-1")))

  val config: AcConfig = AcConfig(AcId(UUID.fromString("7f3c2a9e-5b1d-4c8e-9a6f-2d4b8e1c0a57")), "mpc", "edge-1",
    inputs = Vector(AcInput("PT1", CmRef(Tag("PT-01")), "bar")), cvs = Vector(AcCv("P", "bar", Map("PT1" -> 1.0))),
    outputs = Vector(AcOutput("P1", CmRef(Tag("P-01")), "%")))

  def project(acas: Vector[AcaInstance] = Vector(AcaInstance("edge-1")), withAc: Boolean = true): SigmaProject =
    val em = EquipmentModule("EM-01", "skid", controlModules = Vector(
      PrimitiveCM(CmType.AI, Tag("PT-01"), "pressure"), PrimitiveCM(CmType.AO, Tag("P-01"), "pump")) ++
      Option.when(withAc)(PrimitiveCM(CmType.AC, Tag("AC-01"), "limit", ac = Some(config))))
    SigmaProject(cells = Vector(ProcessCell("C", "c", Vector(ProcessUnit("U-01", "u", ConditionCatalog(Map.empty),
      Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))))), acas = acas)
