package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Phase parameters and their wiring into EM parameters (M37.1, M37.3).
  *
  * The point of the feature is that **one operator entry reaches several EM
  * instances**; without it the same effect costs one EM state per variant, which
  * is the state-count growth the milestone's trigger describes.
  */
class PhaseParameterSpec extends AnyFunSpec with Matchers:

  private val charge = Parameter("charge", "kg", 0.0, 100.0)
  private val setpt  = Parameter("setpoint", "kg", 0.0, 500.0)
  private val narrow = Parameter("narrow", "kg", 0.0, 50.0)

  private def em(id: String, params: Vector[Parameter]) =
    EquipmentModule(id, "dosing", parameters = params,
      states = Vector(State("dosing", Vector.empty)))

  private def unitWith(phase: Phase, ems: Vector[EquipmentModule]): ProcessUnit =
    ProcessUnit("U-01", "Mixer", ConditionCatalog(Map.empty), ems,
      Phases(PhaseModelKind.StateMachine, Vector(phase)))

  private def phaseWiring(
      params: Vector[Parameter],
      wiring: Map[String, String],
      emId:   String = "EM-01"
  ): Phase =
    Phase("Charge",
      execute    = PhaseSlot.Flat(Vector(DeviceStatus(EmRef(emId), StateRef("dosing"), wiring))),
      aborting   = PhaseSlot.Flat(),
      parameters = params)

  private def errorsOf(u: ProcessUnit): List[ValidationError] =
    Validate.processCell(ProcessCell("cell1", "c", Vector(u))).left.getOrElse(Nil)

  describe("the model"):

    it("defaults to no parameters and no wiring, so existing projects are unaffected"):
      val p = Phase("P", PhaseSlot.Flat(), PhaseSlot.Flat())
      p.parameters shouldBe empty
      DeviceStatus(EmRef("EM-01"), StateRef("on")).params shouldBe empty

  describe("Validate — parameter wiring"):

    it("accepts a wiring whose ends both exist and whose range fits"):
      errorsOf(unitWith(
        phaseWiring(Vector(charge), Map("charge" -> "setpoint")),
        Vector(em("EM-01", Vector(setpt)))
      )) shouldBe empty

    it("rejects a wiring reading a phase parameter the phase does not declare"):
      errorsOf(unitWith(
        phaseWiring(Vector.empty, Map("charge" -> "setpoint")),
        Vector(em("EM-01", Vector(setpt)))
      )).collect { case e: ValidationError.UnknownPhaseParameter => e.name } shouldBe List("charge")

    it("rejects a wiring writing an EM parameter that EM does not declare"):
      errorsOf(unitWith(
        phaseWiring(Vector(charge), Map("charge" -> "nope")),
        Vector(em("EM-01", Vector(setpt)))
      )).collect { case e: ValidationError.UnknownEmParameter => e.name } shouldBe List("nope")

    // The check that earns its keep: both ends exist, so nothing else would
    // catch it, and the failure would appear on the PLC as an out-of-range
    // value rather than here as a message.
    it("rejects a wiring whose phase range does not fit the EM parameter"):
      val errs = errorsOf(unitWith(
        phaseWiring(Vector(charge), Map("charge" -> "narrow")),
        Vector(em("EM-01", Vector(narrow)))
      )).collect { case e: ValidationError.IncompatibleParameterRange => e }
      errs should have size 1
      errs.head.message should include("[0.0, 100.0]")
      errs.head.message should include("[0.0, 50.0]")

    it("accepts a phase range strictly inside the EM's"):
      errorsOf(unitWith(
        phaseWiring(Vector(narrow), Map("narrow" -> "setpoint")),
        Vector(em("EM-01", Vector(setpt)))
      )) shouldBe empty

    // `params.toMap` would keep the last silently, so the duplicate has to be an
    // error rather than a preference.
    it("rejects two phase parameters sharing a name"):
      errorsOf(unitWith(
        phaseWiring(Vector(charge, charge), Map.empty),
        Vector(em("EM-01", Vector(setpt)))
      )).collect { case e: ValidationError.DuplicateParameter => e.name } shouldBe List("charge")

    // The other half, and a different fault: distinct names that generate one
    // PLC identifier (SIGMA §1.10).
    it("rejects two phase parameters whose names generate the same identifier"):
      errorsOf(unitWith(
        phaseWiring(Vector(Parameter("set-point", "kg", 0, 10), Parameter("set_point", "kg", 0, 10)), Map.empty),
        Vector(em("EM-01", Vector(setpt)))
      )).collect { case e: ValidationError.NameCollision => e } should have size 1

    // The wiring must be checked wherever an assignment can appear, not only in
    // a Flat slot — a Machine slot's sub-statuses carry assignments too.
    it("checks wiring inside a Machine slot's sub-statuses"):
      val machine = PhaseSlot.Machine(
        Vector(SubStatus("dosing", Vector(DeviceStatus(EmRef("EM-01"), StateRef("dosing"), Map("ghost" -> "setpoint"))))),
        Vector.empty
      )
      val ph = Phase("Charge", execute = machine, aborting = PhaseSlot.Flat(), parameters = Vector(charge))
      errorsOf(unitWith(ph, Vector(em("EM-01", Vector(setpt)))))
        .collect { case e: ValidationError.UnknownPhaseParameter => e.name } shouldBe List("ghost")

    // The feature's reason to exist, stated as a test.
    it("lets one phase parameter reach several EM instances"):
      val ph = Phase("Charge",
        execute = PhaseSlot.Flat(Vector(
          DeviceStatus(EmRef("EM-01"), StateRef("dosing"), Map("charge" -> "setpoint")),
          DeviceStatus(EmRef("EM-02"), StateRef("dosing"), Map("charge" -> "setpoint"))
        )),
        aborting   = PhaseSlot.Flat(),
        parameters = Vector(charge))
      errorsOf(unitWith(ph, Vector(em("EM-01", Vector(setpt)), em("EM-02", Vector(setpt))))) shouldBe empty

    // SIGMA F_0074 — a phase reaches an inner EM's parameter through its parent: the phase wires
    // into the parent's, the parent's state into the child's.
    it("reaches an inner EM's parameters through its parent"):
      val inner = em("pump01", Vector(setpt))
      val outer = EquipmentModule("arbiter", "arb", parameters = Vector(setpt),
        states = Vector(State("dosing", Vector.empty,
          Vector(DeviceStatus(EmRef("pump01"), StateRef("dosing"), Map("setpoint" -> "setpoint"))))),
        equipmentModules = Vector(inner))
      errorsOf(unitWith(
        phaseWiring(Vector(charge), Map("charge" -> "setpoint"), emId = "arbiter"),
        Vector(outer)
      )) shouldBe empty
