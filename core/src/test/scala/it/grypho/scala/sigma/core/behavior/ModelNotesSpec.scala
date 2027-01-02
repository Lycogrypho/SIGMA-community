package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0091 — what validation accepts and a user probably did not mean. */
class ModelNotesSpec extends AnyFunSpec with Matchers:

  private val unconditional = ConditionRef.AlwaysTrue

  private def notes(state: String, target: TransitionTarget, condition: ConditionRef = unconditional): Vector[String] =
    val fill = Phase.empty("fill").withSlot(state,
      PhaseSlot.Machine(Vector(SubStatus("a"), SubStatus("b")), Vector(Transition(condition, target))))
    ModelNotes.of(Vector(ProcessCell("C", "c", Vector(ProcessUnit("U1", "u", ConditionCatalog(Map.empty), Vector.empty,
      Phases(PhaseModelKind.StateMachine, Vector(Phase.empty("drain"), fill)))))))

  describe("an exit from a state that advances by itself"):

    it("is noted with its place, its target and what happens instead"):
      notes("completing", TransitionTarget.ToPhase("drain")) shouldBe Vector(
        "cell 'C' / unit 'U1' / phase 'fill' / completing: the transition to phase 'drain' has no effect, because " +
          "Completing goes on to Complete by itself. Put it in a stable state, such as Execute")

    it("is noted in every transitional state, and in no stable one"):
      OuterStateRegistry.all.foreach { s =>
        withClue(s"${s.key}: ")(notes(s.key, TransitionTarget.ToOuterState("aborting")).size shouldBe (if s.isTransitional then 1 else 0))
      }

    it("is not noted when it only changes the sub-status, or is parked"):
      notes("completing", TransitionTarget.ToSubStatus("b")) shouldBe empty
      notes("completing", TransitionTarget.ToPhase("drain"), ConditionRef.AlwaysFalse) shouldBe empty

  /** F_0123 — 0 has no logarithm, so the generated module stays at the low end of its range. */
  describe("a logarithmic scale"):

    def scaled(t: CmType, config: (String, Double)*): Vector[String] =
      val inner = EquipmentModule("PUMP", "Pump", controlModules = Vector(PrimitiveCM(t, Tag("X-01"), "x", configParams = config.toMap)))
      ModelNotes.of(Vector(ProcessCell("C", "c", Vector(ProcessUnit("U1", "u", ConditionCatalog(Map.empty),
        Vector(EquipmentModule("SKID", "Skid", equipmentModules = Vector(inner))), Phases(PhaseModelKind.StateMachine, Vector.empty))))))

    it("is noted when its range starts at 0 or less, as the default does, with its place"):
      scaled(CmType.AO, "Config_LinearScale" -> 0.0) shouldBe Vector(
        "cell 'C' / unit 'U1' / equipment module 'SKID/PUMP' / 'X-01' has a logarithmic scale that starts at 0.0, which has no " +
          "logarithm, so it stays at the low end of its range. Give it a Config_Min above 0")
      scaled(CmType.AI, "Config_LinearScale" -> 0.0, "Config_MinRaw" -> -5.0).head should (include("starts at -5.0") and include("Config_MinRaw"))

    it("is not noted above 0, nor is a linear one"):
      scaled(CmType.AO, "Config_LinearScale" -> 0.0, "Config_Min" -> 1.0) shouldBe empty
      scaled(CmType.AI, "Config_LinearScale" -> 0.0, "Config_MinRaw" -> 4.0) shouldBe empty
      scaled(CmType.AO) shouldBe empty
      scaled(CmType.DO) shouldBe empty

  /** F_0105 — an interlock blocks an output, and nothing reads the one of another module. */
  describe("an interlock"):

    def interlocked(t: CmType, ref: ConditionRef): Vector[String] =
      val em = EquipmentModule("EM-01", "Tank", controlModules = Vector(PrimitiveCM(t, Tag("X-01"), "x", ref)))
      ModelNotes.of(Vector(ProcessCell("C", "c", Vector(ProcessUnit("U1", "u",
        ConditionCatalog(Map("high" -> Condition.Status(Tag("LS-01")))), Vector(em), Phases(PhaseModelKind.StateMachine, Vector.empty))))))

    it("is noted on an input, with its place"):
      interlocked(CmType.AI, ConditionRef("high")) shouldBe Vector(
        "cell 'C' / unit 'U1' / equipment module 'EM-01' / the interlock of 'X-01' has no effect, because only an output is " +
          "blocked by one. Put it on the outputs it has to stop")
      interlocked(CmType.DI, ConditionRef.AlwaysFalse) should have size 1

    it("is not noted on an output, nor where there is none"):
      interlocked(CmType.AO, ConditionRef("high")) shouldBe empty
      interlocked(CmType.DO, ConditionRef("high")) shouldBe empty
      interlocked(CmType.AI, ConditionRef.AlwaysTrue) shouldBe empty

  /** D_0100 — a generated equipment module is in its first declared state after a download. */
  describe("the state an equipment module starts in"):
    import dsl.*

    val xv = Tag("XV-01")
    val sc = Tag("SC-01")
    val p1 = Tag("P-01")

    def unitNotes(em: EquipmentModule, phase: Phase = Phase.empty("fill")): Vector[String] =
      ModelNotes.of(Vector(processCell("C", "c")(processUnit("U1", "u")(conditions(), equipment(em), phases(stateMachine)(phase)))))

    def inlet(ss: State*): EquipmentModule =
      equipmentModule("EM-01", "Inlet")(controls(dOut(xv, "Inlet valve"), aOut(sc, "Speed")), states(ss*))

    val open   = state("open")(command(cm(xv), "Open"))
    val closed = state("closed")(command(cm(xv), "close"), command(cm(sc), "set", cmdLiteral(0.0)))

    it("is noted when it turns an output on, with its place, its state and the outputs"):
      unitNotes(inlet(open, closed)) shouldBe Vector(
        "cell 'C' / unit 'U1' / equipment module 'EM-01' / after a download it is in its first state, 'open', which " +
          "turns on XV-01 before any phase runs. Declare a safe state first")

    it("is not noted when it turns nothing on, or when there is none"):
      unitNotes(inlet(closed, open)) shouldBe empty
      unitNotes(inlet()) shouldBe empty

    it("counts an analog output that is given a value other than 0"):
      def speed(v: CommandValue) = inlet(state("run")(command(cm(sc), "set", v)))
      unitNotes(speed(cmdLiteral(40.0))).head should include("turns on SC-01")
      unitNotes(speed(cmdParam("Speed"))).head should include("turns on SC-01")
      unitNotes(speed(cmdLiteral(0.0))) shouldBe empty

    it("counts what an analog output takes while its controller is inactive, as it is after a download (F_0102)"):
      def handed(otherwise: CommandValue.Fixed) =
        inlet(state("auto")(command(cm(sc), "set", CommandValue.Ac(Tag("AC-01"), "S", otherwise))))
      unitNotes(handed(CommandValue.Literal(40.0))).head should include("turns on SC-01")
      unitNotes(handed(CommandValue.Param(ParamRef("Speed")))).head should include("turns on SC-01")
      unitNotes(handed(CommandValue.Literal(0.0))) shouldBe empty

    it("does not count a command parked on AlwaysFalse"):
      unitNotes(inlet(state("open")(command(cm(xv), "open", ConditionRef.AlwaysFalse)))) shouldBe empty

    it("is not noted when the first phase chooses the state in Stopped"):
      def stopped(slot: PhaseSlot) = Phase.empty("fill").withSlot("stopped", slot)
      val close = DeviceStatus(emRef("EM-01"), stateRef("closed"))
      unitNotes(inlet(open, closed), stopped(PhaseSlot.Flat(Vector(close)))) shouldBe empty
      unitNotes(inlet(open, closed), stopped(PhaseSlot.Machine(Vector(SubStatus("a", Vector(close))), Vector.empty))) shouldBe empty
      unitNotes(inlet(open, closed), Phase.empty("fill").withSlot("aborted", PhaseSlot.Flat(Vector(close)))) should have size 1

    it("follows the parent's state into an inner module, and its own first state where the parent names none"):
      val pump = equipmentModule("PUMP", "Pump")(controls(dOut(p1, "Pump")),
        states(state("run")(command(cm(p1), "start")), state("off")(command(cm(p1), "stop"))))
      def skid(first: State) = equipmentModule("SKID", "Skid")(controls(), states(first), innerEms(pump))
      unitNotes(skid(state("idle")())) shouldBe Vector(
        "cell 'C' / unit 'U1' / equipment module 'SKID/PUMP' / after a download it is in its first state, 'run', which " +
          "turns on P-01 before any phase runs. Declare a safe state first")
      unitNotes(skid(state("idle")().commanding(device(emRef("PUMP"), stateRef("off"))))) shouldBe empty
      unitNotes(skid(state("feed")().commanding(device(emRef("PUMP"), stateRef("run"))))) shouldBe Vector(
        "cell 'C' / unit 'U1' / equipment module 'SKID/PUMP' / after a download it is in state 'run', by its parent's " +
          "first state, which turns on P-01 before any phase runs. Declare a safe state first")
      // Stopped chooses the skid's state, which reaches the pump only when it names it.
      def inStopped(skidState: State) = unitNotes(skid(skidState), Phase.empty("fill").withSlot("stopped",
        PhaseSlot.Flat(Vector(device(emRef("SKID"), stateRef(skidState.name))))))
      inStopped(state("feed")().commanding(device(emRef("PUMP"), stateRef("run")))) shouldBe empty
      inStopped(state("idle")()) should have size 1
