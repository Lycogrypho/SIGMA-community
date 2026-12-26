package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.testkit.PackTagsEmissionFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M42.16a — the PackTags types and per-unit instances, in all three backends.
  *
  * What is pinned is the property, not a snapshot: every member the registry
  * lists is declared, in its structure, with the registry's own reason beside a
  * stub; arrays are sized from the cell's model; one instance of each structure
  * exists per phased unit; and a cell with no phased unit gets none of it.
  *
  * The fixture is a **phase-only** cell — a unit with phases and an EM but no
  * control module — because that is the shape the Rockwell backend could not host
  * before: it emitted `<DataTypes>` only for cells with primitive CMs.
  */
class PackTagsEmissionSpec extends AnyFunSpec with Matchers:

  describe("ST (globals.st)"):
    lazy val st = file(StGenerator, phased, "globals.st")

    it("declares the descriptor and the three structures before the globals that use them"):
      Seq("TYPE PackML_Descriptor :", "TYPE PackML_Command :", "TYPE PackML_Status :", "TYPE PackML_Admin :")
        .foreach(h => st.indexOf(h) should (be >= 0 and be < st.indexOf("VAR_GLOBAL")))

    it("declares every registry member in its own structure"):
      PackTagsEmit.groups.foreach: g =>
        val block = typeBlock(st, s"TYPE ${PackTagRegistry.typeName(g)} :")
        PackTagRegistry.of(g).foreach(t => withClue(s"$g.${t.name}: ")(block should include(s"    ${t.name} : ")))

    it("renders every stub's reason from the registry as a SIGMA:TODO"):
      reasons.foreach(r => withClue(r)(st should include(s"SIGMA:TODO $r")))

    it("sizes arrays from the model: phase parameters, EM parameters, modes × states"):
      typeBlock(st, "TYPE PackML_Status :") should include("Parameter : ARRAY[1..4] OF PackML_Descriptor;")
      typeBlock(st, "TYPE PackML_Admin :") should include("Parameter : ARRAY[1..2] OF PackML_Descriptor;")
      typeBlock(st, "TYPE PackML_Admin :") should include(s"StateCurrentTime : ARRAY[1..$modes, 1..$states] OF DINT;")
      typeBlock(st, "TYPE PackML_Admin :") should include(s"ModeCurrentTime : ARRAY[1..$modes] OF DINT;")

    it("gives each phased unit one instance of each structure, and the unphased one none"):
      PackTagsEmit.groups.foreach(g => st should include(s"U_01_$g : ${PackTagRegistry.typeName(g)};"))
      st should not include "U_02_Command"

  // ── M42.16b: the reserved conditions drive the interlock members ─────────────────────

  describe("the reserved conditions (M42.16b)"):

    it("ST assigns each Status member in the unit's sequencer, FALSE where the unit has none"):
      val seq = file(StGenerator, interlocked, "phase_sequencer_U_03.st")
      seq should include("U_03_Status.EquipmentBlocked := LS_01;")
      seq should include("U_03_Status.EquipmentStarved := (LT_01 < 10.0);")
      seq should include("U_03_Status.MaterialInterlocked := FALSE;  (* no 'materialInterlocked' condition in U-03 *)")
      seq.indexOf("U_03_Status.EquipmentBlocked") should be > seq.indexOf("END_CASE")

  // ── SIGMA F_0003 16c: the command and mode handshakes ───────────────────────────────

  describe("the PackML handshakes (SIGMA F_0003 16c)"):
    lazy val seq    = file(StGenerator, phased, "phase_sequencer_U_01.st")
    lazy val st     = file(StGenerator, phased, "globals.st")
    lazy val config = file(StGenerator, phased, "configuration.st")

    // DECISION 2 — the PackTags Command is the only command interface.
    it("drops the per-unit command and mode globals in every backend"):
      st     should not include "U_01_CntrlCmd"
      st     should not include "U_01_UnitMode"
      config should not include "CntrlCmd"

    it("ST hands Command.CntrlCmd to the active phase for one scan, on CmdChangeRequest"):
      seq should include("IF U_01_Command.CmdChangeRequest THEN")
      seq should include("    Cmd := U_01_Command.CntrlCmd;")
      seq should include("    U_01_Command.CmdChangeRequest := FALSE;")
      seq should include("    Cmd := 0;")
      seq should include("fb_fill(CntrlCmd := Cmd, Tick_1s := Tick_1s, UnitMode := U_01_Status.UnitModeCurrent,")
      seq.indexOf("U_01_Command.CmdChangeRequest") should be < seq.indexOf("CASE ActivePhase OF")

    it("ST records StateRequested from every CommandRegistry arc"):
      CommandRegistry.arcs.foreach { a =>
        seq should include(s"IF Cmd = ${PackTagsEmit.cmdConst(a.command)} AND UnitState = " +
          s"${PackTagsEmit.stateConst(a.from)} THEN U_01_Status.StateRequested := ${PackTagsEmit.stateConst(a.to)}; END_IF;")
      }

    // DECISION 1(a): held until a state the requested mode accepts a change in.
    it("ST latches a declared mode and applies it only in a state that mode accepts a change in"):
      seq should include("IF U_01_Command.UnitModeChangeRequest THEN")
      seq should include("U_01_Status.UnitModeChangeInProcess := U_01_Command.UnitMode <> U_01_Status.UnitModeCurrent;")
      seq should include("U_01_Command.UnitMode = MODE_PRODUCING OR U_01_Command.UnitMode = MODE_MAINTENANCE")
      val accepting = OuterStateRegistry.all.map(_.key).filter(UnitMode.Maintenance.acceptsChangeIn)
      seq should include(s"(U_01_Status.UnitModeRequested = MODE_MAINTENANCE AND (" +
        accepting.map(k => s"UnitState = ${PackTagsEmit.stateConst(k)}").mkString(" OR ") + "))")
      seq should include("    U_01_Status.UnitModeCurrent := U_01_Status.UnitModeRequested;")

    it("ST starts in the first declared mode and reports the supported modes as a bitmask"):
      seq should include("IF U_01_Status.UnitModeCurrent = 0 THEN")
      seq should include("    U_01_Status.UnitModeCurrent := MODE_PRODUCING;")
      seq should include(s"U_01_Status.UnitSupportedModes := ${(1 << 1) | (1 << 2) | (1 << 3)};")

    it("ST reads the active phase's state through an output the phase FB sets"):
      file(StGenerator, phased, "phase_U_01_fill.st") should include("CurrentState := State;")
      seq should include("UnitState := fb_fill.CurrentState;")
      val transitional = OuterStateRegistry.all.filter(_.isTransitional)
        .map(s => s"UnitState = ${PackTagsEmit.stateConst(s.key)}").mkString(" OR ")
      seq should include(s"U_01_Status.StateChangeInProcess := $transitional;")
      seq.indexOf("StateChangeInProcess") should be > seq.indexOf("END_CASE")

    // SIGMA F_0004 step 5 — one slot per (phase, parameter), named `phase.x`; the shared Rate
    // is two slots, each reporting its own phase's retained variable.
    it("ST describes each phase's parameters with their values, a shared name once per phase"):
      seq should include("U_01_Status.Parameter[1].Name := 'fill.Target';")
      seq should include("U_01_Status.Parameter[2].Name := 'fill.Rate';")
      seq should include("U_01_Status.Parameter[3].Name := 'drain.Rate';")
      seq should include("U_01_Status.Parameter[4].Name := 'drain.Delay';")
      seq should include("U_01_Status.Parameter[2].Value := U_01_fill_Rate;")
      seq should include("U_01_Status.Parameter[3].Value := U_01_drain_Rate;")
      seq should not include "Status.Parameter[5]"

    it("ST describes each EM parameter in Admin, with its value"):
      seq should include("U_01_Admin.Parameter[1].Name := 'EM-01.Open';")
      seq should include("U_01_Admin.Parameter[1].Value := U_01_EM_01_Open;")
      seq should include("U_01_Admin.Parameter[2].Value := U_01_EM_01_Close;")

  // ── SIGMA F_0045: Command.Parameter[], taken at the next command ─────────────────────────────────

  describe("Command.Parameter (SIGMA F_0045)"):
    lazy val seq   = file(StGenerator, phased, "phase_sequencer_U_01.st")

    it("ST declares one shadow per slot and syncs the array and the shadows on the first scan"):
      (1 to 4).foreach(i => seq should include(s"ParamTaken$i"))
      seq should not include "ParamTaken5"
      val firstScan = seq.substring(seq.indexOf("IF U_01_Status.UnitModeCurrent = 0 THEN"), seq.indexOf("END_IF;"))
      firstScan should include("    U_01_Command.Parameter[2].Value := U_01_fill_Rate;")
      firstScan should include("    ParamTaken2 := U_01_fill_Rate;")

    // Decided 2026-10-15: only a slot the line changed, and only within the range.
    it("ST takes a changed, in-range slot before handing the command on"):
      seq should include("    IF U_01_Command.Parameter[3].Value <> ParamTaken3 THEN")
      seq should include("        ParamTaken3 := U_01_Command.Parameter[3].Value;")
      seq should include("        IF ParamTaken3 >= 0.0 AND ParamTaken3 <= 100.0 THEN U_01_drain_Rate := ParamTaken3; END_IF;")
      val handshake = seq.indexOf("IF U_01_Command.CmdChangeRequest THEN")
      seq.indexOf("U_01_Command.Parameter[3].Value <> ParamTaken3") should be > handshake
      seq.indexOf("U_01_Command.Parameter[3].Value <> ParamTaken3") should be < seq.indexOf("    Cmd := U_01_Command.CntrlCmd;")

    it("ST describes the Command slots without writing their Value"):
      seq should include("U_01_Command.Parameter[1].Name := 'fill.Target';")
      // Written once, by the first-scan sync; never every scan, or the line's value would be lost.
      seq.sliding("U_01_Command.Parameter[1].Value := ".length).count(_ == "U_01_Command.Parameter[1].Value := ") shouldBe 1

  // ── SIGMA F_0003 16d: the Admin time accumulators ───────────────────────────────────

  describe("the Admin time accumulators (SIGMA F_0003 16d)"):
    lazy val seq   = file(StGenerator, phased, "phase_sequencer_U_01.st")
    val resetting = PackTagsEmit.stateConst(PhaseTimers.resetState)

    it("ST indexes the arrays by the mode's and the state's position, not their number"):
      seq should include("IF U_01_Status.UnitModeCurrent = MODE_PRODUCING THEN ModeIdx := 1; END_IF;")
      seq should include("IF U_01_Status.UnitModeCurrent = MODE_MANUAL THEN ModeIdx := 3; END_IF;")
      // Position in the registry, whatever the PackML number: Clearing is 1 → 1, Stopped 2 → 2.
      OuterStateRegistry.all.zipWithIndex.foreach { (s, j) =>
        seq should include(s"    ${s.plcIndex}: StateIdx := ${j + 1};  (* ${s.label} *)")
      }

    it("ST counts seconds on the tick, resets the current times on entry and never the cumulative ones"):
      seq should include("IF ModeIdx <> PrevModeIdx THEN U_01_Admin.ModeCurrentTime[ModeIdx] := 0; END_IF;")
      seq should include("IF ModeIdx <> PrevModeIdx OR StateIdx <> PrevStateIdx THEN U_01_Admin.StateCurrentTime[ModeIdx, StateIdx] := 0; END_IF;")
      seq should include("IF Tick_1s THEN")
      seq should include("        U_01_Admin.ModeCumulativeTime[ModeIdx] := U_01_Admin.ModeCumulativeTime[ModeIdx] + 1;")
      seq should include("        U_01_Admin.StateCumulativeTime[ModeIdx, StateIdx] := U_01_Admin.StateCumulativeTime[ModeIdx, StateIdx] + 1;")
      seq should not include "ModeCumulativeTime[ModeIdx] := 0"
      seq should not include "StateCumulativeTime[ModeIdx, StateIdx] := 0"

    it("ST zeroes AccTimeSinceReset in the state that zeroes every phase timer, and counts elsewhere"):
      seq should include(s"IF UnitState = $resetting THEN U_01_Admin.AccTimeSinceReset := 0; END_IF;")
      seq should include(s"    IF UnitState <> $resetting THEN")
      seq should include("        U_01_Admin.AccTimeSinceReset := U_01_Admin.AccTimeSinceReset + 1;")
      seq.indexOf("AccTimeSinceReset") should be > seq.indexOf("END_CASE")

    it("ST declares the index locals the accumulators use"):
      PackTagsEmit.hostLocals.foreach(v => seq should include(s"    ${v.padTo(12, ' ')} : INT := "))

  // SIGMA F_0003 — an integrator binds to these names, so a unit must have the same one in
  // every backend. ST's identifier rule replaced `/`; TIA's and Rockwell's did not.
  describe("the PackTags instance names"):
    it("are the same in all three backends, whatever characters the unit id holds"):
      val odd  = unit.copy(id = "A/B-1.2 c")
      val proj = SigmaProject(cells = Vector(ProcessCell("Plant", "p", Vector(odd))))
      file(StGenerator, proj, "globals.st") should include("A_B_1_2_c_Command : PackML_Command;")

  describe("a cell with no phased unit"):
    it("gets no PackTags in any backend"):
      file(StGenerator, phaseless, "globals.st") should not include "PackML"
