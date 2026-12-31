package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import it.grypho.scala.sigma.testkit.StReverseGeneratorFixture.*

class StReverseGeneratorSpec extends AnyFunSpec with Matchers:

  // ── Flat-unit fixtures ────────────────────────────────────────────────────

  private val openState   = State("open",   Vector.empty)
  private val closedState = State("closed", Vector.empty)
  private val faultState  = State("fault",  Vector.empty)

  private val valve1 = EquipmentModule("EM-01", "Valve 1",
    states = Vector(openState, closedState, faultState))
  private val valve2 = EquipmentModule("EM-02", "Valve 2",
    states = Vector(openState, closedState))

  private val fillPhase = Phase(
    name     = "fill",
    execute  = PhaseSlot.Flat(Vector(
      DeviceStatus(EmRef("EM-01"), StateRef("open")),
      DeviceStatus(EmRef("EM-02"), StateRef("closed"))
    )),
    aborting = PhaseSlot.Flat(Vector(
      DeviceStatus(EmRef("EM-01"), StateRef("fault"))
    ))
  )

  private val flatUnit = ProcessUnit(
    "U-01", "Tank",
    ConditionCatalog(Map.empty),
    Vector(valve1, valve2),
    Phases(PhaseModelKind.StateMachine, Vector(fillPhase))
  )

  private val flatProject = SigmaProject(
    cells = Vector(ProcessCell("Plant", "Plant", Vector(flatUnit)))
  )

  // ── Helpers ───────────────────────────────────────────────────────────────

  private def generatePhaseFile(project: SigmaProject, phaseName: String): String =
    val flat = project.flattenAll match
      case Right(p) => p
      case Left(es) => fail(s"flattenAll failed: $es")
    // SIGMA F_0110 — the phase file carries its unit: `phase_<unit>_<phase>.st`.
    val unit = flat.cells.flatMap(_.units).find(_.phases.phases.exists(_.name == phaseName))
      .getOrElse(fail(s"no unit has phase '$phaseName'")).id
    val path = s"st/Plant/phase_${PlcIdentifiers.ident(unit)}_${PlcIdentifiers.ident(phaseName)}.st"
    StGenerator.generate(flat).find(_.path == path)
      .getOrElse(fail(s"phase file '$path' not found in generated output"))
      .content

  private def reverse(
    project:    SigmaProject,
    cellName:   String,
    stContent:  String
  ): (SigmaProject, ReverseGeneratorDelta) =
    StReverseGenerator(project, cellName, stContent, StPhaseDialect) match
      case Right((p, Vector(d))) => (p, d)
      case Right((_, ds))        => fail(s"one phase file, ${ds.size} deltas")
      case Left(e)               => fail(s"StReverseGenerator failed: $e")

  // ── Tests ─────────────────────────────────────────────────────────────────

  describe("StReverseGenerator"):

    describe("flat unit — no change"):

      it("returns the original project unchanged when no assignments differ"):
        val stContent = generatePhaseFile(flatProject, "fill")
        val (updatedProject, delta) = reverse(flatProject, "Plant", stContent)
        updatedProject shouldBe flatProject
        delta.changes shouldBe empty

    describe("flat unit — single change"):

      it("applies a changed EM state assignment to the correct slot"):
        val stContent = generatePhaseFile(flatProject, "fill")
        // Simulate editing: change EM-01 in execute from "open" to "closed"
        val edited = stContent.replace(
          "U_01_EM_01.State := 0;  (* open *)",
          "U_01_EM_01.State := 1;  (* closed *)"
        )
        val (updated, delta) = reverse(flatProject, "Plant", edited)
        val executeSlot = updated.cells.head.units.head.phases.phases.head.execute
        executeSlot shouldBe PhaseSlot.Flat(Vector(
          DeviceStatus(EmRef("EM-01"), StateRef("closed")),
          DeviceStatus(EmRef("EM-02"), StateRef("closed"))
        ))

      it("reports the changed assignment in the delta"):
        val stContent = generatePhaseFile(flatProject, "fill")
        val edited = stContent.replace(
          "U_01_EM_01.State := 0;  (* open *)",
          "U_01_EM_01.State := 1;  (* closed *)"
        )
        val (_, delta) = reverse(flatProject, "Plant", edited)
        delta.phaseName shouldBe "fill"
        delta.cellName  shouldBe "Plant"
        delta.changes   shouldBe Vector(DeltaLine("execute", "EM-01", Some("open"), "closed"))

      it("does not touch slots that have no parsed assignments"):
        val stContent = generatePhaseFile(flatProject, "fill")
        val edited = stContent.replace(
          "U_01_EM_01.State := 0;  (* open *)",
          "U_01_EM_01.State := 1;  (* closed *)"
        )
        val (updated, _) = reverse(flatProject, "Plant", edited)
        // aborting slot should be unchanged
        val abortSlot = updated.cells.head.units.head.phases.phases.head.aborting
        abortSlot shouldBe flatPhase.aborting

      it("reports no delta when EM-02 (unchanged) is also in execute slot"):
        val stContent = generatePhaseFile(flatProject, "fill")
        val edited = stContent.replace(
          "U_01_EM_01.State := 0;  (* open *)",
          "U_01_EM_01.State := 1;  (* closed *)"
        )
        val (_, delta) = reverse(flatProject, "Plant", edited)
        // EM-02 was unchanged so only EM-01 is in the delta
        delta.changes.map(_.emId) should contain only "EM-01"

    describe("flat unit — multiple changes"):

      it("collects delta lines for every changed assignment in the slot"):
        val stContent = generatePhaseFile(flatProject, "fill")
        val edited = stContent
          .replace("U_01_EM_01.State := 0;  (* open *)",   "U_01_EM_01.State := 2;  (* fault *)")
          .replace("U_01_EM_02.State := 1;  (* closed *)", "U_01_EM_02.State := 0;  (* open *)")
        val (_, delta) = reverse(flatProject, "Plant", edited)
        delta.changes should contain(DeltaLine("execute", "EM-01", Some("open"),   "fault"))
        delta.changes should contain(DeltaLine("execute", "EM-02", Some("closed"), "open"))

    // F_0075 — the phase was rebuilt from seven of its seventeen states, without its timers, its
    // parameters and the parameters its assignments pass on.
    describe("flat unit — what the edited file does not carry"):

      val wired = DeviceStatus(EmRef("EM-01"), StateRef("open"), params = Map("level" -> "setpoint"))
      val rich  = Phase.empty("fill")
        .withSlot("execute", PhaseSlot.Flat(Vector(wired)))
        .withSlot("idle", PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-02"), StateRef("open")))))
        .withSlot("stopping", PhaseSlot.Machine(
          Vector(SubStatus("closing", Vector(DeviceStatus(EmRef("EM-02"), StateRef("closed"))))), Vector.empty))
        .copy(
          timers     = Vector(PhaseTimer("soak", TimerKind.PhaseDuration)),
          parameters = Vector(Parameter("level", "m", 0.0, 5.0)))
      def projectOf(phase: Phase) = flatProject.copy(cells = Vector(ProcessCell("Plant", "Plant",
        Vector(flatUnit.copy(phases = Phases(PhaseModelKind.StateMachine, Vector(phase)))))))
      def imported(from: String, to: String) =
        val file = generatePhaseFile(projectOf(rich), "fill")
        file should include(from)
        reverse(projectOf(rich), "Plant", file.replace(from, to))

      it("keeps the rest of the phase when one assignment changes"):
        val (updated, delta) =
          imported("U_01_EM_01.State := 0;  (* open *)", "U_01_EM_01.State := 1;  (* closed *)")
        updated shouldBe projectOf(
          rich.withSlot("execute", PhaseSlot.Flat(Vector(wired.copy(status = StateRef("closed"))))))
        delta.changes shouldBe Vector(DeltaLine("execute", "EM-01", Some("open"), "closed"))

      it("applies a change in a state such as Idle, and knows what it was"):
        val (updated, delta) =
          imported("U_01_EM_02.State := 0;  (* open *)", "U_01_EM_02.State := 1;  (* closed *)")
        delta.changes shouldBe Vector(DeltaLine("idle", "EM-02", Some("open"), "closed"))
        updated shouldBe projectOf(
          rich.withSlot("idle", PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-02"), StateRef("closed"))))))

      it("finds nothing to change in the file as generated"):
        val (updated, delta) = reverse(projectOf(rich), "Plant", generatePhaseFile(projectOf(rich), "fill"))
        updated shouldBe projectOf(rich)
        delta.changes shouldBe empty

      it("previews a machine in a state such as Stopping as unreadable"):
        val file = generatePhaseFile(projectOf(rich), "fill")
        StReverseGenerator.preview(projectOf(rich), "Plant", file, StPhaseDialect)
          .map(_.changes.map(c => c.outerState -> c.verdict)) shouldBe Right(Vector(
            "stopping" -> ReverseVerdict.Unreadable,
            "execute"  -> ReverseVerdict.Unchanged,
            "idle"     -> ReverseVerdict.Unchanged))

    describe("flat unit — error cases"):

      it("returns Left when the cell is not found"):
        val stContent = generatePhaseFile(flatProject, "fill")
        StReverseGenerator(flatProject, "NoSuchCell", stContent, StPhaseDialect) shouldBe a[Left[?, ?]]

      it("returns Left when the phase is not found in the cell"):
        val badContent = "FUNCTION_BLOCK FB_Phase_nonexistent\nCASE State OF\nEND_CASE\nEND_FUNCTION_BLOCK"
        StReverseGenerator(flatProject, "Plant", badContent, StPhaseDialect) shouldBe a[Left[?, ?]]

      it("returns Left when a normalized EM ID in the ST file is not in the project"):
        val badEm = "FUNCTION_BLOCK FB_Phase_U_01_fill\nCASE State OF\n    4:  (* Execute *)\n        U_01_UNKNOWN_EM.State := 0;  (* open *)\nEND_CASE\nEND_FUNCTION_BLOCK"
        StReverseGenerator(flatProject, "Plant", badEm, StPhaseDialect) shouldBe a[Left[?, ?]]

      it("returns Left when a state name in the ST file is not in the EM's state list"):
        val stContent = generatePhaseFile(flatProject, "fill")
        val edited = stContent.replace(
          "U_01_EM_01.State := 0;  (* open *)",
          "U_01_EM_01.State := 9;  (* nonexistent_state *)"
        )
        StReverseGenerator(flatProject, "Plant", edited, StPhaseDialect) shouldBe a[Left[?, ?]]

    describe("class-bound unit"):

      it("uses EmRef(slotName) in the updated phase (not the instance ID)"):
        val stContent = generatePhaseFile(classProject, "fill")
        val edited = stContent.replace(
          "U_01_EM_01.State := 0;  (* open *)",
          "U_01_EM_01.State := 1;  (* closed *)"
        )
        val (updated, _) = reverse(classProject, "Plant", edited)
        // The class's phases use EmRef("inlet") (slot name), not EmRef("EM-01") (instance id)
        val updatedClass = updated.classes.unitClasses("Tank")
        val execSlot = updatedClass.phases.phases.head.execute
        execSlot shouldBe PhaseSlot.Flat(Vector(DeviceStatus(EmRef("inlet"), StateRef("closed"))))

      it("writes the change to the UnitClass, not to the ProcessUnit"):
        val stContent = generatePhaseFile(classProject, "fill")
        val edited = stContent.replace(
          "U_01_EM_01.State := 0;  (* open *)",
          "U_01_EM_01.State := 1;  (* closed *)"
        )
        val (updated, _) = reverse(classProject, "Plant", edited)
        // The bound unit itself should be unchanged
        updated.cells.head.units.head shouldBe classProject.cells.head.units.head

      it("reports the correct emId (slot name) in the delta for class-bound units"):
        val stContent = generatePhaseFile(classProject, "fill")
        val edited = stContent.replace(
          "U_01_EM_01.State := 0;  (* open *)",
          "U_01_EM_01.State := 1;  (* closed *)"
        )
        val (_, delta) = reverse(classProject, "Plant", edited)
        delta.changes shouldBe Vector(DeltaLine("execute", "inlet", Some("open"), "closed"))

      it("returns no change when the phase already matches the ST file"):
        val stContent = generatePhaseFile(classProject, "fill")
        val (updated, delta) = reverse(classProject, "Plant", stContent)
        updated shouldBe classProject
        delta.changes shouldBe empty

  // ── private reference ─────────────────────────────────────────────────────

  private def flatPhase: Phase = flatUnit.phases.phases.head
