package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0101 — a control module's fault and an interface's `CommLost` as condition operands:
  * the text form, the tag traversal, and the checks only the resolved plant can make. */
class ConditionOperandsSpec extends AnyFunSpec with Matchers:

  private val ai = ControlModule(CmType.AI, Tag("TT-01"), "temperature")
  private val aiNoHH = ControlModule(CmType.AI, Tag("TT-02"), "temperature")
    .copy(configParams = Map("Config_Enable_HH" -> 0.0))
  private def unit(conds: (String, Condition)*) =
    ProcessUnit("U-01", "u", ConditionCatalog(conds.toMap), Vector(EquipmentModule("EM-01", "em",
      controlModules = Vector(ai, aiNoHH))), Phases(PhaseModelKind.StateMachine, Vector.empty), controller = Some("PLC-2"))
  private def cells(conds: (String, Condition)*) = Vector(ProcessCell("A", "a", Vector(unit(conds*))))
  private val feed = Interface("Feed", "PLC-1", Vector("PLC-2"))
  private val pump = DeviceInterface("Pump", "PLC-2", DeviceEnd("PMP"))

  private def problems(conds: (String, Condition)*): String =
    ConditionOperands.validate(cells(conds*), Vector(feed), Vector(pump)).map(_.message).mkString("; ")

  describe("the text form"):

    it("round-trips both leaves"):
      val c = Condition.And(Condition.CmFault(Tag("TT-01"), "Fault_AlmHH"), Condition.Negate(Condition.CommLost("Feed")))
      ConditionExpr.render(c) shouldBe "fault(TT-01, Fault_AlmHH) && !commLost(Feed)"
      ConditionExpr.parse(ConditionExpr.render(c), Set.empty) shouldBe Right(c)

  describe("mapTags"):

    it("rewrites a fault's module and leaves an interface name alone"):
      val c = Condition.Or(Condition.CmFault(Tag("$tt"), "Fault_AlmH"), Condition.CommLost("$tt"))
      c.mapTags(_ => Tag("TT-01")) shouldBe
        Condition.Or(Condition.CmFault(Tag("TT-01"), "Fault_AlmH"), Condition.CommLost("$tt"))

  describe("a fault operand"):

    it("is accepted when the module raises it as configured"):
      problems("hot" -> Condition.CmFault(Tag("TT-01"), "Fault_AlmHH")) shouldBe empty

    it("is refused on a module the unit does not have"):
      problems("hot" -> Condition.CmFault(Tag("TT-09"), "Fault_AlmHH")) should include(
        "which is no primitive control module of this unit")

    it("is refused on a fault the type does not have, naming those it has"):
      problems("hot" -> Condition.CmFault(Tag("TT-01"), "Fault_AlmDiag")) should include(
        "a AI module has no fault 'Fault_AlmDiag'; its faults are Fault_AlmLL")

    it("is refused on a fault its configuration turns off, with the reason"):
      problems("hot" -> Condition.CmFault(Tag("TT-02"), "Fault_AlmHH")) should include(
        "'TT-02' never raises 'Fault_AlmHH' as configured: Config_Enable_HH must be on")

    it("is found inside a combinator"):
      problems("x" -> Condition.Negate(Condition.CmFault(Tag("TT-09"), "Fault_AlmH"))) should include("TT-09")

  // F_0016 — the expression's text separates arguments with ',' and ends them at ')', and trims them:
  // such a tag read back as another condition, or as none.
  describe("a tag"):

    val leaves = Vector[Tag => Condition](
      Condition.Status(_), Condition.OverThreshold(_, Threshold.Literal(1.0)),
      Condition.BelowThreshold(_, Threshold.Literal(1.0)), Condition.CmFault(_, "Fault_AlmHH"))

    it("is refused in every operand when the expression's text could not give it back"):
      for leaf <- leaves; t <- Vector("a,b", "a(b)", "a)", "(a", " a", "a ") do
        withClue(s"${leaf(Tag(t))}: ")(problems("x" -> Condition.Negate(leaf(Tag(t)))) should include(s"tag '$t'"))

    it("is accepted with the characters a tag may have"):
      for t <- Vector("LT-01", "LT 01", "PMP.01", "Länge_1") do
        val c = Condition.Status(Tag(t))
        withClue(s"$t: ")(problems("x" -> c) shouldBe empty)
        ConditionExpr.parse(ConditionExpr.render(c), Set.empty) shouldBe Right(c)

  describe("a CommLost operand"):

    it("is accepted on an interface the controller consumes, and a device interface it runs"):
      problems("lost" -> Condition.CommLost("Feed"), "pump" -> Condition.CommLost("Pump")) shouldBe empty

    it("is refused on the producer, whose watchdog it is not"):
      ConditionOperands.validate(cells("lost" -> Condition.CommLost("Feed")), Vector(feed.copy(consumers = Vector("PLC-3"))),
        Vector.empty).map(_.message).mkString should include("does not consume interface 'Feed'")

    it("is refused on a name nothing declares"):
      problems("lost" -> Condition.CommLost("Nope")) should include("no interface or device interface is named 'Nope'")

  describe("commLostBlock"):

    val ids = Map("PLC-1" -> "PL1", "PLC-2" -> "PL2")

    it("names the consumer's block of an interface, and the controller's block of a device interface"):
      Interfaces.commLostBlock("Feed", "PLC-2", Vector(feed), Vector(pump), ids) shouldBe Some("PL1_PL2_Feed")
      Interfaces.commLostBlock("Pump", "PLC-2", Vector(feed), Vector(pump), ids) shouldBe Some("PMP_PL2_Pump")

    it("is None where the rule finds nothing"):
      Interfaces.commLostBlock("Feed", "PLC-1", Vector(feed), Vector(pump), ids) shouldBe None

  describe("a scenario"):

    def injecting(tag: String) =
      Validate.scenarios(Vector(Scenario.single("s", "A", "U-01", "p", 3,
        Vector(ScenarioInjection(1, Tag(tag), 1.0)), Vector.empty)), cells("lost" -> Condition.CommLost("Feed")))
        .left.toOption.toList.flatten.map(_.message).mkString("; ")

    it("may inject a module's fault and a named interface's lost link, as the run holds them"):
      ConditionOperands.injectable(cells("lost" -> Condition.CommLost("Feed"))) should contain allOf (
        "fault/TT-01/Fault_AlmHH", "iface/Feed/CommLost")
      injecting("fault/TT-01/Fault_AlmHH") should not include "injects"
      injecting("iface/Feed/CommLost") should not include "injects"

    it("may not inject a fault the module never raises"):
      injecting("fault/TT-02/Fault_AlmHH") should include("injects 'fault/TT-02/Fault_AlmHH'")
