package it.grypho.scala.sigma.runtime

import it.grypho.scala.sigma.core.behavior.{
  Condition, ConditionCatalog, ConditionRef, DeviceStatus, EmRef, Phase, PhaseSlot,
  StateRef, SubStatus, Tag, Transition, TransitionTarget
}
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

class PhaseInnerExecutorSpec extends AnyFunSpec with Matchers:

  // ── Fixtures ───────────────────────────────────────────────────────────────

  def ds(emId: String, stateName: String): DeviceStatus =
    DeviceStatus(EmRef(emId), StateRef(stateName))

  val heater = "EM-01"
  val mixer  = "EM-02"
  val tank   = "EM-03"

  // A fully specified phase — all seven state assignments populated.
  val fullPhase: Phase = Phase(
    name       = "production",
    execute    = PhaseSlot.Flat(Vector(ds(heater, "heating"),   ds(mixer, "mixing high speed"), ds(tank, "holding"))),
    aborting   = PhaseSlot.Flat(Vector(ds(heater, "off"),        ds(tank, "draining"))),
    resetting  = PhaseSlot.Flat(Vector(ds(heater, "off"),        ds(mixer, "off"),              ds(tank, "holding"))),
    starting   = PhaseSlot.Flat(Vector(ds(heater, "heating"),   ds(tank, "holding"))),
    completing = PhaseSlot.Flat(Vector(ds(heater, "off"),        ds(mixer, "off"))),
    holding    = PhaseSlot.Flat(Vector(ds(heater, "heating"),   ds(tank, "holding"))),
    held       = PhaseSlot.Flat(Vector(ds(heater, "heating"),   ds(tank, "holding")))
  )

  // A minimal phase — only the two mandatory states.
  val minimalPhase: Phase = Phase(
    name     = "fill",
    execute  = PhaseSlot.Flat(Vector(ds(tank, "filling"))),
    aborting = PhaseSlot.Flat(Vector(ds(tank, "draining")))
  )

  def resolve(ph: Phase, state: PhaseState): Vector[EmActivation] =
    PhaseInnerExecutor.resolve(ph, state)

  // ── Fully specified phase — all active states return the right activations ─

  describe("PhaseInnerExecutor.resolve (fully specified phase)"):

    it("Execute → execute assignments"):
      resolve(fullPhase, PhaseState.Execute) shouldBe Vector(
        EmActivation.active(heater, "heating"),
        EmActivation.active(mixer,  "mixing high speed"),
        EmActivation.active(tank,   "holding")
      )

    it("Aborting → aborting assignments"):
      resolve(fullPhase, PhaseState.Aborting) shouldBe Vector(
        EmActivation.active(heater, "off"),
        EmActivation.active(tank,   "draining")
      )

    it("Resetting → resetting assignments"):
      resolve(fullPhase, PhaseState.Resetting) shouldBe Vector(
        EmActivation.active(heater, "off"),
        EmActivation.active(mixer,  "off"),
        EmActivation.active(tank,   "holding")
      )

    it("Starting → starting assignments"):
      resolve(fullPhase, PhaseState.Starting) shouldBe Vector(
        EmActivation.active(heater, "heating"),
        EmActivation.active(tank,   "holding")
      )

    it("Completing → completing assignments"):
      resolve(fullPhase, PhaseState.Completing) shouldBe Vector(
        EmActivation.active(heater, "off"),
        EmActivation.active(mixer,  "off")
      )

    it("Holding → holding assignments"):
      resolve(fullPhase, PhaseState.Holding) shouldBe Vector(
        EmActivation.active(heater, "heating"),
        EmActivation.active(tank,   "holding")
      )

    it("Held → held assignments"):
      resolve(fullPhase, PhaseState.Held) shouldBe Vector(
        EmActivation.active(heater, "heating"),
        EmActivation.active(tank,   "holding")
      )

  // ── Stable wait states always produce an empty vector ─────────────────────

  describe("Stable states return empty (no EM assignments)"):

    Seq(
      PhaseState.Stopped,
      PhaseState.Idle,
      PhaseState.Complete,
      PhaseState.Aborted
    ).foreach: s =>
      it(s"$s → empty"):
        resolve(fullPhase, s) shouldBe Vector.empty

  // ── Minimal phase — optional states default to empty ──────────────────────

  describe("Minimal phase (only execute + aborting defined)"):

    it("Execute → execute assignment"):
      resolve(minimalPhase, PhaseState.Execute) shouldBe
        Vector(EmActivation.active(tank, "filling"))

    it("Aborting → aborting assignment"):
      resolve(minimalPhase, PhaseState.Aborting) shouldBe
        Vector(EmActivation.active(tank, "draining"))

    it("unspecified transitional states return empty"):
      Seq(
        PhaseState.Resetting,
        PhaseState.Starting,
        PhaseState.Completing,
        PhaseState.Holding,
        PhaseState.Held
      ).foreach: s =>
        resolve(minimalPhase, s) shouldBe Vector.empty

  // ── DSL round-trip: phase builder populates all fields ────────────────────

  describe("Phase model — extended fields"):

    it("default fields are empty when not provided"):
      val p = Phase("x", execute = PhaseSlot.Flat(), aborting = PhaseSlot.Flat())
      p.resetting  shouldBe PhaseSlot.Flat()
      p.starting   shouldBe PhaseSlot.Flat()
      p.completing shouldBe PhaseSlot.Flat()
      p.holding    shouldBe PhaseSlot.Flat()
      p.held       shouldBe PhaseSlot.Flat()

    it("all seven fields are independently addressable"):
      fullPhase.execute.assignments.size    shouldBe 3
      fullPhase.aborting.assignments.size   shouldBe 2
      fullPhase.resetting.assignments.size  shouldBe 3
      fullPhase.starting.assignments.size   shouldBe 2
      fullPhase.completing.assignments.size shouldBe 2
      fullPhase.holding.assignments.size    shouldBe 2
      fullPhase.held.assignments.size       shouldBe 2

  // F_0075 — ten of the seventeen were answered with nothing, whatever the phase commanded there.
  describe("PhaseInnerExecutor.resolve — every state"):
    it("gives what the phase commands in that state"):
      PhaseState.values.foreach { s =>
        val phase = Phase.empty("p").withSlot(s.toString.toLowerCase, PhaseSlot.Flat(Vector(ds(heater, "off"))))
        withClue(s"$s: ")(PhaseInnerExecutor.resolve(phase, s) shouldBe Vector(EmActivation.active(heater, "off")))
      }

  // ── PhaseInnerExecutor.step — Flat slot ───────────────────────────────────

  describe("PhaseInnerExecutor.step — Flat slot"):

    val flatSlot = PhaseSlot.Flat(Vector(ds(heater, "heating"), ds(tank, "holding")))
    val catalog  = ConditionCatalog(Map.empty)

    it("returns flat activations with no sub-status tracking"):
      val (acts, newSub, outerKey, _) = PhaseInnerExecutor.step(flatSlot, None, catalog, SignalMap.empty, 0L)
      acts    shouldBe Vector(EmActivation.active(heater, "heating"), EmActivation.active(tank, "holding"))
      newSub  shouldBe None
      outerKey shouldBe None

    it("empty Flat slot returns empty activations"):
      val (acts, newSub, outerKey, _) = PhaseInnerExecutor.step(PhaseSlot.Flat(), None, catalog, SignalMap.empty, 0L)
      acts     shouldBe Vector.empty
      newSub   shouldBe None
      outerKey shouldBe None

  // ── PhaseInnerExecutor.step — Machine slot ────────────────────────────────

  describe("PhaseInnerExecutor.step — Machine slot"):

    val ss1 = SubStatus("heat-up",  Vector(ds(heater, "heating")))
    val ss2 = SubStatus("hold",     Vector(ds(heater, "hold"),   ds(tank, "holding")))
    val ss3 = SubStatus("cool-down",Vector(ds(heater, "off")))

    val cond  = Condition.Status(Tag("sensor"))
    val tToSS = Transition(ConditionRef("ready"), TransitionTarget.ToSubStatus("hold"))
    val tToOs = Transition(ConditionRef("done"),  TransitionTarget.ToOuterState("completing"))

    val emptyCatalog  = ConditionCatalog(Map.empty)
    val condOff       = ConditionCatalog(Map("ready" -> cond, "done" -> cond))  // sensor OFF → both false
    val condReadyOn   = ConditionCatalog(Map("ready" -> cond, "done" -> cond))  // sensor ON  → first fires
    val condDoneOn    = ConditionCatalog(Map("done"  -> cond))

    def signalOn(tag: String): SignalMap  = SignalMap.of(tag -> 1.0)
    def signalOff(tag: String): SignalMap = SignalMap.of(tag -> 0.0)

    val machine = PhaseSlot.Machine(Vector(ss1, ss2, ss3), Vector(tToSS, tToOs))

    it("no active sub-status defaults to first sub-status"):
      val (acts, newSub, outerKey, _) = PhaseInnerExecutor.step(machine, None, emptyCatalog, SignalMap.empty, 0L)
      acts     shouldBe Vector(EmActivation.active(heater, "heating"))
      newSub   shouldBe Some("heat-up")
      outerKey shouldBe None

    it("explicit active sub-status uses that sub-status"):
      val (acts, newSub, outerKey, _) = PhaseInnerExecutor.step(machine, Some("hold"), emptyCatalog, SignalMap.empty, 0L)
      acts     shouldBe Vector(EmActivation.active(heater, "hold"), EmActivation.active(tank, "holding"))
      newSub   shouldBe Some("hold")
      outerKey shouldBe None

    it("unknown active sub-status falls back to first sub-status"):
      val (acts, newSub, _, _) = PhaseInnerExecutor.step(machine, Some("nonexistent"), emptyCatalog, SignalMap.empty, 0L)
      acts   shouldBe Vector(EmActivation.active(heater, "heating"))
      newSub shouldBe Some("heat-up")

    it("ToSubStatus transition fires when condition is true"):
      val signals = signalOn("sensor")
      val (acts, newSub, outerKey, _) = PhaseInnerExecutor.step(machine, None, condReadyOn, signals, 0L)
      // activations are still from current sub-status (heat-up)
      acts     shouldBe Vector(EmActivation.active(heater, "heating"))
      newSub   shouldBe Some("hold")   // advanced to target
      outerKey shouldBe None

    it("no transition fires when all conditions are false"):
      val signals = signalOff("sensor")
      val (_, newSub, outerKey, _) = PhaseInnerExecutor.step(machine, None, condOff, signals, 0L)
      newSub   shouldBe Some("heat-up")
      outerKey shouldBe None

    it("ToOuterState transition fires and returns the outer-state key"):
      val outerOnly = PhaseSlot.Machine(Vector(ss1), Vector(tToOs))
      val signals   = signalOn("sensor")
      val (acts, newSub, outerKey, _) = PhaseInnerExecutor.step(outerOnly, None, condDoneOn, signals, 0L)
      acts     shouldBe Vector(EmActivation.active(heater, "heating"))
      newSub   shouldBe None
      outerKey shouldBe Some("completing")

    it("empty machine returns empty activations"):
      val empty = PhaseSlot.Machine(Vector.empty, Vector.empty)
      val (acts, newSub, outerKey, _) = PhaseInnerExecutor.step(empty, None, emptyCatalog, SignalMap.empty, 0L)
      acts     shouldBe Vector.empty
      newSub   shouldBe None
      outerKey shouldBe None


  // ── AlwaysTrue guard (1.9) ────────────────────────────────────────────────

  describe("PhaseInnerExecutor.step — AlwaysTrue guard (1.9)"):

    val emptyCat = ConditionCatalog(Map.empty)

    it("an AlwaysTrue arc fires even though the sentinel is absent from the catalog"):
      val slot = PhaseSlot.Machine(
        Vector(SubStatus("a", Vector(ds(heater, "heating"))), SubStatus("b", Vector.empty)),
        Vector(Transition(ConditionRef.AlwaysTrue, TransitionTarget.ToSubStatus("b"))))
      val (_, newSub, _, _) = PhaseInnerExecutor.step(slot, None, emptyCat, SignalMap.empty, 0L)
      newSub shouldBe Some("b")

    it("an AlwaysTrue arc fires to an outer state"):
      val slot = PhaseSlot.Machine(
        Vector(SubStatus("a", Vector.empty)),
        Vector(Transition(ConditionRef.AlwaysTrue, TransitionTarget.ToOuterState("completing"))))
      val (_, _, outerKey, _) = PhaseInnerExecutor.step(slot, None, emptyCat, SignalMap.empty, 0L)
      outerKey shouldBe Some("completing")

    it("an AlwaysTrue arc fires to another phase"):
      val slot = PhaseSlot.Machine(
        Vector(SubStatus("a", Vector.empty)),
        Vector(Transition(ConditionRef.AlwaysTrue, TransitionTarget.ToPhase("drain"))))
      val (_, _, _, target) = PhaseInnerExecutor.step(slot, None, emptyCat, SignalMap.empty, 0L)
      target shouldBe Some("drain")

  // ── AlwaysFalse guard (M32.3) ─────────────────────────────────────────────

  describe("PhaseInnerExecutor.step — AlwaysFalse guard (M32.3)"):

    val emptyCat = ConditionCatalog(Map.empty)

    // The point of the sentinel: parking an arc keeps it, its target and its
    // place in the ordering, where deleting it loses all three.
    it("an AlwaysFalse arc never fires"):
      val slot = PhaseSlot.Machine(
        Vector(SubStatus("a", Vector.empty), SubStatus("b", Vector.empty)),
        Vector(Transition(ConditionRef.AlwaysFalse, TransitionTarget.ToSubStatus("b"))))
      val (_, newSub, _, _) = PhaseInnerExecutor.step(slot, None, emptyCat, SignalMap.empty, 0L)
      // "Nothing fired" is reported as staying in the current sub-status, not as
      // `None` — `None` would mean the machine had no sub-status at all.
      newSub shouldBe Some("a")

    // It must not merely be unknown-and-therefore-dead: an unknown name behaves
    // the same way, so this pins that a *later* arc still gets its turn.
    it("a parked arc does not block the arcs after it"):
      val slot = PhaseSlot.Machine(
        Vector(SubStatus("a", Vector.empty), SubStatus("b", Vector.empty), SubStatus("c", Vector.empty)),
        Vector(
          Transition(ConditionRef.AlwaysFalse, TransitionTarget.ToSubStatus("b")),
          Transition(ConditionRef.AlwaysTrue,  TransitionTarget.ToSubStatus("c"))
        ))
      val (_, newSub, _, _) = PhaseInnerExecutor.step(slot, None, emptyCat, SignalMap.empty, 0L)
      newSub shouldBe Some("c")

    it("first-match-wins is unaffected: a live arc before a parked one still wins"):
      val slot = PhaseSlot.Machine(
        Vector(SubStatus("a", Vector.empty), SubStatus("b", Vector.empty), SubStatus("c", Vector.empty)),
        Vector(
          Transition(ConditionRef.AlwaysTrue,  TransitionTarget.ToSubStatus("b")),
          Transition(ConditionRef.AlwaysFalse, TransitionTarget.ToSubStatus("c"))
        ))
      val (_, newSub, _, _) = PhaseInnerExecutor.step(slot, None, emptyCat, SignalMap.empty, 0L)
      newSub shouldBe Some("b")

    it("an earlier guarded arc still wins over a later AlwaysTrue fallback"):
      val onCat = ConditionCatalog(Map("ready" -> Condition.Status(Tag("sensor"))))
      val slot  = PhaseSlot.Machine(
        Vector(SubStatus("a", Vector.empty), SubStatus("b", Vector.empty), SubStatus("c", Vector.empty)),
        Vector(
          Transition(ConditionRef("ready"),     TransitionTarget.ToSubStatus("b")),
          Transition(ConditionRef.AlwaysTrue,   TransitionTarget.ToSubStatus("c"))))
      val (_, newSub, _, _) =
        PhaseInnerExecutor.step(slot, None, onCat, SignalMap.of("sensor" -> 1.0), 0L)
      newSub shouldBe Some("b")

    it("an AlwaysTrue fallback fires when the earlier guard is false"):
      val offCat = ConditionCatalog(Map("ready" -> Condition.Status(Tag("sensor"))))
      val slot   = PhaseSlot.Machine(
        Vector(SubStatus("a", Vector.empty), SubStatus("b", Vector.empty), SubStatus("c", Vector.empty)),
        Vector(
          Transition(ConditionRef("ready"),   TransitionTarget.ToSubStatus("b")),
          Transition(ConditionRef.AlwaysTrue, TransitionTarget.ToSubStatus("c"))))
      val (_, newSub, _, _) =
        PhaseInnerExecutor.step(slot, None, offCat, SignalMap.of("sensor" -> 0.0), 0L)
      newSub shouldBe Some("c")

  // ── SIGMA F_0043 — a guard built from references ────────────────────────────────────────

  describe("PhaseInnerExecutor.step — a guard built from references (SIGMA F_0043)"):

    // `ready` is `sensorOn && !blocked`, both by name: the M35 way of writing it.
    val refCat = ConditionCatalog(Map(
      "sensorOn" -> Condition.Status(Tag("sensor")),
      "blocked"  -> Condition.Status(Tag("block")),
      "ready"    -> Condition.And(Condition.Ref("sensorOn"), Condition.Negate(Condition.Ref("blocked")))))
    val slot = PhaseSlot.Machine(
      Vector(SubStatus("a", Vector.empty), SubStatus("b", Vector.empty)),
      Vector(Transition(ConditionRef("ready"), TransitionTarget.ToSubStatus("b"))))

    it("fires when the referenced conditions hold"):
      val (_, newSub, _, _) = PhaseInnerExecutor.step(slot, None, refCat, SignalMap.of("sensor" -> 1.0), 0L)
      newSub shouldBe Some("b")

    it("holds when one of them does not"):
      val (_, newSub, _, _) =
        PhaseInnerExecutor.step(slot, None, refCat, SignalMap.of("sensor" -> 1.0, "block" -> 1.0), 0L)
      newSub shouldBe Some("a")
