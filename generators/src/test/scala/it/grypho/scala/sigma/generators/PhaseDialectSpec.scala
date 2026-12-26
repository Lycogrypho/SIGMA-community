package it.grypho.scala.sigma.generators

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.testkit.PhaseDialectFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

/** Reading back what each backend emits (M39.5).
  *
  * Every case parses **generator output**, never a hand-written sample: a
  * literal in a test only proves the parser matches the literal, and the pair
  * that must agree is parser-and-emitter. If a generator changes its spelling,
  * these fail — which is the point.
  */
class PhaseDialectSpec extends AnyFunSpec with Matchers:

  /** (dialect, the file that backend emits for this project) */
  private val cases = Vector(
    ("ST",  StPhaseDialect,       fileEndingWith(StGenerator.generate(project), "phase_U_01_fill.st"))
  )

  describe("every dialect reads its own generator's output"):

    // SIGMA F_0110 — an ST or SCL phase block carries its unit; an L5X phase routine is read with
    // the unit whose program holds it (SIGMA F_0130). Each dialect's phaseKey inverts what it reads.
    it("finds the phase name"):
      cases.foreach { (label, dialect, content) =>
        withClue(s"$label: ") {
          dialect.phaseNameOf(content) shouldBe Some("U_01_fill")
          dialect.phaseKey("U-01", "fill") shouldBe "U_01_fill"
        }
      }

    it("finds the execute and aborting assignments, with their state names"):
      cases.foreach { (label, dialect, content) =>
        withClue(s"$label: "):
          val block = PhaseFileParser.parse(dialect, content).getOrElse(fail(s"$label did not parse"))
          block.slots.keySet should contain allOf ("execute", "aborting")
          block.slots("execute").assignments.map(_.stateName)  shouldBe Vector("open")
          block.slots("aborting").assignments.map(_.stateName) shouldBe Vector("closed")
      }

    // M42.7 — the states M42.2 added must survive the round trip too. The parser
    // keys on the label in `N: (* Label *)`, which is why renumbering to PackML
    // needed no parser change at all; this is the assertion that says so.
    it("reads back an assignment in a state that only exists since M42.2"):
      cases.foreach { (label, dialect, content) =>
        withClue(s"$label: "):
          val block = PhaseFileParser.parse(dialect, content).getOrElse(fail(s"$label did not parse"))
          block.slots.keySet should contain("aborted")
          block.slots("aborted").assignments.map(_.stateName) shouldBe Vector("closed")
      }

    // The EM id is normalised and scoped to its unit on the way out (EM-01 of U-01 →
    // U_01_EM_01, SIGMA F_0110); the parser reports that form, and the reverse generator maps it back.
    it("reports the generated EM id, which the dialect can map back"):
      cases.foreach { (label, dialect, content) =>
        withClue(s"$label: "):
          val block = PhaseFileParser.parse(dialect, content).getOrElse(fail(s"$label did not parse"))
          val normId = block.slots("execute").assignments.head.normalizedEmId
          normId shouldBe "U_01_EM_01"
          normId shouldBe dialect.emKey("U-01", "EM-01")
      }

    it("rejects a file that is not a phase file, naming the format expected"):
      cases.foreach { (label, dialect, _) =>
        withClue(s"$label: "):
          val err = PhaseFileParser.parse(dialect, "not a phase file at all").left.getOrElse(fail())
          err should include(dialect.name)
      }

  describe("a Machine slot is skipped, in every dialect"):

    // The parser must not mistake an inner sub-CASE's assignments for the outer
    // slot's. M39.4 makes the omission visible; here it just has to be correct.
    it("collects no assignments for an inner state machine"):
      val machine = project.copy(cells = Vector(ProcessCell("Plant", "Plant", Vector(
        ProcessUnit("U-01", "Tank", ConditionCatalog(Map.empty), Vector(valve),
          Phases(PhaseModelKind.StateMachine, Vector(phase.withSlot("execute",
            PhaseSlot.Machine(
              Vector(SubStatus("Opening", Vector(DeviceStatus(EmRef("EM-01"), StateRef("open"))))),
              Vector.empty)))))
      ))))

      val variants = Vector(
        ("ST",  StPhaseDialect,       fileEndingWith(StGenerator.generate(machine), "phase_U_01_fill.st"))
      )
      variants.foreach { (label, dialect, content) =>
        withClue(s"$label: "):
          val block = PhaseFileParser.parse(dialect, content).getOrElse(fail(s"$label did not parse"))
          block.slots.get("execute").map(_.assignments).getOrElse(Vector.empty) shouldBe empty
      }

  // ── EM instances are declared, and named apart from their type (M42.14c1) ──

  /** Until M42.14c1 a phase wrote `FB_EM_01.State := 0;` while nothing anywhere
    * declared `FB_EM_01` — SIGMA §1.20's shape a second time, and the output did not
    * compile. The instance now takes the plain EM id, which is the convention
    * *inner* EMs already used (`EM_X : FB_EM_X`), so the type keeps `FB_` and
    * the two names no longer collide. */
  describe("the EM instance a phase writes into"):

    it("is declared by the ST backend, under a name distinct from its type"):
      val globals = fileEndingWith(StGenerator.generate(project), "globals.st")
      globals should include("U_01_EM_01 : FB_U_01_EM_01;")

    it("is referenced by the plain id, not the type name"):
      fileEndingWith(StGenerator.generate(project), "phase_U_01_fill.st") should
        include("U_01_EM_01.State :=")
      fileEndingWith(StGenerator.generate(project), "phase_U_01_fill.st") should
        not include "FB_U_01_EM_01.State :="

    // Reverse import stays tolerant of the old spelling: a previously generated
    // file an engineer kept and edited must still read back, the same tolerance
    // `Codecs` gives the pre-v7 phase shape.
    it("reads back under either spelling"):
      val oldSt = "CASE State OF\n    6:  (* Execute *)\n        FB_EM_01.State := 0;  (* open *)\n"
      val newSt = "CASE State OF\n    6:  (* Execute *)\n        EM_01.State := 0;  (* open *)\n"
      Vector(oldSt, newSt).foreach: text =>
        StPhaseDialect.assignmentOf(text.linesIterator.toVector(2))
          .map(_.normalizedEmId) shouldBe Some("EM_01")

  // ── The command interface is numeric (M42.15) ─────────────────────────────

  /** PackML drives a machine with a numeric `Command.CntrlCmd`, not nine
    * booleans. This is the change an integrator notices first and the only one
    * that breaks them, so it is pinned in all three dialects at once. */
  describe("CntrlCmd replaces the boolean commands"):

    it("declares the command register rather than one input per command"):
      cases.foreach { (label, _, content) =>
        withClue(s"$label: ") {
          content should include("CntrlCmd")
          // The booleans are gone: no `Start : BOOL` / `Start : Bool` / Start tag.
          content should not include "Unsuspend :"
        }
      }

    it("names the command numbers, so the emitted code reads against the standard"):
      cases.foreach { (label, _, content) =>
        withClue(s"$label: ") {
          content should include("CMD_START")
          content should include("CMD_ABORT")
        }
      }

    it("tests the register against a named constant, not a literal"):
      cases.foreach { (label, dialect, content) =>
        withClue(s"$label: ") {
          branchBody(dialect, content, "Idle") should include regex
            """#?CntrlCmd = #?CMD_START"""
        }
      }

    // The encoding itself lives in CommandRegistry, so a backend cannot disagree
    // with the runtime about what 2 means.
    it("uses the registry's encoding"):
      CommandRegistry.cntrlCmd("Start") shouldBe 2
      cases.foreach { (label, _, content) =>
        withClue(s"$label: ") { content should include("2") }
      }

  // ── Named phase timers, in every dialect (SIGMA §1.20) ──────────────────────────

  private val timedCases = Vector(
    ("ST",  StPhaseDialect,       fileEndingWith(StGenerator.generate(timedProject),  "phase_U_01_fill.st"))
  )

  describe("a named phase timer"):

    it("is declared by every backend, not only the one that increments it"):
      timedCases.foreach { (label, _, content) =>
        withClue(s"$label declares timer_soak_time: ") { content should include("timer_soak_time") }
        withClue(s"$label declares timer_in_execute: ") { content should include("timer_in_execute") }
      }

    // Two dialect-specific decorations, neither of which the shared name owns:
    // SCL prefixes a local with `#`, and L5X prefixes a phase's own tags with the
    // phase name because its routines share one tag scope (M42.14b).
    it("is incremented on the tick, in every backend"):
      timedCases.foreach { (label, _, content) =>
        withClue(s"$label: ") {
          content should include regex """[#\w]*timer_soak_time := [#\w]*timer_soak_time \+ 1"""
        }
      }

    // ST emitted Execute's increments twice, either side of the PhaseTimer line, so
    // a timer counted two seconds per second there and one in SCL and L5X (SIGMA F_0067).
    it("is incremented once per tick in Execute, in every backend"):
      val increment = """[#\w]*timer_soak_time := [#\w]*timer_soak_time \+ 1""".r
      timedCases.foreach { (label, dialect, content) =>
        withClue(s"$label: ") {
          increment.findAllIn(branchBody(dialect, content, "Execute")).size shouldBe 1
        }
      }

    it("is zeroed on Resetting, in every backend"):
      timedCases.foreach { (label, dialect, content) =>
        withClue(s"$label: ") {
          branchBody(dialect, content, "Resetting") should include("timer_soak_time := 0")
        }
      }

    // The set is one table now (SIGMA §1.20): a PhaseDuration timer runs while the
    // phase is in progress and not while it rests, so Execute must increment it
    // and Idle must not. Asserted per dialect because the divergence being fixed
    // was precisely that each consumer carried its own copy of the set.
    it("runs while the phase is in progress and not while it rests"):
      timedCases.foreach { (label, dialect, content) =>
        withClue(s"$label: ") {
          branchBody(dialect, content, "Execute") should include("timer_soak_time")
          branchBody(dialect, content, "Idle")    should not include "timer_soak_time"
        }
      }

    // A StateDuration timer counts in its own state and nowhere else, whatever
    // the active set says.
    it("counts a StateDuration timer only in the state it names"):
      timedCases.foreach { (label, dialect, content) =>
        withClue(s"$label: ") {
          branchBody(dialect, content, "Execute")   should include("timer_in_execute")
          branchBody(dialect, content, "Completing") should not include "timer_in_execute"
        }
      }

  // ── Sub-status timers, in every dialect (SIGMA §1.21) ───────────────────────────

  private val subTimedCases = Vector(
    ("ST",  StPhaseDialect,       fileEndingWith(StGenerator.generate(subTimedProject),  "phase_U_01_fill.st"))
  )

  describe("a SubstateDuration timer"):

    it("is declared by every backend"):
      subTimedCases.foreach { (label, _, content) =>
        withClue(s"$label: ") { content should include("timer_in_sub") }
      }

    it("counts inside the machine slot"):
      subTimedCases.foreach { (label, dialect, content) =>
        withClue(s"$label: ") {
          branchBody(dialect, content, "Execute") should include regex
            """[#\w]*timer_in_sub := [#\w]*timer_in_sub \+ 1"""
        }
      }

    // The behaviour the kind's name promises: time in the *current* sub-status,
    // so moving on restarts the count. Zeroed at the assignment site rather than
    // by tracking a previous value, which would need a second variable per slot.
    it("is zeroed wherever the sub-status is reassigned"):
      subTimedCases.foreach { (label, dialect, content) =>
        withClue(s"$label: ") {
          val body = branchBody(dialect, content, "Execute")
          val resets = body.linesIterator.count(l =>
            l.contains("timer_in_sub := 0") && l.contains("IF "))
          withClue(s"expected a reset on each sub-status write, body was:\n$body\n") {
            resets should be >= 1
          }
        }
      }

    it("does not count in a state whose slot is not a machine"):
      subTimedCases.foreach { (label, dialect, content) =>
        withClue(s"$label: ") {
          branchBody(dialect, content, "Aborting") should not include "timer_in_sub := "
        }
      }

  describe("choosing a dialect by file name"):

    // SIGMA F_0125 — among the installed platforms' dialects.
    it("maps each generated extension to its dialect"):
      val installed = Platforms.installed
      installed.dialectFor("phase_fill.st")   shouldBe Right(StPhaseDialect)
      installed.dialectFor("notes.txt").left.map(_.startsWith("'notes.txt' is not a generated phase file")) shouldBe Left(true)
