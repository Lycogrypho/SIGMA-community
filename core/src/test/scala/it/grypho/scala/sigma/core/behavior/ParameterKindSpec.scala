package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0014 — what a parameter is (SIGMA DesignNotes §5.61): `Real`, `Bool` or `Str`, each declared,
  * started and used as its kind allows, and a command's value checked against its target. */
class ParameterKindSpec extends AnyFunSpec with Matchers:

  private val speed  = Parameter("speed", "rpm", 0, 100)
  private val heat   = dsl.boolParameter("heat")
  private val recipe = dsl.textParameter("recipe", "Lager")

  private val ao = Tag("SP-01"); private val dO = Tag("XV-01"); private val di = Tag("LS-01")

  private def em(params: Vector[Parameter], commands: Command*) = EquipmentModule("EM-01", "tank",
    parameters     = params,
    controlModules = Vector(PrimitiveCM(CmType.AO, ao, "speed"), PrimitiveCM(CmType.DO, dO, "valve"),
                            PrimitiveCM(CmType.DI, di, "level")),
    states         = Vector(State("run", commands.toVector)))

  private def unit(e: EquipmentModule, conds: Map[String, Condition] = Map.empty, phases: Vector[Phase] = Vector.empty) =
    ProcessUnit("U-01", "unit", ConditionCatalog(conds), Vector(e), Phases(PhaseModelKind.StateMachine, phases))

  private def errors(u: ProcessUnit): List[ValidationError] =
    Validate.processCell(ProcessCell("C", "c", Vector(u))).left.getOrElse(Nil)

  private def cmd(t: Tag, v: Option[CommandValue]) = Command(CmRef(t), "open", v)
  private def par(n: String) = Some(CommandValue.Param(ParamRef(n)))
  private val all = Vector(speed, heat, recipe)

  describe("declaring a parameter"):

    it("accepts each kind with its own start"):
      errors(unit(em(all :+ dsl.boolParameter("on", true)))) shouldBe empty

    it("refuses a Bool whose range is not 0..1, or that starts elsewhere than 0 or 1"):
      errors(unit(em(Vector(heat.copy(max = 5))))).map(_.productPrefix) shouldBe List("ParameterKindError")
      errors(unit(em(Vector(heat.copy(initial = Some(0.5)))))).map(_.productPrefix) shouldBe List("ParameterKindError")

    it("refuses a Str with a numeric start, or a text longer than the backends hold"):
      errors(unit(em(Vector(recipe.copy(initial = Some(1)))))).map(_.productPrefix) shouldBe List("ParameterKindError")
      val long = recipe.copy(initialText = Some("x" * (ParameterKind.MaxTextLength + 1)))
      errors(unit(em(Vector(long)))).map(_.message).mkString should include("81 characters")

    it("refuses a Real holding a text"):
      errors(unit(em(Vector(speed.copy(initialText = Some("a")))))).map(_.productPrefix) shouldBe List("ParameterKindError")

  describe("a command's value against its target"):

    it("lets an analog output take a literal or a Real, and a digital output follow a Bool"):
      errors(unit(em(all, cmd(ao, par("speed")), cmd(ao, Some(CommandValue.Literal(5))), cmd(dO, par("heat"))))) shouldBe empty

    it("refuses an analog output a Bool, and a digital output a Real or a literal"):
      val es = errors(unit(em(all, cmd(ao, par("heat")), cmd(dO, par("speed")), cmd(dO, Some(CommandValue.Literal(1))))))
      es.map(_.productPrefix).distinct shouldBe List("InvalidCommandValue")
      es.size shouldBe 3

    it("refuses a value on an input, and a Str anywhere"):
      val es = errors(unit(em(all, cmd(di, par("heat")), cmd(ao, par("recipe")))))
      es.map(_.message).mkString("\n") should (include("an input takes no value") and include("'recipe' is Str"))

    it("checks an inner module's commands too"):
      val inner = em(all, cmd(dO, par("speed"))).copy(id = "inner")
      val outer = EquipmentModule("EM-00", "outer", equipmentModules = Vector(inner))
      errors(ProcessUnit("U-01", "unit", ConditionCatalog(Map.empty), Vector(outer),
        Phases(PhaseModelKind.StateMachine, Vector.empty))) should contain(
        ValidationError.InvalidCommandValue("EM-00/inner/run", "XV-01",
          "a digital output follows a Bool parameter; 'speed' is Real"))

  describe("a parameter read by a condition"):

    def over(p: String) = Condition.OverThreshold(Tag("LT-01"), Threshold.Param(ParamRef(p)))

    it("refuses a threshold on a Bool or a Str module parameter"):
      val es = errors(unit(em(all), Map("a" -> over("EM-01.heat"), "b" -> over("EM-01.recipe"), "c" -> over("EM-01.speed"))))
      es.map(_.productPrefix) shouldBe List("ParameterKindError", "ParameterKindError")

    it("refuses a threshold on a Bool phase parameter"):
      val ph = Phase("fill", Map.empty, Vector.empty, Vector(heat))
      errors(unit(em(all), Map("a" -> over("heat")), Vector(ph))).map(_.message).mkString should include("is Bool")

    it("refuses an inner module's Str read as a status"):
      val inner = EquipmentModule("pump", "pump", parameters = Vector(recipe))
      val e     = em(all).copy(equipmentModules = Vector(inner))
      errors(unit(e, Map("a" -> Condition.Status(Tag("pump.recipe"))))).map(_.message).mkString should
        include("a condition cannot read text")

  describe("wiring"):

    it("refuses a phase parameter wired into an EM parameter of another kind, and accepts its own"):
      def wired(from: Parameter, to: String) =
        val ds = DeviceStatus(EmRef("EM-01"), StateRef("run"), Map(from.name -> to))
        Phase("fill", Map("execute" -> PhaseSlot.Flat(Vector(ds))), Vector.empty, Vector(from))
      errors(unit(em(all), phases = Vector(wired(heat, "speed")))).map(_.message).mkString should
        include("is Bool, but 'speed' is Real")
      errors(unit(em(all), phases = Vector(wired(recipe.copy(name = "r"), "recipe")))) shouldBe empty

  describe("what carries a kind further"):

    it("gives a Str no PackTags slot, a Bool one"):
      PackTagLayout.emSlots(Vector(em(all))).map(_.param.name) shouldBe Vector("speed", "heat")

    it("types each SCADA parameter member by its kind"):
      ScadaBlocks.toScadaMembers(unit(em(all))).filter(_.name.startsWith("PAR_")).map(m => m.name -> m.dataType) shouldBe
        Vector("PAR_EM_01_speed" -> ScadaType.Real, "PAR_EM_01_heat" -> ScadaType.Bool, "PAR_EM_01_recipe" -> ScadaType.Text)
