package it.grypho.scala.sigma.generators

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** F_0073 — what counts as a variable declared twice in generated Structured Text. */
class StDeclarationsSpec extends AnyFunSpec with Matchers:

  private def repeated(text: String) = StDeclarations.repeated("st/C/x.st", text)

  describe("a variable declared twice"):

    it("is found across a block's sections, ignoring case"):
      repeated(
        """FUNCTION_BLOCK FB_A
          |VAR_INPUT
          |    state : REAL;  (* 0..1 *)
          |END_VAR
          |VAR
          |    State : INT := 0;
          |END_VAR
          |END_FUNCTION_BLOCK
          |""".stripMargin) shouldBe Vector("FB_A" -> Vector("state", "State"))

    it("is found in one line of several, at an address, and among the globals"):
      repeated("VAR_GLOBAL RETAIN\n  a, b : INT; c AT %IX0.0 : BOOL;\n  B : INT; C : BOOL;\nEND_VAR\n") shouldBe
        Vector("st/C/x.st" -> Vector("b", "B"), "st/C/x.st" -> Vector("c", "C"))

  describe("what is not one"):

    it("is the same name in two blocks, or in a block and the globals"):
      repeated(
        """VAR_GLOBAL
          |    x : INT;
          |END_VAR
          |PROGRAM A
          |VAR
          |    x : INT;
          |END_VAR
          |END_PROGRAM
          |PROGRAM B
          |VAR
          |    x : INT;
          |END_VAR
          |END_PROGRAM
          |""".stripMargin) shouldBe empty

    it("is a name in a comment, a string, an initial value or the code"):
      repeated(
        """PROGRAM A
          |VAR
          |    x : STRING := 'opc.tcp://a; x : y';  (* it's x : INT; *)
          |    r : T := (x := 1, s := 2);  // x : INT;
          |END_VAR
          |x := 1;
          |END_PROGRAM
          |""".stripMargin) shouldBe empty
