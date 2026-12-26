package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0139 — an EM state's commands are checked against that EM, at every depth.
  *
  * The check ran over the top-level EMs only, against every module tag of the unit. An EM
  * commands its own modules (SIGMA F_0074), and the backends look a target up among them and drop one
  * that is not there: a command to another EM's module validated and generated nothing, and an
  * inner EM's command to an unknown module, parameter or guard raised no error at all.
  */
class EmCommandValidationSpec extends AnyFunSpec with Matchers:

  private def errors(ems: EquipmentModule*): List[ValidationError] =
    val unit = ProcessUnit("U-01", "unit", ConditionCatalog(Map.empty), ems.toVector,
      Phases(PhaseModelKind.StateMachine, Vector.empty))
    Validate.processCell(ProcessCell("C", "c", Vector(unit))).left.getOrElse(Nil)

  private def em(id: String, cms: Vector[ControlModule], commands: Command*): EquipmentModule =
    EquipmentModule(id, id, controlModules = cms, states = Vector(State("run", commands.toVector)))

  describe("an EM state's command"):

    it("is refused when it targets another EM's module"):
      val e1 = em("E1", Vector(ControlModule(CmType.DO, Tag("XV-01"), "valve 1")), Command(CmRef(Tag("XV-02")), "start"))
      val e2 = em("E2", Vector(ControlModule(CmType.DO, Tag("XV-02"), "valve 2")))
      errors(e1, e2) should contain(ValidationError.UnknownControlModule("E1/run", "XV-02"))

    it("is checked in an inner EM: its module, its parameter and its guard"):
      val inner = em("pump", Vector(ControlModule(CmType.AO, Tag("M-01"), "motor")),
        Command(CmRef(Tag("M-99")), "start"),
        Command(CmRef(Tag("M-01")), "start", Some(CommandValue.Param(ParamRef("ghost")))),
        Command(CmRef(Tag("M-01")), "start", guards = Vector(ConditionRef("nope"))))
      errors(EquipmentModule("EM-01", "tank", equipmentModules = Vector(inner))) should contain allOf(
        ValidationError.UnknownControlModule("EM-01/pump/run", "M-99"),
        ValidationError.UnknownParameter("EM-01/pump/run", "ghost"),
        ValidationError.UnknownCondition("EM-01/pump/run", "nope"))

    it("names its own module or a composite's command channel, never the feedback channel"):
      val valve = CM_V2S(Tag("V01-cmd"), Tag("V01-fb"), "Feed valve")
      val all = errors(em("E1", Vector(valve, ControlModule(CmType.DO, Tag("XV-01"), "valve")),
        Command(CmRef(Tag("XV-01")), "start"),
        Command(CmRef(Tag("V01-cmd")), "start"),
        Command(CmRef(Tag("V01-fb")), "start")))
      all should contain(ValidationError.UnknownControlModule("E1/run", "V01-fb"))
      all.collect { case ValidationError.UnknownControlModule(_, t) => t } shouldBe List("V01-fb")
