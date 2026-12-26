package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0010 steps 3-5 — the channel classification and the accumulators, as the model sees them:
  * what each type is, what validation refuses, what is addressable, what the SCADA reads and
  * writes, and which alarm a run-hour meter raises. */
class AccumulatorModelSpec extends AnyFunSpec with Matchers:

  import AccumulatorModelSpec.*

  private def errors(u: ProcessUnit) = Validate.processCell(ProcessCell("C", "c", Vector(u))).left.getOrElse(Nil)

  describe("CmType"):

    it("says what each type's channel is and whether its value is analog"):
      CmType.values.map(t => t -> (t.io, t.analog)).toMap shouldBe Map(
        CmType.AI -> (CmIo.Input, true), CmType.DI -> (CmIo.Input, false),
        CmType.AO -> (CmIo.Output, true), CmType.DO -> (CmIo.Output, false),
        CmType.RunHour -> (CmIo.Internal, true), CmType.Totalizer -> (CmIo.Internal, true),
        CmType.Counter -> (CmIo.Internal, true), CmType.AC -> (CmIo.Internal, false))

    it("scans the inputs, then the internal modules reading them, then the outputs"):
      CmType.scanOrder shouldBe Vector(CmType.DI, CmType.AI, CmType.AC, CmType.RunHour, CmType.Totalizer, CmType.Counter,
        CmType.DO, CmType.AO)

  describe("validation"):

    it("accepts the three accumulators wired to what they may name"):
      errors(unit()) shouldBe empty

    it("refuses a run-hour meter without a trigger, or naming no state of its EM"):
      errors(unit(rh = runHour(None))) should contain(ValidationError.MissingCmConfigText("EM-01/RH-01", "Config_TriggerState"))
      errors(unit(rh = runHour(Some("Ghost")))).map(_.message).mkString should include("'Ghost', no state of its equipment module")

    it("refuses a source of the wrong type, or none at all"):
      errors(unit(tot = totalizer("XV-01"))).map(_.message).mkString should include("'XV-01', a DO module, where AI is expected")
      errors(unit(cnt = counter("FT-01"))).map(_.message).mkString should include("'FT-01', an AI module, where DI or DO is expected")
      errors(unit(cnt = counter("NOPE"))).map(_.message).mkString should include("'NOPE', no control module of its unit")

    it("takes 'reset' as an internal module's only command, with no value"):
      errors(unit(commands = Vector(Command(CmRef(Tag("RH-01")), "reset")))) shouldBe empty
      errors(unit(commands = Vector(Command(CmRef(Tag("RH-01")), "start")))).map(_.message).mkString should
        include("an internal module is commanded 'reset' only, not 'start'")
      errors(unit(commands = Vector(Command(CmRef(Tag("RH-01")), "reset", Some(CommandValue.Literal(1.0)))))).map(_.message)
        .mkString should include("an internal module takes no value")

  describe("addressing"):

    it("owns an internal module but never asks an address for it, even read by a condition"):
      val u     = unit().copy(conditions = ConditionCatalog(Map("due" -> Condition.OverThreshold(Tag("RH-01"), Threshold.Literal(100)))))
      val cells = Vector(ProcessCell("C", "c", Vector(u)))
      IoInventory.tags(cells) should contain allOf("FT-01", "LS-01", "XV-01")
      IoInventory.tags(cells) should contain noneOf("RH-01", "TOT-01", "CNT-01")
      IoInventory.ownedTags(u) should contain("RH-01")

  describe("the SCADA blocks"):

    it("read an accumulator's value as a REAL, and no enable an internal module has not got"):
      val members = ScadaBlocks.toScadaMembers(unit()).map(m => m.name -> m.dataType).toMap
      members("CM_RH_01") shouldBe ScadaType.Real
      members("CM_CNT_01") shouldBe ScadaType.Real
      members.keySet should not contain "CM_RH_01_Enabled"
      members.keySet should contain("CM_XV_01_Enabled")

    it("write a reset, and the acknowledge of a meter that raises its maintenance alarm"):
      def written(u: ProcessUnit) = ScadaBlocks.fromScadaMembers(u).map(_.name).filter(_.startsWith("CM_RH_01"))
      written(unit()) shouldBe Vector("CM_RH_01_Reset")
      written(unit(rh = runHour(Some("Running"), Map("Config_MaintInterval" -> 500.0)))) shouldBe
        Vector("CM_RH_01_Reset", "CM_RH_01_AlmAck")

  describe("the maintenance alarm"):

    it("is raised only with an interval set"):
      CmFaults.of(runHour(Some("Running"))) shouldBe empty
      CmFaults.of(runHour(Some("Running"), Map("Config_MaintInterval" -> 500.0))).map(_.member) shouldBe Vector("Fault_AlmMaint")

object AccumulatorModelSpec:

  def runHour(trigger: Option[String], config: Map[String, Double] = Map.empty): PrimitiveCM =
    PrimitiveCM(CmType.RunHour, Tag("RH-01"), "pump hours", configParams = config,
      configText = trigger.fold(Map.empty)(t => Map("Config_TriggerState" -> t)))
  def totalizer(source: String): PrimitiveCM =
    PrimitiveCM(CmType.Totalizer, Tag("TOT-01"), "total", configText = Map("Config_SourceTag" -> source))
  def counter(source: String): PrimitiveCM =
    PrimitiveCM(CmType.Counter, Tag("CNT-01"), "strokes", configText = Map("Config_SourceTag" -> source))

  /** A pump EM with a flow input, a switch and a valve, and the three accumulators. */
  def unit(
      rh: PrimitiveCM = runHour(Some("Running")), tot: PrimitiveCM = totalizer("FT-01"),
      cnt: PrimitiveCM = counter("LS-01"), commands: Vector[Command] = Vector.empty
  ): ProcessUnit =
    val em = EquipmentModule("EM-01", "pump",
      controlModules = Vector(PrimitiveCM(CmType.AI, Tag("FT-01"), "flow"), PrimitiveCM(CmType.DI, Tag("LS-01"), "switch"),
        PrimitiveCM(CmType.DO, Tag("XV-01"), "valve"), rh, tot, cnt),
      states = Vector(State("Idle", commands), State("Running", Vector(Command(CmRef(Tag("XV-01")), "open")))))
    ProcessUnit("U-01", "unit", ConditionCatalog(Map.empty), Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))
