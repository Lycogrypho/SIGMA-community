package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.testkit.CommandGuardFixture.*

/** SIGMA F_0044 — an EM command's guards reach the generated code, in all three backends, with
  * the "while" semantics: commanded while every guard holds, de-energised
  * otherwise (SIGMA DesignNotes §5.46). Before this, no backend compiled a guard at all. */
class CommandGuardSpec extends AnyFunSpec with Matchers:

  describe("Structured Text"):
    lazy val out = file(StGenerator.generate(project), "em_U_G_EM_G.st")

    // SIGMA F_0070 — the CM's effective value, not its record: `NOT (LS_01)` did not compile.
    it("commands a DO only while its guard holds"):
      out should include("HT_01.Commands_AutoIn := NOT (LS_01.Val_Eff);")

    it("gives an AO its value while the guard holds and 0.0 otherwise, a reference inlined"):
      out should include("IF NOT (LS_01.Val_Eff) THEN M_01.Val_AutoIn := 40.0; ELSE M_01.Val_AutoIn := 0.0; END_IF;")

    it("gates a composite's command channel the same way"):
      out should include("V01_cmd := NOT (LS_01.Val_Eff);")

    it("ANDs several guards"):
      out should include("HT_01.Commands_AutoIn := (NOT (LS_01.Val_Eff)) AND (NOT (LS_01.Val_Eff));")

    it("leaves an AlwaysTrue guard as the unguarded command, and makes AlwaysFalse FALSE"):
      out should include("2:  (* free *)\n        HT_01.Commands_AutoIn := TRUE;")
      out should include("3:  (* never *)\n        HT_01.Commands_AutoIn := FALSE;")

    it("keeps an off-action FALSE whatever the guard"):
      out should include("4:  (* halt *)\n        HT_01.Commands_AutoIn := FALSE;")

  describe("a command without guards"):

    it("emits exactly what it did before, so unguarded projects do not move"):
      val plain = project.copy(cells = Vector(ProcessCell("GCell", "Guard cell", Vector(
        unit.copy(equipmentModules = Vector(em.copy(states = Vector(
          State("fill", Vector(cmd("HT-01", "start"),
            Command(CmRef(Tag("M-01")), "start", Some(CommandValue.Literal(40.0)))))))))))))
      val st = file(StGenerator.generate(plain), "em_U_G_EM_G.st")
      st should include("HT_01.Commands_AutoIn := TRUE;")
      st should include("M_01.Val_AutoIn := 40.0;")
      st should not include "IF "
