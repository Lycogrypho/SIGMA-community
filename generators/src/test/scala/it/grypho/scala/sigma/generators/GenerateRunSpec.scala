package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.{Files, Path}

/** F_0015 — a generate run refuses a project whose code would be wrong, instead of writing it, and
  * says why instead of throwing. */
class GenerateRunSpec extends AnyFunSpec with Matchers:

  private val noPhases = Phases(PhaseModelKind.StateMachine, Vector.empty)

  private def project(em: EquipmentModule, phases: Phases = noPhases, conditions: Map[String, Condition] = Map.empty) =
    SigmaProject(cells = Vector(ProcessCell("C", "c", Vector(
      ProcessUnit("U1", "u", ConditionCatalog(conditions), Vector(em), phases)))))

  private val plain = EquipmentModule("EM1", "em",
    controlModules = Vector(PrimitiveCM(CmType.AI, Tag("LT1"), "level")))

  /** What a run on `platform` answers, and how many files it left. */
  private def run(project: SigmaProject, platform: String = "st"): (Either[GenerateRefused, GenerateResult], Long) =
    val out = Files.createTempDirectory("sigma-generate-run")
    try
      val pf     = Platforms.installed.named(platform).fold(e => fail(e), identity)
      val answer = GenerateRun.run(pf, project, out, None, force = false, None)
      val files  = Files.walk(out)
      try (answer, files.filter(Files.isRegularFile(_)).count()) finally files.close()
    finally
      val all = Files.walk(out)
      try all.sorted(java.util.Comparator.reverseOrder[Path]()).forEach(Files.delete(_)) finally all.close()

  private def reasons(project: SigmaProject): List[String] = run(project) match
    case (Left(GenerateRefused.Unresolved(why)), files) => files shouldBe 0L; why
    case (other, _)                                     => fail(s"not refused as unresolved: $other")

  describe("a project validation refuses"):

    it("is not generated: a state its child does not have would be written as -1"):
      val child  = EquipmentModule("EM2", "child", states = Vector(State("open", Vector.empty)))
      val parent = plain.copy(equipmentModules = Vector(child),
        states = Vector(State("fill", Vector.empty, Vector(DeviceStatus(EmRef("EM2"), StateRef("opened"))))))
      exactly(1, reasons(project(parent))) should include("'opened'")

    it("is not generated: a number that is not finite (F_0014)"):
      reasons(project(plain.copy(parameters = Vector(Parameter("speed", "rpm", 0, Double.NaN)))))
        .exists(_.contains("finite")) shouldBe true

    it("is not generated: a condition over the expansion limit (F_0013)"):
      val level = Condition.OverThreshold(Tag("LT1"), Threshold.Literal(90.0))
      val tower = Map("c0" -> level) ++ (1 to 12).map(k =>
        s"c$k" -> Condition.And(Condition.Ref(s"c${k - 1}"), Condition.Ref(s"c${k - 1}")))
      exactly(1, reasons(project(plain, conditions = tower))) should include("'c11'")

    it("is still exported as Scala source, which describes the project as authored"):
      run(project(plain.copy(states = Vector(State("s", Vector(Command(CmRef(Tag("GHOST")), "open")))))), "scala")
        ._1.map(_.written.size) shouldBe Right(1)

  describe("a refusal thrown by a generator"):

    it("is the run's answer"):
      val phases = Phases(PhaseModelKind.StateMachine, Vector(Phase("fill(1)", Map.empty, Vector.empty, Vector.empty)))
      project(plain, phases).validate.isRight shouldBe true
      exactly(1, reasons(project(plain, phases))) should include("'fill(1)'")

  describe("a project whose code is sound"):

    it("is generated with its I/O map incomplete"):
      val p = project(plain).copy(ioMap = Some(IoMaps(Map("C" -> IoMap(Map(Tag("GONE") -> IOAddress("%IW0")))))))
      p.validate.left.getOrElse(Nil).map(_.productPrefix) should contain theSameElementsAs Seq("UnboundTag", "OrphanAddress")
      run(p) match
        case (Right(result), files) => files shouldBe result.written.size.toLong; files should be > 0L
        case (Left(refused), _)     => fail(s"refused: $refused")

    it("is generated with a note for each exit that has no effect (F_0091)"):
      def phases(state: String) = Phases(PhaseModelKind.StateMachine, Vector(Phase.empty("drain"),
        Phase.empty("fill").withSlot(state, PhaseSlot.Machine(Vector(SubStatus("a")),
          Vector(Transition(ConditionRef.AlwaysTrue, TransitionTarget.ToPhase("drain")))))))
      def notes(state: String) = run(project(plain, phases(state)))._1.fold(r => fail(s"refused: $r"), _.notes)
      notes("completing").map(_.takeWhile(_ != ':')) shouldBe Vector("cell 'C' / unit 'U1' / phase 'fill' / completing")
      notes("execute") shouldBe empty

    it("is generated with a scenario that no longer fits it"):
      val p = project(plain).copy(scenarios = Vector(Scenario.single("old", "C", "U1", "gone")))
      p.validate.isLeft shouldBe true
      run(p)._1.isRight shouldBe true
