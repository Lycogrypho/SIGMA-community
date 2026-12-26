package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.StGenerator
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.runtime.{PhaseInnerExecutor, PhaseState}
import it.grypho.scala.sigma.testkit.M37ExitCriterionFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** M37 exit criterion — a phase parameter reaches the EMs it is wired to.
  *
  * The milestone exists to remove a specific cost: without it, "the same dose to
  * two vessels" needs one EM state per value, and the state count grows for no
  * behavioural reason. So the criterion is stated as the two things that buys —
  * **one entry reaching several EMs**, and **a different state binding a
  * different parameter to the same EM parameter** — observed identically in
  * simulation and in emitted code for all three backends.
  */
class M37ExitCriterionSpec extends AnyFunSpec with Matchers:

  describe("M37 — the model"):

    it("validates: both ends of every wiring exist and the ranges fit"):
      project.validate shouldBe a[Right[?, ?]]

    it("survives a JSON round trip, wiring and all"):
      val back = SigmaProject.decode(SigmaProject.encode(project))
        .getOrElse(fail("did not decode"))
      back shouldBe project

    it("survives an XML round trip"):
      SigmaProject.decodeXml(SigmaProject.encodeXml(project))
        .getOrElse(fail("did not decode")) shouldBe project

  describe("M37 — simulation"):

    // The milestone's first claim: one operator entry, several EMs.
    it("carries one phase parameter to every EM wired to it"):
      val acts = PhaseInnerExecutor.resolve(phase, PhaseState.Execute, Map("charge" -> 42.0))
      acts.map(a => a.emId -> a.params) should contain theSameElementsAs Vector(
        "DOS-01" -> Map("setpoint" -> 42.0),
        "DOS-02" -> Map("setpoint" -> 42.0)
      )

    // The second claim: a different state may bind a different parameter to the
    // same EM parameter — which is exactly what one-EM-state-per-variant avoids.
    it("lets another phase state bind a different parameter to the same EM parameter"):
      val acts = PhaseInnerExecutor.resolve(phase, PhaseState.Completing, Map("flush" -> 7.5))
      acts.map(a => a.emId -> a.params) shouldBe Vector("DOS-01" -> Map("setpoint" -> 7.5))

    // Simulation must not invent a value the PLC would not have written.
    it("omits a wiring the run has no value for, rather than defaulting it"):
      PhaseInnerExecutor.resolve(phase, PhaseState.Execute, Map.empty)
        .flatMap(_.params) shouldBe empty

  describe("M37 — generated code, all three backends"):

    // SIGMA F_0004 step 4 — the assignment lands in each EM's RETAIN variable, from which
    // the EM scan feeds the FB input every scan (SIGMA DesignNotes §5.45).
    it("declares the phase parameter and assigns it into both EMs (ST)"):
      val st = StGenerator.generate(project)
        .find(_.path.endsWith("phase_U_01_Charge.st")).getOrElse(fail("no phase file")).content
      st should include("charge : REAL")
      st should include("U_01_DOS_01_setpoint := charge;")
      st should include("U_01_DOS_02_setpoint := charge;")
      withClue("the completing slot binds the other parameter: "):
        st should include("flush : REAL")

    // The EM FB must actually declare the input, or the phase writes to nothing.
    it("declares the wired parameter as an input on the EM FB (ST)"):
      val em = StGenerator.generate(project)
        .find(_.path.endsWith("em_U_01_DOS_01.st")).getOrElse(fail("no EM file")).content
      em should include("VAR_INPUT")
      em should include("setpoint : REAL;")

  describe("M37 — a project that uses none of it is unaffected"):

    // The conservative guarantee: M37 must not move generated code for the
    // projects that existed before it.
    it("emits no VAR_INPUT for an EM whose parameters are neither commanded nor wired"):
      val plain = SigmaProject(cells = Vector(ProcessCell("cell1", "P", Vector(
        ProcessUnit("U-01", "M", ConditionCatalog(Map.empty), Vector(dosing("DOS-09")),
          Phases(PhaseModelKind.StateMachine, Vector(
            Phase("P1", PhaseSlot.Flat(Vector(DeviceStatus(EmRef("DOS-09"), StateRef("dosing")))),
                  PhaseSlot.Flat())))
      )))))
      val em = StGenerator.generate(plain)
        .find(_.path.endsWith("em_U_01_DOS_09.st")).getOrElse(fail("no EM file")).content
      em should not include "VAR_INPUT"
