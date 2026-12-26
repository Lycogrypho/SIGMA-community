package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0004 — what `param(x)` in a unit condition names (SIGMA DesignNotes §5.44): `emId.x` an
  * equipment module's parameter, bare `x` the running phase's; and the validation rules that
  * follow — no bare name where no phase runs, every using phase declares what it reads. */
class ParamNamespaceSpec extends AnyFunSpec with Matchers:

  private def over(param: String)  = Condition.OverThreshold(Tag("LT-01"), Threshold.Param(ParamRef(param)))
  private def p(name: String)      = Parameter(name, "u", 0, 100)
  private val tank = EquipmentModule("EM-01", "tank",
    parameters       = Vector(p("Min level")),
    controlModules   = Vector(PrimitiveCM(CmType.DO, Tag("XV-01"), "valve", ConditionRef("safe"))),
    equipmentModules = Vector(EquipmentModule("pump", "pump", parameters = Vector(p("speed")))))

  private def transitionOn(cond: String) = PhaseSlot.Machine(
    Vector(SubStatus("a", Vector.empty), SubStatus("b", Vector.empty)),
    Vector(Transition(ConditionRef(cond), TransitionTarget.ToSubStatus("b"))))

  private def phase(name: String, params: Vector[Parameter], usesCond: Option[String]) =
    Phase(name, usesCond.fold(Map.empty[String, PhaseSlot])(c => Map("execute" -> transitionOn(c))), Vector.empty, params)

  private def unit(conds: Map[String, Condition], phases: Vector[Phase]) =
    ProcessUnit("U-01", "unit", ConditionCatalog(conds), Vector(tank), Phases(PhaseModelKind.StateMachine, phases))

  private def errors(u: ProcessUnit): List[ValidationError] =
    Validate.processCell(ProcessCell("C", "c", Vector(u))).left.getOrElse(Nil)

  private val emParams = Map("EM-01" -> Set("Min level"), "EM-01/pump" -> Set("speed"))

  describe("ParamNamespace.resolve"):

    it("reads a prefix naming an EM that declares the rest as an EM parameter, spaces included"):
      ParamNamespace.resolve("EM-01.Min level", emParams) shouldBe ParamName.OfEm("EM-01", "Min level")
      ParamNamespace.resolve("EM-01/pump.speed", emParams) shouldBe ParamName.OfEm("EM-01/pump", "speed")

    it("reads anything else as the running phase's parameter, a dotted name included"):
      ParamNamespace.resolve("setpoint", emParams) shouldBe ParamName.OfPhase("setpoint")
      ParamNamespace.resolve("EM-01.ghost", emParams) shouldBe ParamName.OfPhase("EM-01.ghost")
      ParamNamespace.resolve("v1.2", emParams) shouldBe ParamName.OfPhase("v1.2")

    it("collects parameter names through every combinator, and maps them"):
      val c = Condition.And(over("a"), Condition.Negate(Condition.TimerOver("t", Threshold.Param(ParamRef("b")))))
      ParamNamespace.refs(c) shouldBe List("a", "b")
      ParamNamespace.refs(ParamNamespace.mapRefs(c)("X." + _)) shouldBe List("X.a", "X.b")

    it("derives the EM parameter map from the tree, inner modules by path"):
      ParamNamespace.emParams(Vector(tank)) shouldBe emParams

    // The condition-side twin of the phase EmRef rewrite: a rename or a same-unit
    // move must carry `emPath.x` with the module, or the gate refuses the edit.
    it("repoints names under a renamed EM, inner paths included, and leaves bare names alone"):
      val cat = ConditionCatalog(Map(
        "lo"  -> over("EM-01.Min level"),
        "spd" -> Condition.And(over("EM-01/pump.speed"), over("setpoint"))))
      val out = ParamNamespace.repointEm(cat, emParams, "EM-01", "EM-09")
      out.byName.view.mapValues(ParamNamespace.refs).toMap shouldBe Map(
        "lo" -> List("EM-09.Min level"), "spd" -> List("EM-09/pump.speed", "setpoint"))
      ParamNamespace.repointEm(cat, emParams, "EM-02", "EM-09") shouldBe cat

  describe("Validate — the parameter namespace"):

    it("accepts an EM-qualified parameter anywhere, an interlock included"):
      errors(unit(Map("safe" -> over("EM-01.Min level")), Vector.empty)) shouldBe empty

    it("accepts a bare parameter that every phase using the condition declares"):
      errors(unit(Map("safe" -> over("EM-01.Min level"), "full" -> over("setpoint")),
        Vector(phase("fill", Vector(p("setpoint")), Some("full"))))) shouldBe empty

    it("refuses a bare parameter in a condition an interlock reaches, through a reference too"):
      val es = errors(unit(Map("safe" -> Condition.Ref("deep"), "deep" -> over("setpoint")),
        Vector(phase("fill", Vector(p("setpoint")), None))))
      es should contain(ValidationError.PhaseParameterOutsidePhase("unit U-01 / condition 'deep'", "deep", "setpoint"))

    it("names every phase that uses the condition without declaring what it reads"):
      val es = errors(unit(Map("safe" -> over("EM-01.Min level"), "full" -> over("setpoint")), Vector(
        phase("fill", Vector(p("setpoint")), Some("full")),
        phase("drain", Vector.empty, Some("full")))))
      es shouldBe List(ValidationError.PhaseParameterNotDeclared(
        "unit U-01 / condition 'full'", "full", "drain", "setpoint"))

    it("reports a bare name no phase declares, even in a condition nothing uses yet"):
      errors(unit(Map("safe" -> over("EM-01.Min level"), "spare" -> over("typo")),
        Vector(phase("fill", Vector(p("setpoint")), None)))) shouldBe
        List(ValidationError.UnknownParameter("unit U-01 / condition 'spare'", "typo"))

    // What v10 accepted and v11 reads differently: a bare EM parameter. The migration
    // qualifies it; a hand-built model that keeps it bare is told why it is now wrong.
    it("no longer reads a bare name as an EM parameter"):
      errors(unit(Map("safe" -> over("Min level")), Vector.empty)) should contain(
        ValidationError.PhaseParameterOutsidePhase("unit U-01 / condition 'safe'", "safe", "Min level"))

    it("refuses a starting value outside its parameter's range"):
      errors(unit(Map("safe" -> over("EM-01.Min level")),
        Vector(phase("fill", Vector(p("setpoint").copy(initial = Some(120.0))), None)))) shouldBe
        List(ValidationError.ParameterInitialOutOfRange("unit U-01 / phase 'fill'", "setpoint", 120.0, 0.0, 100.0))

    it("requires every phase of a unit to declare what a mode guard reads"):
      val u = unit(Map("safe" -> over("EM-01.Min level"), "ok" -> over("setpoint")), Vector(
        phase("fill", Vector(p("setpoint")), None), phase("drain", Vector.empty, None)))
      val m = UnitMode.Producing.copy(commandGuards = Map("Start" -> ConditionRef("ok")))
      Validate.unitModes(Vector(m), Vector(ProcessCell("C", "c", Vector(u)))).left.getOrElse(Nil) shouldBe List(
        ValidationError.PhaseParameterNotDeclared("unit mode 'Producing' / guard on 'Start' / unit U-01", "ok", "drain", "setpoint"))
