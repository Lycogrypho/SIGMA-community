package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.testkit.ConditionReadsFixture
import it.grypho.scala.sigma.testkit.ConditionReadsFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** SIGMA F_0069, SIGMA F_0070 — what a condition reads, in every backend (SIGMA DesignNotes §5.53): a primitive
  * module's effective value from its record, a composite's channel and a tag no module
  * declares as plain variables — each declared by the backend that reads it.
  *
  * The backends had diverged: ST read a primitive's whole record, TIA its raw channel and,
  * before SIGMA F_0069, `_I` of an output and of a channel; Rockwell read `.Val_Eff` of a
  * composite's plain BOOL; and none declared a tag only a condition reads. The specs had
  * pinned what each emitted. */
class ConditionReadsSpec extends AnyFunSpec with Matchers:

  // ScalaTest's inherited `all` would hide an imported one; a member overloads it, as before the split.
  private def all(files: Vector[GeneratedFile]) = ConditionReadsFixture.all(files)

  describe("Structured Text"):
    val files   = StGenerator.generate(project)
    val globals = files.find(_.path.endsWith("globals.st")).fold(fail("no globals.st"))(_.content)

    it("reads a primitive's effective value, not its record, and a channel bare"):
      all(files) should include("P_04.Val_Interlock := NOT (LS_01.Val_Eff);")
      all(files) should include("P_02.Val_Interlock := NOT (ZS_01);")

    it("declares a tag only a condition reads, typed, at its address"):
      globals should include("XS_99 : BOOL AT %IX9.0;")
      globals should include("TT_99 : REAL;")
      all(files) should include("P_06.Val_Interlock := NOT ((TT_99 > 80.0));")
