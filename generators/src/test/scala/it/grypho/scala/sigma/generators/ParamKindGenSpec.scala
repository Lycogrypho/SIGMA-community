package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import it.grypho.scala.sigma.testkit.ParamKindGenFixture.*

/** SIGMA F_0014 — a `Bool` and a `Str` parameter in every backend and export (SIGMA DesignNotes §5.61):
  * declared in its own type with its own start, a digital output following a `Bool`, PackTags
  * carrying a `Bool` as 0/1 and no `Str`, the SCADA members typed by kind. */
class ParamKindGenSpec extends AnyFunSpec with Matchers:

  describe("ST"):

    val files = StGenerator.generate(project)

    it("declares each parameter in its kind's type, with its start"):
      val g = at(files, "globals.st")
      g should include ("U_01_EM_01_flush : BOOL := TRUE;")
      g should include ("U_01_EM_01_recipe : STRING := 'Lager$'s';")   // SIGMA F_0115: IEC's $' escape
      g should include ("U_01_fill_rinse : BOOL := FALSE;")

    it("makes a digital output follow a Bool parameter, gated by its guards"):
      val fb = at(files, "em_U_01_EM_01.st")
      fb should include ("flush : BOOL;")
      fb should include ("XV_01.Commands_AutoIn := flush;")
      fb should include ("XV_01.Commands_AutoIn := flush AND (LS_01);")

    it("types the phase inputs by kind"):
      val ph = at(files, "phase_U_01_fill.st")
      ph should include ("rinse : BOOL;  (* on/off *)")
      ph should include ("batch : STRING;  (* text, at most 80 characters *)")
      ph should include ("qty : REAL;  (* kg, 0.0..10.0 *)")

    it("carries a Bool through PackTags as 0 or 1, and gives a Str no slot"):
      val seq = at(files, "phase_sequencer_U_01.st")
      seq should include ("IF U_01_fill_rinse THEN U_01_Command.Parameter[1].Value := 1.0; ELSE U_01_Command.Parameter[1].Value := 0.0; END_IF;")
      seq should include ("U_01_fill_rinse := ParamTaken1 <> 0.0;")
      seq should include ("ParamTaken2")
      seq should not include "ParamTaken3"
      seq should not include "Parameter[3]"
      // ...though the phase is still fed its text, as every input is.
      seq should include ("batch := U_01_fill_batch")

    it("types the SCADA parameter members by kind"):
      val scada = at(files, "scada.st")
      scada should include ("PAR_EM_01_flush : BOOL;")
      scada should include ("PAR_EM_01_recipe : STRING;")

  describe("the descriptive exports"):

    it("name the kind"):
      val md = MarkdownGenerator.generate(project).map(_.content).mkString
      md should include ("| flush (Bool) |")
      md should include ("| recipe (Str) |")
      val dsl = ScalaDslGenerator.generate(project).map(_.content).mkString
      dsl should include ("boolParameter(\"flush\", true)")
      dsl should include ("textParameter(\"recipe\", \"Lager's\")")
