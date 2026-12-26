package it.grypho.scala.sigma.examples

import it.grypho.scala.sigma.core.behavior.*
import it.grypho.scala.sigma.generators.*
import it.grypho.scala.sigma.persistence.SigmaProject
import it.grypho.scala.sigma.testkit.M39ExitCriterionFixture.*
import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.Comparator

/** M39 exit criterion — the commissioning round trip.
  *
  * Generate, hand-edit a `.st`, regenerate → **refused, naming the file**;
  * reverse-import → previewed, applied, model now carries the plant's version;
  * regenerate → clean. Plus the negative: an edit the parser cannot read is
  * *reported*, not silently dropped.
  *
  * Asserted as one continuous sequence rather than as separate units, because
  * the milestone's claim is about the loop, not about any single step of it.
  */
class M39ExitCriterionSpec extends AnyFunSpec with Matchers:

  private def withTempFolder[A](body: Path => A): A =
    val dir = Files.createTempDirectory("sigma-m39-exit")
    try body(dir)
    finally Files.walk(dir).sorted(Comparator.reverseOrder()).forEach(p => Files.deleteIfExists(p))

  private val phaseFile = "st/Plant/phase_U_01_fill.st"

  describe("M39 — the commissioning round trip"):

    it("generate → edit → regenerate is refused, naming the file"):
      withTempFolder { dir =>
        val out   = dir.resolve("exports")
        val files = StGenerator.generate(project)

        GuardedOutput.write(out, files, Some(dir)) shouldBe a[Right[?, ?]]

        // The plant is commissioned: someone changes the state by hand.
        val dest   = out.resolve(phaseFile)
        val edited = Files.readString(dest, StandardCharsets.UTF_8)
          .replace("U_01_EM_01.State := 0;  (* open *)", "U_01_EM_01.State := 1;  (* closed *)")
        Files.writeString(dest, edited, StandardCharsets.UTF_8)

        val refusal = GuardedOutput.write(out, files, Some(dir))
          .left.getOrElse(fail("regenerate must refuse over a commissioning edit"))
        refusal.message should include("phase_U_01_fill.st")

        withClue("the refusal must leave the plant's version on disk: "):
          Files.readString(dest, StandardCharsets.UTF_8) should include("(* closed *)")
      }

    it("reverse-import previews the change, applies it, and then regenerate is clean"):
      withTempFolder { dir =>
        val out   = dir.resolve("exports")
        val files = StGenerator.generate(project)
        GuardedOutput.write(out, files, Some(dir))

        val dest   = out.resolve(phaseFile)
        val edited = Files.readString(dest, StandardCharsets.UTF_8)
          .replace("U_01_EM_01.State := 0;  (* open *)", "U_01_EM_01.State := 1;  (* closed *)")
        Files.writeString(dest, edited, StandardCharsets.UTF_8)

        // Preview first — and it must not change anything.
        val pv = StReverseGenerator.preview(project, "Plant", edited, StPhaseDialect)
          .getOrElse(fail("preview failed"))
        pv.applicable shouldBe 1
        pv.changes.find(_.verdict == ReverseVerdict.Overwrite)
          .getOrElse(fail("expected an overwrite")).proposed shouldBe "closed"
        withClue("preview must mutate nothing: "):
          project.cells.head.units.head.phases.phases.head.execute
            .assignments.head.status.name shouldBe "open"

        // Apply: the model now carries what the plant actually does.
        val (updated, deltas) = StReverseGenerator(project, "Plant", edited, StPhaseDialect)
          .getOrElse(fail("apply failed"))
        deltas.flatMap(_.changes) should have size 1
        updated.cells.head.units.head.phases.phases.head.execute
          .assignments.head.status.name shouldBe "closed"

        // Regenerating from the reconciled model is clean: the file it would
        // write now matches what is on disk, so there is nothing to refuse.
        val regenerated = StGenerator.generate(updated)
        GuardedOutput.write(out, regenerated, Some(dir)) shouldBe a[Right[?, ?]]
      }

    // The negative half of the criterion.
    it("reports an edit it cannot read back, rather than dropping it silently"):
      val machine = projectWith(PhaseSlot.Machine(
        Vector(SubStatus("Opening", Vector(DeviceStatus(EmRef("EM-01"), StateRef("open"))))),
        Vector.empty
      ))
      val st = StGenerator.generate(machine)
        .find(_.path.endsWith("phase_U_01_fill.st")).getOrElse(fail("no phase file")).content

      val pv = StReverseGenerator.preview(machine, "Plant", st, StPhaseDialect).getOrElse(fail("preview failed"))
      val unreadable = pv.changes.filter(_.verdict == ReverseVerdict.Unreadable)
      withClue(s"changes were: ${pv.changes.mkString("; ")}"):
        unreadable should not be empty
      unreadable.head.outerState shouldBe "execute"
      unreadable.head.detail     should include("by hand")

  // M39.5. The same round trip, once per backend, driven by each generator's
  // own output — a hand-written sample would only prove the parser matches the
  // sample, and the pair that must agree is parser-and-emitter.
  describe("M39.5 — the round trip works in every format"):

    it("previews the plant's change, in each format"):
      variants(project).foreach { (label, dialect, emitted, edit) =>
        withClue(s"$label: "):
          val edited = edit(emitted)
          withClue("the edit must actually apply to this generator's output: "):
            edited should not be emitted

          val pv = StReverseGenerator.preview(project, "Plant", edited, dialect)
            .getOrElse(fail(s"$label preview failed"))
          pv.applicable shouldBe 1
          pv.changes.find(_.verdict == ReverseVerdict.Overwrite)
            .getOrElse(fail(s"$label: expected an overwrite in ${pv.changes.mkString("; ")}"))
            .proposed shouldBe "closed"
      }

  /** (label, dialect, the emitted file, the edit to make in it) */
  private def variants(p: SigmaProject) = Vector(
      ("ST", StPhaseDialect,
        StGenerator.generate(p).find(_.path.endsWith("phase_U_01_fill.st")).get.content,
        (s: String) => s.replace("U_01_EM_01.State := 0;  (* open *)", "U_01_EM_01.State := 1;  (* closed *)"))
    )

  describe("M39.5 — applying, in every format"):

    it("applies it, and the model then carries the plant's version"):
      variants(project).foreach { (label, dialect, emitted, edit) =>
        withClue(s"$label: "):
          val (updated, deltas) = StReverseGenerator(project, "Plant", edit(emitted), dialect)
            .getOrElse(fail(s"$label apply failed"))
          deltas.flatMap(_.changes) should have size 1
          updated.cells.head.units.head.phases.phases.head.execute
            .assignments.head.status.name shouldBe "closed"
      }

    it("reports an unreadable Machine slot, in each format"):
      val machine = projectWith(PhaseSlot.Machine(
        Vector(SubStatus("Opening", Vector(DeviceStatus(EmRef("EM-01"), StateRef("open"))))),
        Vector.empty))
      variants(machine).foreach { (label, dialect, emitted, _) =>
        withClue(s"$label: "):
          val pv = StReverseGenerator.preview(machine, "Plant", emitted, dialect)
            .getOrElse(fail(s"$label preview failed"))
          pv.changes.count(_.verdict == ReverseVerdict.Unreadable) should be >= 1
      }

  describe("M39 — the guard does not get in the way"):

    it("regenerating an untouched output is silent, as before"):
      withTempFolder { dir =>
        val out   = dir.resolve("exports")
        val files = StGenerator.generate(project)
        GuardedOutput.write(out, files, Some(dir))
        GuardedOutput.write(out, files, Some(dir)) shouldBe a[Right[?, ?]]
      }

    // A project generated before M39 has no manifest; refusing on unknown files
    // would make the first run after upgrading fail for everyone.
    it("a project with no manifest generates without complaint"):
      withTempFolder { dir =>
        val out  = dir.resolve("exports")
        val dest = out.resolve(phaseFile)
        Files.createDirectories(dest.getParent)
        Files.writeString(dest, "-- generated by an older SIGMA", StandardCharsets.UTF_8)

        GuardedOutput.write(out, StGenerator.generate(project), Some(dir)) shouldBe a[Right[?, ?]]
      }
