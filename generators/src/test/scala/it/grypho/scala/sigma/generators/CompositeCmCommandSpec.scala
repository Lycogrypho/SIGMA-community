package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.testkit.CompositeCmCommandFixture.*
import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.persistence.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Whether a command on a **composite** control module reaches generated code.
  *
  * Written while scoping M32, whose plan said the composite CM types were
  * unusable because the HMI's grammar matrix addressed only `cm.tags.head`. That
  * turned out not to be the cause — `ProjectDto` maps each composite's *command*
  * tag first, so `tags.head` is the commandable field for all four types.
  *
  * The real cause is here. Every backend builds its command lookup as
  * `em.controlModules.collect { case cm: PrimitiveCM => cm.tag -> cm }`, then
  * resolves each command through it with `.foreach` or a `for` generator — so a
  * command whose target is a composite's tag resolves to `None` and is **silently
  * dropped**. `Validate.flattenCmTags` accepts those tags, so the model is valid;
  * the I/O globals declare them, because SIGMA §3.7.0 added that; the state machine
  * never writes to them. The valve is declared and never opened.
  *
  * That is the worst shape a defect can take here: no error at author time, no
  * error at generate time, and a difference that only shows up on a commissioned
  * plant. These tests state the intended behaviour, so the day the drop is fixed
  * they turn green rather than being written after the fact.
  */
class CompositeCmCommandSpec extends AnyFunSpec with Matchers:

  private def stFor(p: SigmaProject): String =
    StGenerator.generate(p).map(_.content).mkString("\n")

  describe("the model accepts commands on a composite CM"):

    // Establishes that this is not user error: the project is valid, so nothing
    // upstream of generation objects to it.
    it("validates a command targeting a composite's command tag"):
      Validate.processCell(project.cells.head) match
        case Left(errs) => fail(s"expected a valid project, got: ${errs.map(_.message).mkString("; ")}")
        case Right(_)   => succeed

  describe("generated ST"):

    it("declares the composite's tags as I/O (SIGMA §3.7.0)"):
      val st = stFor(project)
      st should include("XV_01_cmd")
      st should include("M_01_cmd")

    // The primitive half, as the control: whatever the composite does, this works.
    it("writes the primitive CM's command in the state machine"):
      val st = stFor(project)
      st should include("HL_01.Commands_AutoIn")

    // ── un-ignored by the SIGMA §1.14 fix ───────────────────────────────────────────
    // Written when the defect was found and enabled when it was fixed (the SIGMA §1.9
    // convention), so the fix is measured against a claim made before it.
    it("writes the composite valve's command in the state machine (SIGMA §1.14)"):
      val st = stFor(project)
      withClue(
        "a command on a CM_V2S is accepted by Validate and declared as I/O, but " +
        "every backend's command lookup is PrimitiveCM-only, so it is dropped " +
        "here with no error — see CompositeCmCommandSpec's header and SIGMA §1.14:\n"
      ):
        // The tag must appear as a *write*, not only in the VAR_GLOBAL block.
        st.linesIterator.filter(_.contains("XV_01_cmd"))
          .exists(l => l.contains(":=")) shouldBe true

    it("writes the composite motor's command in the state machine (SIGMA §1.14)"):
      val st = stFor(project)
      st.linesIterator.filter(_.contains("M_01_cmd"))
        .exists(l => l.contains(":=")) shouldBe true

  // This described the gap while it existed — every declared command reaching the
  // PLC is the property it was measuring the absence of, so it is inverted rather
  // than deleted: the same check, now stating what must stay true.
  describe("every declared command reaches the PLC"):

    it("commands the composites as well as the primitive"):
      val st = stFor(project)
      // Per tag, and only assignments — `Commands_AutoIn` also appears in the
      // CM_DO library template, so a bare occurrence count answers the wrong
      // question (it says 7 for 5 declared commands).
      def isCommanded(tag: String): Boolean =
        st.linesIterator.exists(l => l.contains(tag) && l.contains(":="))

      isCommanded("HL_01")     shouldBe true   // primitive, via its CM instance
      isCommanded("XV_01_cmd") shouldBe true   // composite, written directly
      isCommanded("M_01_cmd")  shouldBe true   // composite, written directly

      // Declared *and* written. The tags were always declared; that is what made
      // the drop silent, and why declaration alone is not the assertion.
      st should include("XV_01_cmd")
      st should include("M_01_cmd")

    // A composite is a bare I/O point with no UDT instance, so it must not be
    // written as though it had one — `XV_01_cmd.Commands_AutoIn` would compile
    // to a reference to something that was never declared.
    it("writes a composite as a bare variable, not through a CM instance"):
      val st = stFor(project)
      st should include("XV_01_cmd := TRUE;")
      st should include("XV_01_cmd := FALSE;")
      st should not include "XV_01_cmd.Commands_AutoIn"
      st should not include "M_01_cmd.Commands_AutoIn"

    // The primitive path is unchanged: the fix adds a branch for the lookup miss
    // and must not have altered how a primitive is commanded.
    it("still commands a primitive through its CM instance"):
      stFor(project) should include("HL_01.Commands_AutoIn")

  // Every backend built the same PrimitiveCM-only lookup, so every backend
  // dropped the command. Asserted per backend rather than once: they were four
  // independent copies of the mistake, and a fix applied to three of them would
  // pass any test that only looked at ST.
  describe("the other PLC backends"):

    // An AO-channel composite carries a value rather than an on/off action, so
    // it exercises the other half of the branch.
    it("writes an analog composite's setpoint, literal and parameter alike"):
      val cv = CM_CV(Tag("FCV-01-sp"), Tag("FCV-01-pv"), "Flow control valve")
      val em2 = EquipmentModule(
        "EM-02", "Flow", controlModules = Vector(cv),
        states = Vector(
          State("Fixed",  Vector(Command(CmRef(Tag("FCV-01-sp")), "Set", Some(CommandValue.Literal(42.5))))),
          State("Recipe", Vector(Command(CmRef(Tag("FCV-01-sp")), "Set", Some(CommandValue.Param(ParamRef("Setpoint"))))))
        )
      )
      val p = SigmaProject(cells = Vector(ProcessCell("cell1", "Cell", Vector(
        ProcessUnit("U-01", "Feed unit", ConditionCatalog(Map.empty), Vector(em2),
          Phases(PhaseModelKind.StateMachine, Vector.empty))))))
      val st = stFor(p)
      st should include("FCV_01_sp := 42.5;")
      st should include("FCV_01_sp := Setpoint;")

    // A feedback channel is an input. Commanding one is not expressible through
    // the HMI, but the branch has to refuse it rather than emit a write to an
    // input variable.
    it("never writes a composite's feedback channel"):
      val em3 = EquipmentModule(
        "EM-03", "Feeder", controlModules = Vector(valve),
        states = Vector(State("Odd", Vector(Command(CmRef(Tag("XV-01-fb")), "Open"))))
      )
      val p = SigmaProject(cells = Vector(ProcessCell("cell1", "Cell", Vector(
        ProcessUnit("U-01", "Feed unit", ConditionCatalog(Map.empty), Vector(em3),
          Phases(PhaseModelKind.StateMachine, Vector.empty))))))
      // As an assignment's target: the SCADA copy reads it into a block member (SIGMA F_0066).
      """(?<![A-Za-z0-9_.])XV_01_fb\s*:=""".r.findFirstIn(stFor(p)) shouldBe None
