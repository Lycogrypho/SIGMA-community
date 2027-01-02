package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.*
import org.scalatest.EitherValues
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0047 — a run of every phased unit of a cell: each unit commanded on its own, one clock,
  * field signals shared (decided 2026-10-16, SIGMA DesignNotes §5.50). */
class CellRunSpec extends AnyFunSpec with Matchers with EitherValues:

  private val high = ConditionCatalog(Map("high" -> Condition.OverThreshold(Tag("LT-01"), Threshold.Literal(50.0))))
  private def phase(name: String) = Phase(name, PhaseSlot.Flat(), PhaseSlot.Flat(),
    parameters = Vector(Parameter("rate", "%", 0, 100, Some(10.0))))
  private def unit(id: String, phases: String*) =
    ProcessUnit(id, id, high, Vector.empty, Phases(PhaseModelKind.StateMachine, phases.toVector.map(phase)))

  private val cell = ProcessCell("Plant", "p", Vector(
    unit("U-01", "fill"),
    unit("U-02", "mix", "drain"),
    ProcessUnit("U-03", "spare", ConditionCatalog(Map.empty), Vector.empty, Phases(PhaseModelKind.StateMachine, Vector.empty))))

  private def run(phases: Map[String, String] = Map.empty): CellRun = CellRun(cell, UnitMode.standard, phases).value
  private def scoped(u: String, local: String) = Tag(RuntimeTags.unitScope("Plant", u) + local)
  private def state(r: CellRun, u: String) = r.source(u).get.snapshot.phaseState

  describe("building a run"):

    it("has a source per phased unit, in the cell's order, each in its first phase"):
      val r = run()
      r.units.map(_._1) shouldBe Vector("U-01", "U-02")
      r.source("U-02").get.activePhaseName shouldBe "mix"

    it("starts a unit in the phase given for it"):
      run(Map("U-02" -> "drain")).source("U-02").get.activePhaseName shouldBe "drain"

    it("refuses a unit or a phase the cell does not have"):
      CellRun(cell, UnitMode.standard, Map("U-09" -> "fill")).left.value should include("U-09")
      CellRun(cell, UnitMode.standard, Map("U-03" -> "fill")).left.value should include("U-03")
      CellRun(cell, UnitMode.standard, Map("U-01" -> "ghost")).left.value should include("ghost")

    // SIGMA F_0096 — SIGMA F_0095's refusal is gone: the run simulates the controller (AcRunSpec).
    it("runs a cell with an advanced controller"):
      val ac  = PrimitiveCM(CmType.AC, Tag("AC-01"), "ctl")
      val em  = EquipmentModule("EM-01", "skid", controlModules = Vector(ac))
      val withAc = cell.copy(units = cell.units.map(u => if u.id == "U-02" then u.copy(equipmentModules = Vector(em)) else u))
      CellRun(withAc, UnitMode.standard).value.units.map(_._1) shouldBe Vector("U-01", "U-02")

    it("carries a unit's state and values into a rebuilt run"):
      val first = run()
      first.write(scoped("U-01", RuntimeTags.paramPhase("fill", "rate")), RealSignal(40.0f))
      first.write(scoped("U-01", RuntimeValueSource.cmdTag(PhaseCommand.Reset)), BoolSignal(true))
      val vs = first.source("U-01").get
      val again = CellRun(cell, UnitMode.standard,
        carried = Map("U-01" -> CellRun.Carried(vs.snapshot, vs.params))).value
      state(again, "U-01") shouldBe PhaseState.Idle
      again.read(scoped("U-01", RuntimeTags.paramPhase("fill", "rate"))) shouldBe Some(RealSignal(40.0f))

  describe("routing"):

    it("sends a unit's scoped name to that unit only"):
      val r = run()
      r.write(scoped("U-02", RuntimeValueSource.cmdTag(PhaseCommand.Reset)), BoolSignal(true))
      state(r, "U-02") shouldBe PhaseState.Idle
      state(r, "U-01") shouldBe PhaseState.Stopped

    it("keeps two units' same-named parameters apart"):
      val r = run()
      r.write(scoped("U-01", RuntimeTags.paramPhase("fill", "rate")), RealSignal(70.0f))
      r.read(scoped("U-01", RuntimeTags.paramPhase("fill", "rate"))) shouldBe Some(RealSignal(70.0f))
      r.read(scoped("U-02", RuntimeTags.paramPhase("mix", "rate")))  shouldBe Some(RealSignal(10.0f))

    // Cell-wide, as the generated code's cell globals are.
    it("shows a field signal to every unit"):
      val r = run()
      r.write(Tag("LT-01"), RealSignal(80.0f))
      r.source("U-01").get.conditionTruths("high") shouldBe true
      r.source("U-02").get.conditionTruths("high") shouldBe true
      r.read(Tag("LT-01")) shouldBe Some(RealSignal(80.0f))

    it("notifies a field signal's subscriber once per change"):
      val r    = run()
      var seen = Vector.empty[SignalValue]
      r.subscribe(Tag("LT-01"), v => seen = seen :+ v)
      r.write(Tag("LT-01"), RealSignal(5.0f))
      seen shouldBe Vector(RealSignal(5.0f))

  describe("interfaces between controllers (SIGMA F_0056)"):

    val sensor = EquipmentModule("EM-01", "tank", controlModules = Vector(ControlModule(CmType.DI, Tag("LS-01"), "high")))
    val seen   = ConditionCatalog(Map("seen" -> Condition.Status(Tag("LS-01"))))
    def producer(cell: String) = ProcessUnit("U-P", "p", ConditionCatalog(Map.empty), Vector(sensor),
      Phases(PhaseModelKind.StateMachine, Vector(phase("fill"))), controller = Some("PLC-1"))
    val consumer = ProcessUnit("U-C", "c", seen, Vector.empty,
      Phases(PhaseModelKind.StateMachine, Vector(phase("mix"))), controller = Some("PLC-2"))
    val wiring = InterfaceWiring(
      Vector(Interface("Tank", "PLC-1", Vector("PLC-2"), selections = Vector(MemberSelection.OfSignal(Tag("LS-01"))))),
      Map("PLC-1" -> "PL1", "PLC-2" -> "PL2"))
    val oneCell = Vector(ProcessCell("Plant", "p", Vector(producer("Plant"), consumer)))
    def received(r: CellRun) = r.read(Tag("PL1_LS-01"))
    def truth(r: CellRun) = r.source("U-C").get.conditionTruths("seen")

    it("has the consumer read the received name, which the tick boundary fills"):
      val r = CellRun.of(oneCell, "Plant", UnitMode.standard, wiring).value
      r.write(Tag("LS-01"), BoolSignal(true))
      (received(r), truth(r)) shouldBe (None, false)
      r.stepOnce()
      // A field signal is held as a real, as every injection is.
      (received(r), truth(r)) shouldBe (Some(RealSignal(1.0f)), true)

    it("keeps a value written to the received name until the producer's changes"):
      val r = CellRun.of(oneCell, "Plant", UnitMode.standard, wiring).value
      r.write(Tag("LS-01"), BoolSignal(true)); r.stepOnce()
      r.write(Tag("PL1_LS-01"), BoolSignal(false)); r.stepOnce()
      received(r) shouldBe Some(RealSignal(0.0f))
      r.write(Tag("LS-01"), BoolSignal(false)); r.stepOnce()
      r.write(Tag("LS-01"), BoolSignal(true)); r.stepOnce()
      received(r) shouldBe Some(RealSignal(1.0f))

    it("leaves a signal from another cell to be set by the user"):
      val twoCells = Vector(ProcessCell("A", "a", Vector(producer("A"))), ProcessCell("B", "b", Vector(consumer)))
      Interfaces.cellExchange(twoCells, wiring, "B") shouldBe CellExchange(Vector.empty, Vector("PL1_LS-01"))
      val r = CellRun.of(twoCells, "B", UnitMode.standard, wiring).value
      r.exchange shouldBe empty
      r.write(Tag("PL1_LS-01"), BoolSignal(true))
      truth(r) shouldBe true

  describe("the shared clock"):

    it("steps every unit in the same tick"):
      val r = run()
      r.stepOnce(); r.stepOnce()
      r.units.map(_._2.tickCount) shouldBe Vector(2, 2)
      r.tickCount shouldBe 2

    it("ticks every unit from one ticker, and stops it"):
      val r = run()
      r.startTicking(periodMs = 20)
      r.isTicking shouldBe true
      // Waited for rather than slept: on a loaded machine a fixed 150 ms saw no tick at all.
      val deadline = System.currentTimeMillis() + 30000   // SIGMA F_0199: generous, ends at the third tick
      while r.tickCount < 3 && System.currentTimeMillis() < deadline do Thread.sleep(10)
      r.stopTicking()
      r.isTicking shouldBe false
      val counts = r.units.map(_._2.tickCount)
      counts.head should be > 0
      counts.distinct.size shouldBe 1
      r.units.forall(!_._2.isTicking) shouldBe true   // no unit runs a clock of its own

    // F_0035: a read in the middle of a tick saw the first units after it and the last ones before it.
    it("never shows a unit behind the one read before it, while the run ticks"):
      val ids = (1 to 40).map(i => f"U-$i%02d").toVector
      val r   = CellRun(ProcessCell("Plant", "p", ids.map(unit(_, "fill"))), UnitMode.standard).value
      def seconds(u: String): Float =
        r.read(scoped(u, "packml/Admin/AccTimeSinceReset")).fold(fail(s"$u has no clock"))(_.asInstanceOf[RealSignal].value)
      val ticker = new Thread(() => (1 to 400).foreach(_ => r.stepOnce()))
      ticker.start()
      val behind = Iterator.continually((seconds(ids.head), seconds(ids.last)))
        .takeWhile(_ => ticker.isAlive).filter((first, last) => last < first).take(1).toVector
      ticker.join()
      behind shouldBe empty

    // F_0035: it waited 2 s for the tick it was called from.
    it("is stopped at once by a listener called from a tick"):
      val r      = run()
      val waited = new java.util.concurrent.LinkedBlockingQueue[Long]()
      r.subscribe(scoped("U-01", "packml/Admin/AccTimeSinceReset"), { _ =>
        val before = System.nanoTime()
        r.stopTicking()
        waited.add((System.nanoTime() - before) / 1000000L)
      })
      r.startTicking(periodMs = 20)
      try Option(waited.poll(30, java.util.concurrent.TimeUnit.SECONDS)).getOrElse(fail("no tick was heard")) should be < 1000L
      finally r.stopTicking()
      r.isTicking shouldBe false
