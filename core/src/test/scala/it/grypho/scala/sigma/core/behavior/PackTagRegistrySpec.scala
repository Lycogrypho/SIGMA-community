package it.grypho.scala.sigma.core.behavior

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M42.13 — the PackTags surface, and the decision recorded per field.
  *
  * The point of the registry is not the field list, which any document has; it is
  * that every field carries **where its value comes from**, so "which members
  * does SIGMA actually populate" is a question the code answers rather than a
  * paragraph that goes stale. These tests pin that property, not the prose.
  */
class PackTagRegistrySpec extends AnyFunSpec with Matchers:

  import PackTagGroup.*

  // ── Shape ──────────────────────────────────────────────────────────────────

  describe("the three structures"):

    it("has a non-empty table for each"):
      PackTagGroup.values.foreach: g =>
        withClue(s"$g: ") { PackTagRegistry.of(g) should not be empty }

    it("names each field once within its structure"):
      PackTagGroup.values.foreach: g =>
        val names = PackTagRegistry.of(g).map(_.name)
        withClue(s"$g: ") { names.distinct shouldBe names }

    it("files every field under the structure it was declared in"):
      PackTagGroup.values.foreach: g =>
        PackTagRegistry.of(g).foreach(f => withClue(s"${f.name}: ")(f.group shouldBe g))

    it("is the concatenation of the three, in structure order"):
      PackTagRegistry.all shouldBe
        PackTagGroup.values.toVector.flatMap(PackTagRegistry.of)

  // ── The decision per field, which is the deliverable ───────────────────────

  describe("every field says where its value comes from"):

    // The split is exhaustive by construction; this asserts it is also *useful* —
    // that neither side is empty, since a registry where everything is a stub
    // would be a conformant-looking shell, and one where nothing is would be a
    // claim SIGMA cannot back.
    it("partitions into derived and stubbed, with both non-empty"):
      PackTagRegistry.derived should not be empty
      PackTagRegistry.stubs   should not be empty
      (PackTagRegistry.derived ++ PackTagRegistry.stubs).toSet shouldBe PackTagRegistry.all.toSet

    it("gives every derived field a non-blank source"):
      PackTagRegistry.derived.foreach: f =>
        withClue(s"${f.name}: ") {
          f.source match
            case PackTagSource.Derived(from) => from.trim should not be empty
            case other                       => fail(s"expected Derived, got $other")
        }

    it("gives every stub a reason, so the gap is explained rather than silent"):
      PackTagRegistry.stubs.foreach: f =>
        withClue(s"${f.name}: ") {
          f.source match
            case PackTagSource.Stub(reason) => reason.trim should not be empty
            case other                      => fail(s"expected Stub, got $other")
        }

    // The four the survey found have no source anywhere in SIGMA's model. If one
    // of these ever becomes derivable, this test is the reminder to say so.
    it("stubs the fields the model has no source for"):
      Seq("MachSpeed", "CurMachSpeed", "MachDesignSpeed", "StopReason",
          "Product", "ProdConsumedCount", "ProdProcessedCount", "ProdDefectiveCount")
        .foreach: name =>
          withClue(s"$name: ") {
            PackTagRegistry.all.filter(_.name == name) should not be empty
            PackTagRegistry.all.filter(_.name == name).foreach(_.isStub shouldBe true)
          }

    it("derives the fields Parts A and B already supply"):
      Seq("UnitModeCurrent", "UnitSupportedModes", "StateRequested", "CntrlCmd")
        .foreach: name =>
          withClue(s"$name: ") {
            PackTagRegistry.all.find(_.name == name).map(_.isDerived) shouldBe Some(true)
          }

  // ── The members themselves ────────────────────────────────────────────────

  describe("the member lists"):

    it("carries the Command members every vendor library agrees on"):
      PackTagRegistry.of(Command).map(_.name) should contain allOf
        ("UnitMode", "UnitModeChangeRequest", "CntrlCmd", "CmdChangeRequest")

    // Verified against OPC 30050. Two absences are deliberate and were mistakes
    // in an earlier draft of the plan: there is no `EquipmentInterlock`, and no
    // `StateCurrent` — the current state *is* the state machine's.
    it("carries the Status members OPC 30050 lists, and not the invented ones"):
      val status = PackTagRegistry.of(Status).map(_.name)
      status should contain allOf
        ("UnitModeCurrent", "UnitSupportedModes", "StateRequested", "EquipmentBlocked")
      status should not contain "EquipmentInterlock"
      status should not contain "StateCurrent"

    it("carries the Admin members OPC 30050 lists"):
      PackTagRegistry.of(Admin).map(_.name) should contain allOf
        ("AlarmExtent", "AccTimeSinceReset", "StateCumulativeTime", "WarningExtent")

    it("marks the array-valued members as arrays"):
      Seq("Parameter", "Alarm", "Product").foreach: name =>
        withClue(s"$name: ") {
          PackTagRegistry.all.filter(_.name == name).foreach(_.array shouldBe true)
        }

    it("does not mark a scalar as an array"):
      Seq("CntrlCmd", "AlarmExtent", "AccTimeSinceReset").foreach: name =>
        withClue(s"$name: ") {
          PackTagRegistry.all.filter(_.name == name).foreach(_.array shouldBe false)
        }

  // ── Shape and sizing (M42.16a) ─────────────────────────────────────────────────────────

  describe("member shapes, following OPC 30050 member by member"):

    it("makes every Parameter an array of descriptors, sized by the right part of the model"):
      PackTagRegistry.get(Command, "Parameter").map(_.shape) shouldBe
        Some(PackTagShape.Descriptors(PackTagExtent.PhaseParameters))
      PackTagRegistry.get(Status, "Parameter").map(_.shape) shouldBe
        Some(PackTagShape.Descriptors(PackTagExtent.PhaseParameters))
      PackTagRegistry.get(Admin, "Parameter").map(_.shape) shouldBe
        Some(PackTagShape.Descriptors(PackTagExtent.EmParameters))

    // The plan first proposed descriptors for *every* array; the standard has
    // plain Int32 arrays here, and StateCurrentTime is mode × state.
    it("keeps the time accumulators plain integer arrays, by mode and by mode × state"):
      PackTagRegistry.get(Admin, "ModeCurrentTime").map(_.dims) shouldBe Some(Vector(PackTagExtent.Modes))
      PackTagRegistry.get(Admin, "StateCumulativeTime").map(_.dims) shouldBe
        Some(Vector(PackTagExtent.Modes, PackTagExtent.States))
      PackTagRegistry.get(Admin, "StateCurrentTime").map(_.shape) shouldBe
        Some(PackTagShape.Values(Vector(PackTagExtent.Modes, PackTagExtent.States)))

    it("sizes every stubbed array by the one named constant, never by the model"):
      PackTagRegistry.stubs.filter(_.array).foreach: f =>
        withClue(s"${f.name}: ")(f.dims shouldBe Vector(PackTagExtent.Unmodelled))

    it("declares the descriptor as id, name, unit and value"):
      PackTagRegistry.descriptor.map(_._1) shouldBe Vector("ID", "Name", "Unit", "Value")

  describe("PackTagLayout"):

    def phase(name: String, params: String*) =
      Phase(name, Map.empty, Vector.empty, params.map(Parameter(_, "", 0, 1)).toVector)
    def unit(id: String, phases: Vector[Phase], ems: Vector[EquipmentModule] = Vector.empty) =
      ProcessUnit(id, id, ConditionCatalog(Map.empty), ems, Phases(PhaseModelKind.StateMachine, phases))
    def em(id: String, params: Vector[String], inner: Vector[EquipmentModule] = Vector.empty) =
      EquipmentModule(id, id, parameters = params.map(Parameter(_, "", 0, 1)), equipmentModules = inner)

    // SIGMA F_0004 step 5 (decided 2026-10-13): one slot per (phase, parameter), so two phases'
    // `Rate` are two slots; and the extent is the largest unit's, not a cell-wide union.
    it("gives each phase its own slot for a parameter name another phase shares"):
      val u = unit("U1", Vector(phase("fill", "Target", "Rate"), phase("drain", "Rate")))
      PackTagLayout.phaseSlots(u).map(_.name) shouldBe Vector("fill.Target", "fill.Rate", "drain.Rate")

    it("sizes the phase-parameter arrays by the largest unit"):
      val cell = ProcessCell("C", "c", Vector(
        unit("U1", Vector(phase("fill", "Target", "Rate"), phase("drain", "Rate"))),
        unit("U2", Vector(phase("mix", "Speed")))))
      PackTagLayout.counts(cell, UnitMode.standard).phaseParameters shouldBe 3

    it("gives each EM its own slot, through inner modules too, named by path"):
      val u = unit("U1", Vector(phase("p")),
        Vector(em("EM1", Vector("Setpoint"), inner = Vector(em("EM1a", Vector("Delay", "Setpoint"))))))
      PackTagLayout.emSlots(u).map(_.name) shouldBe Vector("EM1.Setpoint", "EM1/EM1a.Delay", "EM1/EM1a.Setpoint")
      PackTagLayout.counts(ProcessCell("C", "c", Vector(u)), UnitMode.standard).emParameters shouldBe 3

    it("ignores units without phases, which host no PackTags"):
      val cell = ProcessCell("C", "c", Vector(unit("Idle", Vector.empty, Vector(em("EM9", Vector("X"))))))
      PackTagLayout.phasedUnits(cell) shouldBe empty
      PackTagLayout.counts(cell, UnitMode.standard).emParameters shouldBe 0

    it("never sizes an array below one, since no dialect accepts an empty one"):
      val c = PackTagLayout.Counts(phaseParameters = 0, emParameters = 0, modes = 0)
      PackTagExtent.values.foreach(e => withClue(s"$e: ")(c.of(e) should be >= 1))

    it("sizes States from the registry and Modes from the project"):
      val c = PackTagLayout.counts(ProcessCell("C", "c", Vector.empty), UnitMode.standard)
      c.of(PackTagExtent.States) shouldBe OuterStateRegistry.all.size
      c.of(PackTagExtent.Modes)  shouldBe 3

  // ── The command encoding, on CommandRegistry rather than a table of its own ─

  describe("CntrlCmd numbers (M42.13)"):

    it("gives every command a number"):
      CommandRegistry.commands.foreach: c =>
        withClue(s"$c: ") { CommandRegistry.cntrlCmd(c) should be > 0 }

    it("gives no two commands the same number"):
      val numbers = CommandRegistry.commands.map(CommandRegistry.cntrlCmd)
      numbers.distinct shouldBe numbers

    it("reserves 0 for no command, as the state numbering reserves it for no state"):
      CommandRegistry.commands.map(CommandRegistry.cntrlCmd) should not contain 0
      CommandRegistry.commandFor(0) shouldBe None

    it("round-trips a number back to its command"):
      CommandRegistry.commands.foreach: c =>
        withClue(s"$c: ") { CommandRegistry.commandFor(CommandRegistry.cntrlCmd(c)) shouldBe Some(c) }

    // Corroborated against a third-party implementation whose *state* numbers
    // match SIGMA's verified OPC 30050 set exactly — which is corroboration, not
    // verification, since the OPC UA rendering uses methods rather than a command
    // tag. Pinned so a future change to these is a deliberate one.
    it("uses the conventional encoding"):
      Vector("Reset", "Start", "Stop", "Hold", "Unhold", "Suspend", "Unsuspend",
             "Abort", "Clear").map(CommandRegistry.cntrlCmd) shouldBe
        Vector(1, 2, 3, 4, 5, 6, 7, 8, 9)
