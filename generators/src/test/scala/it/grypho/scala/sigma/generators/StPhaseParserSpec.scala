package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*

class StPhaseParserSpec extends AnyFunSpec with Matchers:

  // ── Hand-crafted phase blocks (mirrors StGenerator output structure) ──────

  private val flatBlock =
    """FUNCTION_BLOCK FB_Phase_fill
VAR_INPUT
    Start   : BOOL;
END_VAR
VAR
    State : INT := 0;
    PhaseTimer : INT := 0;
END_VAR

CASE State OF

    0:  (* Stopped *)
        IF Start THEN State := 1; END_IF

    1:  (* Resetting *)
        FB_EM_01.State := 0;  (* open *)
        State := 4;

    4:  (* Execute *)
        FB_EM_01.State := 1;  (* closed *)
        IF Tick_1s THEN PhaseTimer := PhaseTimer + 1; END_IF

    5:  (* Completing *)
        FB_EM_01.State := 0;  (* open *)

    7:  (* Aborting *)
        FB_EM_01.State := 2;  (* error *)

END_CASE
END_FUNCTION_BLOCK"""

  private val machineSlotBlock =
    """FUNCTION_BLOCK FB_Phase_drain
VAR
    State : INT := 0;
    SubState_Execute : INT := 0;
END_VAR

CASE State OF

    4:  (* Execute *)
        CASE SubState_Execute OF
            0:  (* default *)
                FB_EM_02.State := 0;  (* idle *)
            1:  (* fast *)
                FB_EM_02.State := 1;  (* running *)
        END_CASE
        IF Stop THEN State := 0; END_IF

END_CASE
END_FUNCTION_BLOCK"""

  private val multiEmBlock =
    """FUNCTION_BLOCK FB_Phase_mix
VAR
    State : INT := 0;
END_VAR

CASE State OF

    4:  (* Execute *)
        FB_Valve_01.State := 1;  (* open *)
        FB_Motor_02.State := 0;  (* fast *)

    7:  (* Aborting *)
        FB_Valve_01.State := 0;  (* closed *)
        FB_Motor_02.State := 2;  (* off *)

END_CASE
END_FUNCTION_BLOCK"""

  // ── Round-trip fixtures (mirrors StGeneratorSpec phase fixtures) ──────────

  private val heatingState = State("heating", Vector.empty)
  private val closeState   = State("close",   Vector.empty)
  private val offState     = State("off",     Vector.empty)

  private val doEM = EquipmentModule("EM-DO", "DO Test",
    states = Vector(heatingState, closeState, offState))

  private val fillPhase = Phase(
    name     = "fill",
    execute  = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-DO"), StateRef("heating")))),
    aborting = PhaseSlot.Flat(Vector(DeviceStatus(EmRef("EM-DO"), StateRef("off"))))
  )

  private val phaseUnit = ProcessUnit(
    "U-PH", "Phase Test Unit",
    ConditionCatalog(Map.empty),
    Vector(doEM),
    Phases(PhaseModelKind.StateMachine, Vector(fillPhase))
  )

  private val phaseProject = SigmaProject(cells = Vector(
    ProcessCell("PhaseCell", "Phase Cell", Vector(phaseUnit))
  ))

  // ── Tests ─────────────────────────────────────────────────────────────────

  describe("StPhaseParser.parse"):

    describe("phase name extraction"):

      it("extracts the normalized phase name from the FUNCTION_BLOCK header"):
        StPhaseParser.parse(flatBlock).map(_.normalizedPhaseName) shouldBe Right("fill")

      it("extracts a multi-word normalized name"):
        StPhaseParser.parse(machineSlotBlock).map(_.normalizedPhaseName) shouldBe Right("drain")

      it("returns Left when no FUNCTION_BLOCK FB_Phase_<name> header is present"):
        val noHeader = "CASE State OF\n    4:  (* Execute *)\nEND_CASE"
        StPhaseParser.parse(noHeader) shouldBe a[Left[?, ?]]

      it("returns Left when no CASE State OF block is present"):
        val noCase = "FUNCTION_BLOCK FB_Phase_test\nVAR\n    State : INT;\nEND_VAR\nEND_FUNCTION_BLOCK"
        StPhaseParser.parse(noCase) shouldBe a[Left[?, ?]]

    describe("flat slot parsing"):

      it("extracts assignments for all recognized outer states"):
        val slots = StPhaseParser.parse(flatBlock).toOption.get.slots
        slots.keySet should contain allOf ("resetting", "execute", "completing", "aborting")

      it("captures the correct EM ID and state name for each assignment"):
        val slots = StPhaseParser.parse(flatBlock).toOption.get.slots
        slots("resetting").assignments shouldBe Vector(ParsedAssignment("EM_01", "open"))
        slots("execute").assignments   shouldBe Vector(ParsedAssignment("EM_01", "closed"))
        slots("aborting").assignments  shouldBe Vector(ParsedAssignment("EM_01", "error"))

      it("skips unrecognized outer-state labels (Stopped, Idle, Complete, Aborted)"):
        val slots = StPhaseParser.parse(flatBlock).toOption.get.slots
        slots should not contain key("stopped")
        slots should not contain key("idle")

      it("collects multiple EM assignments within the same outer state"):
        val slots = StPhaseParser.parse(multiEmBlock).toOption.get.slots
        slots("execute").assignments shouldBe Vector(
          ParsedAssignment("Valve_01", "open"),
          ParsedAssignment("Motor_02", "fast")
        )
        slots("aborting").assignments shouldBe Vector(
          ParsedAssignment("Valve_01", "closed"),
          ParsedAssignment("Motor_02", "off")
        )

    describe("machine slot handling"):

      it("skips assignments inside inner CASE sub-blocks"):
        val slots = StPhaseParser.parse(machineSlotBlock).toOption.get.slots
        // All assignments are inside the machine CASE, so execute has no flat assignments
        slots.get("execute") shouldBe None

      it("parses successfully even when all assignments are in machine sub-blocks"):
        StPhaseParser.parse(machineSlotBlock) shouldBe a[Right[?, ?]]

    describe("round-trip with StGenerator"):

      it("re-parses a phase file produced by StGenerator with matching assignments"):
        val files     = StGenerator.generate(phaseProject)
        val phaseFile = files.find(_.path.endsWith("phase_U_PH_fill.st"))
        phaseFile shouldBe defined

        val parsed = StPhaseParser.parse(phaseFile.get.content)
        parsed shouldBe a[Right[?, ?]]

        val block = parsed.toOption.get
        // SIGMA F_0110 — the block and the instance carry their unit, which PhaseDialect.phaseKey/emKey invert
        block.normalizedPhaseName shouldBe "U_PH_fill"

        // EM-DO of U-PH is the instance U_PH_EM_DO; heating=index 0, off=index 2
        block.slots("execute").assignments  shouldBe Vector(ParsedAssignment("U_PH_EM_DO", "heating"))
        block.slots("aborting").assignments shouldBe Vector(ParsedAssignment("U_PH_EM_DO", "off"))

      it("produces no extra slots beyond what the phase declares"):
        val files    = StGenerator.generate(phaseProject)
        val content  = files.find(_.path.endsWith("phase_U_PH_fill.st")).get.content
        val slots    = StPhaseParser.parse(content).toOption.get.slots
        // only execute and aborting have Flat assignments; all other outer states are empty boilerplate
        slots.keys.toSet should contain only ("execute", "aborting")
